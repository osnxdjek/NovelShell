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
import java.util.List;

/** Private bounded history of API endpoint metadata and opaque Keystore ciphertext. */
public final class ApiConfigHistoryStore {
    public static final int MAX_ENTRIES = 20;
    private static final int MAX_FILE_BYTES = 2 * 1024 * 1024;
    private static final Object LOCK = new Object();
    private final File file;

    /** In-memory rollback point for a multi-store update; ciphertext remains opaque. */
    public static final class Snapshot {
        private final String activeId;
        private final ArrayList<Entry> entries;

        private Snapshot(State state) {
            activeId = state.activeId;
            entries = new ArrayList<>(state.entries);
        }
    }

    public ApiConfigHistoryStore(File filesDir) {
        this.file = new File(filesDir, "api_config_history.json");
    }

    public static final class Entry {
        public final String id;
        public final String name;
        public final String baseUrl;
        public final String model;
        public final String apiMode;
        public final boolean streaming;
        public final String reasoningEffort;
        public final String secretIv;
        public final String secretCiphertext;
        public final long updatedAt;

        public Entry(String id, String name, String baseUrl, String model, String apiMode,
                     boolean streaming, String reasoningEffort, String secretIv,
                     String secretCiphertext, long updatedAt) {
            this.id = safe(id);
            this.name = safe(name);
            this.baseUrl = safe(baseUrl);
            this.model = safe(model);
            this.apiMode = safe(apiMode);
            this.streaming = streaming;
            this.reasoningEffort = safe(reasoningEffort);
            this.secretIv = safe(secretIv);
            this.secretCiphertext = safe(secretCiphertext);
            this.updatedAt = updatedAt;
        }

        JSONObject toJson() throws Exception {
            return new JSONObject().put("id", id).put("name", name).put("base_url", baseUrl)
                    .put("model", model).put("api_mode", apiMode).put("streaming", streaming)
                    .put("reasoning_effort", reasoningEffort).put("secret_iv", secretIv)
                    .put("secret_ciphertext", secretCiphertext).put("updated_at", updatedAt);
        }

        static Entry fromJson(JSONObject value) {
            return new Entry(value.optString("id", ""), value.optString("name", ""),
                    value.optString("base_url", ""), value.optString("model", ""),
                    value.optString("api_mode", "responses"), value.optBoolean("streaming", true),
                    value.optString("reasoning_effort", "none"), value.optString("secret_iv", ""),
                    value.optString("secret_ciphertext", ""), value.optLong("updated_at", 0));
        }
    }

    public List<Entry> list() throws IOException {
        synchronized (LOCK) {
            ArrayList<Entry> entries = readState().entries;
            sortNewestFirst(entries);
            return entries;
        }
    }

    public Entry find(String id) throws IOException {
        if (id == null) return null;
        synchronized (LOCK) {
            for (Entry entry : readState().entries) if (id.equals(entry.id)) return entry;
            return null;
        }
    }

    public String activeId() throws IOException {
        synchronized (LOCK) { return readState().activeId; }
    }

    public Snapshot snapshot() throws IOException {
        synchronized (LOCK) { return new Snapshot(readState()); }
    }

    public void restore(Snapshot snapshot) throws IOException {
        if (snapshot == null) throw new IllegalArgumentException("API 配置历史快照为空");
        synchronized (LOCK) {
            State state = new State();
            state.activeId = snapshot.activeId;
            state.entries.addAll(snapshot.entries);
            writeState(state);
        }
    }

    public void save(Entry entry, boolean activate) throws IOException {
        if (entry == null || entry.id.isEmpty() || entry.name.trim().isEmpty()) {
            throw new IllegalArgumentException("API 配置缺少名称或编号");
        }
        if (entry.name.length() > 40 || entry.baseUrl.length() > 2048 || entry.model.length() > 120
                || entry.secretIv.length() > 256 || entry.secretCiphertext.length() > 1_500_000) {
            throw new IllegalArgumentException("API 配置超出长度限制");
        }
        synchronized (LOCK) {
            State state = readState();
            boolean replaced = false;
            for (int i = 0; i < state.entries.size(); i++) {
                if (entry.id.equals(state.entries.get(i).id)) {
                    state.entries.set(i, entry);
                    replaced = true;
                    break;
                }
            }
            if (!replaced) state.entries.add(entry);
            if (activate) state.activeId = entry.id;
            sortNewestFirst(state.entries);
            while (state.entries.size() > MAX_ENTRIES) {
                int remove = state.entries.size() - 1;
                if (state.entries.get(remove).id.equals(state.activeId)) remove--;
                if (remove < 0) break;
                state.entries.remove(remove);
            }
            writeState(state);
        }
    }

