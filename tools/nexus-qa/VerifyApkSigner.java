import com.android.apksig.ApkVerifier;
import java.io.File;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/** Uses the SDK's own verifier API; never infers signer identity from console formatting. */
public class VerifyApkSigner {
    static String requireIdentity(boolean verified, List<byte[]> certificates, String expected) throws Exception {
        if (!verified || certificates.size() != 1) {
            throw new IllegalStateException("APK not verified or not exactly one certificate: " + certificates.size());
        }
        String fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(certificates.get(0)));
        if (!fingerprint.equals(expected)) {
            throw new IllegalStateException("Verified APK signer does not match pinned certificate: " + fingerprint);
        }
        return fingerprint;
    }

    interface CheckedAction { void run() throws Exception; }
    static void expectReject(CheckedAction action) throws Exception {
        try {
            action.run();
            throw new AssertionError("Invalid candidate accepted");
        } catch (IllegalStateException expected) {
            // Expected negative case only.
        }
    }

    // Predicate-only regression: anonymized bytes test fail-closed count and digest.
    // The real APK is separately verified by Android's ApkVerifier before these checks.
    static void selfTest() throws Exception {
        byte[] cert = new byte[] {1, 2, 3};
        byte[] wrong = new byte[] {3, 2, 1};
        String expected = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(cert));
        if (!expected.equals(requireIdentity(true, List.of(cert), expected))) throw new AssertionError();
        expectReject(() -> requireIdentity(false, List.of(cert), expected));
        expectReject(() -> requireIdentity(true, List.of(), expected));
        expectReject(() -> requireIdentity(true, List.of(cert, cert), expected));
        expectReject(() -> requireIdentity(true, List.of(cert, wrong), expected));
        expectReject(() -> requireIdentity(true, List.of(wrong), expected));
        System.out.println("PASS: verified signer predicate (anonymized bytes; 5 rejection cases)");
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("--self-test")) {
            selfTest();
            return;
        }
        if (args.length != 2 || !args[1].matches("[a-f0-9]{64}")) throw new IllegalArgumentException("Expected APK and pinned SHA256");
        ApkVerifier.Result result = new ApkVerifier.Builder(new File(args[0])).build().verify();
        List<byte[]> certificates = new ArrayList<>();
        for (var certificate : result.getSignerCertificates()) certificates.add(certificate.getEncoded());
        String actual = requireIdentity(result.isVerified(), certificates, args[1]);
        System.out.println("APK cryptographically verified; one certificate (SHA-256): " + actual);
    }
}
