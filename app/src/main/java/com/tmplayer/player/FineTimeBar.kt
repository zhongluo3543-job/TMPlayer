package com.tmplayer.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Region
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.tmplayer.i18n.L
import com.tmplayer.i18n.Translator
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.TimeBar

/**
 * Media3's bar with the app's rounded track, accessibility wording and remote-key behaviour.
 * Touch seeking is intentionally plain: horizontal finger position maps directly to the timeline.
 * Vertical movement is ignored, so neither custom fine-scrub scaling nor Media3's vertical
 * fine-scrub gesture changes the drag speed.
 *
 * Media3 draws the track square-ended; here its two ends are cut round ([onDraw]), the pill of the
 * reference's bar (design/player-glass), and the drag dot stays whole wherever it stands. The bar
 * reaches past its parent's side padding (player_timebar_inset) so the track meets the margins, so that parent must not clip to its padding: a dot at either end stands half in it.
 */
@UnstableApi
class FineTimeBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : DefaultTimeBar(context, attrs, defStyleAttr) {

    /** The increment set from outside, for TalkBack's scroll actions; a key's step is set around it. */
    private var accessibilityIncrementMs = 0L
    private var durationMs = 0L
    private var pendingRemoteKeyCode = KeyEvent.KEYCODE_UNKNOWN
    private var pendingRemoteDownTime = 0L
    private var pendingRemoteBecameDrag = false
    private var remoteDragActive = false
    private var remoteDragDirection = 0
    private var remoteDragX = 0f
    private var remoteDragDownTime = 0L
    private var remoteDragLastFrameAt = 0L
    private val remoteDragHandler = Handler(Looper.getMainLooper())
    private val remoteLongPress = Runnable {
        val keyCode = pendingRemoteKeyCode
        if (!remoteDragActive && keyCode != KeyEvent.KEYCODE_UNKNOWN) {
            remoteDragDirection = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
            val now = SystemClock.uptimeMillis()
            startRemoteDrag(KeyEvent(pendingRemoteDownTime, now, KeyEvent.ACTION_DOWN, keyCode, 1))
        }
    }
    private val remoteDragFrame = object : Runnable {
        override fun run() {
            if (!remoteDragActive) return
            val now = SystemClock.uptimeMillis()
            // Use real elapsed time so a delayed UI frame catches up instead of slowing the drag.
            val elapsed = (now - remoteDragLastFrameAt).coerceAtLeast(0L)
            remoteDragLastFrameAt = now
            val (left, right) = trackBounds()
            val speed = (right - left) / REMOTE_DRAG_TRAVERSE_MS
            remoteDragX = (remoteDragX + remoteDragDirection.toFloat() * speed * elapsed.toFloat()).coerceIn(left, right)
            dispatchRemoteTouch(MotionEvent.ACTION_MOVE, remoteDragX, now)
            remoteDragHandler.postDelayed(this, REMOTE_DRAG_FRAME_MS)
        }
    }

    override fun setKeyTimeIncrement(time: Long) {
        accessibilityIncrementMs = time
        super.setKeyTimeIncrement(time)
    }

    override fun setDuration(duration: Long) {
        durationMs = duration
        super.setDuration(duration)
    }

    private var positionMs = 0L

    override fun setPosition(position: Long) {
        positionMs = position
        super.setPosition(position)
    }

    // The track's figures as Media3 reads them from the same attributes, for the round ends.
    private val barHeightPx: Int
    private val scrubberPx: Int
    private val draggedPx: Int
    private val scrubberPaddingPx: Int

    /** Where a drag (or a remote's scrub) holds the dot, null while none is under way. */
    private var scrubAt: Long? = null
    private val ends = Path()
    private val cut = Path()

