package net.wzmn.adbrelay;

import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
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
    private int hdrPos, payloadLeft, cmd, arg0;
    private final ByteArrayOutputStream payload = new ByteArrayOutputStream();
    private final Set<Integer> syncStreams = new HashSet<>();
    /** Streams running a screenshot (screencap): when one closes, the picture is taken. */
    private final Set<Integer> shotStreams = new HashSet<>();
    /** true: computer to phone (logs commands); false: phone to computer (only marks use). */
    private final boolean fromComputer;

    AdbSniffer(boolean fromComputer) { this.fromComputer = fromComputer; }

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
                    h.getInt();
                    payloadLeft = h.getInt();
                    payload.reset();
                    if (payloadLeft < 0 || payloadLeft > 16 * 1024 * 1024) { payloadLeft = 0; continue; }
                    if (payloadLeft == 0) message();
                } else {
                    int take = Math.min(payloadLeft, end - off);
                    int keep = Math.min(take, KEEP - payload.size());
                    if (keep > 0) payload.write(b, off, keep);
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
            if (service.contains("screencap")) shotStreams.add(arg0);
            logService(service);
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
            }
        } else if (cmd == A_CLSE) {
            syncStreams.remove(arg0);
            if (shotStreams.remove(arg0)) TouchOverlay.onScreenshotDone();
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
