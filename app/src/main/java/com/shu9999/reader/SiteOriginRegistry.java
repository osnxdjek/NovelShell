package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Pure JSON metadata operations for the origins authorized by saved profiles. */
public final class SiteOriginRegistry {
    private static final String SITE_KEY = "site_key";
    private static final String ORIGIN = "origin";
    private static final String ADDED_AT = "added_at";
    private static final String SOURCE = "source";

    /* These are the two origins shipped by SiteProfileStore.defaultProfile(). */
    private static final String BUILTIN_ORIGIN = "https://shu9999.com";
    private static final String BUILTIN_WWW_ORIGIN = "https://www.shu9999.com";

    private SiteOriginRegistry() {}

    /** The stable identity used by SiteProfileStore: site.name + "\\n" + site.home_url. */
    public static String siteKey(JSONObject profile) {
        JSONObject site = profile == null ? null : profile.optJSONObject("site");
        return text(site, "name") + "\n" + text(site, "home_url");
    }

    /**
     * Reconciles origin metadata with the current profile list without changing either input.
     * Existing records retain their timestamp and order; missing records are legacy records.
     */
    public static JSONArray reconcile(JSONArray profiles, JSONArray metadata) {
        List<ProfileData> values = profileData(profiles);
        Map<String, JSONObject> known = new LinkedHashMap<>();

        if (metadata != null) {
            for (int i = 0; i < metadata.length(); i++) {
                JSONObject row = metadata.optJSONObject(i);
                String key = metadataKey(row);
                if (row == null || key == null || !isKnown(key, values) || known.containsKey(key)) continue;
                JSONObject copy = copy(row);
                ProfileData profile = profileForCompoundKey(key, values);
                String origin = copy.optString(ORIGIN, "");
                if (!copy.has(ADDED_AT)) put(copy, ADDED_AT, Long.valueOf(0L));
                else put(copy, ADDED_AT, Long.valueOf(nonNegative(copy.optLong(ADDED_AT, 0L))));
                if (!copy.has(SOURCE) || copy.opt(SOURCE) == JSONObject.NULL) {
                    put(copy, SOURCE, isBuiltinOrigin(profile, origin) ? "builtin" : "legacy");
                }
                if (isBuiltinOrigin(profile, origin)) put(copy, SOURCE, "builtin");
                known.put(key, copy);
            }
        }

        JSONArray result = new JSONArray();
        // Keep existing metadata ordering (it is useful as a stable, human-readable history).
        for (JSONObject row : known.values()) result.put(row);

        for (ProfileData profile : values) {
            for (String origin : profile.origins) {
                String key = compoundKey(profile.siteKey, origin);
                if (known.containsKey(key)) continue;
                JSONObject row = new JSONObject();
                put(row, SITE_KEY, profile.siteKey);
                put(row, ORIGIN, origin);
                put(row, ADDED_AT, Long.valueOf(0L));
                put(row, SOURCE, isBuiltinOrigin(profile, origin) ? "builtin" : "legacy");
                result.put(row);
                known.put(key, row);
            }
        }
        return result;
    }

    /** Returns a copied metadata array with one record for the requested profile/origin. */
    public static JSONArray record(JSONArray metadata, JSONObject profile, String origin,
                                   long addedAt, String source) {
        JSONArray result = new JSONArray();
        Map<String, JSONObject> rows = new LinkedHashMap<>();
        if (metadata != null) {
            for (int i = 0; i < metadata.length(); i++) {
                JSONObject row = metadata.optJSONObject(i);
                String key = metadataKey(row);
                if (row == null || key == null || rows.containsKey(key)) continue;
                rows.put(key, copy(row));
            }
        }

        if (profile != null && origin != null && !origin.isEmpty()) {
            String key = compoundKey(siteKey(profile), origin);
            JSONObject row = rows.get(key);
            if (row == null) {
                row = new JSONObject();
                put(row, SITE_KEY, siteKey(profile));
                put(row, ORIGIN, origin);
                rows.put(key, row);
            }
            put(row, SITE_KEY, siteKey(profile));
            put(row, ORIGIN, origin);
            put(row, ADDED_AT, Long.valueOf(nonNegative(addedAt)));
            put(row, SOURCE, isBuiltinProfile(profile) && isBuiltinOrigin(origin)
                    ? "builtin" : (source == null ? "" : source));
        }

        for (JSONObject row : rows.values()) result.put(row);
        return result;
    }

