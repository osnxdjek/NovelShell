package com.shu9999.reader;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

/** Persistence and selection tests for named API configuration history. */
public final class ApiConfigHistoryStoreTest {
    public static void main(String[] args) throws Exception {
        File root = Files.createTempDirectory("novelshell-api-history").toFile();
        try {
            ApiConfigHistoryStore store = new ApiConfigHistoryStore(root);
            ApiConfigHistoryStore.Entry alpha = entry("alpha", "Alpha", "cipher-a", 10);
            store.save(alpha, true);
            check("alpha".equals(store.activeId()), "new active profile selected");
            store.save(entry("beta", "Beta", "cipher-b", 20), false);
            check("alpha".equals(store.activeId()), "saving an inactive profile preserves selection");
            check(store.list().size() == 2 && "beta".equals(store.list().get(0).id), "profiles sorted newest first");

            store.save(entry("alpha", "Alpha edited", "cipher-a2", 30), false);
            check("alpha".equals(store.activeId()), "editing profile preserves active identity");
            check("Alpha edited".equals(store.find("alpha").name), "editing replaces matching ID");

            File historyFile = new File(root, "api_config_history.json");
            String persisted = new String(Files.readAllBytes(historyFile.toPath()), StandardCharsets.UTF_8);
            check(!persisted.contains("SECRET_KEY") && persisted.contains("cipher-a2"),
                    "only opaque secret ciphertext is persisted by this metadata store");

            String fallback = store.delete("alpha");
            check("beta".equals(fallback) && "beta".equals(store.activeId()), "deleting active selects newest remaining profile");
            check(store.delete("beta").isEmpty() && store.list().isEmpty(), "deleting last profile clears active selection");
            store.setActiveId("");
            store.save(entry("clear-a", "Clear A", "cipher-clear", 50), true);
            store.clearAll();
            check(store.list().isEmpty() && store.activeId().isEmpty(), "clearAll atomically removes entries and active selection");

            for (int i = 0; i < ApiConfigHistoryStore.MAX_ENTRIES + 4; i++) {
                store.save(entry("cap-" + i, "Cap " + i, "cipher-" + i, 100 + i), i == 0);
            }
            List<ApiConfigHistoryStore.Entry> capped = store.list();
            check(capped.size() == ApiConfigHistoryStore.MAX_ENTRIES, "history remains bounded");
            check(store.find("cap-0") != null, "active profile is retained while old records are trimmed");

            ApiConfigHistoryStore.Snapshot beforeOverflow = store.snapshot();
            String oldestId = capped.get(capped.size() - 1).id;
            store.save(entry("cap-extra", "Cap extra", "cipher-extra", 1000), true);
            check(store.find(oldestId) == null, "overflow trims the oldest inactive profile");
            store.restore(beforeOverflow);
            check(store.find(oldestId) != null && store.activeId().equals("cap-0"),
                    "snapshot restore recovers the full list and active selection after failed transaction");

            File backup = new File(historyFile.getPath() + ".bak");
            check(historyFile.renameTo(backup), "simulate interruption with primary moved to backup");
            check(store.find("cap-0") != null && historyFile.isFile(), "missing primary recovers backup");
            System.out.println("ApiConfigHistoryStoreTest: all checks passed");
        } finally {
            remove(root);
        }
    }

    private static ApiConfigHistoryStore.Entry entry(String id, String name, String ciphertext, long time) {
        return new ApiConfigHistoryStore.Entry(id, name, "https://api.example/v1", "model-x",
                "responses", true, "none", "opaque-iv", ciphertext, time);
    }

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }

    private static void remove(File file) {
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) remove(child);
        }
        file.delete();
    }
}
