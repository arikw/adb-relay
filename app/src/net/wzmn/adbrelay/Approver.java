package net.wzmn.adbrelay;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import java.security.MessageDigest;

/**
 * Approves a new computer key from the app, from anywhere: the phone's own "Allow debugging?" dialog closes
 * at once when no USB cable is plugged in, so it can't be used over the relay.
 * - check(): through this app's adb connection, finds the newest key the system was asked to approve
 *   (logcat, tag AdbDebuggingManager) that isn't trusted yet.
 * - approve(): makes it the only computer key: the trusted list becomes this app's key + that key.
 * A request can only reach the phone through the relay, which takes only our computer (mutual TLS);
 * the owner still compares the fingerprint with the one the computer shows.
 */
final class Approver {
    static final String APP_KEY_NAME = "adb-relay-app@phone";

    static volatile String pendingKey, pendingName, pendingFp;
    static volatile String status = "";

    /** Looks for a pending key. Returns true if one is waiting. */
    static synchronized boolean check(Context c) {
        try (AdbClient adb = AdbClient.connect(RelayService.ADB_PORT, false, 10_000)) {
            String log = adb.shell("logcat -d -v raw -s AdbDebuggingManager:D | grep 'Received public key:' | tail -1");
            String trusted = adb.shell("su 0 cat /data/misc/adb/adb_keys");
            if (!trusted.contains(APP_KEY_NAME)) { status = "Couldn't read the trusted keys"; return false; }
            String line = log.trim();
            int i = line.indexOf("Received public key:");
            if (i < 0) { clear(); return false; }
            String[] parts = line.substring(i + "Received public key:".length()).trim().split("\\s+");
            if (parts.length == 0 || parts[0].isEmpty()) { clear(); return false; }
            String key = parts[0];
            String name = parts.length > 1 ? parts[1].replaceAll("[^A-Za-z0-9@._-]", "") : "computer";
            if (!key.matches("[A-Za-z0-9+/=]+") || trusted.contains(key) || ignored(c, key)) { clear(); return false; }
            boolean isNew = !key.equals(pendingKey);
            pendingKey = key;
            pendingName = name;
            pendingFp = fingerprint(key);
            status = "";
            if (isNew) Log.i(RelayService.TAG, "new computer key waiting: " + pendingFp);
            return true;
        } catch (Exception e) {
            status = "Check failed: " + e.getMessage();
            return false;
        }
    }

    /** Trusts the pending key as the one computer key (replacing the previous one). */
    static synchronized boolean approve(Context c) {
        String key = pendingKey, name = pendingName;
        if (key == null) return false;
        try (AdbClient adb = AdbClient.connect(RelayService.ADB_PORT, false, 10_000)) {
            String out = adb.shell("su 0 sh -c '"
                    + "F=/data/misc/adb/adb_keys; A=$(grep -F \" " + APP_KEY_NAME + "\" $F); "
                    + "[ -n \"$A\" ] || exit 1; "
                    + "printf \"%s\\n%s %s\\n\" \"$A\" \"" + key + "\" \"" + name + "\" > $F && echo APPROVED'");
            if (!out.contains("APPROVED")) {
                status = "Approval failed: " + out.trim();
                return false;
            }
            Log.i(RelayService.TAG, "computer key approved: " + pendingFp);
            CommandLog.init(c);
            CommandLog.announce(CommandLog.APP, "New computer approved: " + pendingFp);
            clear();
            status = "Computer approved. Its previous key was removed.";
            return true;
        } catch (Exception e) {
            status = "Approval failed: " + e.getMessage();
            return false;
        }
    }

    static void clear() {
        pendingKey = pendingName = pendingFp = null;
    }

    /** The owner chose not to approve this computer: don't ask about it again (it stays unapproved). */
    static void ignore(Context c) {
        String k = pendingKey;
        if (k == null) return;
        java.util.Set<String> s = new java.util.HashSet<>(
                RelayService.prefs(c).getStringSet(PREF_IGNORED, java.util.Collections.emptySet()));
        s.add(fingerprint(k));
        RelayService.prefs(c).edit().putStringSet(PREF_IGNORED, s).apply();
        CommandLog.init(c);
        CommandLog.announce(CommandLog.APP, "Ignored a computer asking for access (" + pendingName + ", " + pendingFp + ")");
        clear();
    }

    private static final String PREF_IGNORED = "ignored_keys";

    private static boolean ignored(Context c, String key) {
        return RelayService.prefs(c).getStringSet(PREF_IGNORED, java.util.Collections.emptySet()).contains(fingerprint(key));
    }

    /** As the system dialog and `podman logs adb-relay-adb` show it: MD5 of the key, AA:BB:... */
    static String fingerprint(String base64Key) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(Base64.decode(base64Key, Base64.DEFAULT));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < d.length; i++) {
                if (i > 0) sb.append(':');
                sb.append(String.format("%02X", d[i] & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return "?";
        }
    }
}
