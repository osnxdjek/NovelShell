package com.shu9999.reader;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * Small, deterministic URL-only ad policy for the browser WebView.
 *
 * It deliberately does not execute JavaScript, inspect response bodies, or use
 * broad substring matches.  The policy is shared by API 23 and API 24+
 * shouldInterceptRequest callbacks, so it remains offline-testable.
 */
public final class AdBlockPolicy {
    private static final String[] AD_HOST_SUFFIXES = {
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "adnxs.com", "adskeeper.co.uk", "popads.net",
            // Observed in the user-provided xdianding page's injected scripts/overlay.
            "hxsp331.com", "ttyyuuoo.com", "aizhantj.com", "topmachinebiz.com"
    };
    private static final String[] AD_PATH_PREFIXES = {
            "/ads/", "/ad/", "/advert/", "/advertising/", "/banner/",
            "/banners/", "/popup/", "/popunder/", "/adserver/", "/adservice/",
            // xdianding's sampled page loads injected scripts from this directory.
            "/258d/"
    };
    private static final String[] AD_PATH_SEGMENTS = {
            "ads", "ad", "advert", "advertising", "banner", "banners",
            "popup", "popunder", "adserver", "adservice", "tracking", "track"
    };
    private static final String[] RESOURCE_QUERY_KEYS = {
            "adid", "adurl", "clickid", "click_id", "banner", "pop", "popup", "redirect"
    };
    private static final String[] NAVIGATION_QUERY_KEYS = {
            "adid", "adurl", "clickid", "click_id", "target", "dest", "destination", "redirect"
    };

    private AdBlockPolicy() {}

    public static boolean shouldBlockResource(String value, Set<String> blockedOrigins) {
        String quarantineOrigin = NavigationTarget.canonicalQuarantineOrigin(value);
        if (quarantineOrigin != null && blockedOrigins != null && blockedOrigins.contains(quarantineOrigin)) return true;
        String origin = canonicalOrigin(value);
        if (origin == null) return false;
        if (blockedOrigins != null && blockedOrigins.contains(origin)) return true;
        return isLikelyAdResource(value);
    }

    public static boolean shouldBlockNavigation(String value, Set<String> blockedOrigins) {
        String origin = canonicalOrigin(value);
        if (origin == null) return false;
        if (blockedOrigins != null && blockedOrigins.contains(origin)) return true;
        return isLikelyAdNavigation(value);
    }

    public static boolean isLikelyAdResource(String value) {
        Parsed parsed = parse(value);
        if (parsed == null) return false;
        if (isAdHost(parsed.host) || hasPrefix(parsed.path, AD_PATH_PREFIXES)) return true;
        if (hasSegment(parsed.path, AD_PATH_SEGMENTS)) return true;
        return hasQueryKey(parsed.query, RESOURCE_QUERY_KEYS);
    }

    /** High-confidence same-site resource observed in the xdianding sample. */
    public static boolean isObservedAdResource(String value) {
        Parsed parsed = parse(value);
        return parsed != null && parsed.path.startsWith("/258d/") && parsed.path.endsWith(".js");
    }

    public static boolean isKnownAdHost(String value) {
        Parsed parsed = parse(value);
        return parsed != null && isAdHost(parsed.host);
    }

    public static boolean isLikelyAdNavigation(String value) {
        Parsed parsed = parse(value);
        if (parsed == null) return false;
        if (isAdHost(parsed.host)) return true;
        return hasQueryKey(parsed.query, NAVIGATION_QUERY_KEYS);
    }

    public static String canonicalOrigin(String value) {
        try {
            URI uri = new URI(value == null ? "" : value.trim());
            String scheme = uri.getScheme();
            String host = normalizeHost(uri.getHost());
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || host == null || uri.getUserInfo() != null) return null;
            int port = uri.getPort();
            if (port == 80 && "http".equalsIgnoreCase(scheme)) port = -1;
            if (port == 443 && "https".equalsIgnoreCase(scheme)) port = -1;
            return scheme.toLowerCase(Locale.US) + "://" + host + (port < 0 ? "" : ":" + port);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Parsed parse(String value) {
        try {
            URI uri = new URI(value == null ? "" : value.trim());
            String scheme = uri.getScheme();
            String host = normalizeHost(uri.getHost());
            if (!("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                    || host == null || uri.getUserInfo() != null) return null;
            return new Parsed(host, uri.getRawPath() == null ? "" : uri.getRawPath().toLowerCase(Locale.US),
                    uri.getRawQuery() == null ? "" : uri.getRawQuery().toLowerCase(Locale.US));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String normalizeHost(String host) {
        if (host == null || host.length() == 0) return null;
        host = host.toLowerCase(Locale.US);
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        return host.length() == 0 ? null : host;
    }

    private static boolean isAdHost(String host) {
        for (String suffix : AD_HOST_SUFFIXES) {
            if (host.equals(suffix) || host.endsWith("." + suffix)) return true;
        }
        return false;
    }

    private static boolean hasPrefix(String path, String[] prefixes) {
        for (String prefix : prefixes) if (path.startsWith(prefix)) return true;
        return false;
    }

    private static boolean hasSegment(String path, String[] segments) {
        String[] pieces = path.split("/");
        for (String piece : pieces) {
            int semicolon = piece.indexOf(';');
            if (semicolon >= 0) piece = piece.substring(0, semicolon);
            int dot = piece.indexOf('.');
            if (dot >= 0) piece = piece.substring(0, dot);
            for (String segment : segments) if (segment.equals(piece)) return true;
        }
        return false;
    }

    private static boolean hasQueryKey(String query, String[] keys) {
        if (query == null || query.length() == 0) return false;
        for (String pair : query.split("&")) {
            int equals = pair.indexOf('=');
            String key = equals < 0 ? pair : pair.substring(0, equals);
            for (String candidate : keys) if (candidate.equals(key)) return true;
        }
        return false;
    }

    private static final class Parsed {
        final String host;
        final String path;
        final String query;

        Parsed(String host, String path, String query) {
            this.host = host;
            this.path = path;
            this.query = query;
        }
    }
}