    init {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density + 0.5f).toInt()
        val a = context.obtainStyledAttributes(attrs, androidx.media3.ui.R.styleable.DefaultTimeBar, defStyleAttr, 0)
        try {
            barHeightPx = a.getDimensionPixelSize(androidx.media3.ui.R.styleable.DefaultTimeBar_bar_height, dp(MEDIA3_BAR_DP))
            scrubberPx = a.getDimensionPixelSize(androidx.media3.ui.R.styleable.DefaultTimeBar_scrubber_enabled_size, dp(MEDIA3_SCRUBBER_DP))
            draggedPx = a.getDimensionPixelSize(androidx.media3.ui.R.styleable.DefaultTimeBar_scrubber_dragged_size, dp(MEDIA3_DRAGGED_DP))
            val disabled = a.getDimensionPixelSize(androidx.media3.ui.R.styleable.DefaultTimeBar_scrubber_disabled_size, 0)
            // Media3's own inset of the track from each side, so the dot fits at either end.
            scrubberPaddingPx = (maxOf(disabled, scrubberPx, draggedPx) + 1) / 2
        } finally {
            a.recycle()
        }
        addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                scrubAt = position
            }

            override fun onScrubMove(timeBar: TimeBar, position: Long) {
                scrubAt = position
            }

            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                scrubAt = null
            }
        })
    }

    /**
     * Media3's track with round ends: the four corners outside a half circle at each end are cut
     * away before Media3 draws, all but where the dot stands, so a dot at the very start or end is
     * never nicked. The track stands where Media3 lays it out (centred, inset by the dot's half).
     */
    override fun onDraw(canvas: Canvas) {
        val left = paddingLeft + scrubberPaddingPx.toFloat()
        val right = width - paddingRight - scrubberPaddingPx.toFloat()
        val top = ((height - barHeightPx) / 2).toFloat()
        val bottom = top + barHeightPx
        val r = barHeightPx / 2f
        if (barHeightPx <= 1 || right - left < 2 * r) {
            super.onDraw(canvas)
            return
        }
        val middle = top + r
        ends.reset()
        ends.addRect(left, top, left + r, bottom, Path.Direction.CW)
        ends.addRect(right - r, top, right, bottom, Path.Direction.CW)
        cut.reset()
        cut.addCircle(left + r, middle, r, Path.Direction.CW)
        cut.addCircle(right - r, middle, r, Path.Direction.CW)
        ends.op(cut, Path.Op.DIFFERENCE)
        if (durationMs > 0 && isEnabled) {
            val at = (scrubAt ?: positionMs).coerceIn(0L, durationMs)
            val x = left + (right - left) * (at.toFloat() / durationMs)
            cut.reset()
            cut.addCircle(x, middle, (if (scrubAt != null) draggedPx else scrubberPx) / 2f + 1f, Path.Direction.CW)
            ends.op(cut, Path.Op.DIFFERENCE)
        }
        val save = canvas.save()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            canvas.clipOutPath(ends)
        } else {
            @Suppress("DEPRECATION")
            canvas.clipPath(ends, Region.Op.DIFFERENCE)
        }
        super.onDraw(canvas)
        canvas.restoreToCount(save)
    }

    /**
     * What TalkBack reads (WP-17): the app's own name for the bar and "12:03 of 1:42:10" as its
     * state, in place of Media3's bare position. Worked out when a reader asks, never on a tick, so
     * a playing video sends no stream of state changes. Below Android 11 the state rides in the name.
     */
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val clock = Translator.messages.formatter
        val state = if (durationMs > 0) L.playerPositionOf(clock.clock(positionMs), clock.clock(durationMs)) else clock.clock(positionMs)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            info.contentDescription = L.playerSeekBar
            info.stateDescription = state
        } else {
            info.contentDescription = L.playerSeekBar + ", " + state
        }
    }

    /**
     * TalkBack's scroll forward and back move by the 10 s of the skip buttons ([Skip.BUTTON_MS]), not
     * by the 30 s stride the keys keep. Media3 reads the increment as it handles the action, so it is
     * swapped for that call alone.
     */
    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        if (action != ACTION_SCROLL_FORWARD && action != ACTION_SCROLL_BACKWARD) return super.performAccessibilityAction(action, arguments)
        super.setKeyTimeIncrement(Skip.BUTTON_MS)
        return try {
            super.performAccessibilityAction(action, arguments)
        } finally {
            if (accessibilityIncrementMs > 0L) super.setKeyTimeIncrement(accessibilityIncrementMs)
        }
    }

    /**
     * A short Left/Right press keeps the quick two-percent nudge. Holding either key past the
     * long-press threshold becomes a physical thumb drag: pixels move across the actual track and
     * the final touch position maps to time. The video is not seeked until the drag is released.
     */
    var remoteSteps = false

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!remoteSteps || !isEnabled || !isHorizontalArrow(keyCode)) {
            return super.onKeyDown(keyCode, event)
        }
        if (remoteDragActive) {
            remoteDragDirection = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
            return true
        }
        if (event.repeatCount == 0) {
            clearPendingRemoteKey()
            pendingRemoteKeyCode = keyCode
            pendingRemoteDownTime = event.downTime
            pendingRemoteBecameDrag = false
            remoteDragHandler.postDelayed(remoteLongPress, REMOTE_DRAG_HOLD_MS)
            return true
        }
        if (pendingRemoteKeyCode != keyCode) return true
        if (event.eventTime - pendingRemoteDownTime >= REMOTE_DRAG_HOLD_MS) {
            remoteDragHandler.removeCallbacks(remoteLongPress)
            remoteDragDirection = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
            if (startRemoteDrag(event)) return true
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (!remoteSteps || !isHorizontalArrow(keyCode) || pendingRemoteKeyCode != keyCode) {
            return super.onKeyUp(keyCode, event)
        }
        remoteDragHandler.removeCallbacks(remoteLongPress)
        if (pendingRemoteBecameDrag) {
            if (remoteDragActive) finishRemoteDrag(commit = true)
        } else {
            // A tap is still the quick nudge; only a hold changes into a drag.
            val down = KeyEvent(pendingRemoteDownTime, event.eventTime, KeyEvent.ACTION_DOWN, keyCode, 0)
            val step = PlayerRemoteKeys.barStepMs(0, PlayerRemoteKeys.TV_JUMP_MS, event.eventTime, SystemClock.uptimeMillis(), 0L, durationMs)
            if (step > 0L) {
                super.setKeyTimeIncrement(step)
                try {
                    super.onKeyDown(keyCode, down)
                    val finish = KeyEvent(event.downTime, event.eventTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0)
                    super.onKeyDown(KeyEvent.KEYCODE_ENTER, finish)
                } finally {
                    if (accessibilityIncrementMs > 0L) super.setKeyTimeIncrement(accessibilityIncrementMs)
                }
            }
        }
        clearPendingRemoteKey()
        return true
    }

    /** Starts a remote drag whose hold threshold was already handled by PlayerActivity. */
    fun beginRemoteDragFromActivity(keyCode: Int, downTime: Long): Boolean {
        if (!isEnabled || !isHorizontalArrow(keyCode) || durationMs <= 0L) return false
        clearPendingRemoteKey()
        pendingRemoteKeyCode = keyCode
        pendingRemoteDownTime = downTime
        remoteDragDirection = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
        val now = SystemClock.uptimeMillis()
        return startRemoteDrag(KeyEvent(downTime, now, KeyEvent.ACTION_DOWN, keyCode, 1))
    }

    fun updateRemoteDragDirectionFromActivity(keyCode: Int) {
        if (remoteDragActive && isHorizontalArrow(keyCode)) {
            remoteDragDirection = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
        }
    }

    fun finishRemoteDragFromActivity(commit: Boolean) {
        if (remoteDragActive) finishRemoteDrag(commit)
        clearPendingRemoteKey()
    }

    private fun isHorizontalArrow(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT

    private fun trackBounds(): Pair<Float, Float> =
        (paddingLeft + scrubberPaddingPx).toFloat() to (width - paddingRight - scrubberPaddingPx).toFloat()

    private fun positionX(position: Long): Float {
        val (left, right) = trackBounds()
        if (durationMs <= 0L || right <= left) return left
        return left + (right - left) * (position.coerceIn(0L, durationMs).toFloat() / durationMs)
    }

    private fun startRemoteDrag(event: KeyEvent): Boolean {
        if (durationMs <= 0L || width <= 0) return false
        val (left, right) = trackBounds()
        if (right <= left) return false
        remoteDragActive = true
        pendingRemoteBecameDrag = true
        remoteDragDownTime = event.downTime
        remoteDragLastFrameAt = SystemClock.uptimeMillis()
        remoteDragX = positionX(positionMs)
        dispatchRemoteTouch(MotionEvent.ACTION_DOWN, remoteDragX, event.eventTime)
        remoteDragHandler.removeCallbacks(remoteDragFrame)
        remoteDragHandler.postDelayed(remoteDragFrame, REMOTE_DRAG_FRAME_MS)
        return true
    }

    /** The same track coordinates as a finger drag; no percentage-of-duration stepping. */
    private fun dispatchRemoteTouch(action: Int, x: Float, eventTime: Long) {
        val touch = MotionEvent.obtain(remoteDragDownTime, eventTime, action, x, height / 2f, 0)
        try {
            super.onTouchEvent(touch)
        } finally {
            touch.recycle()
        }
    }

    private fun finishRemoteDrag(commit: Boolean) {
        if (!remoteDragActive) return
        remoteDragHandler.removeCallbacks(remoteLongPress)
        remoteDragHandler.removeCallbacks(remoteDragFrame)
        remoteDragActive = false
        dispatchRemoteTouch(
            if (commit) MotionEvent.ACTION_UP else MotionEvent.ACTION_CANCEL,
            remoteDragX,
            SystemClock.uptimeMillis(),
        )
        remoteDragDirection = 0
    }

    private fun clearPendingRemoteKey() {
        remoteDragHandler.removeCallbacks(remoteLongPress)
        pendingRemoteKeyCode = KeyEvent.KEYCODE_UNKNOWN
        pendingRemoteDownTime = 0L
        pendingRemoteBecameDrag = false
    }

    override fun onDetachedFromWindow() {
        finishRemoteDrag(commit = false)
        clearPendingRemoteKey()
        super.onDetachedFromWindow()
    }

    /** Horizontal-only direct dragging; vertical movement never changes the seek rate. */
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val direct = MotionEvent.obtain(event)
        direct.setLocation(event.x, height / 2f)
        return try {
            super.onTouchEvent(direct)
        } finally {
            direct.recycle()
        }
    }

}

/** Media3's DefaultTimeBar defaults, for a bar whose XML leaves one out. */
private const val REMOTE_DRAG_HOLD_MS = 1_000L
private const val REMOTE_DRAG_FRAME_MS = 16L
// Match the former 2%-per-150 ms rate, but move the physical thumb continuously in track pixels.
private const val REMOTE_DRAG_TRAVERSE_MS = 7_500f

private const val MEDIA3_BAR_DP = 4
private const val MEDIA3_SCRUBBER_DP = 12
private const val MEDIA3_DRAGGED_DP = 16

/** Android's accessibility scroll actions (AccessibilityNodeInfo.ACTION_SCROLL_FORWARD and BACKWARD). */
private const val ACTION_SCROLL_FORWARD = 4096
private const val ACTION_SCROLL_BACKWARD = 8192

