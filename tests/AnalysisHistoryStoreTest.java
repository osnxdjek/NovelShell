package com.shu9999.reader;

import java.io.File;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Local persistence regression checks for analysis inputs and generated profiles. */
public final class AnalysisHistoryStoreTest {
    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("novelshell-analysis-history").toFile();
        try {
            AnalysisHistoryStore store = new AnalysisHistoryStore(root);
            AnalysisHistoryStore.Entry input = entry("a", "示例站", "<chapter>原始用户HTML</chapter>", "");
            store.saveInput(input);
            List<AnalysisHistoryStore.Entry> rows = store.list();
            check(rows.size() == 1, "input saved before parsing");
            check("<chapter>原始用户HTML</chapter>".equals(rows.get(0).chapterHtml), "exact user HTML retained");
            check(rows.get(0).profileJson.isEmpty(), "pending record has no fake result");

            String generated = "{\"schema_version\":2,\"site\":{\"name\":\"示例站\"}}";
            String candidates = "{\"resource_candidates\":[{\"url\":\"https://cdn.example/ad.js\"}]}";
            store.saveProfile("a", generated);
            store.saveAdCandidates("a", candidates);
            store.saveDraft("a", "{\"edited\":true}");
            store.saveInput(entry("a", "示例站", "<chapter>原始用户HTML</chapter>", ""));
            AnalysisHistoryStore.Entry restored = store.find("a");
            check(restored != null && "示例站".equals(restored.name), "same-input reanalysis keeps identity");
            check(generated.equals(restored.profileJson), "reanalysis input update preserves parsed JSON");
            check(restored.adCandidatesJson.isEmpty(), "starting a new analysis clears prior one-run candidate evidence");
            check("{\"edited\":true}".equals(restored.draftJson), "review draft retained");

            store.saveInput(entry("a", "变更站名", "变更 HTML", ""));
            AnalysisHistoryStore.Entry changed = store.find("a");
            check(changed != null && "变更站名".equals(changed.name), "changed input is saved");
            check(changed.profileJson.isEmpty() && changed.draftJson.isEmpty(), "changed input cannot be paired with stale JSON");
            check(changed.adCandidatesJson.isEmpty(), "changed input drops stale candidate evidence");

            store.saveInput(entry("sample", "自动取样", "", ""));
            store.saveSamples("sample", "<chapter>自动获取</chapter>", "<catalog>自动获取</catalog>");
            AnalysisHistoryStore.Entry sampled = store.find("sample");
            check(sampled != null && sampled.chapterHtml.isEmpty(), "automatic samples do not replace user-entered fields");
            check("<chapter>自动获取</chapter>".equals(sampled.sampledChapterHtml)
                    && "<catalog>自动获取</catalog>".equals(sampled.sampledCatalogHtml), "automatic samples persist for offline review");
            store.saveInput(entry("sample", "自动取样", "", ""));
            check("<chapter>自动获取</chapter>".equals(store.find("sample").sampledChapterHtml), "same-input retry preserves cached samples");
            store.saveInput(entry("sample", "改过的输入", "", ""));
            check(store.find("sample").sampledChapterHtml.isEmpty(), "changed input drops stale cached samples");

            File primary = new File(root, "analysis_history.json");
            File backup = new File(root, "analysis_history.json.bak");
            check(primary.renameTo(backup), "simulate crash after moving primary to backup");
            check(store.find("sample") != null && primary.isFile(), "backup is recovered when primary is missing");

            store.saveInput(entry("b", "第二站", "", ""));
            Set<String> selected = new HashSet<>(Collections.singletonList("a"));
            check(store.delete(selected) == 1, "batch delete removes selected ID only");
            check(store.find("a") == null && store.find("b") != null, "unselected history remains");

            for (int i = 0; i < AnalysisHistoryStore.MAX_ENTRIES + 3; i++) {
                store.saveInput(entry("cap-" + i, "站点" + i, "", ""));
            }
            check(store.list().size() == AnalysisHistoryStore.MAX_ENTRIES, "history is bounded");
            System.out.println("AnalysisHistoryStoreTest: all checks passed");
        } finally {
            deleteRecursively(root);
        }
    }

    private static AnalysisHistoryStore.Entry entry(String id, String name, String chapterHtml, String profile) {
        return new AnalysisHistoryStore.Entry(id, System.currentTimeMillis(), name,
                "https://example.test/", "https://example.test/chapter", "https://example.test/catalog",
                chapterHtml, "", profile, "");
    }

    private static void check(boolean value, String label) {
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
