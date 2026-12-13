package net.wzmn.adbrelay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.UserManager;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.HashSet;
import java.util.Set;

/**
 * Calls the computer (computerHost:computerPort, through the VPN) and joins that call to the phone's
 * own adbd (127.0.0.1:ADB_PORT, legacy TCP mode).
 * Retrying: after a good call ends, redials in RETRY_MS. After a failed try, waits twice as long as last
 * time, up to RETRY_MAX_MS. With no real network under the VPN (airplane mode, no signal and no Wi-Fi)
 * it doesn't try at all, and tries at once when a network comes back. "Connect now" tries at once.
 * Replaces phone/adb-loop.sh and phone/adb-relay-notify.sh.
 */
public class RelayService extends Service {
    static final String TAG = "AdbRelay";
    /** Where to call: set on the app's screen; defaults from local.env at build time (LocalConfig). */
    static volatile String computerHost = LocalConfig.COMPUTER_HOST;
    static volatile int computerPort = LocalConfig.COMPUTER_PORT;
    static final String PREF_HOST = "computer_host", PREF_PORT = "computer_port";
    static final int ADB_PORT = 5555;
    static final long RETRY_MS = 5_000;
    /** Until when adb was just switched on by hand and is expected to start listening. */
    static volatile long adbOpeningUntil;
    static final long RETRY_MAX_MS = 5 * 60_000;
    /** A call shorter than this that carried no data counts as failed (the computer side wasn't listening). */
    static final long GOOD_CALL_MS = 10_000;
    static final long ACTIVE_WINDOW_MS = 10_000;

    static final String ACTION_STOP = "net.wzmn.adbrelay.STOP";
    static final String ACTION_CONNECT_NOW = "net.wzmn.adbrelay.CONNECT_NOW";
    static final String ACTION_ADB_ON = "net.wzmn.adbrelay.ADB_ON";
    static final String ACTION_ADB_OFF = "net.wzmn.adbrelay.ADB_OFF";
    /** Hang up the current call; the computer reconnects (used after approving its new key). */
    static final String ACTION_REDIAL = "net.wzmn.adbrelay.REDIAL";
    static final String CHANNEL_ASK = "ask";
    static final String CHANNEL_WORK = "work";
    static final int NOTIF_WORK_ID = 3;
    static final int NOTIF_ASK_ID = 2;
    /** Encrypt and authenticate the call to the computer (mutual TLS, see Tls). */
    static final boolean USE_TLS = true;
    /** Close adb after this many minutes with no traffic; 0 = never. */
    static final String PREF_IDLE_MIN = "idle_minutes";
    static final int DEFAULT_IDLE_MIN = 60;
    static final String PREFS = "relay";
    static final String PREF_ENABLED = "enabled";
    static final String CHANNEL = "status";
    static final int NOTIF_ID = 1;

    /** What the line is doing. Read by MainActivity. */
    enum State { OFF, NO_NETWORK, ADB_CLOSED, NO_COMPUTER, CERT_PENDING, WAITING, DIALING, OPEN, ACTIVE }

    static volatile State state = State.OFF;
    static volatile long lastBytesAt = 0;
    static volatile String lastError = "";
    /** When the next try is due (WAITING state), for the app's screen. */
    static volatile long nextTryAt = 0;
    /** Is there a real network (Wi-Fi or cellular) under the VPN right now. */
    static volatile boolean networkUp = true;
    /**
     * Last time adb was really used (a command opened, or data of a running command, either way), or was
     * seen opening: the idle timer counts from here. Connecting and authenticating don't count, so a
     * dropped line that comes back doesn't restart the timer.
     */
    static volatile long lastUseAt = System.currentTimeMillis();
    /** Last seen: adbd listens on 127.0.0.1:5555 (for the setup screen). */
    static volatile boolean adbUp;
    private long lastApprovalLook, lastKeyTouch;
    /** The computer opened a stream through the line (a command ran) since the app started. */
    static volatile boolean computerUsed;
    static final String PREF_EVER_CONNECTED = "ever_connected", PREF_COMPUTER_USED = "computer_used";

    private volatile boolean running;
    private volatile Socket pcSocket, adbSocket;
    private Thread worker, watcher;
    private final Object wake = new Object();
    private volatile boolean poked;
    private long retryMs = RETRY_MS;
    private final Set<Network> networks = new HashSet<>();
    private ConnectivityManager.NetworkCallback netCallback;
    private boolean adbWasListening;

