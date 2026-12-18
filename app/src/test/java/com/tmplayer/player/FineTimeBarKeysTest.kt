package com.tmplayer.player

import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.TimeBar
import com.tmplayer.i18n.L
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Remote arrows scrub continuously while held and commit once as soon as the key is released. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FineTimeBarKeysTest {

    private lateinit var bar: FineTimeBar
    private val commits = mutableListOf<Long>()
    private val moves = mutableListOf<Long>()

    @Before
    fun setUp() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val root = FrameLayout(activity)
        activity.setContentView(root)
        bar = FineTimeBar(activity)
        bar.remoteSteps = true
        root.addView(bar, FrameLayout.LayoutParams(960, 48))
        bar.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(960, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(48, android.view.View.MeasureSpec.EXACTLY),
        )
        bar.layout(0, 0, 960, 48)
        bar.setKeyTimeIncrement(Skip.BAR_MS)
        bar.addListener(object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) { moves += position }
            override fun onScrubMove(timeBar: TimeBar, position: Long) { moves += position }
            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                if (!canceled) commits += position
            }
        })
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun load(durationMs: Long, positionMs: Long) {
        bar.setDuration(durationMs)
        bar.setPosition(positionMs)
    }

    private fun press(keyCode: Int, repeat: Int = 0, eventTime: Long = SystemClock.uptimeMillis()) {
        val down = eventTime
        bar.onKeyDown(keyCode, KeyEvent(down, eventTime, KeyEvent.ACTION_DOWN, keyCode, repeat))
    }

    private fun release(keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        bar.onKeyUp(keyCode, KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
    }

    @Test
    fun `one press moves exactly two percent in either direction`() {
        val duration = 120 * 60_000L
        val start = 10 * 60_000L
        val twoPercent = duration / 50
        load(duration, start)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        release(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("a short press keeps the quick two-percent nudge", listOf(start + twoPercent), commits)
        bar.setPosition(start + twoPercent)
        commits.clear()
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        release(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("the reverse tap returns to the starting position", listOf(start), commits)
    }

    @Test
    fun `long hold keeps moving without repeat gaps and commits on release`() {
        val duration = 120 * 60_000L
        val start = duration / 2
        load(duration, start)
        val down = SystemClock.uptimeMillis()
        press(KeyEvent.KEYCODE_DPAD_RIGHT, eventTime = down)
        // The scheduled long-press transition starts the drag without needing repeat events.
        // Keep holding beyond the old idle timeout: the thumb must continue moving without a pause.
        idle(1_400)
        assertTrue("the preview thumb keeps moving while held", moves.size > 10)
        assertTrue("the thumb follows the track to the right", moves.last() > start)
        assertTrue("the player is not committed during the drag", commits.isEmpty())
        val landing = moves.last()
        release(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("release commits the landing position once", listOf(landing), commits)
    }

    @Test
    fun `activity managed hold starts immediately and commits once on release`() {
        val duration = 120 * 60_000L
        val start = duration / 2
        load(duration, start)
        assertTrue(bar.beginRemoteDragFromActivity(KeyEvent.KEYCODE_DPAD_RIGHT, SystemClock.uptimeMillis()))
        idle(240)
        assertTrue("the activity-managed drag moves the preview thumb", moves.size > 1)
        assertTrue("the player is not committed before release", commits.isEmpty())
        val landing = moves.last()
        bar.finishRemoteDragFromActivity(commit = true)
        assertEquals(listOf(landing), commits)
    }

    @Test
    fun `stale queued repeats are ignored`() {
        val duration = 120 * 60_000L
        load(duration, 0)
        val down = SystemClock.uptimeMillis()
        press(KeyEvent.KEYCODE_DPAD_RIGHT, eventTime = down)
        idle(400)
        val now = SystemClock.uptimeMillis()
        // A queued repeat that was generated too early cannot turn this tap into a drag.
        bar.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(down, now - 300, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 1))
        assertTrue("no scrub starts before the long-press threshold", moves.isEmpty())
        release(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(listOf(duration / 50), commits)
    }

    @Test
    fun `unknown duration keeps the ten second fallback increment`() {
        assertEquals(
            PlayerRemoteKeys.TV_JUMP_MS,
            PlayerRemoteKeys.barStepMs(
                repeatCount = 0,
                baseMs = PlayerRemoteKeys.TV_JUMP_MS,
                eventMs = 0L,
                nowMs = 0L,
                lastStepMs = 0L,
                durationMs = 0L,
            ),
        )
        // Media3 cannot scrub a live stream with no duration, so the view must not invent a target.
        assertTrue(moves.isEmpty())
    }

    @Test
    fun `TalkBack scroll remains ten seconds and does not change the two percent key step`() {
        load(120 * 60_000L, 0)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        release(KeyEvent.KEYCODE_DPAD_RIGHT)
        commits.clear()
        bar.setPosition(72_000L)
        assertTrue(bar.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        assertEquals(listOf(82_000L), commits)
        commits.clear()
        bar.setPosition(0)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        release(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(listOf(144_000L), commits)
    }

    @Test
    fun `TalkBack name and position state remain available`() {
        load(6_130_000L, 723_000L)
        val info = bar.createAccessibilityNodeInfo()
        assertEquals("android.widget.SeekBar", info.className)
        assertEquals(L.playerSeekBar, info.contentDescription)
        assertEquals(L.playerPositionOf("12:03", "1:42:10"), info.stateDescription)
        bar.setPosition(3_723_000L)
        assertEquals(L.playerPositionOf("1:02:03", "1:42:10"), bar.createAccessibilityNodeInfo().stateDescription)
    }

    @Test
    fun `TalkBack scroll actions are offered and move ten seconds`() {
        load(6_130_000L, 723_000L)
        val ids = bar.createAccessibilityNodeInfo().actionList.map { it.id }
        assertTrue("scroll forward", 4096 in ids)
        assertTrue("scroll backward", 8192 in ids)
        assertTrue(bar.performAccessibilityAction(4096, null))
        assertEquals(listOf(733_000L), commits)
        bar.setPosition(733_000L)
        assertTrue(bar.performAccessibilityAction(8192, null))
        assertEquals(listOf(733_000L, 723_000L), commits)
    }
}
