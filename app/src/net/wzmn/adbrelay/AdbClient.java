package net.wzmn.adbrelay;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;

/**
 * A minimal adb client: connects to the phone's own adbd (legacy TCP, 127.0.0.1:5555), authenticates with
 * this app's RSA key, and runs shell commands. The key lives in the Android Keystore (hardware-backed):
 * it can sign but can never be read out, not even by this app.
 * Protocol: https://android.googlesource.com/platform/packages/modules/adb/+/refs/heads/main/protocol.txt
 */
final class AdbClient implements Closeable {
    private static final int A_CNXN = 0x4e584e43, A_AUTH = 0x48545541, A_OPEN = 0x4e45504f,
            A_OKAY = 0x59414b4f, A_CLSE = 0x45534c43, A_WRTE = 0x45545257;
    private static final int VERSION = 0x01000001, MAX_DATA = 256 * 1024;
    private static final int AUTH_TOKEN = 1, AUTH_SIGNATURE = 2, AUTH_RSAPUBLICKEY = 3;
    private static final String KEY_ALIAS = "adb";
    /** DER prefix of a SHA-1 DigestInfo: adbd signs its token as if it were a SHA-1 digest. */
    private static final byte[] SHA1_PREFIX = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02,
            0x1a, 0x05, 0x00, 0x04, 0x14};

    /** adbd didn't accept our key (not approved on screen, or the owner declined). */
    static final class NotAuthorized extends IOException {
        NotAuthorized(String m) { super(m); }
    }

    private final Socket sock;
    private final DataInputStream in;
    private final OutputStream out;

    private AdbClient(Socket s) throws IOException {
        sock = s;
        in = new DataInputStream(s.getInputStream());
        out = s.getOutputStream();
    }

    /**
     * Connects and authenticates. If our key isn't approved yet: with askApproval, sends the public key so
     * the phone shows its "Allow debugging?" dialog and waits up to approvalWaitMs; otherwise throws.
     */
    static AdbClient connect(int port, boolean askApproval, int approvalWaitMs)
            throws IOException, GeneralSecurityException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress("127.0.0.1", port), 3_000);
        s.setSoTimeout(10_000);
        AdbClient c = new AdbClient(s);
        try {
            c.send(A_CNXN, VERSION, MAX_DATA, "host::\0".getBytes(StandardCharsets.UTF_8));
            boolean signed = false, sentKey = false;
            while (true) {
                Msg m;
                try {
                    m = c.read();
                } catch (SocketTimeoutException e) {
                    throw new NotAuthorized(sentKey ? "Not approved on screen in time" : "adb didn't answer");
                }
                if (m.cmd == A_CNXN) return c;
                if (m.cmd != A_AUTH || m.arg0 != AUTH_TOKEN) continue;
                if (!signed) {
                    c.send(A_AUTH, AUTH_SIGNATURE, 0, sign(m.data));
                    signed = true;
                } else if (askApproval && !sentKey) {
                    c.send(A_AUTH, AUTH_RSAPUBLICKEY, 0, publicKeyLine());
                    sentKey = true;
                    s.setSoTimeout(approvalWaitMs);
                } else {
                    throw new NotAuthorized("This app's key isn't approved in adb");
                }
            }
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            c.close();
            throw e;
        }
    }

    /** Runs one command as the shell user (uid 2000) and returns everything it printed. */
    String shell(String cmd) throws IOException {
        final int local = 1;
        send(A_OPEN, local, 0, ("shell:" + cmd + "\0").getBytes(StandardCharsets.UTF_8));
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int remote = 0;
        sock.setSoTimeout(30_000);
        while (true) {
            Msg m = read();
            if (m.cmd == A_OKAY) {
                remote = m.arg0;
            } else if (m.cmd == A_WRTE) {
                remote = m.arg0;
                buf.write(m.data);
                send(A_OKAY, local, remote, null);
            } else if (m.cmd == A_CLSE) {
                if (remote != 0) send(A_CLSE, local, remote, null);
                return buf.toString("UTF-8");
            }
        }
    }

    @Override public void close() {
        try { sock.close(); } catch (IOException ignored) { }
    }

    // ---- wire format: 6 little-endian uint32s, then the payload ----

    private static final class Msg {
        int cmd, arg0, arg1;
        byte[] data;
    }

    private void send(int cmd, int arg0, int arg1, byte[] data) throws IOException {
        int len = data == null ? 0 : data.length;
        int sum = 0;
        for (int i = 0; i < len; i++) sum += data[i] & 0xff;
        ByteBuffer h = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN);
        h.putInt(cmd).putInt(arg0).putInt(arg1).putInt(len).putInt(sum).putInt(cmd ^ 0xffffffff);
        out.write(h.array());
        if (len > 0) out.write(data);
        out.flush();
    }

    private Msg read() throws IOException {
        byte[] hb = new byte[24];
        in.readFully(hb);
        ByteBuffer h = ByteBuffer.wrap(hb).order(ByteOrder.LITTLE_ENDIAN);
        Msg m = new Msg();
        m.cmd = h.getInt();
        m.arg0 = h.getInt();
        m.arg1 = h.getInt();
        int len = h.getInt();
        if (len < 0 || len > MAX_DATA * 4) throw new IOException("bad adb message length " + len);
        m.data = new byte[len];
        in.readFully(m.data);
        return m;
    }

    // ---- the key ----

    private static KeyStore keyStore() throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(KEY_ALIAS)) {
            KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
            g.initialize(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_NONE)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                    .build());
            g.generateKeyPair();
        }
        return ks;
    }

    private static byte[] sign(byte[] token) throws GeneralSecurityException, IOException {
        PrivateKey k = (PrivateKey) keyStore().getKey(KEY_ALIAS, null);
        Signature s = Signature.getInstance("NONEwithRSA");
        s.initSign(k);
        s.update(SHA1_PREFIX);
        s.update(token);
        return s.sign();
    }

    /** The public key in adb's own binary format (see android_pubkey_encode in libcrypto_utils). */
    static byte[] publicKeyBlob() throws GeneralSecurityException, IOException {
        RSAPublicKey pub = (RSAPublicKey) keyStore().getCertificate(KEY_ALIAS).getPublicKey();
        BigInteger n = pub.getModulus();
        BigInteger r32 = BigInteger.ONE.shiftLeft(32);
        BigInteger n0inv = n.mod(r32).modInverse(r32).negate().mod(r32);
        BigInteger rr = BigInteger.ONE.shiftLeft(4096).mod(n);
        ByteBuffer b = ByteBuffer.allocate(4 + 4 + 256 + 256 + 4).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(64);
        b.putInt(n0inv.intValue());
        b.put(littleEndian(n, 256));
        b.put(littleEndian(rr, 256));
        b.putInt(pub.getPublicExponent().intValue());
        return b.array();
    }

    private static byte[] publicKeyLine() throws GeneralSecurityException, IOException {
        String line = Base64.encodeToString(publicKeyBlob(), Base64.NO_WRAP) + " adb-relay-app@phone\0";
        return line.getBytes(StandardCharsets.UTF_8);
    }

    /** What the phone's "Allow debugging?" dialog shows: MD5 of the key, as AA:BB:... */
    private static volatile String fingerprintCache;

    static String fingerprint() {
        if (fingerprintCache != null) return fingerprintCache;
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(publicKeyBlob());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < d.length; i++) {
                if (i > 0) sb.append(':');
                sb.append(String.format("%02X", d[i] & 0xff));
            }
            return fingerprintCache = sb.toString();
        } catch (Exception e) {
            return "(" + e.getMessage() + ")";
        }
    }

    private static byte[] littleEndian(BigInteger v, int size) {
        byte[] be = v.toByteArray();
        byte[] le = new byte[size];
        for (int i = 0; i < size && i < be.length; i++) le[i] = be[be.length - 1 - i];
        return le;
    }
}
