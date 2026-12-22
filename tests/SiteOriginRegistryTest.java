package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

/** Focused contract checks for SiteOriginRegistry's immutable JSON operations. */
public final class SiteOriginRegistryTest {
    public static void main(String[] args) {
        testSiteKeyAndReconcile();
        testRecordAndEntries();
        testRemove();
        testRenamedBuiltinAndLegacyProfile();
        testBuiltinMigrationPreservesCustomOrigins();
        testDuplicateBuiltinKeysKeepEachTimestamp();
        System.out.println("SiteOriginRegistryTest: all checks passed");
    }

    private static void testSiteKeyAndReconcile() {
        JSONObject builtin = profile("AU文学", "https://shu9999.com/", "https://shu9999.com",
                "https://www.shu9999.com", "https://shu9999.com/");
        JSONObject custom = profile("Custom", "https://custom.example/", "https://custom.example",
                "https://mirror.example", "https://sample.example/chapter");
        JSONArray profiles = new JSONArray().put(builtin).put(custom);
        JSONArray metadata = new JSONArray()
                .put(new JSONObject().put("site_key", "Custom\nhttps://custom.example/")
                        .put("origin", "https://mirror.example").put("added_at", 44L).put("source", "user"))
                .put(new JSONObject().put("site_key", "gone\nhttps://gone/")
                        .put("origin", "https://gone").put("added_at", 99L).put("source", "user"));
        String beforeProfiles = profiles.toString();
        String beforeMetadata = metadata.toString();
        JSONArray reconciled = SiteOriginRegistry.reconcile(profiles, metadata);
        check(beforeProfiles.equals(profiles.toString()), "reconcile does not mutate profiles");
        check(beforeMetadata.equals(metadata.toString()), "reconcile does not mutate metadata");
        check(reconciled.length() == 5, "orphan removed and missing origins added");
        check(find(reconciled, "Custom\nhttps://custom.example/", "https://mirror.example").optLong("added_at") == 44L,
                "existing timestamp retained");
        check("builtin".equals(find(reconciled, "AU文学\nhttps://shu9999.com/", "https://shu9999.com").optString("source")),
                "built-in source marked");
        check("builtin".equals(find(reconciled, "AU文学\nhttps://shu9999.com/", "https://www.shu9999.com").optString("source")),
                "both built-in origins marked");
        check("Custom\nhttps://custom.example/".equals(SiteOriginRegistry.siteKey(custom)), "site key identity");
    }

    private static void testRecordAndEntries() {
        JSONObject custom = profile("Custom", "https://custom.example/", "https://custom.example",
                "https://mirror.example", "https://sample.example/chapter");
        JSONArray metadata = new JSONArray().put(new JSONObject().put("site_key", SiteOriginRegistry.siteKey(custom))
                .put("origin", "https://mirror.example").put("added_at", 2L).put("source", "legacy"));
        JSONArray updated = SiteOriginRegistry.record(metadata, custom, "https://mirror.example", 20L, "user");
        check(updated.length() == 1, "record deduplicates");
        check(updated.getJSONObject(0).optLong("added_at") == 20L, "record updates timestamp");
        check("user".equals(updated.getJSONObject(0).optString("source")), "record updates source");
        List<SiteOriginRegistry.Entry> entries = SiteOriginRegistry.entries(new JSONArray().put(custom), updated);
        check(entries.size() == 3, "entries includes every allowed origin");
        check("https://mirror.example".equals(entries.get(0).origin), "newest entry first");
        check(entries.get(1).addedAt == 0L && entries.get(2).addedAt == 0L, "unknown timestamps last");
        check(!entries.get(1).removable, "home origin is protected");
        check(!entries.get(2).removable, "sample origin is protected");
    }

    private static void testRemove() {
        JSONObject builtin = profile("AU文学", "https://shu9999.com/", "https://shu9999.com",
                "https://www.shu9999.com", "https://shu9999.com/");
        JSONObject custom = profile("Custom", "https://custom.example/", "https://custom.example",
                "https://mirror.example", "https://sample.example/chapter");
        JSONArray profiles = new JSONArray().put(builtin).put(custom);
        JSONArray metadata = SiteOriginRegistry.reconcile(profiles, new JSONArray());
        String before = profiles.toString();
        HashSet<String> selected = new HashSet<>(Arrays.asList(
                SiteOriginRegistry.siteKey(custom) + "\nhttps://mirror.example",
                SiteOriginRegistry.siteKey(custom) + "\nhttps://custom.example",
                SiteOriginRegistry.siteKey(builtin) + "\nhttps://shu9999.com"));
        JSONObject result = SiteOriginRegistry.remove(profiles, metadata, selected);
        check(before.equals(profiles.toString()), "remove does not mutate profiles");
        check(result.optInt("removed") == 1 && result.optInt("protected") == 2, "remove counts");
        check(result.optJSONArray("removed_keys").length() == 1, "removed key list");
        check(result.optJSONArray("protected_keys").length() == 2, "protected key list");
        JSONArray nextProfiles = result.optJSONArray("profiles");
        check(nextProfiles.getJSONObject(1).getJSONObject("site").getJSONArray("allowed_origins").length() == 2,
                "custom removable origin deleted");
        check(result.optJSONArray("metadata").length() == 4, "metadata for removed origin deleted");
    }

