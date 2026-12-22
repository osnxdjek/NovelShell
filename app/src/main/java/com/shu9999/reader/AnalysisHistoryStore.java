package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Private, bounded history of site-analysis inputs and generated SiteProfile JSON. */
public final class AnalysisHistoryStore {
    public static final int MAX_ENTRIES = 30;
    private final File file;

    public AnalysisHistoryStore(File filesDir) {
        this.file = new File(filesDir, "analysis_history.json");
    }

    public static final class Entry {
        public final String id;
        public final long updatedAt;
        public final String name;
        public final String homeUrl;
        public final String chapterUrl;
        public final String catalogUrl;
        public final String chapterHtml;
        public final String catalogHtml;
        public final String sampledChapterHtml;
        public final String sampledCatalogHtml;
        public final String profileJson;
        public final String draftJson;
        public final String adRulesJson;
        public final String adCandidatesJson;

        public Entry(String id, long updatedAt, String name, String homeUrl, String chapterUrl,
                     String catalogUrl, String chapterHtml, String catalogHtml,
                     String profileJson, String draftJson) {
            this(id, updatedAt, name, homeUrl, chapterUrl, catalogUrl, chapterHtml, catalogHtml,
                    "", "", profileJson, draftJson, "", "");
        }

        public Entry(String id, long updatedAt, String name, String homeUrl, String chapterUrl,
                     String catalogUrl, String chapterHtml, String catalogHtml,
                     String sampledChapterHtml, String sampledCatalogHtml, String profileJson, String draftJson) {
            this(id, updatedAt, name, homeUrl, chapterUrl, catalogUrl, chapterHtml, catalogHtml,
                    sampledChapterHtml, sampledCatalogHtml, profileJson, draftJson, "", "");
        }

        public Entry(String id, long updatedAt, String name, String homeUrl, String chapterUrl,
                     String catalogUrl, String chapterHtml, String catalogHtml,
                      String sampledChapterHtml, String sampledCatalogHtml, String profileJson,
                      String draftJson, String adRulesJson) {
            this(id, updatedAt, name, homeUrl, chapterUrl, catalogUrl, chapterHtml, catalogHtml,
                    sampledChapterHtml, sampledCatalogHtml, profileJson, draftJson, adRulesJson, "");
        }

        public Entry(String id, long updatedAt, String name, String homeUrl, String chapterUrl,
                     String catalogUrl, String chapterHtml, String catalogHtml,
                     String sampledChapterHtml, String sampledCatalogHtml, String profileJson,
                     String draftJson, String adRulesJson, String adCandidatesJson) {
            this.id = safe(id);
            this.updatedAt = updatedAt;
            this.name = safe(name);
            this.homeUrl = safe(homeUrl);
            this.chapterUrl = safe(chapterUrl);
            this.catalogUrl = safe(catalogUrl);
            this.chapterHtml = safe(chapterHtml);
            this.catalogHtml = safe(catalogHtml);
            this.sampledChapterHtml = safe(sampledChapterHtml);
            this.sampledCatalogHtml = safe(sampledCatalogHtml);
            this.profileJson = safe(profileJson);
            this.draftJson = safe(draftJson);
            this.adRulesJson = safe(adRulesJson);
            this.adCandidatesJson = safe(adCandidatesJson);
        }

        public boolean hasProfile() { return !profileJson.isEmpty(); }

        private JSONObject toJson() throws Exception {
            return new JSONObject().put("id", id).put("updated_at", updatedAt).put("name", name)
                    .put("home_url", homeUrl).put("chapter_url", chapterUrl).put("catalog_url", catalogUrl)
                    .put("chapter_html", chapterHtml).put("catalog_html", catalogHtml)
                    .put("sampled_chapter_html", sampledChapterHtml).put("sampled_catalog_html", sampledCatalogHtml)
                    .put("profile_json", profileJson).put("draft_json", draftJson)
                    .put("ad_rules_json", adRulesJson).put("ad_candidates_json", adCandidatesJson);
        }

        private static Entry fromJson(JSONObject value) {
            return new Entry(value.optString("id", ""), value.optLong("updated_at", 0),
                    value.optString("name", ""), value.optString("home_url", ""),
                    value.optString("chapter_url", ""), value.optString("catalog_url", ""),
                    value.optString("chapter_html", ""), value.optString("catalog_html", ""),
                    value.optString("sampled_chapter_html", ""), value.optString("sampled_catalog_html", ""),
                    value.optString("profile_json", ""), value.optString("draft_json", ""),
                    value.optString("ad_rules_json", ""), value.optString("ad_candidates_json", ""));
        }

