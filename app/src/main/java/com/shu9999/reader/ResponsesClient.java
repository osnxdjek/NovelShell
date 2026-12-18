package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** OpenAI-compatible Responses and Chat Completions client; never logs credentials or page data. */
public final class ResponsesClient {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final int MAX_SSE_LINE_CHARS = 262144;
    private static final int MAX_SSE_RESPONSE_CHARS = 2000000;
    private static final int MAX_OUTPUT_CHARS = 200000;
    private static final int MAX_CUSTOM_HEADERS_CHARS = 8192;
    private static final int MAX_CUSTOM_HEADERS_COUNT = 24;
    private static final int MAX_HEADER_VALUE_CHARS = 2048;
    private static final String DEFAULT_USER_AGENT = "deepseek-harness/0.2.2-rc.5(+https://github.com/deepseek-ai/dsh) dsh-profile/desktop";
    private static final Pattern HEADER_NAME = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");
    private static final Set<String> RESERVED_HEADERS = new HashSet<>(java.util.Arrays.asList(
            "authorization", "content-type", "content-length", "host", "transfer-encoding",
            "connection", "proxy-authorization", "proxy-connection", "accept", "accept-encoding",
            "te", "trailer", "upgrade"));
    private ResponsesClient() {}

    public static String complete(String baseUrl, String model, String apiKey,
                                  String instructions, String input, int maxTokens) throws Exception {
        return complete(baseUrl, model, apiKey, instructions, input, maxTokens, "responses", true, "none");
    }

    public static String complete(String baseUrl, String model, String apiKey,
                                  String instructions, String input, int maxTokens,
                                  String apiMode, boolean streaming, String reasoningEffort) throws Exception {
        return complete(baseUrl, model, apiKey, instructions, input, maxTokens, apiMode, streaming, reasoningEffort, "");
    }