    /** Lists profile origins, globally sorted by newest timestamp, with unknown timestamps last. */
    public static List<Entry> entries(JSONArray profiles, JSONArray metadata) {
        List<ProfileData> values = profileData(profiles);
        JSONArray reconciled = reconcile(profiles, metadata);
        Map<String, JSONObject> rows = metadataMap(reconciled);
        ArrayList<Entry> result = new ArrayList<>();
        Set<String> seenProfiles = new HashSet<>();
        for (ProfileData profile : values) {
            if (!seenProfiles.add(profile.siteKey)) continue;
            for (String origin : profile.origins) {
                JSONObject row = rows.get(compoundKey(profile.siteKey, origin));
                long addedAt = row == null ? 0L : nonNegative(row.optLong(ADDED_AT, 0L));
                String source = row == null ? "legacy" : row.optString(SOURCE, "legacy");
                if (isBuiltinOrigin(profile, origin)) source = "builtin";
                result.add(new Entry(profile.siteKey, profile.siteName, profile.homeUrl, origin,
                        addedAt, source, removable(profile, origin)));
            }
        }
        Collections.sort(result, new Comparator<Entry>() {
            @Override public int compare(Entry left, Entry right) {
                boolean leftUnknown = left.addedAt == 0L;
                boolean rightUnknown = right.addedAt == 0L;
                if (leftUnknown != rightUnknown) return leftUnknown ? 1 : -1;
                if (left.addedAt == right.addedAt) return 0;
                return left.addedAt < right.addedAt ? 1 : -1;
            }
        });
        return result;
    }

    /**
     * Removes selected non-required custom origins. The returned arrays are fresh copies and
     * report both key lists and counts for callers that only need a summary.
     */
    public static JSONObject remove(JSONArray profiles, JSONArray metadata, Set<String> compoundKeys) {
        Set<String> selected = compoundKeys == null ? Collections.<String>emptySet() : new HashSet<>(compoundKeys);
        JSONArray nextProfiles = new JSONArray();
        JSONArray removedKeys = new JSONArray();
        JSONArray protectedKeys = new JSONArray();
        Set<String> removed = new HashSet<>();

        if (profiles != null) {
            for (int i = 0; i < profiles.length(); i++) {
                JSONObject profile = profiles.optJSONObject(i);
                if (profile == null) {
                    nextProfiles.put(profiles.opt(i));
                    continue;
                }
                ProfileData data = fromProfile(profile);
                if (data == null) {
                    nextProfiles.put(copy(profile));
                    continue;
                }
                JSONObject copy = copy(profile);
                JSONObject site = copy.optJSONObject("site");
                JSONArray origins = site == null ? null : site.optJSONArray("allowed_origins");
                JSONArray kept = new JSONArray();
                if (origins != null) {
                    for (int j = 0; j < origins.length(); j++) {
                        Object rawOrigin = origins.opt(j);
                        if (!(rawOrigin instanceof String)) {
                            kept.put(rawOrigin);
                            continue;
                        }
                        String origin = (String) rawOrigin;
                        String key = compoundKey(data.siteKey, origin);
                        if (!selected.contains(key)) {
                            kept.put(origin);
                            continue;
                        }
                        if (!removable(data, origin)) {
                            kept.put(origin);
                            protectedKeys.put(key);
                        } else {
                            removedKeys.put(key);
                            removed.add(key);
                        }
                    }
                }
                if (site != null) put(site, "allowed_origins", kept);
                nextProfiles.put(copy);
            }
        }

        JSONArray nextMetadata = new JSONArray();
        if (metadata != null) {
            for (int i = 0; i < metadata.length(); i++) {
                Object raw = metadata.opt(i);
                JSONObject row = raw instanceof JSONObject ? (JSONObject) raw : null;
                String key = metadataKey(row);
                if (key != null && removed.contains(key)) continue;
                nextMetadata.put(row == null ? raw : copy(row));
            }
        }
        JSONObject result = new JSONObject();
        put(result, "profiles", nextProfiles);
        put(result, "metadata", nextMetadata);
        put(result, "removed", removedKeys.length());
        put(result, "protected", protectedKeys.length());
        put(result, "removed_keys", removedKeys);
        put(result, "protected_keys", protectedKeys);
        return result;
    }

