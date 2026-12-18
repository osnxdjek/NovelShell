package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.CookieHandler;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import javax.net.ssl.HttpsURLConnection;

/** Small anonymous HTTPS session. Never shares WebView cookies, API credentials or caller-supplied headers. */
public final class SiteHttpClient {
    public static final int MAX_HTML_BYTES = 2000000;
    public static final int MAX_REDIRECTS = 3;
    private static final Pattern CHARSET = Pattern.compile("(?i)charset\\s*=\\s*['\"]?([^;'\"\\s]+)");
    private final Object lock = new Object();
    private final Set<HttpsURLConnection> active = Collections.newSetFromMap(new IdentityHashMap<HttpsURLConnection, Boolean>());
    private final ConnectionFactory factory;
    private volatile boolean cancelled;

    public static final class Page {
        public final String url;
        public final String html;
        public Page(String url, String html) { this.url = url; this.html = html; }
    }

    /** Package-local transport seam for deterministic offline tests; production always uses platform TLS. */
    interface ConnectionFactory { HttpsURLConnection open(URL url) throws IOException; }

    public SiteHttpClient() {
        this(new ConnectionFactory() {
            @Override public HttpsURLConnection open(URL url) throws IOException {
                URLConnection connection = url.openConnection();
                if (!(connection instanceof HttpsURLConnection)) throw new IOException("只允许 HTTPS 连接");
                return (HttpsURLConnection) connection;
            }
        });
    }

    SiteHttpClient(ConnectionFactory factory) {
        if (factory == null) throw new IllegalArgumentException("ConnectionFactory 不能为空");
        this.factory = factory;
    }

