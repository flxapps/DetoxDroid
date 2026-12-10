package com.flx_apps.digitaldetox;

import android.content.ContentResolver;
import android.provider.Settings;

import com.flx_apps.digitaldetox.features.GrayscaleAppsFeatureKt;

import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowSettings;

/**
 * Secure settings as a system has them that refuses writes to extra dim even to an app holding
 * WRITE_SECURE_SETTINGS. Every other key is stored as usual.
 */
@Implements(Settings.Secure.class)
public class RefusingExtraDimSecure extends ShadowSettings.ShadowSecure {

    @Implementation
    protected static boolean putInt(ContentResolver resolver, String name, int value) {
        if (GrayscaleAppsFeatureKt.EXTRA_DIM.equals(name)) {
            throw new SecurityException("Settings key: <" + name + "> is not readable.");
        }
        return ShadowSettings.ShadowSecure.putInt(resolver, name, value);
    }
}
