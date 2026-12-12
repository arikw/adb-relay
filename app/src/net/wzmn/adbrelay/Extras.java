package net.wzmn.adbrelay;

import android.content.Context;

/**
 * Additions that exist only in the owner's private build (PRIVATE=1, app/private/, not in git). The public build,
 * the one released on GitHub, has none of them: here they are looked up by name and are simply absent.
 */
final class Extras {
    private Extras() { }

    /** Something on this phone that can open adb inside the phone by itself (e.g. after a reboot). */
    interface AdbOpener {
        /** Its name, for the Settings card and the command log. */
        String title();
        /** One line for the Settings card: whether it is there and works. */
        String status();
        /** Look again (e.g. when the Settings page opens). */
        void refresh(Runnable changed);
        /** Whether this phone has it at all. */
        boolean present();
        /**
         * Opens adb inside the phone only, the way scripts/after-reboot.sh does (guard rules for this app's uid,
         * then adb on 127.0.0.1:5555). Blocks (the owner may have to approve it on the phone the first time): call
         * it off the main thread. Returns null when done, or why not.
         */
        String openAdb();
    }

    private static AdbOpener opener;
    private static boolean looked;

    /** null in the public build. */
    static synchronized AdbOpener adbOpener(Context c) {
        if (!looked) {
            looked = true;
            try {
                opener = (AdbOpener) Class.forName("net.wzmn.adbrelay.Extra")
                        .getMethod("create", Context.class).invoke(null, c.getApplicationContext());
            } catch (Throwable e) {
                opener = null;
            }
        }
        return opener;
    }
}
