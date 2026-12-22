package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Private, bounded store for explicitly approved per-site AI ad rules. */
public final class AiAdRuleStore {
    public static final int MAX_SITE_RULES = 50;
    private static final long MAX_BYTES = 1024L * 1024L;
    private static final Object LOCK = new Object();
    private final File file;

    public AiAdRuleStore(File filesDir) { this.file = new File(filesDir, "ai_ad_rules.json"); }

    public static String siteKey(JSONObject profile) {
        JSONObject site = profile == null ? null : profile.optJSONObject("site");
        return (site == null ? "" : site.optString("name", "")) + "\n"
                + (site == null ? "" : site.optString("home_url", ""));
    }

    /** Returns a copy with stale=true if the exact SiteProfile has since changed. */
    public JSONObject get(JSONObject profile) throws IOException {
        if (profile == null) return null;
        synchronized (LOCK) {
            JSONArray records = read();
            for (int i = records.length() - 1; i >= 0; i--) {
                JSONObject saved = records.optJSONObject(i);
                if (saved != null && siteKey(profile).equals(saved.optString("site_key", ""))) {
                    try {
                        JSONObject result = new JSONObject(saved.toString());
                        result.put("stale", !ProfileDownloadTask.fingerprint(profile).equals(
                                saved.optString("profile_fingerprint", "")));
                        return result;
                    } catch (Exception e) { throw new IOException("AI 广告规则记录无效", e); }
                }
            }
            return null;
        }
    }

    public JSONObject getEnabled(JSONObject profile) throws IOException {
        JSONObject saved = get(profile);
        return saved != null && saved.optBoolean("enabled", false) && !saved.optBoolean("stale", true)
                ? saved : null;
    }