    /**
     * Settings live in device-protected storage, readable before the first unlock after a boot, so the
     * service can put the firewall rules back while the phone is still locked.
     */
    static SharedPreferences prefs(Context c) {
        Context dp = c.createDeviceProtectedStorageContext();
        if (c.getSystemService(UserManager.class).isUserUnlocked()) {
            dp.moveSharedPreferencesFrom(c, PREFS);   // one-time move from the older, credential-protected place
        }
        return dp.getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    static void setEnabled(Context c, boolean on) {
        prefs(c).edit().putBoolean(PREF_ENABLED, on).apply();
    }

    static boolean isEnabled(Context c) {
        return prefs(c).getBoolean(PREF_ENABLED, false);
    }

    static void start(Context c) {
        setEnabled(c, true);
        c.startForegroundService(new Intent(c, RelayService.class));
    }

    static void connectNow(Context c) {
        c.startService(new Intent(c, RelayService.class).setAction(ACTION_CONNECT_NOW));
    }

    static void loadComputer(Context c) {
        computerHost = prefs(c).getString(PREF_HOST, LocalConfig.COMPUTER_HOST);
        computerPort = prefs(c).getInt(PREF_PORT, LocalConfig.COMPUTER_PORT);
    }

    /** Saves a new address and makes the service hang up and call there. */
    static void setComputer(Context c, String host, int port) {
        prefs(c).edit().putString(PREF_HOST, host).putInt(PREF_PORT, port).apply();
        computerHost = host;
        computerPort = port;
        c.startService(new Intent(c, RelayService.class).setAction(ACTION_REDIAL));
    }

    static int idleMinutes(Context c) {
        return prefs(c).getInt(PREF_IDLE_MIN, DEFAULT_IDLE_MIN);
    }

    static void adbSwitch(Context c, boolean on) {
        c.startService(new Intent(c, RelayService.class).setAction(on ? ACTION_ADB_ON : ACTION_ADB_OFF));
    }

    static void stop(Context c) {
        setEnabled(c, false);
        c.startService(new Intent(c, RelayService.class).setAction(ACTION_STOP));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            setEnabled(this, false);
            shutdown();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && (ACTION_ADB_ON.equals(intent.getAction()) || ACTION_ADB_OFF.equals(intent.getAction()))) {
            boolean on = ACTION_ADB_ON.equals(intent.getAction());
            if (AdbSwitch.set(this, on, on ? "opened by hand" : "closed by hand")) {
                lastUseAt = System.currentTimeMillis();
                adbOpeningUntil = on ? lastUseAt + 30_000 : 0;
                if (on) rootOpenTriedAt = 0;            // opened by hand: may open inside the phone at once
                if (!on) hangUp();
                retryMs = RETRY_MS;
                poke();
            }
            if (running) return START_STICKY;
        }
        if (intent != null && ACTION_REDIAL.equals(intent.getAction()) && running) {
            hangUp();
            getSystemService(NotificationManager.class).cancel(NOTIF_ASK_ID);
            return START_STICKY;
        }
        if (intent != null && ACTION_CONNECT_NOW.equals(intent.getAction()) && running) {
            retryMs = RETRY_MS;
            poke();
            return START_STICKY;
        }
        CommandLog.init(this);
        CommandLog.listener = this::notifyWorkStarted;
        loadComputer(this);
        createChannel();
        startForeground(NOTIF_ID, buildNotification(State.DIALING), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        if (!running) {
            running = true;
            TouchOverlay.init(this);
            watchNetworks();
            new Thread(Tls::logCert, "cert").start();
            worker = new Thread(this::relayLoop, "relay");
            worker.start();
            watcher = new Thread(this::watchLoop, "watch");
            watcher.start();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    /**
     * `adb shell dumpsys activity service net.wzmn.adbrelay/.RelayService`: the state, this app's adb key and
     * its TLS certificate (both public). scripts/after-reboot.sh approves the key and gives the relay the certificate. Only callers allowed to dump
     * (adb's shell, the system) get here.
     */
    @Override
    protected void dump(java.io.FileDescriptor fd, java.io.PrintWriter pw, String[] args) {
        pw.println("state: " + shownState());
        try {
            pw.println("adb key: " + android.util.Base64.encodeToString(AdbClient.publicKeyBlob(),
                    android.util.Base64.NO_WRAP) + " " + Approver.APP_KEY_NAME);
        } catch (Exception e) {
            pw.println("no adb key: " + e);
        }
        try {
            pw.print(Tls.certPem());
        } catch (Exception e) {
            pw.println("no certificate: " + e);
        }
    }

    private void shutdown() {
        running = false;
        if (netCallback != null) {
            try { getSystemService(ConnectivityManager.class).unregisterNetworkCallback(netCallback); }
            catch (Exception ignored) { }
            netCallback = null;
        }
        hangUp();
        TouchOverlay.clear();
        if (worker != null) worker.interrupt();
        if (watcher != null) watcher.interrupt();
        state = State.OFF;
    }

    // ---- the relay ----

    private void relayLoop() {
        while (running) {
            // After a boot, put the firewall rules back first, before anything else (needs our approved adb key).
            if (Root.available() && Guard.isApproved(this) && (!Guard.doneThisBoot(this) || !AdbSwitch.canControl(this))
                    && adbListening()) Guard.apply(this, false);
            // Not approved yet: the computer may have approved our key (after-reboot.sh). Look now and then,
            // without asking (no dialog); success marks the app approved.
            if (Root.available() && !Guard.isApproved(this) && System.currentTimeMillis() - lastApprovalLook > 30_000 && adbListening()) {
                lastApprovalLook = System.currentTimeMillis();
                Guard.apply(this, false);
            }
            // Once a day use our key, so Android doesn't forget it; when it was lost, look every half hour
            // whether it is back (the computer's after-reboot.sh puts it back).
            if (Root.available() && Guard.isApproved(this) && (Guard.keyDue(this) || Guard.keyLost(this))
                    && System.currentTimeMillis() - lastKeyTouch > 30 * 60_000 && adbListening()) {
                lastKeyTouch = System.currentTimeMillis();
                Guard.touch(this);
            }
            if (!hasNetwork()) {
                state = State.NO_NETWORK;
                waitFor(RETRY_MAX_MS);          // a network coming back pokes us
                retryMs = RETRY_MS;
                continue;
            }
            if (!adbListening()) {              // local check only, no radio
                state = State.ADB_CLOSED;
                adbWasListening = false;
                openByItself();
                // Just switched on: adbd takes a moment to listen, so look again soon (not in 10 s).
                waitFor(System.currentTimeMillis() < adbOpeningUntil ? 1_000 : RETRY_MS * 2);
                continue;
            }
            if (!adbWasListening) {             // adb just opened: the idle timer starts now
                adbWasListening = true;
                lastUseAt = System.currentTimeMillis();
            }
            if (computerHost == null || computerHost.isEmpty()) {
                state = State.NO_COMPUTER;      // set on the app's screen; saving it pokes us
                waitFor(RETRY_MAX_MS);
                continue;
            }
            boolean good = false;
            boolean certPending = false;
            try {
                state = State.DIALING;
                Socket raw = new Socket();
                pcSocket = raw;
                raw.setTcpNoDelay(true);
                String host = computerHost;
                int port = computerPort;
                raw.connect(new InetSocketAddress(host, port), 15_000);
                setKeepAlive(raw);
                Socket pc = USE_TLS ? Tls.wrap(this, raw, host, port) : raw;
                pcSocket = pc;

                Socket adb = new Socket();
                adbSocket = adb;
                adb.setTcpNoDelay(true);
                adb.connect(new InetSocketAddress("127.0.0.1", ADB_PORT), 5_000);

                state = State.OPEN;
                if (!prefs(this).getBoolean(PREF_EVER_CONNECTED, false))
                    prefs(this).edit().putBoolean(PREF_EVER_CONNECTED, true).apply();
                long openedAt = System.currentTimeMillis();
                long bytesBefore = lastBytesAt;
                Log.i(TAG, "line open");
                checkNewComputerSoon();
                Thread up = pump(adb.getInputStream(), pc.getOutputStream(), pc, adb, new AdbSniffer(false));
                Thread down = pump(pc.getInputStream(), adb.getOutputStream(), pc, adb, new AdbSniffer(true));
                up.join();
                down.join();
                if (computerUsed && !prefs(this).getBoolean(PREF_COMPUTER_USED, false))
                    prefs(this).edit().putBoolean(PREF_COMPUTER_USED, true).apply();
                good = System.currentTimeMillis() - openedAt >= GOOD_CALL_MS || lastBytesAt != bytesBefore;
                lastError = good ? "" : "The computer hung up at once (probably not waiting for the phone)";
                Log.i(TAG, "line closed, good=" + good);
            } catch (InterruptedException e) {
                break;
            } catch (Exception e) {
                lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
                Log.w(TAG, lastError);
                for (Throwable t = e; t != null; t = t.getCause()) {
                    if (t instanceof Tls.Unconfirmed) { certPending = true; break; }
                }
            } finally {
                closeQuietly(pcSocket);
                closeQuietly(adbSocket);
                TouchOverlay.clear();           // the call ended: no taps left on the screen
            }
            if (!running) break;
            if (certPending && Tls.pendingRelayFp != null) {
                state = State.CERT_PENDING;
                notifyCertPending();
                waitFor(RETRY_MAX_MS);          // trusting it on the screen pokes us
                continue;
            }
            if (good) retryMs = RETRY_MS;
            long wait = retryMs;
            if (!good) retryMs = Math.min(retryMs * 2, RETRY_MAX_MS);
            state = State.WAITING;
            nextTryAt = System.currentTimeMillis() + wait;
            waitFor(wait);
        }
    }

    /**
     * A few seconds into each call, looks whether the computer came with a key the phone doesn't trust yet
     * (e.g. after the computer restarted) and, if so, asks the owner in a notification.
     */
    private void checkNewComputerSoon() {
        if (!Root.available()) return;          // approving a key from here needs root; the phone asks itself
        new Thread(() -> {
            for (long delay : new long[]{6_000, 15_000}) {
                sleep(delay);
                if (!running || state != State.OPEN) return;
                if (Approver.check(this)) { notifyNewComputer(); return; }
            }
        }, "approver").start();
    }

    /** A pop-up (no sound) when someone starts working on the phone: which project, and what first. */
    private void notifyWorkStarted(String project, String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL_WORK, "Work started on the phone",
                NotificationManager.IMPORTANCE_HIGH);
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        String who = CommandLog.UNKNOWN.equals(project) ? "An unknown client" : project;
        PendingIntent open = PendingIntent.getActivity(this, 6,
                new Intent(this, MainActivity.class).putExtra("tab", "log"), PendingIntent.FLAG_IMMUTABLE);
        nm.notify(NOTIF_WORK_ID, new Notification.Builder(this, CHANNEL_WORK)
                .setSmallIcon(R.drawable.ic_relay)
                .setContentTitle(who + " started working on the phone")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(10 * 60_000)
                .build());
    }

    private void notifyCertPending() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_ASK, "A new computer asks for access",
                NotificationManager.IMPORTANCE_HIGH));
        PendingIntent open = PendingIntent.getActivity(this, 7,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        String t = (Tls.pendingIsChange ? "The computer's certificate CHANGED. " : "")
                + "Open the app and trust it only if this matches what the computer shows: " + Tls.pendingRelayFp;
        nm.notify(NOTIF_ASK_ID + 10, new Notification.Builder(this, CHANNEL_ASK)
                .setSmallIcon(R.drawable.ic_relay)
                .setContentTitle(Tls.pendingIsChange ? "Computer certificate changed" : "Confirm the computer's certificate")
                .setContentText(t)
                .setStyle(new Notification.BigTextStyle().bigText(t))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
    }

    private void notifyNewComputer() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_ASK, "A new computer asks for access",
                NotificationManager.IMPORTANCE_HIGH));
        PendingIntent open = PendingIntent.getActivity(this, 5,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        String text = "Fingerprint: " + Approver.pendingFp + "\nOpen the app to approve, only if it matches what the computer shows.";
        nm.notify(NOTIF_ASK_ID, new Notification.Builder(this, CHANNEL_ASK)
                .setSmallIcon(R.drawable.ic_relay)
                .setContentTitle("A new computer asks for adb access")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build());
    }

    /** Waits up to ms, or until poke() (Connect now, or a network came back). */
    private void waitFor(long ms) {
        synchronized (wake) {
            if (!poked && running) {
                try { wake.wait(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            poked = false;
        }
    }

    private void poke() {
        synchronized (wake) { poked = true; wake.notifyAll(); }
    }

    /** Tracks real networks (Wi-Fi, cellular), not the VPN, which stays up even with nothing under it. */
    private void watchNetworks() {
        NetworkRequest req = new NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build();
        netCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) {
                boolean wasDown;
                synchronized (networks) { wasDown = networks.isEmpty(); networks.add(n); }
                networkUp = true;
                // After a full outage the open line may be silently dead; redial rather than wait minutes
                // for the keepalive to notice. (A plain Wi-Fi <-> cellular switch never empties the set.)
                if (wasDown && (state == State.OPEN)) hangUp();
                retryMs = RETRY_MS;
                poke();
            }
            @Override public void onLost(Network n) {
                synchronized (networks) { networks.remove(n); networkUp = !networks.isEmpty(); }
            }
        };
        networkUp = false;  // the callback reports every current network right away
        getSystemService(ConnectivityManager.class).registerNetworkCallback(req, netCallback);
    }

    private boolean hasNetwork() {
        synchronized (networks) { return !networks.isEmpty(); }
    }

    /** Copies one direction; when it ends, closes both sockets so the other direction ends too. */
    private Thread pump(InputStream in, OutputStream out, Socket a, Socket b, AdbSniffer sniffer) {
        Thread t = new Thread(() -> {
            byte[] buf = new byte[64 * 1024];
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    // watch before passing on: the far side can't answer (or close) before we've seen the bytes
                    if (sniffer != null) sniffer.feed(buf, 0, n);
                    out.write(buf, 0, n);
                    out.flush();
                    lastBytesAt = System.currentTimeMillis();
                }
            } catch (IOException ignored) {
            } finally {
                closeQuietly(a);
                closeQuietly(b);
            }
        }, "pump");
        t.start();
        return t;
    }

    /** True if adbd accepts connections on 127.0.0.1:ADB_PORT (i.e. the after-reboot script has run). */
    private long rootOpenTriedAt;
    private String rootOpenLastErr;

    /**
     * The owner's private build, on a phone where it can open adb by itself: adb is switched on (left on before a
     * reboot, or "Open adb" just now) but doesn't listen on 5555 (after a reboot nothing does), so open it inside
     * the phone, guard rules first. What the computer's after-reboot.sh does, without the computer. At most every
     * 2 minutes.
     */
    private void openByItself() {
        Extras.AdbOpener rs = Extras.adbOpener(this);
        if (rs == null || !rs.present()) return;
        // Wanted: switched on, or last left open. (Builds before PREF_WANTED existed: the last switch line says.)
        boolean wanted = prefs(this).contains(AdbSwitch.PREF_WANTED)
                ? prefs(this).getBoolean(AdbSwitch.PREF_WANTED, false)
                : prefs(this).getString("last_switch", "").startsWith("opened");
        if (!AdbSwitch.isOn(this) && !wanted) return;
        long now = System.currentTimeMillis();
        if (now - rootOpenTriedAt < 120_000) return;
        rootOpenTriedAt = now;
        String err = rs.openAdb();
        // Right after boot the root service may not be up yet: try again in 10 s, not 2 min.
        if (err != null && err.contains("can't be reached")) rootOpenTriedAt = now - 110_000;
        CommandLog.init(this);
        if (err == null || !err.equals(rootOpenLastErr))    // a repeated failure is logged once
            CommandLog.announce(CommandLog.APP, err == null ? "adb opened inside the phone (" + rs.title() + ")"
                    : "couldn't open adb (" + rs.title() + "): " + err);
        rootOpenLastErr = err;
        if (err == null) adbOpeningUntil = System.currentTimeMillis() + 30_000;
    }

    static boolean adbListening() {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", ADB_PORT), 2_000);
            return adbUp = true;
        } catch (IOException e) {
            return adbUp = false;
        }
    }

    /** Notice a dead path in about 6.5 minutes instead of the system default of 2 hours.
     *  A probe goes out only after 5 minutes with no traffic, so an idle line costs little radio time. */
    private static void setKeepAlive(Socket s) {
        try {
            s.setKeepAlive(true);
            ParcelFileDescriptor pfd = ParcelFileDescriptor.fromSocket(s);
            // Linux TCP_KEEPIDLE=4, TCP_KEEPINTVL=5, TCP_KEEPCNT=6
            Os.setsockoptInt(pfd.getFileDescriptor(), OsConstants.IPPROTO_TCP, 4, 300);
            Os.setsockoptInt(pfd.getFileDescriptor(), OsConstants.IPPROTO_TCP, 5, 30);
            Os.setsockoptInt(pfd.getFileDescriptor(), OsConstants.IPPROTO_TCP, 6, 3);
            pfd.close();
        } catch (Exception e) {
            Log.w(TAG, "keepalive: " + e);
        }
    }

    // ---- the notification ----

    static State shownState() {
        State s = state;
        if (s != State.OFF && !networkUp) return State.NO_NETWORK;
        if (s == State.OPEN && System.currentTimeMillis() - lastBytesAt < ACTIVE_WINDOW_MS) return State.ACTIVE;
        return s;
    }

    private void watchLoop() {
        State last = null;
        NotificationManager nm = getSystemService(NotificationManager.class);
        while (running) {
            closeIfIdle();
            State s = shownState();
            if (s != last) {
                nm.notify(NOTIF_ID, buildNotification(s));
                last = s;
            }
            sleep(2_000);
        }
    }

    /** Closes adb after the owner's chosen time with no traffic (only if it is open and we may switch it). */
    private long idleCloseAt;
    private int idleCloseTries;

    /**
     * Closes adb after the owner's idle time. One try a minute at most, and at most 3 tries while adb stays up
     * (then one line in the log saying it didn't close), so a close that doesn't take can't flood the log.
     */
    private void closeIfIdle() {
        int min = idleMinutes(this);
        if (min <= 0 || !adbWasListening) { idleCloseTries = 0; return; }
        long now = System.currentTimeMillis();
        if (now - lastUseAt < min * 60_000L || now - idleCloseAt < 60_000) return;
        if (idleCloseTries >= 3) return;
        idleCloseAt = now;
        idleCloseTries++;
        if (idleCloseTries == 3) {
            CommandLog.init(this);
            CommandLog.announce(CommandLog.APP, "adb didn't close after " + min + " min unused (tried 3 times)");
            return;
        }
        if (AdbSwitch.isOn(this) && AdbSwitch.set(this, false, "unused for " + min + " min")) {
            closeQuietly(pcSocket);
            closeQuietly(adbSocket);
            poke();
        }
    }

    static String title(State s) {
        switch (s) {
            case ACTIVE: return "Remote adb: in use now";
            case OPEN: return "Remote adb: open";
            case DIALING: return "Remote adb: connecting";
            case WAITING: return "Remote adb: waiting to retry";
            case NO_NETWORK: return "Remote adb: no network";
            case ADB_CLOSED: return "Remote adb: adb closed";
            case NO_COMPUTER: return "Remote adb: no computer set";
            case CERT_PENDING: return "Remote adb: confirm the computer";
            default: return "Remote adb: off";
        }
    }

    static String text(State s) {
        switch (s) {
            case ACTIVE: return "The computer " + computerHost + " is running commands on the phone right now.";
            case OPEN: return "The computer " + computerHost + " is connected and can run commands on the phone.";
            case DIALING: return "Calling the computer " + computerHost + ".";
            case WAITING: return "The computer " + computerHost + " didn\'t answer. Will try again soon, or tap \"Connect now\".";
            case NO_NETWORK: return "No Wi-Fi and no mobile data. Will connect when a network is back.";
            case ADB_CLOSED: return "adb is closed, so the computer can\'t connect. \"Open adb\" opens it. After a phone restart, the computer has to open it once.";
            case NO_COMPUTER: return "Enter the computer's address below.";
            case CERT_PENDING: return "The computer presented a certificate you haven't confirmed. Compare its fingerprint below with the one the computer shows.";
            default: return "The computer can't connect.";
        }
    }

    private void createChannel() {
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Connection status", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);   // a status line, not news: no dot on the app icon
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.deleteNotificationChannel("relay");   // the old channel showed a badge; a channel's badge setting can't change
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(State s) {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent now = PendingIntent.getService(this, 2,
                new Intent(this, RelayService.class).setAction(ACTION_CONNECT_NOW), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent adbOn = PendingIntent.getService(this, 3,
                new Intent(this, RelayService.class).setAction(ACTION_ADB_ON), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent adbOff = PendingIntent.getService(this, 4,
                new Intent(this, RelayService.class).setAction(ACTION_ADB_OFF), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_relay)
                .setContentTitle(title(s))
                .setContentText(text(s))
                .setStyle(new Notification.BigTextStyle().bigText(text(s)))
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        if (s == State.WAITING || s == State.NO_NETWORK)
            b.addAction(new Notification.Action.Builder(null, "Connect now", now).build());
        if (AdbSwitch.canControl(this)) {
            if (s == State.ADB_CLOSED) b.addAction(new Notification.Action.Builder(null, "Open adb", adbOn).build());
            else b.addAction(new Notification.Action.Builder(null, "Close adb", adbOff).build());
        }
        return b.build();
    }

    // ---- helpers ----

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    /** Hangs up the current call. Safe on any thread: closing TLS writes to the network. */
    private void hangUp() {
        Socket a = pcSocket, b = adbSocket;
        new Thread(() -> { closeQuietly(a); closeQuietly(b); }, "hangup").start();
    }

    private static void closeQuietly(Socket s) {
        if (s != null) try { s.close(); } catch (IOException ignored) { }
    }
}