    public void setActiveId(String id) throws IOException {
        synchronized (LOCK) {
            State state = readState();
            if (id != null && !id.isEmpty() && findIn(state.entries, id) == null) {
                throw new IOException("API 配置不存在");
            }
            state.activeId = safe(id);
            writeState(state);
        }
    }

    /** Atomically replaces the history with an empty state. */
    public void clearAll() throws IOException {
        synchronized (LOCK) { writeState(new State()); }
    }

    /** Deletes one entry and chooses the newest remaining entry if it was active. */
    public String delete(String id) throws IOException {
        if (id == null || id.isEmpty()) return activeId();
        synchronized (LOCK) {
            State state = readState();
            boolean removed = false;
            for (int i = state.entries.size() - 1; i >= 0; i--) {
                if (id.equals(state.entries.get(i).id)) {
                    state.entries.remove(i);
                    removed = true;
                }
            }
            if (!removed) return state.activeId;
            if (id.equals(state.activeId)) {
                sortNewestFirst(state.entries);
                state.activeId = state.entries.isEmpty() ? "" : state.entries.get(0).id;
            }
            writeState(state);
            return state.activeId;
        }
    }

    private static Entry findIn(List<Entry> entries, String id) {
        for (Entry entry : entries) if (id.equals(entry.id)) return entry;
        return null;
    }

    private State readState() throws IOException {
        File backup = new File(file.getPath() + ".bak");
        if (!file.exists() && backup.isFile() && !backup.renameTo(file)) {
            throw new IOException("无法恢复 API 配置历史备份");
        }
        if (file.exists() && backup.exists()) backup.delete();
        if (!file.isFile()) return new State();
        if (file.length() > MAX_FILE_BYTES) throw new IOException("API 配置历史超出安全读取上限");
        byte[] bytes = new byte[(int) file.length()];
        try (FileInputStream in = new FileInputStream(file)) {
            int offset = 0;
            while (offset < bytes.length) {
                int count = in.read(bytes, offset, bytes.length - offset);
                if (count < 0) break;
                offset += count;
            }
            if (offset != bytes.length) throw new IOException("API 配置历史读取不完整");
        }
        try {
            JSONObject root = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
            State state = new State();
            state.activeId = root.optString("active_id", "");
            JSONArray rows = root.optJSONArray("entries");
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row == null) continue;
                    Entry entry = Entry.fromJson(row);
                    if (!entry.id.isEmpty() && !entry.name.trim().isEmpty()) state.entries.add(entry);
                }
            }
            if (!state.activeId.isEmpty() && findIn(state.entries, state.activeId) == null) state.activeId = "";
            sortNewestFirst(state.entries);
            while (state.entries.size() > MAX_ENTRIES) {
                int remove = state.entries.size() - 1;
                if (state.entries.get(remove).id.equals(state.activeId)) remove--;
                if (remove < 0) break;
                state.entries.remove(remove);
            }
            return state;
        } catch (Exception e) {
            throw new IOException("API 配置历史损坏，未覆盖原文件", e);
        }
    }

    private void writeState(State state) throws IOException {
        JSONObject root = new JSONObject();
        JSONArray rows = new JSONArray();
        try {
            for (Entry entry : state.entries) rows.put(entry.toJson());
            root.put("version", 1).put("active_id", state.activeId).put("entries", rows);
        } catch (Exception e) {
            throw new IOException("无法序列化 API 配置历史", e);
        }
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("无法创建 API 配置目录");
        File temp = new File(file.getPath() + ".tmp");
        File backup = new File(file.getPath() + ".bak");
        byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_FILE_BYTES) throw new IOException("API 配置历史超出安全写入上限");
        try (FileOutputStream out = new FileOutputStream(temp, false)) {
            out.write(bytes);
            out.getFD().sync();
        } catch (IOException e) {
            temp.delete();
            throw e;
        }
        if (backup.exists() && !backup.delete()) { temp.delete(); throw new IOException("无法清理 API 配置备份"); }
        boolean hadOriginal = file.exists();
        if (hadOriginal && !file.renameTo(backup)) { temp.delete(); throw new IOException("无法暂存旧 API 配置历史"); }
        if (!temp.renameTo(file)) {
            if (hadOriginal) backup.renameTo(file);
            temp.delete();
            throw new IOException("无法提交 API 配置历史");
        }
        if (backup.exists() && !backup.delete()) backup.deleteOnExit();
    }

    private static void sortNewestFirst(ArrayList<Entry> entries) {
        Collections.sort(entries, new Comparator<Entry>() {
            @Override public int compare(Entry left, Entry right) {
                if (left.updatedAt < right.updatedAt) return 1;
                if (left.updatedAt > right.updatedAt) return -1;
                return left.name.compareToIgnoreCase(right.name);
            }
        });
    }

    private static String safe(String value) { return value == null ? "" : value; }

    private static final class State {
        String activeId = "";
        final ArrayList<Entry> entries = new ArrayList<>();
    }
}
