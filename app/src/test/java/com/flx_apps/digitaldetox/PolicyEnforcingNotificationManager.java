package com.flx_apps.digitaldetox;

import android.app.NotificationManager;

import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowNotificationManager;

/**
 * A notification manager that refuses to change the interruption filter without Do Not Disturb
 * access, as Android does. Robolectric's own lets any caller change it.
 */
@Implements(NotificationManager.class)
public class PolicyEnforcingNotificationManager extends ShadowNotificationManager {

    @Override
    @Implementation
    protected void setInterruptionFilter(int interruptionFilter) {
        if (!isNotificationPolicyAccessGranted()) {
            throw new SecurityException("Notification policy access denied");
        }
        super.setInterruptionFilter(interruptionFilter);
    }
}
