package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Strict, data-only validator for the shared SiteProfile v1 and v2 contracts. */
public final class SiteProfileValidator {
    private static final Pattern TAG = Pattern.compile("[A-Za-z][A-Za-z0-9_-]*");
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_-]*");
    private static final Pattern HOST = Pattern.compile("(?i)[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*");
    private SiteProfileValidator() {}

    public static JSONObject parse(String json) throws JSONException {
        JSONObject profile = new JSONObject(json);
        validate(profile);
        return profile;
    }

    public static void validate(JSONObject p) {
        Object schemaVersion = p.opt("schema_version");
        boolean version1 = isInteger(schemaVersion, 1);
        boolean version2 = isInteger(schemaVersion, 2);
        if (!version1 && !version2) fail("schema_version 必须为整数 1 或 2");
        if (version2) {
            requireKeys(p, new String[]{"schema_version", "site", "book", "catalog", "chapter", "sample", "download"}, "profile");
        } else {
            requireKeys(p, new String[]{"schema_version", "site", "book", "catalog", "chapter", "sample"}, "profile");
        }
        JSONObject site = object(p, "site");
        requireKeys(site, new String[]{"name", "home_url", "allowed_origins"}, "site");
        String name = string(site, "name", 80, false);
        if (name.trim().isEmpty()) fail("site.name 不能为空");
        JSONArray origins = array(site, "allowed_origins");
        if (origins.length() < 1 || origins.length() > 8) fail("allowed_origins 数量必须为 1–8");
        Set<String> allowed = new HashSet<>();
        for (int i = 0; i < origins.length(); i++) {
            String origin;
            try { origin = origins.getString(i); }
            catch (Exception e) { fail("allowed_origins 只能包含字符串"); return; }
            if (origin.length() > 267) fail("allowed_origins origin 最长 267 字符");
            String canonical = canonicalOrigin(origin);
            if (!origin.equals(canonical)) fail("allowed_origins 必须是规范的 HTTPS origin");
            if (!allowed.add(canonical)) fail("allowed_origins 不能重复");
        }
        requireAllowed(string(site, "home_url", 2048, false), allowed, "site.home_url");

        JSONObject book = object(p, "book");
        requireKeys(book, new String[]{"title", "author", "description", "catalog_url"}, "book");
        for (String key : new String[]{"title", "author", "description", "catalog_url"}) selector(book, key, "book." + key, false);
        JSONObject catalog = object(p, "catalog");
        requireKeys(catalog, new String[]{"container", "item", "title", "url", "next_page"}, "catalog");
        for (String key : new String[]{"container", "item", "title", "url", "next_page"}) selector(catalog, key, "catalog." + key, false);
        JSONObject chapter = object(p, "chapter");
        requireKeys(chapter, new String[]{"title", "content", "paragraph", "previous", "next", "exclude"}, "chapter");
        for (String key : new String[]{"title", "content", "paragraph", "previous", "next"}) selector(chapter, key, "chapter." + key, false);
        JSONArray excludes = array(chapter, "exclude");
        if (excludes.length() > 32) fail("chapter.exclude 最多 32 项");
        Set<String> uniqueExcludes = new HashSet<>();
        for (int i = 0; i < excludes.length(); i++) {
            String value;
            try { value = excludes.getString(i); }
            catch (Exception e) { fail("chapter.exclude 只能包含字符串"); return; }
            if (value == null || !isSelector(value)) fail("chapter.exclude[" + i + "] 不是允许的 CSS selector：" + selectorForError(value));
            if (!uniqueExcludes.add(value)) fail("chapter.exclude 不能重复");
        }

        JSONObject sample = object(p, "sample");
        requireKeys(sample, new String[]{"page_url", "page_type"}, "sample");
        requireAllowed(string(sample, "page_url", 2048, false), allowed, "sample.page_url");
        String pageType = string(sample, "page_type", 16, false);
        if (!"book".equals(pageType) && !"catalog".equals(pageType) && !"chapter".equals(pageType)) {
            fail("sample.page_type 必须是 book、catalog 或 chapter");
        }
        if ("book".equals(pageType) && selector(book, "title", true).isEmpty()) fail("book 样本必须提供 book.title selector");
        if ("catalog".equals(pageType) && (selector(catalog, "item", true).isEmpty()
                || selector(catalog, "title", true).isEmpty() || selector(catalog, "url", true).isEmpty())) {
            fail("catalog 样本必须提供 catalog.item/title/url selector");
        }
        if ("chapter".equals(pageType) && (selector(chapter, "title", true).isEmpty()
                || selector(chapter, "content", true).isEmpty())) {
            fail("chapter 样本必须提供 chapter.title/content selector");
        }

        if (version2) {
            if (!"chapter".equals(pageType)) fail("SiteProfile v2 的 sample.page_type 必须为 chapter");
            JSONObject download = object(p, "download");
            requireKeys(download, new String[]{"enabled", "catalog_url", "max_catalog_pages", "max_chapters"}, "download");
            Object enabledValue = download.opt("enabled");
            if (!(enabledValue instanceof Boolean)) fail("download.enabled 必须是布尔值");
            selector(download, "catalog_url", "download.catalog_url", false);
            integer(download, "max_catalog_pages", 1, 200);
            integer(download, "max_chapters", 1, 20000);
            if (Boolean.TRUE.equals(enabledValue)
                    && (selector(catalog, "item", true).isEmpty()
                    || selector(catalog, "title", true).isEmpty()
                    || selector(catalog, "url", true).isEmpty()
                    || selector(chapter, "title", true).isEmpty()
                    || selector(chapter, "content", true).isEmpty())) {
                fail("启用下载时必须提供 catalog.item/title/url 和 chapter.title/content selector");
            }
        }
    }

    private static boolean isInteger(Object value, int expected) {
        if (!(value instanceof Number)) return false;
        String text = value.toString();
        if (!text.matches("-?(0|[1-9][0-9]*)")) return false;
        try { return Long.parseLong(text) == expected; }
        catch (NumberFormatException ignored) { return false; }
    }

    private static int integer(JSONObject parent, String key, int min, int max) {
        Object raw = parent.opt(key);
        if (!(raw instanceof Number)) fail("download." + key + " 必须是整数");
        String text = raw.toString();
        if (!text.matches("-?(0|[1-9][0-9]*)")) fail("download." + key + " 必须是整数");
        try {
            long value = Long.parseLong(text);
            if (value < min || value > max) fail("download." + key + " 必须在 " + min + "–" + max + " 范围内");
            return (int) value;
        } catch (NumberFormatException ignored) {
            fail("download." + key + " 超出整数范围");
            return 0;
        }
    }

    private static void requireKeys(JSONObject value, String[] keys, String path) {
        Set<String> expected = new HashSet<>();
        for (String key : keys) expected.add(key);
        Iterator<String> actual = value.keys();
        while (actual.hasNext()) {
            String key = actual.next();
            if (!expected.contains(key)) fail(path + " 存在未知字段：" + key);
        }
        for (String key : keys) if (!value.has(key)) fail(path + " 缺少字段：" + key);
    }

    private static JSONObject object(JSONObject parent, String key) {
        JSONObject result = parent.optJSONObject(key);
        if (result == null) fail(key + " 必须是对象");
        return result;
    }

    private static JSONArray array(JSONObject parent, String key) {
        JSONArray result = parent.optJSONArray(key);
        if (result == null) fail(key + " 必须是数组");
        return result;
    }

    private static String string(JSONObject parent, String key, int max, boolean allowEmpty) {
        Object raw = parent.opt(key);
        if (!(raw instanceof String)) fail(key + " 必须是字符串");
        String value = (String) raw;
        if (value.length() > max || (!allowEmpty && value.trim().isEmpty())) fail(key + " 长度无效");
        for (int i = 0; i < value.length(); i++) if (Character.isISOControl(value.charAt(i))) fail(key + " 包含控制字符");
        return value;
    }

    private static String selector(JSONObject parent, String key, boolean alreadyValidated) {
        return selector(parent, key, key, alreadyValidated);
    }

    private static String selector(JSONObject parent, String key, String fieldPath, boolean alreadyValidated) {
        String raw = string(parent, key, 256, true);
        String value = raw.trim();
        if (!raw.equals(value)) fail(fieldPath + " 不允许首尾空格");
        if (!value.isEmpty() && !isSelector(value)) {
            fail(fieldPath + " 不是允许的 CSS selector：" + selectorForError(value)
                    + "（仅允许标签、#id、.class、单空格后代；禁止属性、逗号、>、伪类）");
        }
        return value;
    }

    private static String selectorForError(String value) {
        if (value == null) return "<null>";
        String compact = value.replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
        return compact.length() > 96 ? compact.substring(0, 96) + "…" : compact;
    }

    public static boolean isSelector(String selector) {
        if (selector == null || selector.length() > 256) return false;
        String trimmed = selector.trim();
        if (trimmed.isEmpty()) return true;
        if (!trimmed.equals(selector) || selector.contains("\t") || selector.contains("\n") || selector.contains("\r")) return false;
        String[] compounds = selector.split(" ", -1);
        if (compounds.length > 5) return false;
        int tokens = 0;
        for (String compound : compounds) {
            if (compound.isEmpty()) return false;
            int pos = 0;
            boolean hasPart = false;
            int start = pos;
            while (pos < compound.length() && isNameChar(compound.charAt(pos), pos == start, false)) pos++;
            if (pos > 0) {
                String tag = compound.substring(0, pos);
                if (!TAG.matcher(tag).matches()) return false;
                hasPart = true;
                tokens++;
            }
            while (pos < compound.length()) {
                char marker = compound.charAt(pos++);
                if (marker != '#' && marker != '.') return false;
                start = pos;
                while (pos < compound.length() && isNameChar(compound.charAt(pos), pos == start, true)) pos++;
                if (pos == start || !NAME.matcher(compound.substring(start, pos)).matches()) return false;
                hasPart = true;
                tokens++;
            }
            if (!hasPart) return false;
        }
        return tokens <= 10;
    }

    /**
     * Removes only optional book selectors that the model filled with visible text or
     * unsupported CSS. Book selectors are not needed by chapter-sample v2 generation;
     * clearing them keeps the strict validator unchanged and leaves the result reviewable.
     * Required catalog/chapter selectors are never changed here.
     */
    public static JSONArray clearInvalidOptionalBookSelectors(JSONObject profile) throws JSONException {
        JSONArray cleared = new JSONArray();
        if (profile == null) return cleared;
        JSONObject book = profile.optJSONObject("book");
        if (book == null) return cleared;
        for (String key : new String[]{"title", "author", "description", "catalog_url"}) {
            Object raw = book.opt(key);
            if (!(raw instanceof String)) continue;
            String value = (String) raw;
            if (!value.isEmpty() && value.equals(value.trim()) && !isSelector(value)) {
                book.put(key, "");
                cleared.put("book." + key);
            }
        }
        return cleared;
    }

    private static boolean isNameChar(char c, boolean first, boolean identifier) {
        if (first && identifier) return isAsciiLetter(c) || c == '_';
        if (first) return isAsciiLetter(c);
        return isAsciiLetter(c) || (c >= '0' && c <= '9') || c == '_' || c == '-';
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    public static String originOf(String value) {
        try {
            if (value == null || value.length() > 2048) return null;
            URI uri = new URI(value);
            String rawHost = uri.getHost();
            if (uri.isOpaque() || !"https".equalsIgnoreCase(uri.getScheme()) || rawHost == null
                    || rawHost.length() > 253 || !HOST.matcher(rawHost).matches()
                    || uri.getRawUserInfo() != null || uri.getPort() == 0 || uri.getPort() > 65535) return null;
            String host = rawHost.toLowerCase(Locale.ROOT);
            int port = uri.getPort();
            String authority = uri.getRawAuthority();
            String expectedAuthority = rawHost + (port == -1 ? "" : ":" + port);
            if (authority == null || !authority.equalsIgnoreCase(expectedAuthority)) return null;
            return "https://" + host + (port == -1 || port == 443 ? "" : ":" + port);
        } catch (Exception ignored) { return null; }
    }

    private static String canonicalOrigin(String value) {
        if (value == null || value.length() > 267) return null;
        String origin = originOf(value);
        if (origin == null) return null;
        try {
            URI uri = new URI(value);
            String path = uri.getRawPath();
            return (path == null || path.isEmpty()) && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && value.equals(origin) ? origin : null;
        } catch (Exception ignored) { return null; }
    }

    private static void requireAllowed(String url, Set<String> origins, String field) {
        String origin = originOf(url);
        if (origin == null || !origins.contains(origin)) fail(field + " 必须是 allowlist 内的 HTTPS URL");
    }

    public static boolean isAllowedUrl(JSONObject profile, String url) {
        if (profile == null || url == null) return false;
        String origin = originOf(url);
        if (origin == null) return false;
        JSONArray origins = profile.optJSONObject("site") == null ? null : profile.optJSONObject("site").optJSONArray("allowed_origins");
        if (origins == null) return false;
        for (int i = 0; i < origins.length(); i++) if (origin.equals(origins.optString(i))) return true;
        return false;
    }

    /** True only for a valid, explicitly enabled v2 generic-download profile. */
    public static boolean isDownloadEnabled(JSONObject profile) {
        if (profile == null) return false;
        try {
            validate(profile);
            if (!isInteger(profile.opt("schema_version"), 2)) return false;
            JSONObject download = profile.optJSONObject("download");
            return download != null && Boolean.TRUE.equals(download.opt("enabled"));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static void fail(String message) { throw new IllegalArgumentException(message); }
}
