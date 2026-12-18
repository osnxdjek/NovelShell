package com.shu9999.reader;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.nio.charset.Charset;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

/** Stores provider settings locally and encrypts the API secret with Android Keystore. */
public final class AiConfigStore {
    private static final String PREFS = "novelshell_ai_v1";
    private static final String ALIAS = "NovelShellAiKeyV1";
    private static final String HEADERS_ALIAS = "NovelShellCustomHeadersV1";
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
                .putString("reasoning_effort", reasoningEffort);
        if (key != null && !key.trim().isEmpty()) {
            if (Build.VERSION.SDK_INT < 23) throw new IllegalStateException("Android Keystore AES-GCM 需要 API 23+");
            encrypt(editor, "key", key.trim(), ALIAS);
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