    private static void testRenamedBuiltinAndLegacyProfile() {
        JSONObject renamed = profile("书页", "https://shu9999.com/", "https://shu9999.com",
                "https://www.shu9999.com", "https://shu9999.com/");
        JSONObject legacy = profile("AU文学", "https://shu9999.com/", "https://shu9999.com",
                "https://www.shu9999.com", "https://shu9999.com/");
        JSONArray profiles = new JSONArray().put(renamed).put(legacy);
        JSONArray metadata = SiteOriginRegistry.reconcile(profiles, new JSONArray());
        check(metadata.length() == 4, "renamed and legacy built-in profiles both reconcile origins");

        List<SiteOriginRegistry.Entry> entries = SiteOriginRegistry.entries(profiles, metadata);
        check(entries.size() == 4, "renamed and legacy built-in profiles both list origins");
        for (SiteOriginRegistry.Entry entry : entries) {
            check("builtin".equals(entry.source), "renamed/legacy built-in origin keeps builtin source");
            check(!entry.removable, "renamed/legacy built-in origin is protected from deletion");
        }

        HashSet<String> selected = new HashSet<>();
        selected.add(SiteOriginRegistry.siteKey(renamed) + "\nhttps://shu9999.com");
        selected.add(SiteOriginRegistry.siteKey(renamed) + "\nhttps://www.shu9999.com");
        selected.add(SiteOriginRegistry.siteKey(legacy) + "\nhttps://shu9999.com");
        selected.add(SiteOriginRegistry.siteKey(legacy) + "\nhttps://www.shu9999.com");
        JSONObject removed = SiteOriginRegistry.remove(profiles, metadata, selected);
        check(removed.optInt("removed") == 0 && removed.optInt("protected") == 4,
                "renamed and legacy built-in origins cannot be deleted");
        JSONObject noSlash = completeProfile("AU文学", "https://shu9999.com", new JSONArray()
                .put("https://shu9999.com").put("https://mirror.example"), "https://shu9999.com/chapter");
        check(SiteOriginRegistry.isBuiltinProfile(noSlash), "legacy builtin home without trailing slash is recognized");
    }

    private static void testBuiltinMigrationPreservesCustomOrigins() {
        JSONObject legacy = completeProfile("AU文学", "https://shu9999.com/", new JSONArray()
                .put("https://shu9999.com").put("https://mirror.example"), "https://shu9999.com/chapter");
        JSONObject builtin = completeProfile("书页", "https://shu9999.com/", new JSONArray()
                .put("https://shu9999.com").put("https://www.shu9999.com"), "https://shu9999.com/chapter");
        String legacyKey = SiteOriginRegistry.siteKey(legacy);
        JSONArray metadata = new JSONArray().put(new JSONObject().put("site_key", legacyKey)
                .put("origin", "https://mirror.example").put("added_at", 1234L).put("source", "user_continue"));

        JSONObject migrated = SiteOriginRegistry.migrateBuiltins(new JSONArray().put(legacy), metadata,
                builtin, "书页（自定义授权）");
        JSONArray profiles = migrated.optJSONArray("profiles");
        check(profiles != null && profiles.length() == 1, "old extra origins move to one custom fork");
        JSONObject fork = profiles.optJSONObject(0);
        check("书页（自定义授权）".equals(fork.optJSONObject("site").optString("name")),
                "fork receives the managed custom authorization name");
        check(SiteProfileValidator.isAllowedUrl(fork, "https://mirror.example/chapter"),
                "fork preserves the old extra origin");
        JSONObject activeMap = migrated.optJSONObject("active_map");
        check(SiteOriginRegistry.siteKey(fork).equals(activeMap.optString(legacyKey)),
                "active legacy profile maps to its fork");
        JSONArray migratedMetadata = migrated.optJSONArray("metadata");
        JSONObject moved = find(migratedMetadata, SiteOriginRegistry.siteKey(fork), "https://mirror.example");
        check(moved.optLong("added_at") == 1234L && "user_continue".equals(moved.optString("source")),
                "extra origin timestamp and source survive migration");
        JSONArray allProfiles = new JSONArray().put(migrated.optJSONObject("builtin")).put(fork);
        List<SiteOriginRegistry.Entry> entries = SiteOriginRegistry.entries(allProfiles, migratedMetadata);
        boolean mirrorRemovable = false, builtinWwwProtected = false;
        for (SiteOriginRegistry.Entry entry : entries) {
            if ("https://mirror.example".equals(entry.origin)) mirrorRemovable = entry.removable;
            if ("https://www.shu9999.com".equals(entry.origin) && "书页".equals(entry.siteName)) {
                builtinWwwProtected = !entry.removable;
            }
        }
        check(mirrorRemovable, "migrated extra origin stays individually removable");
        check(builtinWwwProtected, "new built-in origin remains protected");

        JSONObject noSlash = completeProfile("AU文学", "https://shu9999.com", new JSONArray()
                .put("https://shu9999.com").put("https://no-slash.example"), "https://shu9999.com/chapter");
        JSONArray noSlashMetadata = new JSONArray().put(new JSONObject()
                .put("site_key", "AU文学\nhttps://shu9999.com/")
                .put("origin", "https://no-slash.example").put("added_at", 333L).put("source", "user_continue"));
        JSONObject noSlashMigration = SiteOriginRegistry.migrateBuiltins(new JSONArray().put(noSlash), noSlashMetadata,
                builtin, "书页（自定义授权）");
        JSONObject noSlashFork = noSlashMigration.optJSONArray("profiles").optJSONObject(0);
        check("https://shu9999.com/".equals(noSlashFork.optJSONObject("site").optString("home_url")),
                "migration canonicalizes legacy root home URL");
        check(SiteOriginRegistry.siteKey(noSlashFork).equals(
                        noSlashMigration.optJSONObject("active_map").optString("AU文学\nhttps://shu9999.com/")),
                "active key with alternate slash form maps to canonical fork");
        check(find(noSlashMigration.optJSONArray("metadata"), SiteOriginRegistry.siteKey(noSlashFork),
                        "https://no-slash.example").optLong("added_at") == 333L,
                "metadata with alternate slash key retains timestamp");
    }

