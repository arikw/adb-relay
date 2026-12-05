package net.wzmn.adbrelay;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;

/**
 * Whether adb's shell can become root on this phone (`su`, as on a userdebug build). With it, the app guards
 * port 5555 (firewall rules) and approves new computer keys from anywhere. Without it, everything else works,
 * and the screen says plainly that adb is protected only by its key approval.
 *
 * `setprop debug.adbrelay.noroot 1` makes a rooted phone act as one without root (for trying that mode;
 * scripts/after-reboot.sh reads the same property).
 */
final class Root {
    private static volatile Boolean cached;

    static boolean available() {
        Boolean c = cached;
        if (c != null) return c;
        // On a userdebug or eng build adb's shell has su, but the su file itself is hidden from apps (SELinux),
        // and the app may not be able to read ro.debuggable either: the build type says it.
        boolean has = !"1".equals(prop("debug.adbrelay.noroot"))
                && ("userdebug".equals(android.os.Build.TYPE) || "eng".equals(android.os.Build.TYPE)
                    || new File("/system/xbin/su").exists() || new File("/system/bin/su").exists());
        cached = has;
        return has;
    }

    /** Looks again (after the debug property changed). */
    static void forget() { cached = null; }

    private static String prop(String name) {
        try {
            Process p = new ProcessBuilder("/system/bin/getprop", name).redirectErrorStream(true).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line = r.readLine();
                return line == null ? "" : line.trim();
            } finally {
                p.destroy();
            }
        } catch (Exception e) {
            return "";
        }
    }

    private Root() { }
}
