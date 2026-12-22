package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** Offline persistence checks for explicitly enabled AI ad-rule bundles. */
public final class AiAdRuleStoreTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("novelshell-ai-ad-rules").toFile();
        try {
            testDisabledFreshStaleAndDelete(root);
            System.out.println("AiAdRuleStoreTest: " + checks + " checks passed");
        } finally {
            deleteRecursively(root);
        }
    }

    private static void testDisabledFreshStaleAndDelete(File root) throws Exception {
        JSONObject profile = profile("original");
        JSONArray selectorScopes = new JSONArray().put(new JSONObject().put("selector", ".ad-banner")
                .put("page_types", new JSONArray().put("chapter")));
        JSONObject rules = new JSONObject().put("hide_selectors", new JSONArray().put(".ad-banner"))
                .put("block_urls", new JSONArray().put("https://store.example/static/ad.js"))
                .put("block_url_scopes", new JSONArray().put(new JSONObject()
                        .put("url", "https://store.example/static/ad.js")
                        .put("page_types", new JSONArray().put("chapter"))))
                .put("hide_page_types", new JSONArray().put("chapter"))
                .put("hide_selector_scopes", selectorScopes)
                .put("chapter_sample_url", "https://store.example/chapter.html");
        AiAdRuleStore store = new AiAdRuleStore(root);

        check(store.get(profile) == null, "store is empty before the first save");
        store.save(profile, rules);
        JSONObject fresh = store.get(profile);
        check(fresh != null && !fresh.optBoolean("stale", true), "saved bundle is fresh");
        check(!fresh.optBoolean("enabled", true), "newly saved bundle is disabled by default");
        check("chapter".equals(fresh.getJSONArray("hide_selector_scopes").getJSONObject(0)
                        .getJSONArray("page_types").getString(0)),
                "selector scope survives persistence");
        check("https://store.example/static/ad.js".equals(fresh.getJSONArray("block_url_scopes")
                        .getJSONObject(0).getString("url")), "resource URL scope survives persistence");
        check(store.getEnabled(profile) == null, "disabled bundle is not returned as enabled");

        check(store.setEnabled(profile, true), "fresh bundle can be enabled");
        JSONObject enabled = store.getEnabled(profile);
        check(enabled != null && enabled.optBoolean("enabled", false), "enabled fresh bundle is returned");

        JSONObject changed = profile("profile changed");
        JSONObject stale = store.get(changed);
        check(stale != null && stale.optBoolean("stale", false), "profile fingerprint change marks bundle stale");
        check(store.getEnabled(changed) == null, "stale bundle is never returned as enabled");
        check(!store.setEnabled(changed, true), "stale bundle cannot be enabled");
        check(store.get(profile).optBoolean("enabled", false),
                "failed stale enable leaves the previously saved bundle unchanged");

        store.save(changed, rules);
        JSONObject changedFresh = store.get(changed);
        check(changedFresh != null && !changedFresh.optBoolean("stale", true)
                        && !changedFresh.optBoolean("enabled", true),
                "saving the changed profile creates a fresh disabled bundle");
        check(store.setEnabled(changed, true) && store.getEnabled(changed) != null,
                "only the newly fresh bundle can then be enabled");

        check(store.delete(changed), "delete removes the site bundle");
        check(store.get(changed) == null, "deleted bundle is absent");
        check(!store.delete(changed), "deleting an absent bundle reports false");

        JSONObject wrongScope = new JSONObject(rules.toString()).put("chapter_sample_url", "https://store.example/other.html");
        try {
            store.save(profile("wrong scope"), wrongScope);
            throw new AssertionError("wrong chapter sample scope should be rejected");
        } catch (IOException expected) { checks++; }

        JSONObject wrongUrlScope = new JSONObject(rules.toString());
        wrongUrlScope.put("block_url_scopes", new JSONArray().put(new JSONObject()
                .put("url", "https://store.example/static/ad.js")
                .put("page_types", new JSONArray().put("catalog"))));
        try {
            store.save(profile("wrong resource page type"), wrongUrlScope);
            throw new AssertionError("resource URL outside its reviewed sample scope should be rejected");
        } catch (IOException expected) { checks++; }

        JSONObject wrongPageScope = new JSONObject(rules.toString());
        wrongPageScope.put("hide_selector_scopes", new JSONArray().put(new JSONObject()
                .put("selector", ".ad-banner").put("page_types", new JSONArray().put("catalog"))));
        try {
            store.save(profile("wrong page type"), wrongPageScope);
            throw new AssertionError("selector page type outside the reviewed scope should be rejected");
        } catch (IOException expected) { checks++; }
    }

    private static JSONObject profile(String marker) {
        return new JSONObject().put("site", new JSONObject()
                .put("name", "Store Site").put("home_url", "https://store.example/"))
                .put("sample", new JSONObject().put("page_url", "https://store.example/chapter.html"))
                .put("marker", marker);
    }

    private static void check(boolean value, String label) {
        checks++;
        if (!value) throw new AssertionError(label);
    }

    private static void deleteRecursively(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursively(child);
        }
        file.delete();
    }
}
