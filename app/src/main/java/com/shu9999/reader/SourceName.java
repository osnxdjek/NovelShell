package com.shu9999.reader;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Resolves one source name without Android APIs or network access. */
public final class SourceName {
    private static final String DEFAULT_NAME = "shu9999.com";
    private static final Pattern SOURCE_PATH = Pattern.compile(
            "^/([^/]+)/([^/]+)/[0-9]+(?:/[^/]+\\.html)?/?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} _-]{0,39}");
    private static final Pattern SITE_SUFFIX = Pattern.compile(
            ".*(?:文学|小说网?|笔趣阁|书屋|书阁|书院|书城|书斋|中文网|读书网|阅读网)[0-9]*");

    private SourceName() {}

    public static String resolve(String pageUrl, String logo, String pageTitle) {
        URI uri = siteUri(pageUrl);
        String name = validName(logo);
        if (uri != null && (name.isEmpty() || "AU文学".equals(name))) return "书页";
        if (!name.isEmpty()) return name;

        if (uri == null) return DEFAULT_NAME;

        String path = uri.getPath(); // URI decodes UTF-8 percent escapes; '+' stays literal.
        Matcher match = SOURCE_PATH.matcher(path == null ? "" : path);
        if (match.matches() && !validName(match.group(2)).isEmpty()) {
            name = validName(match.group(1));
            if (!name.isEmpty()) return name;
        }

        name = titleSource(pageTitle);
        if (uri != null && "AU文学".equals(name)) return "书页";
        if (!name.isEmpty()) return name;
        return path == null || path.isEmpty() || "/".equals(path) ? "书页" : DEFAULT_NAME;
    }

    private static URI siteUri(String value) {
        if (value == null) return null;
        try {
            URI uri = new URI(value.trim());
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (("https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme))
                    && ("shu9999.com".equalsIgnoreCase(host)
                    || "www.shu9999.com".equalsIgnoreCase(host))
                    && uri.getRawUserInfo() == null) return uri;
        } catch (URISyntaxException ignored) {
            // Malformed URLs use the same stable fallback as unknown paths.
        }
        return null;
    }

    private static String validName(String value) {
        if (value == null) return "";
        String name = value.trim();
        if (!NAME.matcher(name).matches() || name.matches("[0-9]+")) return "";
        switch (name.toLowerCase(Locale.ROOT)) {
            case "null": case "undefined": case "shu9999": case "www":
            case "search": case "s": case "api": case "ajax": case "assets":
            case "static": case "js": case "css": case "images": case "img":
            case "book": case "books": case "read": case "chapter":
            case "category": case "categories": case "sort": case "rank":
            case "ranking": case "user": case "login": case "register":
            case "tag": case "tags": case "modules":
            case "首页": case "搜索": case "搜索结果": case "书库": case "排行榜":
                return "";
            default:
                return name;
        }
    }

    private static String titleSource(String value) {
        if (value == null) return "";
        String[] parts = value.trim().split("\\s*[-_—–|｜·]+\\s*");
        if (parts.length < 2) return "";
        int last = parts.length - 1;
        if ("shu9999.com".equalsIgnoreCase(parts[last])
                || "www.shu9999.com".equalsIgnoreCase(parts[last])) last--;
        if (last < 0) return "";
        String name = validName(parts[last]);
        return SITE_SUFFIX.matcher(name).matches() ? name : "";
    }
}
