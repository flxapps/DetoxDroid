package com.flx_apps.digitaldetox

import android.app.Application
import android.app.NotificationManager
import com.flx_apps.digitaldetox.features.DoNotDisturbFeature
import com.flx_apps.digitaldetox.util.AccessibilityEventUtil
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Do Not Disturb access can be taken away in the system settings while the feature is on. The
 * service runs the feature when it starts, when it stops and on every app switch, and it shares
 * its process with the app, so none of these may throw.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    application = Application::class,
    sdk = [34],
    shadows = [PolicyEnforcingNotificationManager::class]
)
class DoNotDisturbAccessRevokedTest {

    @Test
    fun revokedAccessLeavesTheFilterAsItIs() {
        val context = RuntimeEnvironment.getApplication()
        DetoxDroidApplication.appContext = context
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        val access = shadowOf(notificationManager)

        access.setNotificationPolicyAccessGranted(true)
        DoNotDisturbFeature.onStart(context)
        assertEquals(
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            notificationManager.currentInterruptionFilter
        )

        // the user switches Do Not Disturb off, then takes the access away
        notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        access.setNotificationPolicyAccessGranted(false)

        DoNotDisturbFeature.onAppOpened(
            context, "com.example.feed", AccessibilityEventUtil.createEvent()
        )
        DoNotDisturbFeature.onPause(context)
        DoNotDisturbFeature.onStart(context)
        assertEquals(
            NotificationManager.INTERRUPTION_FILTER_ALL,
            notificationManager.currentInterruptionFilter
        )
    }
}