    /** Save only already reviewed/validated rules; a newly saved bundle is always disabled. */
    public void save(JSONObject profile, JSONObject approvedRules) throws IOException {
        if (profile == null || approvedRules == null) throw new IOException("AI 广告规则缺少站点或内容");
        JSONArray selectors = approvedRules.optJSONArray("hide_selectors");
        JSONArray urls = approvedRules.optJSONArray("block_urls");
        JSONArray rawPageTypes = approvedRules.optJSONArray("hide_page_types");
        JSONArray rawSelectorScopes = approvedRules.optJSONArray("hide_selector_scopes");
        JSONArray rawUrlScopes = approvedRules.optJSONArray("block_url_scopes");
        if (selectors == null || urls == null || (selectors.length() == 0 && urls.length() == 0)
                || selectors.length() > AiAdRulePolicy.MAX_SELECTED_SELECTORS
                || urls.length() > AiAdRulePolicy.MAX_SELECTED_URLS) {
            throw new IOException("没有可保存的 AI 广告规则，或候选数量超出上限");
        }
        JSONArray safeSelectors = new JSONArray();
        java.util.HashSet<String> unique = new java.util.HashSet<>();
        java.util.HashSet<String> selectorSet = new java.util.HashSet<>();
        for (int i = 0; i < selectors.length(); i++) {
            String selector = selectors.optString(i, "");
            if (!SiteProfileValidator.isSelector(selector) || !unique.add(selector)) throw new IOException("AI 广告 selector 无效");
            selectorSet.add(selector);
            safeSelectors.put(selector);
        }
        JSONArray safeUrls = new JSONArray();
        unique.clear();
        java.util.HashSet<String> urlSet = new java.util.HashSet<>();
        for (int i = 0; i < urls.length(); i++) {
            String url = urls.optString(i, "");
            if (!url.equals(AiAdRulePolicy.canonicalExactHttpsUrl(url)) || !unique.add(url)) throw new IOException("AI 广告 URL 无效");
            urlSet.add(url);
            safeUrls.put(url);
        }
        JSONArray safePageTypes = new JSONArray();
        java.util.HashSet<String> pageTypeSet = new java.util.HashSet<>();
        if (rawPageTypes != null) for (int i = 0; i < rawPageTypes.length(); i++) {
            String pageType = rawPageTypes.optString(i, "");
            if (!("chapter".equals(pageType) || "catalog".equals(pageType)) || !pageTypeSet.add(pageType)) {
                throw new IOException("AI 广告页面作用域无效");
            }
            safePageTypes.put(pageType);
        }
        String chapterSampleUrl = approvedRules.optString("chapter_sample_url", "");
        String catalogSampleUrl = approvedRules.optString("catalog_sample_url", "");
        if (urls.length() > 0 && (rawUrlScopes == null || rawUrlScopes.length() != urls.length())) {
            throw new IOException("资源拦截规则缺少逐 URL 样本页面作用域");
        }
        JSONArray safeUrlScopes = new JSONArray();
        java.util.HashSet<String> scopedUrls = new java.util.HashSet<>();
        for (int i = 0; rawUrlScopes != null && i < rawUrlScopes.length(); i++) {
            JSONObject scope = rawUrlScopes.optJSONObject(i);
            String url = scope == null ? "" : scope.optString("url", "");
            JSONArray pageTypes = scope == null ? null : scope.optJSONArray("page_types");
            if (!urlSet.contains(url) || !scopedUrls.add(url) || pageTypes == null || pageTypes.length() == 0) {
                throw new IOException("AI 广告 URL 样本作用域无效");
            }
            JSONArray safeScopeTypes = new JSONArray();
            java.util.HashSet<String> localTypes = new java.util.HashSet<>();
            for (int j = 0; j < pageTypes.length(); j++) {
                String pageType = pageTypes.optString(j, "");
                if (!pageTypeSet.contains(pageType) || !localTypes.add(pageType)) throw new IOException("AI URL 页类型不属于已审核样本");
                if ("chapter".equals(pageType)) {
                    String profileSample = profile.optJSONObject("sample") == null ? ""
                            : profile.optJSONObject("sample").optString("page_url", "");
                    String chapterCanonical = AiAdRulePolicy.canonicalExactHttpsUrl(chapterSampleUrl);
                    if (chapterCanonical == null || !chapterCanonical.equals(AiAdRulePolicy.canonicalExactHttpsUrl(profileSample))) {
                        throw new IOException("章节资源规则必须绑定到 SiteProfile 的精确样本 URL");
                    }
                } else if ("catalog".equals(pageType)) {
                    String catalogCanonical = AiAdRulePolicy.canonicalExactHttpsUrl(catalogSampleUrl);
                    if (catalogCanonical == null || !catalogCanonical.equals(catalogSampleUrl)
                            || !SiteProfileValidator.isAllowedUrl(profile, catalogCanonical)) {
                        throw new IOException("目录资源规则必须绑定到已授权的精确样本 URL");
                    }
                } else throw new IOException("AI 广告 URL 页类型无效");
                safeScopeTypes.put(pageType);
            }
            try { safeUrlScopes.put(new JSONObject().put("url", url).put("page_types", safeScopeTypes)); }
            catch (Exception e) { throw new IOException("无法验证 AI URL 页面作用域", e); }
        }
        if (scopedUrls.size() != urls.length()) throw new IOException("AI 广告 URL 作用域不完整");
        if (selectors.length() > 0 && (safePageTypes.length() == 0 || rawSelectorScopes == null
                || rawSelectorScopes.length() != selectors.length())) {
            throw new IOException("DOM 隐藏规则缺少逐 selector 样本页面作用域");
        }
        JSONArray safeSelectorScopes = new JSONArray();
        java.util.HashSet<String> scopedSelectors = new java.util.HashSet<>();
        for (int i = 0; rawSelectorScopes != null && i < rawSelectorScopes.length(); i++) {
            JSONObject scope = rawSelectorScopes.optJSONObject(i);
            String selector = scope == null ? "" : scope.optString("selector", "");
            JSONArray pageTypes = scope == null ? null : scope.optJSONArray("page_types");
            if (!selectorSet.contains(selector) || !scopedSelectors.add(selector)
                    || pageTypes == null || pageTypes.length() == 0) {
                throw new IOException("AI 广告 selector 样本作用域无效");
            }
            JSONArray safeScopeTypes = new JSONArray();
            java.util.HashSet<String> localTypes = new java.util.HashSet<>();
            for (int j = 0; j < pageTypes.length(); j++) {
                String pageType = pageTypes.optString(j, "");
                if (!pageTypeSet.contains(pageType) || !localTypes.add(pageType)) {
                    throw new IOException("AI 广告 selector 页类型不属于已审核样本");
                }
                safeScopeTypes.put(pageType);
            }
            try { safeSelectorScopes.put(new JSONObject().put("selector", selector).put("page_types", safeScopeTypes)); }
            catch (Exception e) { throw new IOException("无法验证 AI selector 页面作用域", e); }
        }
        if (scopedSelectors.size() != selectors.length()) throw new IOException("AI 广告 selector 作用域不完整");
        if (pageTypeSet.contains("chapter")) {
            String sampleUrl = profile.optJSONObject("sample") == null ? ""
                    : profile.optJSONObject("sample").optString("page_url", "");
            String chapterCanonical = AiAdRulePolicy.canonicalExactHttpsUrl(chapterSampleUrl);
            if (chapterCanonical == null || !chapterCanonical.equals(AiAdRulePolicy.canonicalExactHttpsUrl(sampleUrl))) {
                throw new IOException("章节页 DOM 规则必须绑定到 SiteProfile 的精确样本 URL");
            }
            chapterSampleUrl = chapterCanonical;
        }
        if (pageTypeSet.contains("catalog")) {
            String catalogCanonical = AiAdRulePolicy.canonicalExactHttpsUrl(catalogSampleUrl);
            if (catalogCanonical == null || !SiteProfileValidator.isAllowedUrl(profile, catalogCanonical)) {
                throw new IOException("目录页 DOM 规则必须绑定到已授权的精确 HTTPS 样本 URL");
            }
            catalogSampleUrl = catalogCanonical;
        }
        JSONObject site = profile.optJSONObject("site");
        try {
            JSONObject entry = new JSONObject().put("site_key", siteKey(profile))
                    .put("site_name", site == null ? "" : site.optString("name", ""))
                    .put("home_url", site == null ? "" : site.optString("home_url", ""))
                    .put("profile_fingerprint", ProfileDownloadTask.fingerprint(profile))
                    .put("updated_at", System.currentTimeMillis()).put("enabled", false)
                     .put("hide_selectors", safeSelectors).put("block_urls", safeUrls)
                     .put("hide_page_types", safePageTypes)
                     .put("hide_selector_scopes", safeSelectorScopes)
                     .put("block_url_scopes", safeUrlScopes)
                    .put("chapter_sample_url", chapterSampleUrl)
                    .put("catalog_sample_url", catalogSampleUrl);
            synchronized (LOCK) {
                JSONArray records = read();
                JSONArray next = new JSONArray();
                for (int i = 0; i < records.length(); i++) {
                    JSONObject old = records.optJSONObject(i);
                    if (old != null && !siteKey(profile).equals(old.optString("site_key", ""))) next.put(old);
                }
                next.put(entry);
                while (next.length() > MAX_SITE_RULES) next = dropOldest(next);
                write(next);
            }
        } catch (IOException e) { throw e; }
        catch (Exception e) { throw new IOException("无法保存 AI 广告规则", e); }
    }

