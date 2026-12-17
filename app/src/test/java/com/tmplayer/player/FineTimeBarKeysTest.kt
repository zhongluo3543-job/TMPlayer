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

    private fun hold(keyCode: Int, repeats: Int, everyMs: Long = 50) {
        val down = SystemClock.uptimeMillis()
        for (repeat in 0 until repeats) {
            val now = SystemClock.uptimeMillis()
            bar.onKeyDown(keyCode, KeyEvent(down, now, KeyEvent.ACTION_DOWN, keyCode, repeat))
            idle(everyMs)
        }
    }

    @Test
    fun `one press moves exactly one percent in either direction`() {
        val duration = 120 * 60_000L
        val start = 10 * 60_000L
        val onePercent = duration / 100
        load(duration, start)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(start + onePercent, moves.last())
        press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(start, moves.last())
        release(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("release commits the scrub once", listOf(start), commits)
    }

    @Test
    fun `held arrows repeat one percent steps at a safe pace and commit once`() {
        val duration = 120 * 60_000L
        load(duration, 0)
        hold(KeyEvent.KEYCODE_DPAD_RIGHT, repeats = 10)
        assertTrue("nothing commits while held", commits.isEmpty())
        release(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("release commits exactly once", 1, commits.size)
        // 50 ms repeats are accepted every 150 ms; each accepted repeat is one percent.
        assertEquals(duration / 100 * 4, commits.single())
    }

    @Test
    fun `stale queued repeats are ignored`() {
        val duration = 120 * 60_000L
        load(duration, 0)
        val down = SystemClock.uptimeMillis()
        press(KeyEvent.KEYCODE_DPAD_RIGHT, eventTime = down)
        idle(400)
        val now = SystemClock.uptimeMillis()
        // A repeat created 300 ms ago is stale and must not move the seek target.
        bar.onKeyDown(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent(down, now - 300, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 1))
        assertEquals(listOf(duration / 100), moves)
        release(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(listOf(duration / 100), commits)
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
    fun `TalkBack scroll remains ten seconds and does not change the one percent key step`() {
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
        assertEquals(listOf(72_000L), commits)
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
