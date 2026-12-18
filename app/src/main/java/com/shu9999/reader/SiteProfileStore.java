package com.shu9999.reader;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Device-local registry for validated SiteProfile v1 and v2 records. */
public final class SiteProfileStore {
    private static final String PREFS = "shu_page";
    private static final String PROFILES = "novelshell_site_profiles_v1";
    private static final String ACTIVE = "novelshell_active_site_v1";
    private SiteProfileStore() {}

    public static JSONObject defaultProfile() {
        try {
            JSONObject profile = new JSONObject();
            // Keep the built-in ShuPage on v1 so it remains on its legacy download path.
            profile.put("schema_version", 1);
            JSONObject site = new JSONObject();
            site.put("name", "AU文学");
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

    public static List<JSONObject> list(Context context) {
        ArrayList<JSONObject> result = new ArrayList<>();
        String saved = prefs(context).getString(PROFILES, "[]");
        try {
            JSONArray profiles = new JSONArray(saved);
            for (int i = 0; i < profiles.length(); i++) {
                JSONObject profile = profiles.optJSONObject(i);
                if (profile == null) continue;
                try { SiteProfileValidator.validate(profile); result.add(profile); }
                catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        return result;
    }

    public static JSONObject active(Context context) {
        String key = prefs(context).getString(ACTIVE, "");
        for (JSONObject profile : list(context)) if (key(profile).equals(key)) return profile;
        return defaultProfile();
    }

    public static void saveAndActivate(Context context, JSONObject profile) throws Exception {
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
        if (!prefs(context).edit().putString(PROFILES, next.toString()).putString(ACTIVE, key).commit()) {
            throw new IllegalStateException("無法保存站点配置");
        }
    }

    public static boolean updateProfile(Context context, JSONObject previous, JSONObject updated) throws Exception {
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
        SharedPreferences.Editor editor = prefs(context).edit().putString(PROFILES, next.toString());
        if (oldKey.equals(prefs(context).getString(ACTIVE, ""))) editor.putString(ACTIVE, newKey);
        return editor.commit();
    }

    public static boolean delete(Context context, JSONObject profile) {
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
        SharedPreferences.Editor editor = prefs(context).edit().putString(PROFILES, next.toString());
        if (targetKey.equals(prefs(context).getString(ACTIVE, ""))) editor.putString(ACTIVE, key(defaultProfile()));
        return editor.commit();
    }

    public static boolean moveCustom(Context context, JSONObject profile, int delta) {
        if (profile == null || isBuiltinProfile(profile) || delta == 0) return false;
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

    public static void activate(Context context, JSONObject profile) {
        SiteProfileValidator.validate(profile);
        prefs(context).edit().putString(ACTIVE, key(profile)).apply();
    }

    public static boolean isBuiltinShuPage(JSONObject profile, String url) {
        String origin = SiteProfileValidator.originOf(url);
        if (origin == null || !("https://shu9999.com".equals(origin) || "https://www.shu9999.com".equals(origin))) return false;
        return profile != null && SiteProfileValidator.isAllowedUrl(profile, url);
    }

    public static boolean isBuiltinProfile(JSONObject profile) {
        return profile != null && key(profile).equals(key(defaultProfile()));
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