    /**
     * Migrate renamed built-in copies without losing user-authorized origins. Extra origins move
     * to a custom fork so they remain individually removable; caller commits all returned arrays
     * as one preference transaction.
     */
    public static JSONObject migrateBuiltins(JSONArray profiles, JSONArray metadata,
                                             JSONObject renamedBuiltin, String forkName) {
        try {
            JSONObject builtin = copy(renamedBuiltin);
            SiteProfileValidator.validate(builtin);
            String builtinKey = siteKey(builtin);
            JSONObject builtinSite = builtin.optJSONObject("site");
            JSONArray builtinAllowed = builtinSite == null ? null : builtinSite.optJSONArray("allowed_origins");
            if (builtinAllowed == null) throw new IllegalArgumentException("新内置配置缺少 origin 列表");
            LinkedHashMap<String, Boolean> baseOrigins = new LinkedHashMap<>();
            for (int i = 0; i < builtinAllowed.length(); i++) {
                String origin = builtinAllowed.optString(i, "");
                if (!origin.isEmpty()) baseOrigins.put(origin, Boolean.TRUE);
            }

            ArrayList<JSONObject> storedBuiltins = new ArrayList<>();
            JSONArray customProfiles = new JSONArray();
            if (profiles != null) for (int i = 0; i < profiles.length(); i++) {
                JSONObject profile = profiles.optJSONObject(i);
                if (profile == null) { customProfiles.put(profiles.opt(i)); continue; }
                if (isBuiltinProfile(profile)) {
                    SiteProfileValidator.validate(profile);
                    storedBuiltins.add(copy(profile));
                } else customProfiles.put(copy(profile));
            }

            JSONObject activeMap = new JSONObject();
            JSONObject targetMap = new JSONObject();
            JSONObject originTargets = new JSONObject();
            HashSet<String> usedForkNames = new HashSet<>();
            JSONObject builtinTarget = new JSONObject();
            put(builtinTarget, "site_key", builtinKey);
            put(builtinTarget, "origins", builtinAllowed);
            put(targetMap, builtinKey, builtinTarget);
            for (int i = 0; i < customProfiles.length(); i++) {
                JSONObject custom = customProfiles.optJSONObject(i);
                JSONObject customSite = custom == null ? null : custom.optJSONObject("site");
                String home = customSite == null ? "" : customSite.optString("home_url", "");
                if ("https://shu9999.com/".equals(home) || "https://shu9999.com".equals(home)) {
                    usedForkNames.add(customSite.optString("name", ""));
                }
            }
            for (JSONObject profile : storedBuiltins) {
                String targetKey = builtinKey;
                JSONObject site = profile.optJSONObject("site");
                JSONArray origins = site == null ? null : site.optJSONArray("allowed_origins");
                boolean hasExtra = false;
                if (origins != null) for (int i = 0; i < origins.length(); i++) {
                    if (!baseOrigins.containsKey(origins.optString(i, ""))) hasExtra = true;
                }
                if (hasExtra) {
                    if (forkName == null || forkName.trim().isEmpty()) throw new IllegalArgumentException("缺少旧站点自定义副本名称");
                    String candidate = forkName;
                    for (int suffix = 2; usedForkNames.contains(candidate); suffix++) candidate = forkName + " " + suffix;
                    usedForkNames.add(candidate);
                    JSONObject fork = copy(profile);
                    JSONObject forkSite = fork.optJSONObject("site");
                    if (forkSite == null) throw new IllegalArgumentException("旧内置配置缺少 site 对象");
                    put(forkSite, "name", candidate);
                    put(forkSite, "home_url", builtinSite.optString("home_url", "https://shu9999.com/"));
                    SiteProfileValidator.validate(fork);
                    targetKey = siteKey(fork);
                    customProfiles.put(fork);
                    JSONObject allowed = new JSONObject();
                    put(allowed, "site_key", targetKey);
                    put(allowed, "origins", origins);
                    put(targetMap, targetKey, allowed);
                } else {
                    JSONObject allowed = new JSONObject();
                    put(allowed, "site_key", builtinKey);
                    put(allowed, "origins", builtinAllowed);
                    put(targetMap, builtinKey, allowed);
                }
                String oldKey = siteKey(profile);
                if (!activeMap.has(oldKey)) put(activeMap, oldKey, targetKey);
                JSONObject byOrigin = originTargets.optJSONObject(oldKey);
                if (byOrigin == null) byOrigin = new JSONObject();
                if (origins != null) for (int i = 0; i < origins.length(); i++) {
                    String origin = origins.optString(i, "");
                    if (!origin.isEmpty() && !byOrigin.has(origin)) put(byOrigin, origin, targetKey);
                }
                put(originTargets, oldKey, byOrigin);
                String alternateKey = alternateBuiltinSiteKey(oldKey);
                if (alternateKey != null) {
                    if (!activeMap.has(alternateKey)) put(activeMap, alternateKey, targetKey);
                    JSONObject alternateOrigins = originTargets.optJSONObject(alternateKey);
                    if (alternateOrigins == null) alternateOrigins = new JSONObject();
                    if (origins != null) for (int i = 0; i < origins.length(); i++) {
                        String origin = origins.optString(i, "");
                        if (!origin.isEmpty() && !alternateOrigins.has(origin)) put(alternateOrigins, origin, targetKey);
                    }
                    put(originTargets, alternateKey, alternateOrigins);
                }
            }

            LinkedHashMap<String, JSONObject> rows = new LinkedHashMap<>();
            if (metadata != null) for (int i = 0; i < metadata.length(); i++) {
                JSONObject row = metadata.optJSONObject(i);
                if (row == null) continue;
                String oldKey = row.optString(SITE_KEY, ""), origin = row.optString(ORIGIN, "");
                if (isBuiltinSiteKey(oldKey)) {
                    JSONObject byOrigin = originTargets.optJSONObject(oldKey);
                    String targetKey = byOrigin == null ? "" : byOrigin.optString(origin, "");
                    if (targetKey.isEmpty() && baseOrigins.containsKey(origin)) targetKey = builtinKey;
                    JSONObject target = targetMap.optJSONObject(targetKey);
                    JSONArray allowed = target == null ? null : target.optJSONArray("origins");
                    if (!contains(allowed, origin)) continue;
                    oldKey = targetKey;
                }
                JSONObject mapped = copy(row);
                put(mapped, SITE_KEY, oldKey);
                String compound = compoundKey(oldKey, origin);
                JSONObject previous = rows.get(compound);
                if (previous == null || nonNegative(mapped.optLong(ADDED_AT, 0L))
                        > nonNegative(previous.optLong(ADDED_AT, 0L))) rows.put(compound, mapped);
            }
            JSONArray mappedMetadata = new JSONArray();
            for (JSONObject row : rows.values()) mappedMetadata.put(row);
            JSONArray allProfiles = new JSONArray().put(builtin);
            for (int i = 0; i < customProfiles.length(); i++) allProfiles.put(customProfiles.opt(i));
            JSONArray reconciled = reconcile(allProfiles, mappedMetadata);
            JSONObject result = new JSONObject();
            put(result, "builtin", builtin);
            put(result, "profiles", customProfiles);
            put(result, "metadata", reconciled);
            put(result, "active_map", activeMap);
            return result;
        } catch (Exception e) {
            throw new IllegalStateException("无法迁移旧内置站点授权", e);
        }
    }