    public boolean setEnabled(JSONObject profile, boolean enabled) throws IOException {
        if (profile == null) return false;
        synchronized (LOCK) {
            JSONArray records = read();
            boolean found = false;
            String key = siteKey(profile);
            String fingerprint = ProfileDownloadTask.fingerprint(profile);
            for (int i = 0; i < records.length(); i++) {
                JSONObject entry = records.optJSONObject(i);
                if (entry == null || !key.equals(entry.optString("site_key", ""))) continue;
                if (enabled && !fingerprint.equals(entry.optString("profile_fingerprint", ""))) return false;
                try { entry.put("enabled", enabled); entry.put("updated_at", System.currentTimeMillis()); }
                catch (Exception e) { throw new IOException("无法更新 AI 广告规则开关", e); }
                found = true;
            }
            if (found) write(records);
            return found;
        }
    }

    public boolean delete(JSONObject profile) throws IOException {
        if (profile == null) return false;
        synchronized (LOCK) {
            String key = siteKey(profile);
            JSONArray records = read(), next = new JSONArray();
            boolean removed = false;
            for (int i = 0; i < records.length(); i++) {
                JSONObject entry = records.optJSONObject(i);
                if (entry != null && key.equals(entry.optString("site_key", ""))) removed = true;
                else if (entry != null) next.put(entry);
            }
            if (removed) write(next);
            return removed;
        }
    }

    private JSONArray read() throws IOException {
        File backup = new File(file.getPath() + ".bak");
        if (!file.exists() && backup.isFile()) backup.renameTo(file);
        if (file.exists() && backup.exists()) backup.delete();
        if (!file.isFile()) return new JSONArray();
        if (file.length() > MAX_BYTES) throw new IOException("AI 广告规则记录超出安全读取上限");
        byte[] bytes = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = in.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
            if (offset != bytes.length) throw new IOException("AI 广告规则记录读取不完整");
        }
        try { return new JSONArray(new String(bytes, StandardCharsets.UTF_8)); }
        catch (Exception e) { throw new IOException("AI 广告规则文件损坏，未覆盖原文件", e); }
    }

    private void write(JSONArray records) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("无法创建 AI 广告规则目录");
        byte[] bytes = records.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("AI 广告规则记录超出安全写入上限");
        File temp = new File(file.getPath() + ".tmp"), backup = new File(file.getPath() + ".bak");
        try (FileOutputStream out = new FileOutputStream(temp, false)) { out.write(bytes); out.getFD().sync(); }
        if (backup.exists() && !backup.delete()) { temp.delete(); throw new IOException("无法清理 AI 广告规则备份"); }
        boolean hadOriginal = file.exists();
        if (hadOriginal && !file.renameTo(backup)) { temp.delete(); throw new IOException("无法暂存 AI 广告规则"); }
        if (!temp.renameTo(file)) {
            if (hadOriginal) backup.renameTo(file);
            temp.delete();
            throw new IOException("无法提交 AI 广告规则");
        }
        if (backup.exists() && !backup.delete()) backup.deleteOnExit();
    }

    private static JSONArray dropOldest(JSONArray records) {
        long min = Long.MAX_VALUE; int drop = -1;
        for (int i = 0; i < records.length(); i++) {
            JSONObject value = records.optJSONObject(i);
            long timestamp = value == null ? 0 : value.optLong("updated_at", 0);
            if (timestamp < min) { min = timestamp; drop = i; }
        }
        JSONArray kept = new JSONArray();
        for (int i = 0; i < records.length(); i++) if (i != drop) kept.put(records.opt(i));
        return kept;
    }
}
