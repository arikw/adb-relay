package net.wzmn.adbrelay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Runs at boot, already while the phone is still locked (LOCKED_BOOT_COMPLETED), so adb's port is guarded
 * within seconds of power-on and not only after the first unlock.
 * - Relay on: starts the service, which puts the rules back before anything else.
 * - Relay off: still puts the rules back (retrying for up to ~40 s while adbd comes up).
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (RelayService.isEnabled(c)) {
            RelayService.start(c);
            return;
        }
        if (!Guard.isApproved(c) || Guard.doneThisBoot(c)) return;
        PendingResult done = goAsync();
        Context app = c.getApplicationContext();
        new Thread(() -> {
            try {
                for (int n = 0; n < 8 && !Guard.doneThisBoot(app); n++) {
                    if (Guard.apply(app, false)) break;
                    try { Thread.sleep(5_000); } catch (InterruptedException e) { break; }
                }
            } finally {
                done.finish();
            }
        }, "guard-boot").start();
    }
}
