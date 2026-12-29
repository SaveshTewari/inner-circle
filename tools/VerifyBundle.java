import java.util.HexFormat;
import java.util.jar.JarFile;
import java.io.OutputStream;
import java.security.MessageDigest;

// Verify every payload entry, including entries that a partial JAR signature would leave unsigned.
class VerifyBundle {
    public static void main(String[] args) throws Exception {
        try (var jar = new JarFile(args[0], true)) {
            var entries = jar.entries();
            int checked = 0;
            while (entries.hasMoreElements()) {
                var e = entries.nextElement();
                if (e.isDirectory() || e.getName().matches("(?i)META-INF/(MANIFEST.MF|[^/]+\\.(SF|RSA|DSA|EC))")) continue;
                try (var in = jar.getInputStream(e)) { in.transferTo(OutputStream.nullOutputStream()); }
                var signers = e.getCodeSigners();
                if (signers == null || signers.length != 1) throw new SecurityException(e.getName());
                var cert = signers[0].getSignerCertPath().getCertificates().get(0);
                var hash = MessageDigest.getInstance("SHA-256").digest(cert.getEncoded());
                if (!HexFormat.of().formatHex(hash).equals(args[1])) throw new SecurityException("Wrong signer");
                checked++;
            }
            if (checked == 0) throw new SecurityException("Empty AAB");
            System.out.println("Verified signed AAB entries: " + checked);
        }
    }
}