    /** Only site.allowed_origins is required: sample collection may run before a full profile exists. */
    public Page fetch(String requestedUrl, JSONObject profile) throws IOException {
        JSONObject access = accessSnapshot(profile);
        String current = allowed(requestedUrl, access);
        Set<String> visited = new LinkedHashSet<>();
        for (int redirects = 0; ; redirects++) {
            checkCancelled();
            if (!visited.add(current)) throw new IOException("页面发生循环重定向");
            // HttpURLConnection's global cookie handler can implicitly attach/save browser state.
            // Refuse it instead of changing process-global state or silently sharing a login session.
            if (CookieHandler.getDefault() != null) throw new IOException("匿名站点获取不允许使用全局 CookieHandler");
            HttpsURLConnection connection = factory.open(new URL(current));
            synchronized (lock) {
                if (cancelled) { connection.disconnect(); throw cancelled(); }
                active.add(connection);
            }
            try {
                connection.setConnectTimeout(12000);
                connection.setReadTimeout(15000);
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setRequestMethod("GET");
                connection.setRequestProperty("Accept", "text/html,application/xhtml+xml;q=0.9");
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("User-Agent", "NovelShell/1.0 (Android; anonymous HTML reader)");
                connection.setRequestProperty("Cookie", "");
                connection.setRequestProperty("Cookie2", "");
                connection.setRequestProperty("Authorization", "");
                connection.setRequestProperty("Proxy-Authorization", "");
                checkCancelled();
                int status = connection.getResponseCode();
                checkCancelled();
                if (isRedirect(status)) {
                    if (redirects >= MAX_REDIRECTS) throw new IOException("页面重定向次数超过 3 次");
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.trim().isEmpty()) throw new IOException("HTTPS 重定向缺少 Location");
                    try { current = allowed(new URI(current).resolve(new URI(location.trim())).toString(), access); }
                    catch (IOException unsafe) { throw unsafe; }
                    catch (Exception invalid) { throw new IOException("重定向 URL 无效"); }
                    continue;
                }
                if (status < 200 || status >= 300) throw new IOException("页面返回 HTTP " + status);
                if (connection.getContentLength() > MAX_HTML_BYTES) throw new IOException("页面响应超过 2 MB");
                String contentType = connection.getContentType();
                if (contentType != null && !contentType.trim().isEmpty()) {
                    String mime = contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
                    if (!"text/html".equals(mime) && !"application/xhtml+xml".equals(mime)) {
                        throw new IOException("目标响应不是 HTML 页面");
                    }
                }
                byte[] bytes;
                try (InputStream input = connection.getInputStream()) {
                    bytes = readBody(input, connection.getContentEncoding());
                }
                checkCancelled();
                String html = decodeHtml(bytes, contentType);
                if (html.trim().isEmpty()) throw new IOException("页面 HTML 为空");
                if (html.length() > HtmlProfileExtractor.MAX_HTML_CHARS) throw new IOException("HTML 超过 2,000,000 字符");
                checkCancelled();
                return new Page(current, html);
            } finally {
                synchronized (lock) { active.remove(connection); }
                connection.disconnect();
            }
        }
    }

    /** Permanently cancel this session, disconnecting every concurrent request (including redirects). */
    public void cancel() {
        List<HttpsURLConnection> connections;
        synchronized (lock) {
            cancelled = true;
            connections = new ArrayList<>(active);
        }
        for (HttpsURLConnection connection : connections) {
            try { connection.disconnect(); } catch (RuntimeException ignored) { }
        }
    }

    private static JSONObject accessSnapshot(JSONObject profile) throws IOException {
        JSONObject site = profile == null ? null : profile.optJSONObject("site");
        JSONArray origins = site == null ? null : site.optJSONArray("allowed_origins");
        if (origins == null || origins.length() < 1 || origins.length() > 8) throw new IOException("缺少 HTTPS origin 授权列表");
        try {
            JSONArray copy = new JSONArray();
            for (int i = 0; i < origins.length(); i++) {
                Object value = origins.opt(i);
                if (!(value instanceof String)) throw new IOException("授权 origin 必须是字符串");
                String origin = (String) value;
                if (!origin.equals(SiteProfileValidator.originOf(origin))) throw new IOException("授权列表必须为规范 HTTPS origins");
                copy.put(origin);
            }
            JSONObject frozenSite = new JSONObject();
            frozenSite.put("allowed_origins", copy);
            JSONObject snapshot = new JSONObject();
            snapshot.put("site", frozenSite);
            return snapshot;
        } catch (IOException invalid) { throw invalid; }
        catch (Exception invalid) { throw new IOException("无法读取 HTTPS origin 授权列表"); }
    }

    private static String allowed(String value, JSONObject profile) throws IOException {
        try { return HtmlProfileExtractor.requireAllowedUrl(value, profile); }
        catch (IllegalArgumentException unsafe) { throw new IOException("已阻止非授权 HTTPS URL"); }
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    private void checkCancelled() throws InterruptedIOException {
        if (cancelled || Thread.currentThread().isInterrupted()) throw cancelled();
    }

    private static InterruptedIOException cancelled() { return new InterruptedIOException("站点获取已取消"); }

    private byte[] readBody(InputStream raw, String encoding) throws IOException {
        InputStream limited = new FilterInputStream(raw) {
            private int count;
            @Override public int read() throws IOException {
                checkCancelled();
                int value = in.read();
                if (value >= 0 && ++count > MAX_HTML_BYTES) throw new IOException("页面响应超过 2 MB");
                return value;
            }
            @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                checkCancelled();
                int read = in.read(buffer, offset, Math.min(length, MAX_HTML_BYTES - count + 1));
                if (read > 0) {
                    count += read;
                    if (count > MAX_HTML_BYTES) throw new IOException("页面响应超过 2 MB");
                }
                return read;
            }
        };
        InputStream decoded = limited;
        if (encoding != null && !encoding.trim().isEmpty() && !"identity".equalsIgnoreCase(encoding.trim())) {
            if (!"gzip".equalsIgnoreCase(encoding.trim())) throw new IOException("不支持的 HTTP 内容编码");
            decoded = new GZIPInputStream(limited);
        }
        try (InputStream input = decoded; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkCancelled();
                if (output.size() + count > MAX_HTML_BYTES) throw new IOException("HTML 解压后超过 2 MB");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    /** BOM wins, then HTTP charset, then the HTML meta declaration; GB2312 is decoded with its GBK superset. */
    static String decodeHtml(byte[] bytes, String contentType) throws IOException {
        int skip = 0;
        Charset charset = null;
        if (bytes.length >= 3 && (bytes[0] & 255) == 239 && (bytes[1] & 255) == 187 && (bytes[2] & 255) == 191) {
            charset = Charset.forName("UTF-8"); skip = 3;
        } else if (bytes.length >= 2 && (bytes[0] & 255) == 255 && (bytes[1] & 255) == 254) {
            charset = Charset.forName("UTF-16LE"); skip = 2;
        } else if (bytes.length >= 2 && (bytes[0] & 255) == 254 && (bytes[1] & 255) == 255) {
            charset = Charset.forName("UTF-16BE"); skip = 2;
        }
        if (charset == null) charset = charsetIn(contentType);
        if (charset == null) {
            String prefix = new String(bytes, 0, Math.min(bytes.length, 8192), Charset.forName("ISO-8859-1"));
            for (Element meta : Jsoup.parse(prefix).select("meta[charset],meta[http-equiv]")) {
                String value = meta.attr("charset");
                if (!value.isEmpty()) charset = namedCharset(value);
                if (charset == null && "content-type".equalsIgnoreCase(meta.attr("http-equiv"))) charset = charsetIn(meta.attr("content"));
                if (charset != null) break;
            }
        }
        if (charset == null) charset = Charset.forName("UTF-8");
        return new String(bytes, skip, bytes.length - skip, charset);
    }

    private static Charset charsetIn(String declaration) {
        if (declaration == null) return null;
        Matcher matcher = CHARSET.matcher(declaration);
        return matcher.find() ? namedCharset(matcher.group(1)) : null;
    }

    private static Charset namedCharset(String value) {
        if (value == null || value.length() > 80) return null;
        String name = value.trim();
        if ("gb2312".equalsIgnoreCase(name) || "gbk".equalsIgnoreCase(name)
                || "x-gbk".equalsIgnoreCase(name) || "windows-936".equalsIgnoreCase(name)) name = "GBK";
        try { return Charset.forName(name); } catch (Exception unsupported) { return null; }
    }
}
