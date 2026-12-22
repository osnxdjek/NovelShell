package com.shu9999.reader;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Safe, bounded in-memory candidates captured from an explicitly opted-in WebView observation. */
public final class RenderedResourceEvidence {
    public static final int MAX_URLS = 64;
    public static final int MAX_TOTAL_BYTES = 16 * 1024;
    private static final Pattern CREDENTIAL_MARKER = Pattern.compile(
            "(?i)(token|auth|session|cookie|secret|signature|sig|nonce|csrf|jwt|credential|bearer|password|passwd|key|code|ticket|state|sid|user[_-]?id|uid)");

    private RenderedResourceEvidence() {}

    /** Canonical runtime URL kept only in memory; callers must never send or display it verbatim. */
    public static String canonicalCapturedUrl(String value) {
        if (value == null || value.length() > 2048) return null;
        String canonical = AiAdRulePolicy.canonicalExactHttpsUrl(value);
        if (canonical == null || !hasSafePath(canonical)) return null;
        return canonical;
    }

    /** Safe model/review hint that never includes query keys or values. */
    public static String redactedHint(String value) {
        String canonical = canonicalCapturedUrl(value);
        if (canonical == null) return "[URL 已隐藏]";
        try {
            java.net.URI uri = new java.net.URI(canonical);
            return uri.getScheme() + "://" + uri.getRawAuthority() + uri.getRawPath()
                    + (uri.getRawQuery() == null ? "" : "?[query omitted]");
        } catch (Exception e) {
            return "[URL 已隐藏]";
        }
    }

    /** Stable de-duplication with both URL-count and aggregate UTF-8 byte caps. */
    public static List<String> boundedUnique(Collection<String> values) {
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        int totalBytes = 0;
        if (values != null) for (String value : values) {
            String canonical = canonicalCapturedUrl(value);
            if (canonical == null || unique.contains(canonical)) continue;
            int bytes = canonical.getBytes(StandardCharsets.UTF_8).length;
            if (totalBytes + bytes > MAX_TOTAL_BYTES) break;
            unique.add(canonical);
            totalBytes += bytes;
            if (unique.size() >= MAX_URLS) break;
        }
        return new ArrayList<>(unique);
    }

    /** Rejects encoded or obviously credential-like host/path parts; raw query stays in memory only. */
    private static boolean hasSafePath(String value) {
        try {
            java.net.URI uri = new java.net.URI(value);
            if (uri.getRawPath() == null || uri.getRawPath().contains("%")
                    || !hasSafeHost(uri.getHost())) return false;
            if (uri.getRawQuery() != null && uri.getRawQuery().length() > 1024) return false;
            for (String rawSegment : uri.getRawPath().split("/")) {
                if (rawSegment.isEmpty()) continue;
                String segment = rawSegment.toLowerCase(Locale.US);
                if (segment.length() > 80 || CREDENTIAL_MARKER.matcher(segment).find()) return false;
                String stem = segment;
                int dot = stem.lastIndexOf('.');
                if (dot > 0) stem = stem.substring(0, dot);
                if (stem.matches("[0-9]{6,}")
                        || (stem.length() >= 6 && stem.matches("[a-z0-9_-]+")
                        && stem.matches(".*[a-z].*") && stem.matches(".*[0-9].*"))
                        || stem.length() >= 24) return false;
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean hasSafeHost(String host) {
        if (host == null || CREDENTIAL_MARKER.matcher(host).find()) return false;
        for (String label : host.toLowerCase(Locale.US).split("\\.")) {
            if (label.length() > 40) return false;
            if (label.matches("[a-z0-9_-]{12,}") && label.matches(".*[a-z].*")
                    && label.matches(".*[0-9].*")) return false;
            if (label.matches("[0-9]{6,}")) return false;
        }
        return true;
    }
}
