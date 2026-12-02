package local.adbrelay;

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
 * - This app trusts only the computer's certificate, built into the app (res/raw/relay_cert).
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

    /** Wraps a connected socket in TLS 1.3 and completes the handshake. */
    static SSLSocket wrap(Context c, Socket plain, String host, int port) throws Exception {
        KeyStore ks = keyStore();
        PrivateKey key = (PrivateKey) ks.getKey(ALIAS, null);
        X509Certificate mine = (X509Certificate) ks.getCertificate(ALIAS);
        X509Certificate computer;
        try (InputStream in = c.getResources().openRawResource(R.raw.relay_cert)) {
            computer = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
        }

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
                if (chain == null || chain.length == 0
                        || !Arrays.equals(chain[0].getEncoded(), computer.getEncoded())) {
                    throw new CertificateException("not our computer's certificate");
                }
            }
            public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[]{computer}; }
        };
        SSLContext ctx = SSLContext.getInstance("TLSv1.3");
        ctx.init(new KeyManager[]{km}, new TrustManager[]{tm}, null);
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(plain, host, port, true);
        s.setEnabledProtocols(new String[]{"TLSv1.3"});
        s.startHandshake();
        return s;
    }
}
