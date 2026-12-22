package com.shu9999.reader;

/** Regression coverage for the redirect-cancel quarantine origin identity. */
public final class NavigationTargetTest {
    public static void main(String[] args) {
        check("https://external.example".equals(NavigationTarget.canonicalQuarantineOrigin(
                "http://external.example/path?q=1")), "default-port HTTP uses the HTTPS banner candidate origin");
        check("https://external.example".equals(NavigationTarget.canonicalQuarantineOrigin(
                "http://external.example:80/path?q=1")), "explicit HTTP :80 matches the HTTPS candidate origin");
        check("https://external.example/path?q=1".equals(NavigationTarget.httpsCandidate(
                "http://external.example:80/path?q=1")), "explicit HTTP :80 is removed from the HTTPS candidate");
        check("https://external.example".equals(NavigationTarget.canonicalQuarantineOrigin(
                "https://external.example/other")), "HTTPS origin is stable across paths");
        check("http://external.example:8080".equals(NavigationTarget.canonicalQuarantineOrigin(
                "http://external.example:8080/path")), "non-default HTTP port is not silently upgraded");
        check(NavigationTarget.canonicalQuarantineOrigin("http://user:pass@external.example/") == null,
                "credentialed HTTP does not acquire a quarantine identity");
        System.out.println("NavigationTargetTest: 6 checks passed");
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
