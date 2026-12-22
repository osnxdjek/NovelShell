package com.shu9999.reader;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Base64;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.nio.charset.Charset;
import java.security.KeyStore;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

/** Stores provider settings locally and encrypts the API secret with Android Keystore. */
public final class AiConfigStore {
    private static final String PREFS = "novelshell_ai_v1";
    private static final String ALIAS = "NovelShellAiKeyV1";
    private static final String HEADERS_ALIAS = "NovelShellCustomHeadersV1";
    private static final String PROFILE_SECRET_ALIAS = "NovelShellApiProfilesV1";
    private static final String HISTORY_EMPTY_KEY = "api_history_explicitly_empty";
    private static final String HISTORY_CLEAR_PENDING_KEY = "api_history_clear_pending";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private AiConfigStore() {}

    public static String getBaseUrl(Context context) { return prefs(context).getString("base_url", ""); }
    public static String getModel(Context context) { return prefs(context).getString("model", ""); }
    public static String getApiMode(Context context) { return prefs(context).getString("api_mode", "responses"); }
    public static boolean getStreaming(Context context) { return prefs(context).getBoolean("streaming", true); }
    public static String getReasoningEffort(Context context) { return prefs(context).getString("reasoning_effort", "none"); }
    public static String getCustomHeaders(Context context) throws Exception {
        return decrypt(prefs(context), "custom_headers", HEADERS_ALIAS);
    }

    /** Non-secret profile metadata returned to settings; credentials never leave Keystore ciphertext here. */
    public static final class Profile {
        public final String id;
        public final String name;
        public final String baseUrl;
        public final String model;
        public final String apiMode;
        public final boolean streaming;
        public final String reasoningEffort;

        private Profile(ApiConfigHistoryStore.Entry entry) {
            id = entry.id;
            name = entry.name;
            baseUrl = entry.baseUrl;
            model = entry.model;
            apiMode = entry.apiMode;
            streaming = entry.streaming;
            reasoningEffort = entry.reasoningEffort;
        }
    }

    public static List<Profile> getProfiles(Context context) throws Exception {
        ApiConfigHistoryStore history = history(context);
        ensureHistoryMigrated(context, history);
        ArrayList<Profile> result = new ArrayList<>();
        for (ApiConfigHistoryStore.Entry entry : history.list()) result.add(new Profile(entry));
        return result;
    }

    public static Profile getProfile(Context context, String id) throws Exception {
        ApiConfigHistoryStore history = history(context);
        ensureHistoryMigrated(context, history);
        ApiConfigHistoryStore.Entry entry = history.find(id);
        return entry == null ? null : new Profile(entry);
    }

    public static String getActiveProfileId(Context context) throws Exception {
        ApiConfigHistoryStore history = history(context);
        ensureHistoryMigrated(context, history);
        return history.activeId();
    }

    public static String getActiveProfileName(Context context) throws Exception {
        String id = getActiveProfileId(context);
        Profile profile = id.isEmpty() ? null : getProfile(context, id);
        return profile == null ? "" : profile.name;
    }

    /** Reconciles the compatibility singleton with the durable active history record after a crash. */
    public static void reconcileActiveConfiguration(Context context) throws Exception {
        ApiConfigHistoryStore history = history(context);
        try {
            ensureHistoryMigrated(context, history);
            String id = history.activeId();
            if (id.isEmpty()) {
                if (!history.list().isEmpty()) clearCurrentConfiguration(context);
                return;
            }
            ApiConfigHistoryStore.Entry entry = history.find(id);
            if (entry == null) {
                clearCurrentConfiguration(context);
                return;
            }
            JSONObject secret = openSecret(entry);
            save(context, entry.baseUrl, entry.model, secret.optString("key", ""), entry.apiMode,
                    entry.streaming, entry.reasoningEffort, secret.optString("headers", ""));
        } catch (Exception failure) {
            // Do not risk sending stale credentials to a possibly different API endpoint.
            try { clearCurrentConfiguration(context); }
            catch (Exception clearFailure) { failure.addSuppressed(clearFailure); }
            throw failure;
        }
    }

    public static String getProfileCustomHeaders(Context context, String id) throws Exception {
        return openSecret(findHistoryEntry(context, id)).optString("headers", "");
    }

    public static String getProfileKey(Context context, String id) throws Exception {
        return openSecret(findHistoryEntry(context, id)).optString("key", "");
    }

