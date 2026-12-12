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
    /** What the owner (or the idle timer) last chose: on or off. Survives a reboot; where the switch itself can't
     *  be read (Android 17), this is what says adb should come back after one. */
    static final String PREF_WANTED = "adb_wanted";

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
            if (!on && !"1".equals(Settings.Global.getString(c.getContentResolver(), Settings.Global.ADB_ENABLED))) {
                // The switch already reads off (or can't be read) while adbd runs: it was started directly (after
                // a reboot, by after-reboot.sh or the root service). Writing 0 again changes nothing and Android
                // stops nothing, so switch it on and off: the change to off is what stops adbd.
                Settings.Global.putInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, 1);
                try { Thread.sleep(500); } catch (InterruptedException ignored) { }
            }
            Settings.Global.putInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, on ? 1 : 0);
            Log.i(RelayService.TAG, "adb switched " + (on ? "on" : "off") + ": " + why);
            CommandLog.init(c);
            CommandLog.announce(CommandLog.APP, (on ? "adb opened" : "adb closed") + " (" + why + ")");
            RelayService.prefs(c).edit().putBoolean(PREF_WANTED, on).putString("last_switch",
                    (on ? "opened" : "closed") + " " + new java.text.SimpleDateFormat("dd/MM HH:mm").format(new java.util.Date())
                            + " (" + why + ")").apply();
            return true;
        } catch (SecurityException e) {
            Log.w(RelayService.TAG, "adb switch: " + e);
            return false;
        }
    }
}
