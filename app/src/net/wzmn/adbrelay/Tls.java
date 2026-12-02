package net.wzmn.adbrelay;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import java.io.InputStream;
import java.net.Socket;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import javax.net.ssl.X509TrustManager;

/**
 * Mutual TLS between this app and the relay on the computer.
 * - This app proves itself with an EC key in the Android Keystore (alias "tls"; can't be read out).
 *   The relay trusts only that key's certificate (relay/tls/phone.crt on the computer).
 * - This app trusts only the computer's certificate that the owner confirmed on first contact (its SHA-256
 *   fingerprint is compared with the one the computer shows), stored in the app's settings. Nothing about
 *   the computer is built into the app, so one APK serves everyone.
 */
final class Tls {
    private static final String ALIAS = "tls";

    private static KeyStore keyStore() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            g.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256,
                            KeyProperties.DIGEST_SHA384, KeyProperties.DIGEST_SHA512)
                    .setCertificateSubject(new javax.security.auth.x500.X500Principal("CN=adb-relay-phone"))
                    .build());
            g.generateKeyPair();
        }
        return ks;
    }

    /** This app's certificate as PEM (public; the computer needs it once). */
    static String certPem() throws Exception {
        byte[] der = keyStore().getCertificate(ALIAS).getEncoded();
        return "-----BEGIN CERTIFICATE-----\n" + Base64.encodeToString(der, Base64.DEFAULT)
                + "-----END CERTIFICATE-----\n";
    }

    /** Puts the certificate in the log, where the computer reads it over adb: `logcat -d -s AdbRelayCert`. */
    static void logCert() {
        try {
            for (String line : certPem().split("\n")) Log.i("AdbRelayCert", line);
        } catch (Exception e) {
            Log.w("AdbRelayCert", "no cert: " + e);
        }
    }

    static final String PREF_RELAY_CERT = "relay_cert";
    /** A certificate the computer presented that the owner hasn't confirmed yet (shown on the screen). */
    static volatile X509Certificate pendingRelayCert;
    static volatile String pendingRelayFp;
    /** True if a different certificate than the trusted one was presented (the computer's key changed, or not our computer). */
    static volatile boolean pendingIsChange;

    static final class Unconfirmed extends CertificateException {
        Unconfirmed(String m) { super(m); }
    }

    static X509Certificate trusted(Context c) {
        String b64 = RelayService.prefs(c).getString(PREF_RELAY_CERT, null);
        if (b64 == null) return null;
        try {
            return (X509Certificate) CertificateFactory.getInstance("X.509")
                    .generateCertificate(new java.io.ByteArrayInputStream(Base64.decode(b64, Base64.DEFAULT)));
        } catch (Exception e) {
            return null;
        }
    }

    static String trustedFingerprint(Context c) {
        X509Certificate t = trusted(c);
        try { return t == null ? null : fingerprint(t.getEncoded()); } catch (Exception e) { return null; }
    }

    /** The owner confirmed the pending certificate: from now on only it is accepted. */
    static boolean trustPending(Context c) {
        X509Certificate p = pendingRelayCert;
        if (p == null) return false;
        try {
            RelayService.prefs(c).edit()
                    .putString(PREF_RELAY_CERT, Base64.encodeToString(p.getEncoded(), Base64.NO_WRAP)).apply();
        } catch (Exception e) {
            return false;
        }
        CommandLog.init(c);
        CommandLog.announce(CommandLog.APP, "Computer certificate trusted: " + pendingRelayFp);
        pendingRelayCert = null;
        pendingRelayFp = null;
        pendingIsChange = false;
        return true;
    }

    static void forget(Context c) {
        RelayService.prefs(c).edit().remove(PREF_RELAY_CERT).apply();
    }

    /** SHA-256 as AA:BB:..., the same format as `openssl x509 -noout -fingerprint -sha256`. */
    static String fingerprint(byte[] der) throws Exception {
        byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(der);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < d.length; i++) { if (i > 0) sb.append(':'); sb.append(String.format("%02X", d[i] & 0xff)); }
        return sb.toString();
    }

    /** Wraps a connected socket in TLS 1.3 and completes the handshake. */
    static SSLSocket wrap(Context c, Socket plain, String host, int port) throws Exception {
        KeyStore ks = keyStore();
        PrivateKey key = (PrivateKey) ks.getKey(ALIAS, null);
        X509Certificate mine = (X509Certificate) ks.getCertificate(ALIAS);
        X509Certificate computer = trusted(c);

        X509KeyManager km = new X509KeyManager() {
            public String chooseClientAlias(String[] t, Principal[] i, Socket s) { return ALIAS; }
            public String chooseServerAlias(String t, Principal[] i, Socket s) { return null; }
            public X509Certificate[] getCertificateChain(String a) { return new X509Certificate[]{mine}; }
            public String[] getClientAliases(String t, Principal[] i) { return new String[]{ALIAS}; }
            public String[] getServerAliases(String t, Principal[] i) { return null; }
            public PrivateKey getPrivateKey(String a) { return key; }
        };
        X509TrustManager tm = new X509TrustManager() {
            public void checkClientTrusted(X509Certificate[] chain, String a) throws CertificateException {
                throw new CertificateException("not a server");
            }
            public void checkServerTrusted(X509Certificate[] chain, String a) throws CertificateException {
                if (chain == null || chain.length == 0) throw new CertificateException("no certificate");
                if (computer != null && Arrays.equals(chain[0].getEncoded(), computer.getEncoded())) return;
                // Unknown: remember it for the owner to confirm, and refuse this call.
                pendingRelayCert = chain[0];
                try { pendingRelayFp = fingerprint(chain[0].getEncoded()); } catch (Exception e) { pendingRelayFp = "?"; }
                pendingIsChange = computer != null;
                throw new Unconfirmed(computer == null ? "computer certificate not confirmed yet"
                        : "the computer's certificate changed");
            }
            public X509Certificate[] getAcceptedIssuers() {
                return computer == null ? new X509Certificate[0] : new X509Certificate[]{computer};
            }
        };
        SSLContext ctx = SSLContext.getInstance("TLSv1.3");
        ctx.init(new KeyManager[]{km}, new TrustManager[]{tm}, null);
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(plain, host, port, true);
        s.setEnabledProtocols(new String[]{"TLSv1.3"});
        s.startHandshake();
        return s;
    }
}
