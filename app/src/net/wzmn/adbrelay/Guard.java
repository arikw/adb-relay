package net.wzmn.adbrelay;

import android.content.Context;
import android.provider.Settings;

/**
 * Puts back, after every boot, the two firewall rules that guard adbd's port 5555 (they don't survive a
 * reboot). Runs them as root through adb, with this app's own approved key:
 *  1. INPUT:  drop connections to 5555 that come from outside the phone.
 *  2. OUTPUT: inside the phone, only this app's uid may connect to 5555; every other app is refused at once
 *     (before adbd could even show an "Allow debugging?" dialog).
 */
final class Guard {
    static final String PREF_APPROVED = "adb_key_approved";
    static final String PREF_RULES_BOOT = "rules_boot";
    /** When this app last got into adb with its key, and whether its key, once approved, stopped working. */
    static final String PREF_KEY_USED_AT = "key_used_at", PREF_KEY_LOST = "key_lost";
    static final long KEY_USE_EVERY_MS = 24 * 3600_000L;

    /** Shown on the app's screen. */
    static volatile String status = "";
    static volatile boolean rulesOk = false;

    static String rulesScript(int uid) {
        String p = String.valueOf(RelayService.ADB_PORT);
        String in = "INPUT -p tcp --dport " + p + " ! -i lo -j DROP";
        String outRule = "OUTPUT -o lo -p tcp --dport " + p + " -m owner ! --uid-owner " + uid
                + " -j REJECT --reject-with tcp-reset";
        String body = "for T in iptables ip6tables; do "
                + "$T -w -C " + in + " 2>/dev/null || $T -w -I " + in + " || exit 1; "
                + "$T -w -C " + outRule + " 2>/dev/null || $T -w -I " + outRule + " || exit 1; "
                + "done; echo RULES-OK";
        // Also lets this app turn adb on and off by itself (a development permission only shell can grant).
        return "su 0 sh -c '" + body + "'; pm grant net.wzmn.adbrelay android.permission.WRITE_SECURE_SETTINGS";
    }

    /**
     * This app's key was approved and now isn't. Android drops a key it doesn't know from its own list when it
     * rewrites adb's key file (for example when a computer is paired over Wireless debugging), and forgets keys
     * unused for 7 days.
     */
    static boolean keyLost(Context c) {
        return RelayService.prefs(c).getBoolean(PREF_KEY_LOST, false);
    }

    private static void keyWorked(Context c) {
        RelayService.prefs(c).edit().putBoolean(PREF_APPROVED, true).putBoolean(PREF_KEY_LOST, false)
                .putLong(PREF_KEY_USED_AT, System.currentTimeMillis()).apply();
    }

    private static void keyRefused(Context c) {
        if (isApproved(c)) RelayService.prefs(c).edit().putBoolean(PREF_KEY_LOST, true).apply();
    }

    /** Time to use the key again: once a day, so Android's 7-day limit never removes it. */
    static boolean keyDue(Context c) {
        return System.currentTimeMillis() - RelayService.prefs(c).getLong(PREF_KEY_USED_AT, 0) > KEY_USE_EVERY_MS;
    }

    /**
     * Gets into adb with this app's key and runs nothing of note: keeps the key in use, and finds out whether it
     * still works. Returns false if adb isn't reachable or refused the key (then keyLost says so).
     */
    static synchronized boolean touch(Context c) {
        try (AdbClient adb = AdbClient.connect(RelayService.ADB_PORT, false, 20_000)) {
            adb.shell("echo ok");
            keyWorked(c);
            return true;
        } catch (AdbClient.NotAuthorized e) {
            keyRefused(c);
            status = e.getMessage();
            return false;
        } catch (Exception e) {
            return false;                       // adb closed, or busy: not a verdict on the key
        }
    }

    static boolean isApproved(Context c) {
        return RelayService.prefs(c).getBoolean(PREF_APPROVED, false);
    }

    private static int bootCount(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    /** True if the rules were already put back since this boot. */
    static boolean doneThisBoot(Context c) {
        int b = bootCount(c);
        return b >= 0 && RelayService.prefs(c)
                .getInt(PREF_RULES_BOOT, -2) == b;
    }

    /**
     * Connects to adbd and puts the rules back. With askApproval the phone may show its approval dialog
     * (first time only). Returns true on success; the reason for a failure is left in status.
     */
    static synchronized boolean apply(Context c, boolean askApproval) {
        try (AdbClient adb = AdbClient.connect(RelayService.ADB_PORT, askApproval, 90_000)) {
            keyWorked(c);
            String out = adb.shell(rulesScript(android.os.Process.myUid()));
            if (!out.contains("RULES-OK")) {
                rulesOk = false;
                status = "Turning protection on failed: " + out.trim();
                return false;
            }
            RelayService.prefs(c).edit()
                    .putInt(PREF_RULES_BOOT, bootCount(c)).apply();
            rulesOk = true;
            status = "";
            CommandLog.init(c);
            CommandLog.announce(CommandLog.APP, "Protection rules for port " + RelayService.ADB_PORT + " are on");
            return true;
        } catch (AdbClient.NotAuthorized e) {
            rulesOk = false;
            keyRefused(c);
            status = e.getMessage();
            return false;
        } catch (Exception e) {
            rulesOk = false;
            status = e.getClass().getSimpleName() + ": " + e.getMessage();
            return false;
        }
    }
}
