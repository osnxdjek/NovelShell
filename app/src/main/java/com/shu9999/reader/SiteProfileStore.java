package com.shu9999.reader;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Device-local registry for validated SiteProfile v1 and v2 records. */
public final class SiteProfileStore {
    private static final String PREFS = "shu_page";
    private static final String PROFILES = "novelshell_site_profiles_v1";
    private static final String ACTIVE = "novelshell_active_site_v1";
    private static final String ORIGIN_METADATA = "novelshell_allowed_origin_metadata_v1";
    private SiteProfileStore() {}

    public static JSONObject defaultProfile() {
        try {
            JSONObject profile = new JSONObject();
            // Keep the built-in ShuPage on v1 so it remains on its legacy download path.
            profile.put("schema_version", 1);
            JSONObject site = new JSONObject();
            site.put("name", "书页");
            site.put("home_url", "https://shu9999.com/");
            JSONArray origins = new JSONArray(); origins.put("https://shu9999.com"); origins.put("https://www.shu9999.com");
            site.put("allowed_origins", origins); profile.put("site", site);
            JSONObject book = new JSONObject();
            book.put("title", ".book-detail-info h2"); book.put("author", "");
            book.put("description", ".book-detail-info .intro p"); book.put("catalog_url", "");
            profile.put("book", book);
            JSONObject catalog = new JSONObject();
            catalog.put("container", ".all_site_list"); catalog.put("item", ".all_site_list tr");
            catalog.put("title", "a"); catalog.put("url", "a"); catalog.put("next_page", "");
            profile.put("catalog", catalog);
            JSONObject chapter = new JSONObject();
            chapter.put("title", ".title h1"); chapter.put("content", ".entry-content");
            chapter.put("paragraph", ".entry-content p"); chapter.put("previous", ".pre_chapter");
            chapter.put("next", ".next_chapter");
            JSONArray excludes = new JSONArray(); excludes.put("#content_html_bottom"); excludes.put("script");
            excludes.put("style"); excludes.put("noscript"); chapter.put("exclude", excludes);
            profile.put("chapter", chapter);
            JSONObject sample = new JSONObject();
            sample.put("page_url", "https://shu9999.com/"); sample.put("page_type", "chapter");
            profile.put("sample", sample);
            SiteProfileValidator.validate(profile);
            return profile;
        } catch (Exception e) { throw new IllegalStateException("内置 ShuPage 配置无效", e); }
    }