        private static String safe(String value) { return value == null ? "" : value; }
    }

    public synchronized List<Entry> list() throws IOException {
        ArrayList<Entry> entries = readEntries();
        sortNewestFirst(entries);
        return entries;
    }

    public synchronized Entry find(String id) throws IOException {
        if (id == null) return null;
        for (Entry entry : readEntries()) if (id.equals(entry.id)) return entry;
        return null;
    }

    /** Save the exact user-entered fields before starting any network or AI request. */
    public synchronized Entry saveInput(Entry input) throws IOException {
        ArrayList<Entry> entries = readEntries();
        Entry previous = null;
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (input.id.equals(entries.get(i).id)) { previous = entries.remove(i); }
        }
        boolean sameInput = previous != null && previous.name.equals(input.name)
                && previous.homeUrl.equals(input.homeUrl) && previous.chapterUrl.equals(input.chapterUrl)
                && previous.catalogUrl.equals(input.catalogUrl) && previous.chapterHtml.equals(input.chapterHtml)
                && previous.catalogHtml.equals(input.catalogHtml);
        Entry saved = new Entry(input.id, System.currentTimeMillis(), input.name, input.homeUrl,
                input.chapterUrl, input.catalogUrl, input.chapterHtml, input.catalogHtml,
                sameInput ? previous.sampledChapterHtml : "",
                sameInput ? previous.sampledCatalogHtml : "",
                sameInput ? previous.profileJson : input.profileJson,
                sameInput ? previous.draftJson : input.draftJson,
                sameInput ? previous.adRulesJson : "",
                "");
        entries.add(saved);
        sortAndTrim(entries);
        writeEntries(entries);
        return saved;
    }

    /** Persist the validated model result before opening the cancellable review dialog. */
    public synchronized Entry saveProfile(String id, String profileJson) throws IOException {
        return update(id, profileJson, profileJson, true);
    }

    /** Persist validated, still-unapproved AI ad-rule candidates beside the profile result. */
    public synchronized Entry saveAdRules(String id, String adRulesJson) throws IOException {
        ArrayList<Entry> entries = readEntries();
        for (int i = 0; i < entries.size(); i++) {
            Entry old = entries.get(i);
            if (old.id.equals(id)) {
                Entry updated = new Entry(old.id, System.currentTimeMillis(), old.name, old.homeUrl,
                        old.chapterUrl, old.catalogUrl, old.chapterHtml, old.catalogHtml,
                        old.sampledChapterHtml, old.sampledCatalogHtml, old.profileJson,
                        old.draftJson, adRulesJson, old.adCandidatesJson);
                entries.set(i, updated);
                sortAndTrim(entries);
                writeEntries(entries);
                return updated;
            }
        }
        throw new IOException("解析历史记录不存在，可能已被删除");
    }

    /** Persist bounded, sanitized candidate evidence for direct offline review from this record. */
    public synchronized Entry saveAdCandidates(String id, String adCandidatesJson) throws IOException {
        ArrayList<Entry> entries = readEntries();
        for (int i = 0; i < entries.size(); i++) {
            Entry old = entries.get(i);
            if (old.id.equals(id)) {
                Entry updated = new Entry(old.id, System.currentTimeMillis(), old.name, old.homeUrl,
                        old.chapterUrl, old.catalogUrl, old.chapterHtml, old.catalogHtml,
                        old.sampledChapterHtml, old.sampledCatalogHtml, old.profileJson,
                        old.draftJson, old.adRulesJson, adCandidatesJson);
                entries.set(i, updated);
                sortAndTrim(entries);
                writeEntries(entries);
                return updated;
            }
        }
        throw new IOException("解析历史记录不存在，可能已被删除");
    }

    /** Save fetched samples separately from the exact HTML values entered by the user. */
    public synchronized Entry saveSamples(String id, String chapterHtml, String catalogHtml) throws IOException {
        ArrayList<Entry> entries = readEntries();
        for (int i = 0; i < entries.size(); i++) {
            Entry old = entries.get(i);
            if (old.id.equals(id)) {
                Entry updated = new Entry(old.id, System.currentTimeMillis(), old.name, old.homeUrl,
                        old.chapterUrl, old.catalogUrl, old.chapterHtml, old.catalogHtml,
                        old.chapterHtml.trim().isEmpty() ? chapterHtml : old.sampledChapterHtml,
                        old.catalogHtml.trim().isEmpty() ? catalogHtml : old.sampledCatalogHtml,
                        old.profileJson, old.draftJson, old.adRulesJson, old.adCandidatesJson);
                entries.set(i, updated);
                sortAndTrim(entries);
                writeEntries(entries);
                return updated;
            }
        }
        throw new IOException("解析历史记录不存在，可能已被删除");
    }

    /** Preserve user-edited JSON when they leave the review screen. */
    public synchronized Entry saveDraft(String id, String draftJson) throws IOException {
        return update(id, null, draftJson, false);
    }

    public synchronized int delete(Set<String> ids) throws IOException {
        if (ids == null || ids.isEmpty()) return 0;
        ArrayList<Entry> entries = readEntries();
        Set<String> removedIds = new HashSet<>();
        for (int i = entries.size() - 1; i >= 0; i--) {
            if (ids.contains(entries.get(i).id)) {
                removedIds.add(entries.remove(i).id);
            }
        }
        if (!removedIds.isEmpty()) writeEntries(entries);
        return removedIds.size();
    }

    private Entry update(String id, String profileJson, String draftJson, boolean setProfile) throws IOException {
        ArrayList<Entry> entries = readEntries();
        for (int i = 0; i < entries.size(); i++) {
            Entry old = entries.get(i);
            if (old.id.equals(id)) {
                Entry updated = new Entry(old.id, System.currentTimeMillis(), old.name, old.homeUrl,
                        old.chapterUrl, old.catalogUrl, old.chapterHtml, old.catalogHtml,
                        old.sampledChapterHtml, old.sampledCatalogHtml,
                        setProfile ? profileJson : old.profileJson,
                        draftJson == null ? old.draftJson : draftJson, old.adRulesJson, old.adCandidatesJson);
                entries.set(i, updated);
                sortAndTrim(entries);
                writeEntries(entries);
                return updated;
            }
        }
        throw new IOException("解析历史记录不存在，可能已被删除");
    }

    private ArrayList<Entry> readEntries() throws IOException {
        ArrayList<Entry> entries = new ArrayList<>();
        File backup = new File(file.getPath() + ".bak");
        if (!file.exists() && backup.isFile()) backup.renameTo(file);
        if (file.exists() && backup.exists()) backup.delete();
        if (!file.isFile()) return entries;
        if (file.length() > 64L * 1024L * 1024L) throw new IOException("解析历史文件超出安全读取上限");
        byte[] bytes = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = in.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
            if (offset != bytes.length) throw new IOException("解析历史文件读取不完整");
        }
        try {
            JSONArray array = new JSONArray(new String(bytes, StandardCharsets.UTF_8));
            for (int i = 0; i < array.length(); i++) {
                JSONObject value = array.optJSONObject(i);
                if (value != null && !value.optString("id", "").isEmpty()) entries.add(Entry.fromJson(value));
            }
        } catch (Exception e) {
            throw new IOException("解析历史文件损坏，未覆盖原文件", e);
        }
        return entries;
    }

    private void writeEntries(List<Entry> entries) throws IOException {
        JSONArray array = new JSONArray();
        try {
            for (Entry entry : entries) array.put(entry.toJson());
        } catch (Exception e) {
            throw new IOException("无法序列化解析历史", e);
        }
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("无法创建解析历史目录");
        File temp = new File(file.getPath() + ".tmp");
        File backup = new File(file.getPath() + ".bak");
        byte[] bytes = array.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 64 * 1024 * 1024) throw new IOException("解析历史总量超出安全写入上限，请先删除旧记录");
        try (FileOutputStream out = new FileOutputStream(temp, false)) {
            out.write(bytes);
            out.getFD().sync();
        } catch (IOException e) {
            temp.delete();
            throw e;
        }
        if (backup.exists() && !backup.delete()) { temp.delete(); throw new IOException("无法清理解析历史备份"); }
        boolean hadOriginal = file.exists();
        if (hadOriginal && !file.renameTo(backup)) { temp.delete(); throw new IOException("无法暂存旧解析历史"); }
        if (!temp.renameTo(file)) {
            if (hadOriginal) backup.renameTo(file);
            temp.delete();
            throw new IOException("无法提交解析历史");
        }
        if (backup.exists() && !backup.delete()) backup.deleteOnExit();
    }

    private void sortAndTrim(ArrayList<Entry> entries) {
        sortNewestFirst(entries);
        while (entries.size() > MAX_ENTRIES) entries.remove(entries.size() - 1);
    }

    private void sortNewestFirst(ArrayList<Entry> entries) {
        Collections.sort(entries, new Comparator<Entry>() {
            @Override public int compare(Entry left, Entry right) {
                if (left.updatedAt < right.updatedAt) return 1;
                if (left.updatedAt > right.updatedAt) return -1;
                return 0;
            }
        });
    }
}