    /** Metadata row exposed to the UI/model layer. */
    public static final class Entry {
        public final String siteKey;
        public final String siteName;
        public final String homeUrl;
        public final String origin;
        public final long addedAt;
        public final String source;
        public final boolean removable;

        private Entry(String siteKey, String siteName, String homeUrl, String origin,
                      long addedAt, String source, boolean removable) {
            this.siteKey = siteKey;
            this.siteName = siteName;
            this.homeUrl = homeUrl;
            this.origin = origin;
            this.addedAt = addedAt;
            this.source = source;
            this.removable = removable;
        }
    }

    private static final class ProfileData {
        final String siteKey;
        final String siteName;
        final String homeUrl;
        final List<String> origins;
        final JSONObject profile;

        ProfileData(String siteKey, String siteName, String homeUrl, List<String> origins, JSONObject profile) {
            this.siteKey = siteKey;
            this.siteName = siteName;
            this.homeUrl = homeUrl;
            this.origins = origins;
            this.profile = profile;
        }
    }

    private static List<ProfileData> profileData(JSONArray profiles) {
        ArrayList<ProfileData> result = new ArrayList<>();
        if (profiles == null) return result;
        for (int i = 0; i < profiles.length(); i++) {
            JSONObject profile = profiles.optJSONObject(i);
            ProfileData data = fromProfile(profile);
            if (data != null) result.add(data);
        }
        return result;
    }

    private static ProfileData fromProfile(JSONObject profile) {
        if (profile == null) return null;
        JSONObject site = profile.optJSONObject("site");
        if (site == null) return null;
        ArrayList<String> origins = new ArrayList<>();
        JSONArray values = site.optJSONArray("allowed_origins");
        if (values != null) {
            for (int i = 0; i < values.length(); i++) {
                Object value = values.opt(i);
                if (value instanceof String && !origins.contains((String) value)) origins.add((String) value);
            }
        }
        return new ProfileData(siteKey(profile), text(site, "name"), text(site, "home_url"), origins, profile);
    }

