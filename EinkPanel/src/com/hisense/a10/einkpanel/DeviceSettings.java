/*
 * Hisense A10 (HNR667N): the hisense_* settings are device-wide (front light, e-ink modes, side
 * button, lock screen image) and live in the owner's (user 0) Settings.System, which
 * com.hisense.a10.eink (system_server) reads. This app runs as the user in front, so it reads
 * and writes them for user 0 explicitly (INTERACT_ACROSS_USERS_FULL, platform-signed).
 */

package com.hisense.a10.einkpanel;

import android.content.ContentResolver;
import android.os.UserHandle;
import android.provider.Settings;

final class DeviceSettings {
    private DeviceSettings() {
    }

    static int getInt(ContentResolver cr, String key, int def) {
        return Settings.System.getIntForUser(cr, key, def, UserHandle.USER_SYSTEM);
    }

    static void putInt(ContentResolver cr, String key, int value) {
        Settings.System.putIntForUser(cr, key, value, UserHandle.USER_SYSTEM);
    }

    static String getString(ContentResolver cr, String key) {
        return Settings.System.getStringForUser(cr, key, UserHandle.USER_SYSTEM);
    }

    static void putString(ContentResolver cr, String key, String value) {
        Settings.System.putStringForUser(cr, key, value, UserHandle.USER_SYSTEM);
    }
}