    /** Saves a named profile. A blank key while editing preserves that profile's encrypted key. */
    public static String saveProfile(Context context, String id, String name, String baseUrl, String model,
                                     String key, String apiMode, boolean streaming, String reasoningEffort,
                                     String customHeaders, boolean activate) throws Exception {
        validateMode(apiMode, reasoningEffort);
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isEmpty() || cleanName.length() > 40) {
            throw new IllegalArgumentException("配置名称不能为空且最多 40 字符");
        }
        ResponsesClient.endpoint(baseUrl, apiMode);
        if (model == null || model.trim().isEmpty() || model.trim().length() > 120) {
            throw new IllegalArgumentException("模型名称不能为空且最多 120 字符");
        }
        String headers = customHeaders == null ? "" : customHeaders;
        ResponsesClient.parseCustomHeaders(headers);
        ApiConfigHistoryStore history = history(context);
        ensureHistoryMigrated(context, history);
        ApiConfigHistoryStore.Entry previous = id == null || id.isEmpty() ? null : history.find(id);
        if (id != null && !id.isEmpty() && previous == null) throw new IllegalArgumentException("API 配置不存在");
        for (ApiConfigHistoryStore.Entry saved : history.list()) {
            if ((previous == null || !previous.id.equals(saved.id))
                    && cleanName.equalsIgnoreCase(saved.name)) {
                throw new IllegalArgumentException("配置名称已存在，请换一个名称");
            }
        }
        String savedKey = key == null ? "" : key.trim();
        if (savedKey.isEmpty() && previous != null) savedKey = openSecret(previous).optString("key", "");
        if (savedKey.isEmpty() && previous == null) throw new IllegalArgumentException("请填写 API 密钥");
        String profileId = previous == null ? UUID.randomUUID().toString() : previous.id;
        String[] sealed = sealSecret(savedKey, headers);
        ApiConfigHistoryStore.Entry updated = new ApiConfigHistoryStore.Entry(profileId, cleanName,
                baseUrl.trim(), model.trim(), apiMode, streaming, reasoningEffort,
                sealed[0], sealed[1], System.currentTimeMillis());
        boolean becomeActive = activate || previous == null;
        String previousActive = history.activeId();
        ApiConfigHistoryStore.Snapshot previousHistory = becomeActive ? history.snapshot() : null;
        history.save(updated, becomeActive);
        if (becomeActive) {
            try {
                save(context, updated.baseUrl, updated.model, savedKey, updated.apiMode,
                        updated.streaming, updated.reasoningEffort, headers);
            } catch (Exception failure) {
                try {
                    history.restore(previousHistory);
                    if (previousActive.isEmpty()) clearCurrentConfiguration(context);
                    else reconcileActiveConfiguration(context);
                } catch (Exception rollbackFailure) {
                    failure.addSuppressed(rollbackFailure);
                }
                throw failure;
            }
        }
        return profileId;
    }

    public static void activateProfile(Context context, String id) throws Exception {
        ApiConfigHistoryStore history = history(context);
        ensureHistoryMigrated(context, history);
        ApiConfigHistoryStore.Entry entry = history.find(id);
        if (entry == null) throw new IllegalArgumentException("API 配置不存在");
        JSONObject secret = openSecret(entry);
        String key = secret.optString("key", "");
        String previousActive = history.activeId();
        history.setActiveId(id);
        try {
            save(context, entry.baseUrl, entry.model, key, entry.apiMode,
                    entry.streaming, entry.reasoningEffort, secret.optString("headers", ""));
        } catch (Exception failure) {
            try {
                history.setActiveId(previousActive);
                if (previousActive.isEmpty()) clearCurrentConfiguration(context);
                else reconcileActiveConfiguration(context);
            }
            catch (Exception rollbackFailure) { failure.addSuppressed(rollbackFailure); }
            throw failure;
        }
    }

    /** Returns the resulting active ID, or empty when the last profile was removed. */
    public static String deleteProfile(Context context, String id) throws Exception {
        ApiConfigHistoryStore history = history(context);
        ensureHistoryMigrated(context, history);
        String before = history.activeId();
        if (id != null && id.equals(before)) {
            ApiConfigHistoryStore.Entry replacement = null;
            for (ApiConfigHistoryStore.Entry entry : history.list()) {
                if (!id.equals(entry.id)) { replacement = entry; break; }
            }
            if (replacement == null) {
                SharedPreferences.Editor marker = prefs(context).edit()
                        .putBoolean(HISTORY_CLEAR_PENDING_KEY, true)
                        .putBoolean(HISTORY_EMPTY_KEY, false);
                if (!marker.commit()) throw new IllegalStateException("无法记录 API 配置清除状态");
                history.clearAll();
                clearCurrentConfiguration(context);
                return "";
            }
            // Activate/decrypt the replacement before removing the current entry. If it is
            // corrupt or cannot be saved, the old active profile and credentials remain intact.
            activateProfile(context, replacement.id);
            history.delete(id);
            return replacement.id;
        }
        return history.delete(id);
    }

    /** Explicit destructive recovery when the history file itself is unreadable. */
    public static void resetAllProfiles(Context context) throws Exception {
        if (!prefs(context).edit().putBoolean(HISTORY_CLEAR_PENDING_KEY, true)
                .putBoolean(HISTORY_EMPTY_KEY, false).commit()) {
            throw new IllegalStateException("无法记录 API 配置清除状态");
        }
        history(context).clearAll();
        clearCurrentConfiguration(context);
    }

    public static void clearProfileKey(Context context, String id) throws Exception {
        ApiConfigHistoryStore history = history(context);
        ensureHistoryMigrated(context, history);
        ApiConfigHistoryStore.Entry entry = history.find(id);
        if (entry == null) throw new IllegalArgumentException("API 配置不存在");
        JSONObject secret = openSecret(entry);
        String[] sealed = sealSecret("", secret.optString("headers", ""));
        history.save(new ApiConfigHistoryStore.Entry(entry.id, entry.name, entry.baseUrl, entry.model,
                entry.apiMode, entry.streaming, entry.reasoningEffort, sealed[0], sealed[1],
                System.currentTimeMillis()), false);
        if (id.equals(history.activeId())) clearKey(context);
    }

    private static ApiConfigHistoryStore history(Context context) {
        return new ApiConfigHistoryStore(new File(context.getFilesDir(), "api-config-history"));
    }

    /** One-time import of the pre-history singleton configuration. */
    private static void ensureHistoryMigrated(Context context, ApiConfigHistoryStore history) throws Exception {
        SharedPreferences current = prefs(context);
        if (current.getBoolean(HISTORY_CLEAR_PENDING_KEY, false)) {
            history.clearAll();
            clearCurrentConfiguration(context);
            return;
        }
        if (!history.list().isEmpty()) return;
        if (current.getBoolean(HISTORY_EMPTY_KEY, false)) return;
        String base = getBaseUrl(context);
        String model = getModel(context);
        if (base.trim().isEmpty() && model.trim().isEmpty()) return;
        String key = getKey(context);
        String headers = getCustomHeaders(context);
        String[] sealed = sealSecret(key, headers);
        history.save(new ApiConfigHistoryStore.Entry(UUID.randomUUID().toString(), "默认配置",
                base, model, getApiMode(context), getStreaming(context), getReasoningEffort(context),
                sealed[0], sealed[1], System.currentTimeMillis()), true);
    }

    private static ApiConfigHistoryStore.Entry findHistoryEntry(Context context, String id) throws Exception {
        ApiConfigHistoryStore history = history(context);
        ensureHistoryMigrated(context, history);
        ApiConfigHistoryStore.Entry entry = history.find(id);
        if (entry == null) throw new IllegalArgumentException("API 配置不存在");
        return entry;
    }

    private static String[] sealSecret(String key, String headers) throws Exception {
        if (Build.VERSION.SDK_INT < 23) throw new IllegalStateException("API 配置历史的密钥加密需要 Android 6.0+");
        JSONObject payload = new JSONObject().put("key", key == null ? "" : key)
                .put("headers", headers == null ? "" : headers);
        Cipher cipher = Cipher.getInstance(CIPHER);
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(PROFILE_SECRET_ALIAS));
        byte[] encrypted = cipher.doFinal(payload.toString().getBytes(UTF8));
        return new String[]{Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP),
                Base64.encodeToString(encrypted, Base64.NO_WRAP)};
    }

    private static JSONObject openSecret(ApiConfigHistoryStore.Entry entry) throws Exception {
        if (entry.secretIv.isEmpty() && entry.secretCiphertext.isEmpty()) return new JSONObject();
        if (entry.secretIv.isEmpty() || entry.secretCiphertext.isEmpty()) {
            throw new IllegalStateException("本机 API 配置历史密文不完整");
        }
        Cipher cipher = Cipher.getInstance(CIPHER);
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(PROFILE_SECRET_ALIAS),
                new GCMParameterSpec(128, Base64.decode(entry.secretIv, Base64.NO_WRAP)));
        byte[] plain = cipher.doFinal(Base64.decode(entry.secretCiphertext, Base64.NO_WRAP));
        return new JSONObject(new String(plain, UTF8));
    }

    private static void validateMode(String apiMode, String reasoningEffort) {
        if (!"responses".equals(apiMode) && !"chat_completions".equals(apiMode)) {
            throw new IllegalArgumentException("AI 接口模式无效");
        }
        if (!"none".equals(reasoningEffort) && !"low".equals(reasoningEffort)
                && !"medium".equals(reasoningEffort) && !"high".equals(reasoningEffort)) {
            throw new IllegalArgumentException("推理强度无效");
        }
    }

    private static void clearCurrentConfiguration(Context context) {
        SharedPreferences.Editor editor = prefs(context).edit().clear()
                .putBoolean(HISTORY_EMPTY_KEY, true).putBoolean(HISTORY_CLEAR_PENDING_KEY, false);
        if (!editor.commit()) {
            throw new IllegalStateException("无法清除当前 API 配置");
        }
        deleteAlias(ALIAS);
        deleteAlias(HEADERS_ALIAS);
    }

    private static void deleteAlias(String alias) {
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if (store.containsAlias(alias)) store.deleteEntry(alias);
        } catch (Exception ignored) { }
    }

    public static void save(Context context, String baseUrl, String model, String key) throws Exception {
        save(context, baseUrl, model, key, "responses", true, "none");
    }

    public static void save(Context context, String baseUrl, String model, String key,
                            String apiMode, boolean streaming, String reasoningEffort) throws Exception {
        save(context, baseUrl, model, key, apiMode, streaming, reasoningEffort, getCustomHeaders(context));
    }

    public static void save(Context context, String baseUrl, String model, String key,
                            String apiMode, boolean streaming, String reasoningEffort,
                            String customHeaders) throws Exception {
        if (!"responses".equals(apiMode) && !"chat_completions".equals(apiMode)) {
            throw new IllegalArgumentException("AI 接口模式无效");
        }
        if (!"none".equals(reasoningEffort) && !"low".equals(reasoningEffort)
                && !"medium".equals(reasoningEffort) && !"high".equals(reasoningEffort)) {
            throw new IllegalArgumentException("推理强度无效");
        }
        SharedPreferences.Editor editor = prefs(context).edit()
                .putString("base_url", baseUrl.trim()).putString("model", model.trim())
                .putString("api_mode", apiMode).putBoolean("streaming", streaming)
                .putString("reasoning_effort", reasoningEffort)
                .putBoolean(HISTORY_EMPTY_KEY, false).putBoolean(HISTORY_CLEAR_PENDING_KEY, false);
        boolean removeKeyAlias = key == null || key.trim().isEmpty();
        if (!removeKeyAlias) {
            if (Build.VERSION.SDK_INT < 23) throw new IllegalStateException("Android Keystore AES-GCM 需要 API 23+");
            encrypt(editor, "key", key.trim(), ALIAS);
        } else {
            editor.remove("key_iv").remove("key_ciphertext");
        }
        String headers = customHeaders == null ? "" : customHeaders;
        ResponsesClient.parseCustomHeaders(headers);
        if (headers.trim().isEmpty()) {
            editor.remove("custom_headers_iv").remove("custom_headers_ciphertext");
        } else {
            if (Build.VERSION.SDK_INT < 23) throw new IllegalStateException("Android Keystore AES-GCM 需要 API 23+");
            encrypt(editor, "custom_headers", headers, HEADERS_ALIAS);
        }
        if (!editor.commit()) throw new IllegalStateException("无法保存 AI 配置");
        if (removeKeyAlias) deleteAlias(ALIAS);
    }

    public static String getKey(Context context) throws Exception {
        return decrypt(prefs(context), "key", ALIAS);
    }

    private static void encrypt(SharedPreferences.Editor editor, String prefix,
                                String value, String alias) throws Exception {
        Cipher cipher = Cipher.getInstance(CIPHER);
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(alias));
        byte[] encrypted = cipher.doFinal(value.getBytes(UTF8));
        editor.putString(prefix + "_iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP));
        editor.putString(prefix + "_ciphertext", Base64.encodeToString(encrypted, Base64.NO_WRAP));
    }

    private static String decrypt(SharedPreferences preferences, String prefix, String alias) throws Exception {
        String iv = preferences.getString(prefix + "_iv", null);
        String encrypted = preferences.getString(prefix + "_ciphertext", null);
        if (iv == null && encrypted == null) return "";
        if (iv == null || encrypted == null) throw new IllegalStateException("本机加密配置不完整");
        Cipher cipher = Cipher.getInstance(CIPHER);
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(alias), new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
        return new String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), UTF8);
    }

    public static void clearKey(Context context) {
        prefs(context).edit().remove("key_iv").remove("key_ciphertext").apply();
        try {
            KeyStore store = KeyStore.getInstance("AndroidKeyStore");
            store.load(null);
            if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS);
        } catch (Exception ignored) { }
    }

    private static SecretKey getOrCreateKey(String alias) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        java.security.Key existing = store.getKey(alias, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