    private static void testDuplicateBuiltinKeysKeepEachTimestamp() {
        String home = "https://shu9999.com/";
        String key = "AU文学\n" + home;
        JSONObject first = completeProfile("AU文学", home, new JSONArray()
                .put("https://shu9999.com").put("https://a.example"), "https://shu9999.com/chapter");
        JSONObject second = completeProfile("AU文学", home, new JSONArray()
                .put("https://shu9999.com").put("https://b.example"), "https://shu9999.com/chapter");
        JSONObject builtin = completeProfile("书页", home, new JSONArray()
                .put("https://shu9999.com").put("https://www.shu9999.com"), "https://shu9999.com/chapter");
        JSONArray metadata = new JSONArray()
                .put(new JSONObject().put("site_key", key).put("origin", "https://a.example")
                        .put("added_at", 111L).put("source", "user_continue"))
                .put(new JSONObject().put("site_key", key).put("origin", "https://b.example")
                        .put("added_at", 222L).put("source", "user_continue"));
        JSONObject migrated = SiteOriginRegistry.migrateBuiltins(new JSONArray().put(first).put(second), metadata,
                builtin, "书页（自定义授权）");
        JSONArray profiles = migrated.optJSONArray("profiles");
        check(profiles.length() == 2, "duplicate legacy keys become separate uniquely named forks");
        JSONObject forkA = profiles.optJSONObject(0), forkB = profiles.optJSONObject(1);
        String forkAKey = SiteOriginRegistry.siteKey(forkA), forkBKey = SiteOriginRegistry.siteKey(forkB);
        JSONArray migratedMetadata = migrated.optJSONArray("metadata");
        JSONObject rowA = find(migratedMetadata, forkAKey, "https://a.example");
        JSONObject rowB = find(migratedMetadata, forkBKey, "https://b.example");
        check(rowA.optLong("added_at") == 111L && rowB.optLong("added_at") == 222L,
                "timestamps for distinct origins under a repeated site key are preserved");
        check(forkAKey.equals(migrated.optJSONObject("active_map").optString(key)),
                "ambiguous repeated active key deterministically selects the first fork");
    }

    private static JSONObject find(JSONArray rows, String siteKey, String origin) {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row != null && siteKey.equals(row.optString("site_key")) && origin.equals(row.optString("origin"))) return row;
        }
        throw new AssertionError("missing metadata row " + siteKey + " / " + origin);
    }

    private static JSONObject profile(String name, String home, String first, String second, String sample) {
        JSONObject site = new JSONObject().put("name", name).put("home_url", home)
                .put("allowed_origins", new JSONArray().put(first).put(second));
        String sampleOrigin = SiteProfileValidator.originOf(sample);
        if (sampleOrigin != null && !sampleOrigin.equals(first) && !sampleOrigin.equals(second)) {
            site.getJSONArray("allowed_origins").put(sampleOrigin);
        }
        return new JSONObject().put("site", site)
                .put("sample", new JSONObject().put("page_url", sample));
    }

    private static JSONObject completeProfile(String name, String home, JSONArray origins, String sampleUrl) {
        return new JSONObject().put("schema_version", 1)
                .put("site", new JSONObject().put("name", name).put("home_url", home).put("allowed_origins", origins))
                .put("book", new JSONObject().put("title", "").put("author", "")
                        .put("description", "").put("catalog_url", ""))
                .put("catalog", new JSONObject().put("container", "").put("item", "")
                        .put("title", "").put("url", "").put("next_page", ""))
                .put("chapter", new JSONObject().put("title", "h1").put("content", "#content")
                        .put("paragraph", "").put("previous", "").put("next", "").put("exclude", new JSONArray()))
                .put("sample", new JSONObject().put("page_url", sampleUrl).put("page_type", "chapter"));
    }

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }
}
