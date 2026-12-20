package vn.uiacat.umcp.core.transport;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** Loads the PKCS12 key store used for the optional built-in HTTPS listener. */
public final class TlsSupport {
    private TlsSupport() {
    }

    public static SSLContext context(Path keystore, char[] password) throws IOException, GeneralSecurityException {
        KeyStore ks = load(keystore, password);
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, password);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    /** Subject and expiry of the first certificate in the key store, for the self-test. Reads the file only. */
    public static String describe(Path keystore, char[] password) throws IOException, GeneralSecurityException {
        KeyStore ks = load(keystore, password);
        for (String alias : Collections.list(ks.aliases())) {
            if (ks.getCertificate(alias) instanceof X509Certificate) {
                X509Certificate c = (X509Certificate) ks.getCertificate(alias);
                long days = Duration.between(Instant.now(), c.getNotAfter().toInstant()).toDays();
                return c.getSubjectX500Principal().getName() + ", valid until " + c.getNotAfter().toInstant()
                        + (days < 0 ? " (EXPIRED)" : " (" + days + " days left)");
            }
        }
        return "no certificate found in the key store";
    }

    private static KeyStore load(Path keystore, char[] password) throws IOException, GeneralSecurityException {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore)) {
            ks.load(in, password);
        }
        return ks;
    }
}
