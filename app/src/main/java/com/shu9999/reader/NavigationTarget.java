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
                    || uri.getHost() == null || uri.getPort() != -1) return null;
            String upgraded = "https:" + value.substring(value.indexOf(':') + 1);
            return SiteProfileValidator.originOf(upgraded) == null ? null : upgraded;
        } catch (Exception ignored) { return null; }
    }
}
