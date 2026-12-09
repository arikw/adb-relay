package net.wzmn.adbrelay;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;
import android.util.Log;

/**
 * The phone's "USB debugging" switch (Settings.Global.ADB_ENABLED), which turns the whole adb service on
 * or off: USB, port 5555 and wireless debugging alike. Needs WRITE_SECURE_SETTINGS, which Guard grants
 * this app through its own adb connection.
 */
final class AdbSwitch {
    static boolean canControl(Context c) {
        return c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * adb is on: the switch says so, or adbd answers on its port inside the phone. (On Android 17 an app may not
     * be able to read the switch, and then reads it as off; adbd answering settles it.)
     */
    static boolean isOn(Context c) {
        return "1".equals(Settings.Global.getString(c.getContentResolver(), Settings.Global.ADB_ENABLED))
                || RelayService.adbUp;
    }

    /** Returns false if this app may not change the switch. */
    static boolean set(Context c, boolean on, String why) {
        if (!canControl(c)) return false;
        try {
            Settings.Global.putInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, on ? 1 : 0);
            Log.i(RelayService.TAG, "adb switched " + (on ? "on" : "off") + ": " + why);
            CommandLog.init(c);
            CommandLog.announce(CommandLog.APP, (on ? "adb opened" : "adb closed") + " (" + why + ")");
            RelayService.prefs(c).edit().putString("last_switch",
                    (on ? "opened" : "closed") + " " + new java.text.SimpleDateFormat("dd/MM HH:mm").format(new java.util.Date())
                            + " (" + why + ")").apply();
            return true;
        } catch (SecurityException e) {
            Log.w(RelayService.TAG, "adb switch: " + e);
            return false;
        }
    }
}
