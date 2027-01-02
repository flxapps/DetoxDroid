package com.flx_apps.digitaldetox

import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.flx_apps.digitaldetox.features.BreakDoomScrollingFeature
import com.flx_apps.digitaldetox.rules.RuleGroup
import com.flx_apps.digitaldetox.rules.RuleGroups
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Writing in a chat is no doomscrolling. The chat's list sends a scroll event with no distance in
 * either direction each time it is laid out anew: for a message that comes in, or the text field
 * growing by a line.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TypingIsNoDoomScrollingTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var group: RuleGroup

    @Before
    fun setUp() {
        DetoxDroidApplication.appContext = RuntimeEnvironment.getApplication()
        group = RuleGroups.create {
            name = "Chats"
            appExceptions = setOf(MESSENGER)
            scrollBreakAfterMs = 3 * 60_000L
        }
    }

    @After
    fun tearDown() = RuleGroups.delete(group.id)

    private fun chatListEvent(deltaY: Int) = BreakDoomScrollingFeature.onScrollEvent(
        context, MESSENGER, scrollViewId = 1, scrollViewSize = 50, viewIdResourceName = null,
        accessibilityEvent = AccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED).apply {
            packageName = MESSENGER
            className = "androidx.recyclerview.widget.RecyclerView"
            scrollDeltaX = 0
            scrollDeltaY = deltaY
        }
    )

    @Test
    fun `a chat list laid out anew every two seconds for four minutes brings up no break`() {
        chatListEvent(deltaY = 40)
        repeat(120) {
            SystemClock.sleep(Duration.ofSeconds(2).toMillis())
            chatListEvent(deltaY = 0)
        }
        assertNull(shadowOf(context).nextStartedService)
    }

    private companion object {
        const val MESSENGER = "com.example.messenger"
    }
}