    private static Map<String, JSONObject> metadataMap(JSONArray metadata) {
        Map<String, JSONObject> result = new LinkedHashMap<>();
        if (metadata == null) return result;
        for (int i = 0; i < metadata.length(); i++) {
            JSONObject row = metadata.optJSONObject(i);
            String key = metadataKey(row);
            if (row != null && key != null && !result.containsKey(key)) result.put(key, row);
        }
        return result;
    }

    private static boolean isKnown(String key, List<ProfileData> profiles) {
        for (ProfileData profile : profiles) {
            String prefix = profile.siteKey + "\n";
            if (key.startsWith(prefix)) return profile.origins.contains(key.substring(prefix.length()));
        }
        return false;
    }

    private static ProfileData profileForCompoundKey(String key, List<ProfileData> profiles) {
        for (ProfileData profile : profiles) {
            String prefix = profile.siteKey + "\n";
            if (key.startsWith(prefix) && profile.origins.contains(key.substring(prefix.length()))) return profile;
        }
        return null;
    }

    private static String metadataKey(JSONObject row) {
        if (row == null) return null;
        Object rawSite = row.opt(SITE_KEY);
        Object rawOrigin = row.opt(ORIGIN);
        if (!(rawSite instanceof String) || !(rawOrigin instanceof String)
                || ((String) rawSite).isEmpty() || ((String) rawOrigin).isEmpty()) return null;
        return compoundKey((String) rawSite, (String) rawOrigin);
    }

    private static String compoundKey(String siteKey, String origin) {
        return (siteKey == null ? "" : siteKey) + "\n" + (origin == null ? "" : origin);
    }

    private static boolean contains(JSONArray values, String expected) {
        if (values == null || expected == null) return false;
        for (int i = 0; i < values.length(); i++) if (expected.equals(values.optString(i, ""))) return true;
        return false;
    }

    public static boolean isBuiltinProfile(JSONObject profile) {
        return profile != null && isBuiltinSiteKey(siteKey(profile));
    }

    public static boolean isBuiltinSiteKey(String value) {
        if (value == null) return false;
        int separator = value.indexOf('\n');
        if (separator < 0) return false;
        String name = value.substring(0, separator);
        String home = value.substring(separator + 1);
        return ("AU文学".equals(name) || "书页".equals(name))
                && ("https://shu9999.com/".equals(home) || "https://shu9999.com".equals(home));
    }

    private static String alternateBuiltinSiteKey(String value) {
        if (!isBuiltinSiteKey(value)) return null;
        int separator = value.indexOf('\n');
        String name = value.substring(0, separator);
        String home = value.substring(separator + 1);
        return name + "\n" + (home.endsWith("/") ? home.substring(0, home.length() - 1) : home + "/");
    }

    private static boolean isBuiltinOrigin(ProfileData profile, String origin) {
        return profile != null && isBuiltinProfile(profile.profile) && isBuiltinOrigin(origin);
    }

    private static boolean isBuiltinOrigin(String origin) {
        return BUILTIN_ORIGIN.equals(origin) || BUILTIN_WWW_ORIGIN.equals(origin);
    }

    private static boolean removable(ProfileData profile, String origin) {
        if (profile == null || isBuiltinProfile(profile.profile) || isBuiltinOrigin(origin)) return false;
        String homeOrigin = SiteProfileValidator.originOf(profile.homeUrl);
        String sampleOrigin = null;
        JSONObject sample = profile.profile.optJSONObject("sample");
        if (sample != null) sampleOrigin = SiteProfileValidator.originOf(sample.optString("page_url", ""));
        return !origin.equals(homeOrigin) && !origin.equals(sampleOrigin);
    }

    private static String text(JSONObject object, String key) {
        if (object == null) return "";
        Object value = object.opt(key);
        return value instanceof String ? (String) value : "";
    }

    private static JSONObject copy(JSONObject value) {
        try { return value == null ? new JSONObject() : new JSONObject(value.toString()); }
        catch (Exception e) { throw new IllegalStateException("无法复制授权 origin 元数据", e); }
    }

    private static long nonNegative(long value) {
        return value < 0L ? 0L : value;
    }

    private static void put(JSONObject object, String key, Object value) {
        try { object.put(key, value); }
        catch (Exception e) { throw new IllegalStateException("无法更新授权 origin 元数据", e); }
    }
}