    public static synchronized List<JSONObject> list(Context context) {
        boolean migrationSucceeded = migrateBuiltinProfiles(context);
        JSONObject canonicalBuiltin = defaultProfile();
        ArrayList<JSONObject> result = new ArrayList<>();
        String saved = prefs(context).getString(PROFILES, "[]");
        try {
            JSONArray profiles = new JSONArray(saved);
            for (int i = 0; i < profiles.length(); i++) {
                JSONObject profile = profiles.optJSONObject(i);
                if (profile == null) continue;
                try {
                    SiteProfileValidator.validate(profile);
                    // The pre-rename built-in record used AU文学. Keep it recognized as the
                    // protected built-in identity, but don't surface a duplicate editable card.
                    if (!isBuiltinProfile(profile) || (!migrationSucceeded
                            && !profile.toString().equals(canonicalBuiltin.toString()))) result.add(profile);
                }
                catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        return result;
    }

    public static synchronized JSONObject active(Context context) {
        List<JSONObject> profiles = list(context);
        String key = prefs(context).getString(ACTIVE, "");
        for (JSONObject profile : profiles) if (key(profile).equals(key)) return profile;
        return defaultProfile();
    }

    public static synchronized void saveAndActivate(Context context, JSONObject profile) throws Exception {
        if (!migrateBuiltinProfiles(context)) throw new IllegalStateException("旧内置站点授权迁移未完成；暂不覆盖站点配置");
        SiteProfileValidator.validate(profile);
        JSONObject builtin = defaultProfile();
        if (isBuiltinProfile(profile) && !profile.toString().equals(builtin.toString())) {
            throw new IllegalArgumentException("不能用其他规则覆盖内置 ShuPage 配置");
        }
        List<JSONObject> values = list(context);
        String key = key(profile);
        JSONArray next = new JSONArray();
        for (JSONObject value : values) if (!key(value).equals(key)) next.put(value);
        next.put(profile);
        JSONArray all = allProfilesArray(next);
        JSONArray metadata = reconcileMetadata(context, all, readOriginMetadata(context));
        if (!prefs(context).edit().putString(PROFILES, next.toString()).putString(ACTIVE, key)
                .putString(ORIGIN_METADATA, metadata.toString()).commit()) {
            throw new IllegalStateException("無法保存站点配置");
        }
    }

    public static synchronized boolean updateProfile(Context context, JSONObject previous, JSONObject updated) throws Exception {
        if (!migrateBuiltinProfiles(context)) throw new IllegalStateException("旧内置站点授权迁移未完成；暂不编辑站点配置");
        SiteProfileValidator.validate(updated);
        if (previous == null || isBuiltinProfile(previous) || isBuiltinProfile(updated)) {
            throw new IllegalArgumentException("内置 ShuPage 配置不能编辑");
        }
        String oldKey = key(previous);
        String newKey = key(updated);
        ArrayList<JSONObject> values = new ArrayList<>();
        boolean replaced = false;
        for (JSONObject value : list(context)) {
            String valueKey = key(value);
            if (valueKey.equals(oldKey)) {
                values.add(updated);
                replaced = true;
            } else {
                if (valueKey.equals(newKey)) throw new IllegalArgumentException("同名且同首页的站点配置已存在");
                values.add(value);
            }
        }
        if (!replaced) throw new IllegalArgumentException("要编辑的站点配置已不存在");
        JSONArray next = new JSONArray();
        for (JSONObject value : values) next.put(value);
        JSONArray all = allProfilesArray(next);
        JSONArray oldMetadata = readOriginMetadata(context);
        JSONArray remapped = remapMetadata(oldMetadata, oldKey, updated);
        JSONArray metadata = reconcileMetadata(context, all, remapped);
        SharedPreferences.Editor editor = prefs(context).edit().putString(PROFILES, next.toString())
                .putString(ORIGIN_METADATA, metadata.toString());
        if (oldKey.equals(prefs(context).getString(ACTIVE, ""))) editor.putString(ACTIVE, newKey);
        return editor.commit();
    }

    public static synchronized boolean delete(Context context, JSONObject profile) {
        if (!migrateBuiltinProfiles(context)) return false;
        if (profile == null || isBuiltinProfile(profile)) return false;
        String targetKey = key(profile);
        ArrayList<JSONObject> remaining = new ArrayList<>();
        boolean removed = false;
        for (JSONObject value : list(context)) {
            if (!removed && targetKey.equals(key(value))) removed = true;
            else remaining.add(value);
        }
        if (!removed) return false;
        JSONArray next = new JSONArray();
        for (JSONObject value : remaining) next.put(value);
        JSONArray all = allProfilesArray(next);
        JSONArray metadata = reconcileMetadata(context, all,
                readOriginMetadata(context));
        SharedPreferences.Editor editor = prefs(context).edit().putString(PROFILES, next.toString())
                .putString(ORIGIN_METADATA, metadata.toString());
        if (targetKey.equals(prefs(context).getString(ACTIVE, ""))) editor.putString(ACTIVE, key(defaultProfile()));
        return editor.commit();
    }

    public static synchronized boolean moveCustom(Context context, JSONObject profile, int delta) {
        if (profile == null || isBuiltinProfile(profile) || delta == 0) return false;
        if (!migrateBuiltinProfiles(context)) return false;
        ArrayList<JSONObject> custom = new ArrayList<>();
        for (JSONObject value : list(context)) if (!isBuiltinProfile(value)) custom.add(value);
        String targetKey = key(profile);
        int index = -1;
        for (int i = 0; i < custom.size(); i++) if (targetKey.equals(key(custom.get(i)))) { index = i; break; }
        int target = index + (delta < 0 ? -1 : 1);
        if (index < 0 || target < 0 || target >= custom.size()) return false;
        Collections.swap(custom, index, target);
        JSONArray next = new JSONArray();
        for (JSONObject value : custom) next.put(value);
        return prefs(context).edit().putString(PROFILES, next.toString()).commit();
    }

    public static synchronized void activate(Context context, JSONObject profile) {
        if (!migrateBuiltinProfiles(context)) throw new IllegalStateException("旧内置站点授权迁移未完成；暂不切换站点配置");
        SiteProfileValidator.validate(profile);
        if (!prefs(context).edit().putString(ACTIVE, key(profile)).commit()) {
            throw new IllegalStateException("无法保存当前站点配置");
        }
    }

    public static boolean isBuiltinShuPage(JSONObject profile, String url) {
        String origin = SiteProfileValidator.originOf(url);
        if (origin == null || !("https://shu9999.com".equals(origin) || "https://www.shu9999.com".equals(origin))) return false;
        return profile != null && SiteProfileValidator.isAllowedUrl(profile, url);
    }

    public static boolean isBuiltinProfile(JSONObject profile) {
        return SiteOriginRegistry.isBuiltinProfile(profile);
    }

    /** Every currently saved profile's exact HTTPS origins, newest authorization first. */
    public static synchronized List<SiteOriginRegistry.Entry> listAllowedOrigins(Context context) throws Exception {
        if (!migrateBuiltinProfiles(context)) {
            throw new IllegalStateException("旧内置站点授权迁移未完成；暂不重写白名单时间记录");
        }
        JSONArray profiles = allProfilesArray(list(context));
        JSONArray current = readOriginMetadata(context);
        JSONArray reconciled = reconcileMetadata(context, profiles, current);
        if (!reconciled.toString().equals(current.toString())
                && !prefs(context).edit().putString(ORIGIN_METADATA, reconciled.toString()).commit()) {
            throw new IllegalStateException("无法保存 origin 白名单时间索引");
        }
        return SiteOriginRegistry.entries(profiles, reconciled);
    }

    /** Adds a confirmed origin and its timestamp in the same SharedPreferences commit as the profile. */
    public static synchronized JSONObject authorizeOrigin(Context context, JSONObject profile,
                                                          String origin, long addedAt) throws Exception {
        if (!migrateBuiltinProfiles(context)) throw new IllegalStateException("旧内置站点授权迁移未完成；暂不修改站点 origin");
        SiteProfileValidator.validate(profile);
        String canonical = SiteProfileValidator.originOf(origin);
        if (canonical == null || !canonical.equals(origin)) throw new IllegalArgumentException("只允许规范 HTTPS origin");
        JSONObject site = profile.getJSONObject("site");
        JSONArray origins = site.getJSONArray("allowed_origins");
        for (int i = 0; i < origins.length(); i++) if (canonical.equals(origins.optString(i))) {
            throw new IllegalArgumentException("此 origin 已在站点规则中");
        }
        if (origins.length() >= 8) throw new IllegalArgumentException("站点 origin 白名单已达到 8 项上限");

        JSONObject updated = new JSONObject(profile.toString());
        JSONObject updatedSite = updated.getJSONObject("site");
        String oldKey = key(profile);
        if (isBuiltinProfile(profile)) updatedSite.put("name", uniqueForkName(context, "书页（自定义授权）"));
        updatedSite.getJSONArray("allowed_origins").put(canonical);
        SiteProfileValidator.validate(updated);

        ArrayList<JSONObject> values = new ArrayList<>();
        boolean replaced = false;
        for (JSONObject value : list(context)) {
            if (key(value).equals(oldKey)) {
                if (isBuiltinProfile(profile)) {
                    if (!key(value).equals(key(defaultProfile()))) values.add(value);
                } else {
                    values.add(updated);
                    replaced = true;
                }
            } else values.add(value);
        }
        if (!isBuiltinProfile(profile) && !replaced) throw new IllegalArgumentException("授权时站点配置已不存在");
        if (isBuiltinProfile(profile)) values.add(updated);
        JSONArray nextProfiles = new JSONArray();
        for (JSONObject value : values) nextProfiles.put(value);
        JSONArray all = allProfilesArray(nextProfiles);
        JSONArray currentMetadata = readOriginMetadata(context);
        JSONArray remapped = isBuiltinProfile(profile) ? currentMetadata
                : remapMetadata(currentMetadata, oldKey, updated);
        JSONArray metadata = SiteOriginRegistry.record(remapped, updated, canonical,
                Math.max(1L, addedAt), "user_continue");
        metadata = reconcileMetadata(context, all, metadata);
        SharedPreferences.Editor editor = prefs(context).edit().putString(PROFILES, nextProfiles.toString())
                .putString(ACTIVE, key(updated)).putString(ORIGIN_METADATA, metadata.toString());
        if (!editor.commit()) throw new IllegalStateException("无法原子保存站点授权和时间记录");
        return updated;
    }

    /** Removes selected optional origins and their history metadata in one preference commit. */
    public static synchronized JSONObject removeAllowedOrigins(Context context, Set<String> compoundKeys) throws Exception {
        if (!migrateBuiltinProfiles(context)) {
            throw new IllegalStateException("旧内置站点授权迁移未完成；为保护数据，暂不删除白名单");
        }
        JSONArray profiles = allProfilesArray(list(context));
        JSONArray metadata = reconcileMetadata(context, profiles,
                readOriginMetadata(context));
        JSONObject result = SiteOriginRegistry.remove(profiles, metadata, compoundKeys);
        if (result.optInt("removed", 0) > 0) {
            JSONArray updatedProfiles = result.getJSONArray("profiles");
            JSONArray custom = customProfilesArray(updatedProfiles);
            JSONArray updatedMetadata = result.getJSONArray("metadata");
            for (int i = 0; i < updatedProfiles.length(); i++) {
                JSONObject item = updatedProfiles.optJSONObject(i);
                if (item != null && !isBuiltinProfile(item)) SiteProfileValidator.validate(item);
            }
            if (!prefs(context).edit().putString(PROFILES, custom.toString())
                    .putString(ORIGIN_METADATA, updatedMetadata.toString()).commit()) {
                throw new IllegalStateException("无法原子删除 origin 与其授权记录");
            }
        }
        return result;
    }

    private static String uniqueForkName(Context context, String baseName) {
        HashSet<String> names = new HashSet<>();
        for (JSONObject item : list(context)) {
            JSONObject site = item.optJSONObject("site");
            if (site != null && isBuiltinHome(site.optString("home_url", ""))) {
                names.add(site.optString("name", ""));
            }
        }
        if (!names.contains(baseName)) return baseName;
        for (int i = 2; i < 100; i++) {
            String candidate = baseName + " " + i;
            if (!names.contains(candidate)) return candidate;
        }
        throw new IllegalStateException("无法为内置站点创建自定义授权副本");
    }

    private static JSONArray allProfilesArray(List<JSONObject> custom) {
        JSONArray result = new JSONArray().put(defaultProfile());
        if (custom != null) for (JSONObject profile : custom) if (profile != null) result.put(profile);
        return result;
    }

    private static JSONArray allProfilesArray(JSONArray custom) {
        JSONArray result = new JSONArray().put(defaultProfile());
        if (custom != null) for (int i = 0; i < custom.length(); i++) {
            JSONObject profile = custom.optJSONObject(i);
            if (profile != null && !isBuiltinProfile(profile)) result.put(profile);
        }
        return result;
    }

    private static JSONArray customProfilesArray(JSONArray profiles) {
        JSONArray result = new JSONArray();
        if (profiles != null) for (int i = 0; i < profiles.length(); i++) {
            JSONObject profile = profiles.optJSONObject(i);
            if (profile != null && !isBuiltinProfile(profile)) result.put(profile);
        }
        return result;
    }

    private static JSONArray reconcileMetadata(Context context, JSONArray profiles, JSONArray metadata) {
        return SiteOriginRegistry.reconcile(profiles, metadata);
    }

    private static JSONArray readOriginMetadata(Context context) {
        String saved = prefs(context).getString(ORIGIN_METADATA, "[]");
        try { return new JSONArray(saved); }
        catch (Exception e) { throw new IllegalStateException("授权 origin 时间记录损坏；未覆盖原数据", e); }
    }

    private static JSONArray remapMetadata(JSONArray metadata, String oldKey, JSONObject updated) {
        JSONArray result = new JSONArray();
        JSONArray allowed = updated.optJSONObject("site").optJSONArray("allowed_origins");
        String newKey = key(updated);
        if (metadata != null) for (int i = 0; i < metadata.length(); i++) {
            JSONObject row = metadata.optJSONObject(i);
            if (row == null) continue;
            if (!oldKey.equals(row.optString("site_key", ""))) {
                try { result.put(new JSONObject(row.toString())); }
                catch (Exception e) { throw new IllegalStateException("无法复制授权 origin 时间记录", e); }
                continue;
            }
            String origin = row.optString("origin", "");
            boolean retained = false;
            if (allowed != null) for (int j = 0; j < allowed.length(); j++) {
                if (origin.equals(allowed.optString(j, ""))) retained = true;
            }
            if (!retained) continue;
            try {
                JSONObject copy = new JSONObject(row.toString());
                copy.put("site_key", newKey);
                result.put(copy);
            } catch (Exception ignored) { }
        }
        return result;
    }

    private static boolean migrateBuiltinProfiles(Context context) {
        SharedPreferences preferences = prefs(context);
        JSONArray stored;
        try { stored = new JSONArray(preferences.getString(PROFILES, "[]")); }
        catch (Exception ignored) { return false; }
        String activeKey = preferences.getString(ACTIVE, "");
        JSONObject builtin = defaultProfile();
        String builtinKey = key(builtin);
        boolean needsMigration = SiteOriginRegistry.isBuiltinSiteKey(activeKey) && !builtinKey.equals(activeKey);
        for (int i = 0; i < stored.length(); i++) {
            JSONObject profile = stored.optJSONObject(i);
            if (isBuiltinProfile(profile) && !profile.toString().equals(builtin.toString())) needsMigration = true;
        }
        if (!needsMigration) return true;
        try {
            JSONArray metadata = readOriginMetadata(context);
            String forkName = uniqueForkNameFrom(stored, "书页（自定义授权）");
            JSONObject migrated = SiteOriginRegistry.migrateBuiltins(stored, metadata, builtin, forkName);
            JSONArray profiles = migrated.getJSONArray("profiles");
            JSONArray remappedMetadata = migrated.getJSONArray("metadata");
            JSONObject activeMap = migrated.getJSONObject("active_map");
            String newActive = SiteOriginRegistry.isBuiltinSiteKey(activeKey)
                    ? activeMap.optString(activeKey, builtinKey) : activeKey;
            if (!preferences.edit().putString(PROFILES, profiles.toString())
                    .putString(ACTIVE, newActive).putString(ORIGIN_METADATA, remappedMetadata.toString()).commit()) {
                return false;
            }
            return true;
        } catch (Exception ignored) { return false; }
    }

    private static String uniqueForkNameFrom(JSONArray profiles, String baseName) {
        HashSet<String> names = new HashSet<>();
        if (profiles != null) for (int i = 0; i < profiles.length(); i++) {
            JSONObject item = profiles.optJSONObject(i);
            JSONObject site = item == null ? null : item.optJSONObject("site");
            if (site != null && ("https://shu9999.com/".equals(site.optString("home_url", ""))
                    || "https://shu9999.com".equals(site.optString("home_url", "")))) {
                names.add(site.optString("name", ""));
            }
        }
        if (!names.contains(baseName)) return baseName;
        for (int i = 2; i < 100; i++) {
            String candidate = baseName + " " + i;
            if (!names.contains(candidate)) return candidate;
        }
        throw new IllegalStateException("无法为旧内置站点创建自定义授权副本");
    }

    private static boolean isBuiltinHome(String home) {
        return "https://shu9999.com/".equals(home) || "https://shu9999.com".equals(home);
    }

    private static String key(JSONObject profile) {
        JSONObject site = profile.optJSONObject("site");
        return (site == null ? "" : site.optString("name", "")) + "\n"
                + (site == null ? "" : site.optString("home_url", ""));
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