    public static String complete(String baseUrl, String model, String apiKey,
                                  String instructions, String input, int maxTokens,
                                  String apiMode, boolean streaming, String reasoningEffort,
                                  String customHeaders) throws Exception {
        if (apiKey == null || apiKey.trim().isEmpty()) throw new IllegalArgumentException("请先配置 AI API 密钥");
        if (model == null || model.trim().isEmpty() || model.length() > 120) throw new IllegalArgumentException("模型名称无效");
        String mode = normalizeMode(apiMode);
        String effort = normalizeEffort(reasoningEffort);
        Map<String, String> extraHeaders = parseCustomHeaders(customHeaders);
        String endpoint = endpoint(baseUrl, mode);
        int tokenLimit = Math.max(16, Math.min(maxTokens, 8000));
        JSONObject body = new JSONObject();
        body.put("model", model.trim());
        body.put("stream", streaming);
        if ("responses".equals(mode)) {
            body.put("instructions", instructions == null ? "" : instructions);
            body.put("input", input == null ? "" : input);
            body.put("max_output_tokens", tokenLimit);
            if (!"none".equals(effort)) body.put("reasoning", new JSONObject().put("effort", effort));
        } else {
            JSONArray messages = new JSONArray();
            messages.put(new JSONObject().put("role", "system").put("content", instructions == null ? "" : instructions));
            messages.put(new JSONObject().put("role", "user").put("content", input == null ? "" : input));
            body.put("messages", messages);
            body.put("max_tokens", tokenLimit);
            if (!"none".equals(effort)) body.put("reasoning_effort", effort);
        }

        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(endpoint).openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(90000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Authorization", "Bearer " + apiKey.trim());
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", streaming ? "text/event-stream" : "application/json, text/event-stream");
            connection.setRequestProperty("User-Agent", DEFAULT_USER_AGENT);
            for (Map.Entry<String, String> header : extraHeaders.entrySet()) {
                connection.setRequestProperty(header.getKey(), header.getValue());
            }
            byte[] bytes = body.toString().getBytes(UTF8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = connection.getOutputStream()) { out.write(bytes); }

            int status = connection.getResponseCode();
            InputStream stream = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (stream == null) throw new IllegalStateException("AI 服务未返回响应");
            String contentType = connection.getContentType();
            String text;
            if (contentType != null && contentType.toLowerCase(java.util.Locale.ROOT).contains("text/event-stream")) {
                text = readSse(stream, apiKey, mode, extraHeaders);
            } else {
                String responseBody = readBounded(stream, MAX_SSE_RESPONSE_CHARS);
                if (status < 200 || status >= 300) {
                    String message = errorMessage(responseBody, apiKey, extraHeaders);
                    throw new IllegalStateException("AI API HTTP " + status + (message.isEmpty() ? "" : "：" + message));
                }
                JSONObject response;
                try { response = new JSONObject(responseBody); }
                catch (Exception e) { throw new IllegalStateException("AI API 返回了无效 JSON"); }
                text = "responses".equals(mode) ? responsesText(response) : chatText(response);
            }
            if (status < 200 || status >= 300) throw new IllegalStateException("AI API HTTP " + status + (text.isEmpty() ? "" : "：" + text));
            if (text != null && text.length() > MAX_OUTPUT_CHARS) throw new IllegalStateException("AI 返回内容超过限制");
            if (text == null || text.trim().isEmpty()) throw new IllegalStateException("AI 服务没有返回文本内容");
            return stripFence(text);
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    /** Parse and validate newline-separated custom HTTP headers. */
    public static Map<String, String> parseCustomHeaders(String raw) {
        if (raw == null || raw.trim().isEmpty()) return Collections.emptyMap();
        if (raw.length() > MAX_CUSTOM_HEADERS_CHARS) throw new IllegalArgumentException("自定义请求头总长度最多 8,192 字符");
        String normalized = raw.replace("\r\n", "\n");
        if (normalized.indexOf('\r') >= 0) throw new IllegalArgumentException("自定义请求头换行格式无效");
        LinkedHashMap<String, String> result = new LinkedHashMap<>();
        Set<String> names = new HashSet<>();
        for (String line : normalized.split("\n", -1)) {
            if (line.trim().isEmpty()) continue;
            int colon = line.indexOf(':');
            if (colon <= 0) throw new IllegalArgumentException("每行请求头格式应为 Name: value");
            String name = line.substring(0, colon);
            if (!name.equals(name.trim()) || !HEADER_NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("自定义请求头名称无效");
            }
            String lower = name.toLowerCase(Locale.ROOT);
            if (RESERVED_HEADERS.contains(lower)) throw new IllegalArgumentException("此请求头由应用管理，不能自定义：" + name);
            if (!names.add(lower)) throw new IllegalArgumentException("自定义请求头名称不能重复：" + name);
            String value = line.substring(colon + 1).trim();
            if (value.length() > MAX_HEADER_VALUE_CHARS) throw new IllegalArgumentException("请求头值最多 2,048 字符：" + name);
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if ((Character.isISOControl(c) && c != '\t') || c == 0x7f) throw new IllegalArgumentException("请求头值含控制字符：" + name);
            }
            result.put(name, value);
            if (result.size() > MAX_CUSTOM_HEADERS_COUNT) throw new IllegalArgumentException("自定义请求头最多 24 项");
        }
        return Collections.unmodifiableMap(result);
    }

    public static String endpoint(String baseUrl) { return endpoint(baseUrl, "responses"); }

    public static String endpoint(String baseUrl, String apiMode) {
        if (baseUrl == null || baseUrl.trim().length() > 2048) throw new IllegalArgumentException("API 地址长度无效");
        String mode = normalizeMode(apiMode);
        String value = baseUrl.trim();
        try {
            URI uri = new URI(value);
            if (uri.isOpaque() || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
                throw new IllegalArgumentException("AI API 必须是无凭据的 HTTPS 地址");
            }
        } catch (IllegalArgumentException e) { throw e; }
        catch (Exception e) { throw new IllegalArgumentException("AI API 地址无效"); }
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        if (value.endsWith("/responses")) value = value.substring(0, value.length() - "/responses".length());
        if (value.endsWith("/chat/completions")) value = value.substring(0, value.length() - "/chat/completions".length());
        return value + ("responses".equals(mode) ? "/responses" : "/chat/completions");
    }

    private static String normalizeMode(String value) {
        if (value == null || "responses".equals(value)) return "responses";
        if ("chat_completions".equals(value)) return "chat_completions";
        throw new IllegalArgumentException("AI 接口模式无效");
    }

    private static String normalizeEffort(String value) {
        if (value == null || value.isEmpty() || "none".equals(value)) return "none";
        if ("low".equals(value) || "medium".equals(value) || "high".equals(value)) return value;
        throw new IllegalArgumentException("推理强度无效");
    }

    private static String readSse(InputStream stream, String apiKey, String mode,
                                  Map<String, String> extraHeaders) throws Exception {
        StringBuilder deltas = new StringBuilder();
        StringBuilder errors = new StringBuilder();
        int responseChars = 0;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, UTF8))) {
            String line;
            while ((line = readLineLimited(reader, MAX_SSE_LINE_CHARS)) != null) {
                responseChars += line.length() + 1;
                if (responseChars > MAX_SSE_RESPONSE_CHARS) throw new IllegalStateException("AI 响应超过限制");
                if (!line.startsWith("data:")) continue;
                String data = line.substring(5).trim();
                if (data.isEmpty() || "[DONE]".equals(data)) continue;
                try {
                    JSONObject event = new JSONObject(data);
                    JSONObject error = event.optJSONObject("error");
                    String type = event.optString("type", "");
                    if (error != null || "response.failed".equals(type) || "error".equals(type)) {
                        if (error == null && event.optJSONObject("response") != null) error = event.optJSONObject("response").optJSONObject("error");
                        String message = error == null ? "模型请求失败" : safe(error.optString("message", "模型请求失败"), apiKey, extraHeaders);
                        if (errors.length() + message.length() > 2000) throw new IllegalStateException("AI 错误信息超过限制");
                        errors.append(message);
                        continue;
                    }
                    String delta = "responses".equals(mode) ? responseDelta(event) : chatDelta(event);
                    appendBounded(deltas, delta);
                    if (deltas.length() == 0 && "response.completed".equals(type)) {
                        JSONObject response = event.optJSONObject("response");
                        if (response != null) appendBounded(deltas, responsesText(response));
                    }
                } catch (IllegalStateException e) {
                    throw e;
                } catch (Exception ignored) {
                    // Ignore non-JSON SSE keepalive lines; validate the final result below.
                }
            }
        }
        if (errors.length() > 0) throw new IllegalStateException(errors.toString());
        return deltas.toString();
    }

    private static String responseDelta(JSONObject event) {
        if ("response.output_text.delta".equals(event.optString("type", ""))) return event.optString("delta", "");
        return "";
    }

    private static String chatDelta(JSONObject event) {
        JSONArray choices = event.optJSONArray("choices");
        if (choices == null || choices.length() == 0) return "";
        JSONObject choice = choices.optJSONObject(0);
        JSONObject delta = choice == null ? null : choice.optJSONObject("delta");
        if (delta == null && choice != null) delta = choice.optJSONObject("message");
        return delta == null ? "" : contentText(delta.opt("content"));
    }

    private static String responsesText(JSONObject response) {
        String direct = response.optString("output_text", "");
        if (!direct.isEmpty()) return direct;
        JSONArray output = response.optJSONArray("output");
        if (output == null) return "";
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < output.length(); i++) {
            JSONObject item = output.optJSONObject(i);
            if (item == null) continue;
            JSONArray content = item.optJSONArray("content");
            if (content == null) continue;
            for (int j = 0; j < content.length(); j++) {
                JSONObject part = content.optJSONObject(j);
                if (part == null) continue;
                String type = part.optString("type", "");
                if ("output_text".equals(type) || "text".equals(type)) text.append(part.optString("text", ""));
            }
        }
        return text.toString();
    }

    private static String chatText(JSONObject response) {
        JSONArray choices = response.optJSONArray("choices");
        if (choices == null || choices.length() == 0) return "";
        JSONObject choice = choices.optJSONObject(0);
        JSONObject message = choice == null ? null : choice.optJSONObject("message");
        return message == null ? "" : contentText(message.opt("content"));
    }

    private static String contentText(Object content) {
        if (content instanceof String) return (String) content;
        if (!(content instanceof JSONArray)) return "";
        StringBuilder text = new StringBuilder();
        JSONArray parts = (JSONArray) content;
        for (int i = 0; i < parts.length(); i++) {
            JSONObject part = parts.optJSONObject(i);
            if (part != null) text.append(part.optString("text", ""));
        }
        return text.toString();
    }

    private static void appendBounded(StringBuilder target, String value) {
        if (value == null || value.isEmpty()) return;
        if (target.length() + value.length() > MAX_OUTPUT_CHARS) throw new IllegalStateException("AI 返回内容超过限制");
        target.append(value);
    }

    private static String readBounded(InputStream stream, int maxChars) throws Exception {
        StringBuilder output = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, UTF8))) {
            char[] buffer = new char[4096];
            int count;
            while ((count = reader.read(buffer)) != -1) {
                if (output.length() + count > maxChars) throw new IllegalStateException("AI 响应超过限制");
                output.append(buffer, 0, count);
            }
        }
        return output.toString();
    }

    private static String errorMessage(String body, String apiKey, Map<String, String> extraHeaders) {
        try {
            JSONObject json = new JSONObject(body);
            JSONObject error = json.optJSONObject("error");
            if (error == null) return "";
            return safe(error.optString("message", ""), apiKey, extraHeaders);
        } catch (Exception ignored) { return ""; }
    }

    private static String stripFence(String value) {
        String result = value.trim();
        if (result.startsWith("```")) {
            int first = result.indexOf('\n');
            int last = result.lastIndexOf("```");
            if (first >= 0 && last > first) result = result.substring(first + 1, last).trim();
        }
        return result;
    }

    private static String readLineLimited(BufferedReader reader, int maxChars) throws java.io.IOException {
        StringBuilder line = new StringBuilder();
        boolean readAny = false;
        int value;
        while ((value = reader.read()) != -1) {
            readAny = true;
            if (value == '\n') break;
            if (value == '\r') continue;
            if (line.length() >= maxChars) throw new IllegalStateException("AI SSE 单行超过限制");
            line.append((char) value);
        }
        return !readAny && line.length() == 0 ? null : line.toString();
    }

    private static String safe(String value, String secret, Map<String, String> extraHeaders) {
        String text = value == null ? "模型请求失败" : value;
        if (secret != null && !secret.isEmpty()) text = text.replace(secret, "[密钥已隐藏]");
        if (extraHeaders != null) {
            for (String headerValue : extraHeaders.values()) {
                if (headerValue != null && !headerValue.isEmpty()) text = text.replace(headerValue, "[请求头值已隐藏]");
            }
        }
        String redacted = text.replaceAll("(?i)bearer\\s+[^\\s,;]+", "Bearer [密钥已隐藏]");
        return redacted.length() <= 360 ? redacted : redacted.substring(0, 360);
    }
}
