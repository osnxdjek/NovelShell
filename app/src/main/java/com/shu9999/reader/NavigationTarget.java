package com.shu9999.reader;

import java.net.URI;

/** Explicit navigation candidate; this never grants trust by hostname suffix. */
public final class NavigationTarget {
    private NavigationTarget() {}

    public static String httpsCandidate(String value) {
        try {
            if (value == null || value.length() > 2048) return null;
            URI uri = new URI(value);
            if ("https".equalsIgnoreCase(uri.getScheme())) {
                return SiteProfileValidator.originOf(value) == null ? null : value;
            }
            if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getRawUserInfo() != null
                    || uri.getHost() == null || (uri.getPort() != -1 && uri.getPort() != 80)) return null;
            String authority = uri.getRawAuthority();
            if (uri.getPort() == 80 && authority != null && authority.endsWith(":80")) {
                authority = authority.substring(0, authority.length() - 3);
            }
            if (authority == null || authority.isEmpty()) return null;
            StringBuilder upgradedValue = new StringBuilder("https://").append(authority);
            if (uri.getRawPath() != null) upgradedValue.append(uri.getRawPath());
            if (uri.getRawQuery() != null) upgradedValue.append('?').append(uri.getRawQuery());
            if (uri.getRawFragment() != null) upgradedValue.append('#').append(uri.getRawFragment());
            String upgraded = upgradedValue.toString();
            return SiteProfileValidator.originOf(upgraded) == null ? null : upgraded;
        } catch (Exception ignored) { return null; }
    }

    /** Origin identity used by the cancel quarantine must match the banner's HTTP→HTTPS upgrade. */
    public static String canonicalQuarantineOrigin(String value) {
        String candidate = httpsCandidate(value);
        return AdBlockPolicy.canonicalOrigin(candidate == null ? value : candidate);
    }
}
