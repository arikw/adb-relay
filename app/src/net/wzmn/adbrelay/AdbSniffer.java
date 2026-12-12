package net.wzmn.adbrelay;

import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the adb messages the computer sends to the phone (plain adb, after the relay's TLS) and logs what
 * they ask for: each OPEN names a service ("shell:...", "exec:...", "sync:"), and a sync stream's first
 * request names the file pushed or pulled. Never changes the bytes; only watches a copy.
 *
 * The computer's `phone <project> <adb args>` wrapper first runs a no-op shell command
 * ": adb-relay project=<name> b64=<base64 of the command>" so the log can say which project asked.
 */
final class AdbSniffer {
    private static final int A_OPEN = 0x4e45504f, A_WRTE = 0x45545257, A_CLSE = 0x45534c43;
    private static final int KEEP = 1024;   // payload bytes kept for parsing; the rest is skipped
    private static final Pattern MARKER = Pattern.compile(
            "^: adb-relay project=([A-Za-z0-9._-]{1,64}) b64=([A-Za-z0-9+/=]*)\\s*$");

    private final byte[] hdr = new byte[24];
    private int hdrPos, payloadLeft, cmd, arg0, arg1;
    private final ByteArrayOutputStream payload = new ByteArrayOutputStream();
    private final Set<Integer> syncStreams = new HashSet<>();
    /**
     * Streams running a screenshot (screencap), by the computer's stream id, shared by both directions of a call:
     * the phone's answer (the picture, when it is sent back) is kept to show it shrinking into the corner, and
     * when the stream closes the picture is taken. Nothing of it is stored.
     */
    private static final ConcurrentHashMap<Integer, Shot> SHOTS = new ConcurrentHashMap<>();
    private static final int SHOT_MAX = 24 * 1024 * 1024;

    static final class Shot {
        final boolean v2;            // "shell,v2": the output comes in packets (id, length, data)
        String project = CommandLog.UNKNOWN;   // who ran it, as the command log shows it
        String file;                 // "screencap -p /path.png": saved on the phone, not sent back
        boolean pull;                // a sync stream pulling that file: the data comes as DATA chunks
        volatile boolean taken;      // the flash was shown (at the first bytes of the answer)

        /** The file's bytes from a pull's answer: DATA chunks (id, length, data) up to DONE. */
        byte[] pulled() {
            byte[] d = data.toByteArray();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int i = 0;
            // skip what came before the file (answers to STAT and the like): find the first DATA chunk
            while (i + 8 <= d.length && !(d[i] == 'D' && d[i + 1] == 'A' && d[i + 2] == 'T' && d[i + 3] == 'A'
                    && i + 12 <= d.length && (d[i + 8] & 0xff) == 0x89 && d[i + 9] == 'P')) i++;
            while (i + 8 <= d.length && d[i] == 'D' && d[i + 1] == 'A' && d[i + 2] == 'T' && d[i + 3] == 'A') {
                int len = ByteBuffer.wrap(d, i + 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                if (len < 0 || i + 8 + len > d.length) break;
                out.write(d, i + 8, len);
                i += 8 + len;
            }
            return out.toByteArray();
        }
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        Shot(boolean v2) { this.v2 = v2; }

        /** The picture's bytes (PNG), or what came back if it wasn't sent back (screencap to a file). */
        byte[] bytes() {
            byte[] d = data.toByteArray();
            if (!v2) return d;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            int i = 0;
            while (i + 5 <= d.length) {
                int id = d[i] & 0xff;
                int len = ByteBuffer.wrap(d, i + 1, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                if (len < 0 || i + 5 + len > d.length) break;
                if (id == 1) out.write(d, i + 5, len);           // stdout
                i += 5 + len;
            }
            return out.toByteArray();
        }
    }
    /**
     * Screenshots saved to a file on the phone ("screencap -p /path.png"), by path: the effect waits up to
     * PULL_WAIT_MS for the computer to pull that file, to show the picture in it; without a pull it runs without.
     */
    private static final ConcurrentHashMap<String, Shot> SAVED = new ConcurrentHashMap<>();
    private static final long PULL_WAIT_MS = 3000;
    private static final android.os.Handler TIMER = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Pattern SHOT_FILE = Pattern.compile("screencap\\b[^;&|]*?\\s(/[^\\s;&|'\"]+)");
    private Shot sink;               // the screenshot this message's payload belongs to, if any
    /** true: computer to phone (logs commands); false: phone to computer (only marks use). */
    private final boolean fromComputer;

    AdbSniffer(boolean fromComputer) {
        this.fromComputer = fromComputer;
        if (fromComputer) SHOTS.clear();      // a new call: stream ids start over
    }

    void feed(byte[] b, int off, int n) {
        try {
            int end = off + n;
            while (off < end) {
                if (payloadLeft == 0) {
                    int take = Math.min(24 - hdrPos, end - off);
                    System.arraycopy(b, off, hdr, hdrPos, take);
                    hdrPos += take;
                    off += take;
                    if (hdrPos < 24) return;
                    hdrPos = 0;
                    ByteBuffer h = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
                    cmd = h.getInt();
                    arg0 = h.getInt();
                    arg1 = h.getInt();
                    payloadLeft = h.getInt();
                    // The phone writing to a screenshot stream (arg1 = the computer's id for it): keep the picture.
                    sink = !fromComputer && cmd == A_WRTE ? SHOTS.get(arg1) : null;
                    // The first bytes of a screenshot's answer: the picture has just been taken. Flash now.
                    if (sink != null && !sink.pull && !sink.taken) {
                        sink.taken = true;
                        TouchOverlay.onScreenshotTaken(sink.project);
                    }
                    payload.reset();
                    if (payloadLeft < 0 || payloadLeft > 16 * 1024 * 1024) { payloadLeft = 0; continue; }
                    if (payloadLeft == 0) message();
                } else {
                    int take = Math.min(payloadLeft, end - off);
                    int keep = Math.min(take, KEEP - payload.size());
                    if (keep > 0) payload.write(b, off, keep);
                    Shot sh = sink;
                    if (sh != null && sh.data.size() + take <= SHOT_MAX) sh.data.write(b, off, take);
                    off += take;
                    payloadLeft -= take;
                    if (payloadLeft == 0) message();
                }
            }
        } catch (RuntimeException e) {
            // A watcher must never break the relay: start over at the next message boundary we can find.
            hdrPos = 0;
            payloadLeft = 0;
        }
    }

    private void message() {
        if (cmd == A_OPEN || cmd == A_WRTE) RelayService.lastUseAt = System.currentTimeMillis();
        if (!fromComputer) return;
        if (cmd == A_OPEN) RelayService.computerUsed = true;
        byte[] p = payload.toByteArray();
        if (cmd == A_OPEN) {
            String service = new String(p, StandardCharsets.UTF_8).replace("\0", " ").trim();
            if (service.startsWith("sync:")) {
                syncStreams.add(arg0);
                return;
            }
            Shot shot = null;
            if (service.contains("screencap")) {
                TouchOverlay.onScreenshotStart();        // first: hide our layer before the picture is taken
                shot = new Shot(service.startsWith("shell,v2"));
                Matcher f = SHOT_FILE.matcher(service);
                if (f.find()) shot.file = f.group(1);
                SHOTS.put(arg0, shot);
            }
            logService(service);
            if (shot != null) shot.project = CommandLog.newestProject();
        } else if (cmd == A_WRTE && syncStreams.contains(arg0) && p.length >= 8) {
            String id = new String(p, 0, 4, StandardCharsets.US_ASCII);
            int len = ByteBuffer.wrap(p, 4, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
            if (len <= 0 || len > p.length - 8) return;
            String path = new String(p, 8, len, StandardCharsets.UTF_8);
            if (id.equals("SEND") || id.equals("SND2")) {
                int comma = path.lastIndexOf(',');
                CommandLog.service("push " + (comma > 0 ? path.substring(0, comma) : path));
            } else if (id.equals("RECV") || id.equals("RCV2")) {
                CommandLog.service("pull " + path);
                Shot saved = SAVED.remove(path);
                if (saved != null) {                    // the screenshot's file: keep it as it goes by
                    Shot sh = new Shot(false);
                    sh.pull = true;
                    sh.project = saved.project;
                    SHOTS.put(arg0, sh);
                }
            }
        } else if (cmd == A_CLSE) {
            syncStreams.remove(arg0);
            Shot sh = SHOTS.remove(arg0);
            if (sh == null) return;
            if (sh.pull) {
                new Thread(() -> TouchOverlay.onScreenshotPicture(sh.pulled(), sh.project), "screenshot").start();
                return;
            }
            if (!sh.taken) { sh.taken = true; TouchOverlay.onScreenshotTaken(sh.project); }   // saved to a file, or no answer
            if (sh.file != null) {
                SAVED.put(sh.file, sh);
                TIMER.postDelayed(() -> {
                    if (SAVED.remove(sh.file, sh)) TouchOverlay.onScreenshotPicture(null, sh.project);   // not pulled
                }, PULL_WAIT_MS);
                return;
            }
            new Thread(() -> TouchOverlay.onScreenshotPicture(sh.bytes(), sh.project), "screenshot").start();
        }
    }

    private void logService(String service) {
        // "shell:cmd", "shell,v2,raw:cmd", "exec:cmd ..." -> the kind and the command
        int colon = service.indexOf(':');
        String kind = colon > 0 ? service.substring(0, colon) : service;
        String rest = colon > 0 ? service.substring(colon + 1).trim() : "";
        if (kind.startsWith("shell")) {
            Matcher m = MARKER.matcher(rest);
            if (m.matches()) {
                String text;
                try {
                    text = new String(Base64.decode(m.group(2), Base64.DEFAULT), StandardCharsets.UTF_8);
                } catch (IllegalArgumentException e) {
                    text = "?";
                }
                CommandLog.announce(m.group(1), text);
                return;
            }
            CommandLog.service(rest.isEmpty() ? "shell (interactive)" : "shell: " + rest);
            TouchOverlay.onShell(rest);
        } else if (kind.equals("exec") || kind.equals("abb_exec") || kind.equals("abb")) {
            CommandLog.service(rest);
            if (kind.equals("exec")) TouchOverlay.onShell(rest);
        } else if (!kind.isEmpty()) {
            CommandLog.service(service);
        }
    }
}
