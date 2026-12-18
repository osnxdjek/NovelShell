package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.URL;
import java.nio.charset.Charset;
import java.security.Principal;
import java.security.cert.Certificate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

import javax.net.ssl.HttpsURLConnection;

/** No live websites, Android runtime, JUnit, credentials, DNS, or external test service is needed. */
public final class HtmlEngineTest {
    private static int assertions;
    private static final String PAGE = "https://novel.example/book/chapter/1";

    private interface Checked { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        chaptersAndPreviews();
        relativeCatalogScope();
        catalogNavigationAndSafety();
        catalogRulesAndV1();
        boundsAndSelectors();
        charsetAndResponses();
        redirectsAndAllowlist();
        concurrentCancellation();
        System.out.println("HTML engine tests passed (" + assertions + " assertions; all HTTP transports offline)");
    }

    private static JSONObject profile() throws Exception {
        JSONObject p = new JSONObject();
        p.put("schema_version", 2);
        p.put("site", new JSONObject().put("name", "测试站").put("home_url", "https://novel.example/")
                .put("allowed_origins", new JSONArray().put("https://novel.example")));
        p.put("book", new JSONObject().put("title", "h2.book").put("author", ".author")
                .put("description", ".intro").put("catalog_url", "a.catalog"));
        p.put("catalog", new JSONObject().put("container", ".list").put("item", "a")
                .put("title", "a").put("url", "a").put("next_page", ""));
        p.put("chapter", new JSONObject().put("title", "h1").put("content", "#content")
                .put("paragraph", "").put("previous", "a.previous").put("next", "a.next")
                .put("exclude", new JSONArray().put(".ad").put(".navigation")));
        p.put("sample", new JSONObject().put("page_url", PAGE).put("page_type", "chapter"));
        p.put("download", new JSONObject().put("enabled", true).put("catalog_url", "a.download-catalog")
                .put("max_catalog_pages", 5).put("max_chapters", 500));
        return p;
    }

    private static JSONObject access() throws Exception {
        return new JSONObject().put("site", new JSONObject().put("allowed_origins", new JSONArray().put("https://novel.example")));
    }

    private static void chaptersAndPreviews() throws Exception {
        JSONObject p = profile();
        String html = "<base href='https://evil.example/'><h1>第&#x4e00;章 &amp; 开始</h1>"
                + "<div id=content>第一行<br>第二行<div>第三行 &copy; &nbsp; &#x1F600;</div>"
                + "<div class=ad>删除广告<p>广告段</div><script>window.bad='<p>伪造正文</p>'</script>"
                + "<style>.ad{display:none}</style><div class=navigation><a href='/previous'>导航删除</a></div>尾声</div>"
                + "<a class=previous href='../0#top'>上章</a><a class=next href='javascript:alert(1)'>下章</a>"
                + "<a class=catalog href='/catalog'>目录</a>";
        JSONObject result = HtmlProfileExtractor.chapter(html, PAGE, p);
        eq("第一章 & 开始", result.getString("title"));
        eq("第一行\n第二行\n第三行 © 😀\n尾声", result.getString("content"));
        eq("https://novel.example/book/0", result.getString("previous"));
        eq("", result.getString("next"));
        eq("https://novel.example/catalog", result.getString("catalog_url"));
        JSONObject preview = SafeHtmlPreview.preview(html, p);
        eq(result.getString("content"), preview.getString("content"));
        eq(4, preview.getJSONArray("paragraphs").length());

        p.getJSONObject("chapter").put("paragraph", "#content p");
        String implicit = "<h1>章</h1><div id=content><p>第一段<p>第二段 &lt;安全&gt;<p class=ad>不要<p>第三段</div>";
        eq("第一段\n第二段 <安全>\n第三段", HtmlProfileExtractor.chapter(implicit, PAGE, p).getString("content"));
        p.getJSONObject("chapter").put("paragraph", "").put("exclude", new JSONArray().put("#content").put(".ad"));
        eq("保留\n正文", HtmlProfileExtractor.chapter("<h1>章</h1><div id=content>保留<br>正文<span class=ad>广告</span></div>", PAGE, p).getString("content"));
        rejects(() -> HtmlProfileExtractor.chapter("<h1>甲</h1><h1>乙</h1><div id=content>文</div>", PAGE, p));
        rejects(() -> HtmlProfileExtractor.chapter("<h1>章</h1><div id=content>文</div><div id=content>重复</div>", PAGE, p));
        rejects(() -> HtmlProfileExtractor.chapter("<script><h1>伪标题</h1><div id=content>伪正文</div></script>", PAGE, p));
    }

    private static void relativeCatalogScope() throws Exception {
        JSONObject p = profile();
        String html = "<a href='/outside'>页外链接</a><section class=list>"
                + "<a href='../1#top'>第一章</a><a href='../1#other'>重复第一章</a>"
                + "<a href='../2'>第二章 &amp; 结尾</a><div class=list><a href='../3'>第三章</a></div></section>";
        JSONArray entries = HtmlProfileExtractor.catalog(html, PAGE, p).getJSONArray("items");
        eq(3, entries.length());
        eq("第一章", entries.getJSONObject(0).getString("name"));
        eq("https://novel.example/book/1", entries.getJSONObject(0).getString("url"));
        eq("第二章 & 结尾", entries.getJSONObject(1).getString("name"));
        p.getJSONObject("catalog").put("title", ".list a");
        // .list is outside each a item, so it must not escape the item scope to obtain a title.
        eq(0, HtmlProfileExtractor.catalog(html, PAGE, p).getJSONArray("items").length());
        p.getJSONObject("catalog").put("container", "").put("item", "a.chapter").put("title", "a.chapter").put("url", "a.chapter");
        eq(1, HtmlProfileExtractor.catalog("<a class=chapter href='/c'>self 匹配</a>", PAGE, p).getJSONArray("items").length());
    }

    private static void catalogNavigationAndSafety() throws Exception {
        JSONObject p = profile();
        String html = "<h2 class=book>小说</h2><i class=author>作者</i><div class=intro>简介</div>"
                + "<div class=list><a href='/c1'>一</a><a href='https://evil.example/c'>外链</a>"
                + "<a href='http://novel.example/c'>明文</a><a href='https://u:p@novel.example/c'>凭据</a>"
                + "<a href='javascript:alert(1)'>脚本</a><a href='#top'>锚点</a>"
                + "<script><a href='/fake'>不可见假章节</a></script></div><a class=next href='/catalog?p=2'>下页</a>";
        JSONObject result = HtmlProfileExtractor.catalog(html, PAGE, p);
        eq("小说", result.getString("title")); eq("作者", result.getString("author")); eq("简介", result.getString("intro"));
        eq(1, result.getJSONArray("items").length()); eq(4, result.getInt("rejected_links"));
        eq("", result.getString("next_page")); // No selector means no inferred pagination.
        p.getJSONObject("catalog").put("next_page", "a.next");
        eq("https://novel.example/catalog?p=2", HtmlProfileExtractor.catalog(html, PAGE, p).getString("next_page"));
        rejects(() -> HtmlProfileExtractor.catalog(html.replace("href='/catalog?p=2'", "href='https://evil.example/p2'"), PAGE, p));
        eq("", HtmlProfileExtractor.catalog("<div class=list></div>", PAGE, p).getString("next_page"));
        rejects(() -> HtmlProfileExtractor.catalog(html, "https://evil.example/", p));
    }

    private static void catalogRulesAndV1() throws Exception {
        JSONObject p = profile();
        String html = "<a class=download-catalog href='/download-list'>新目录</a><a class=catalog href='/legacy-list'>旧目录</a>";
        eq("https://novel.example/download-list", HtmlProfileExtractor.catalogUrl(html, PAGE, p));
        eq("https://novel.example/legacy-list", HtmlProfileExtractor.catalogUrl("<a class=catalog href='/legacy-list'>目录</a>", PAGE, p));
        String detailHtml = "<a href='./all.html'>查看更多章节&gt;&gt;</a>";
        eq("https://novel.example/book/all.html", HtmlProfileExtractor.catalogUrl(
                detailHtml, "https://novel.example/book/detail.html", p));
        eq("", HtmlProfileExtractor.catalogUrl(
                "<a href='/recommendation'>章节目录推荐阅读</a>", "https://novel.example/book/detail.html", p));
        String fragmentCatalog = "<div class=list><dd><a href='#footer'>↓↓↓ 直达页面底部</a></dd>"
                + "<dd><a href='/book/1.html'>第一章</a></dd></div>";
        JSONObject fragmentResult = HtmlProfileExtractor.catalog(
                fragmentCatalog, "https://novel.example/book/all.html", p);
        eq(1, fragmentResult.getJSONArray("items").length());
        eq(0, fragmentResult.getInt("rejected_links"));
        rejects(() -> HtmlProfileExtractor.catalogUrl(
                "<a href='https://evil.example/all'>查看更多章节</a>", PAGE, p));
        p.remove("download"); p.put("schema_version", 1);
        eq("https://novel.example/legacy-list", HtmlProfileExtractor.catalogUrl(html, PAGE, p));
        eq("文\n章", HtmlProfileExtractor.chapter("<h1>题</h1><div id=content>文<br>章</div>", PAGE, p).getString("content"));
        rejects(() -> HtmlProfileExtractor.catalogUrl("<a class=catalog href='https://evil.example/'>目录</a>", PAGE, p));
        eq("", HtmlProfileExtractor.catalogUrl("<p>没有目录</p>", PAGE, p));
        // v1 permits catalog-page samples; v2 intentionally requires a chapter sample.
        p.put("schema_version", 1);
        p.getJSONObject("sample").put("page_type", "catalog");
        JSONObject preview = SafeHtmlPreview.preview("<div class=list><a href='/one'>章一</a><a href='/one'>重复</a></div>", p);
        eq(1, preview.getInt("item_count")); eq("章一", preview.getJSONArray("items").getJSONObject(0).getString("title"));
    }

    private static void boundsAndSelectors() throws Exception {
        JSONObject p = profile();
        rejects(() -> HtmlProfileExtractor.chapter("<h1>" + repeat("题", 2001) + "</h1><div id=content>文</div>", PAGE, p));
        rejects(() -> HtmlProfileExtractor.chapter("<h1>题</h1><div id=content>" + repeat("文", 300001) + "</div>", PAGE, p));
        rejects(() -> HtmlProfileExtractor.chapter("<h1>题</h1>" + repeat("<div>", 130) + "<div id=content>文</div>" + repeat("</div>", 130), PAGE, p));
        rejects(() -> HtmlProfileExtractor.catalog("<div class=list>" + repeat("<a href='/one'>一</a>", 20001) + "</div>", PAGE, p));
        rejects(() -> HtmlProfileExtractor.chapter(repeat("x", 2000001), PAGE, p));
        rejects(() -> SafeHtmlPreview.preview(repeat("x", 240001), p));
        p.getJSONObject("chapter").put("content", "div:has(script)");
        rejects(() -> HtmlProfileExtractor.chapter("<h1>题</h1><div>文</div>", PAGE, p));
    }

    private static void charsetAndResponses() throws Exception {
        String chinese = "<h1>中文</h1><div id=content>龙龘汉字 &amp; 文本</div>";
        eq(chinese, SiteHttpClient.decodeHtml(chinese.getBytes("GBK"), "text/html; charset=gb2312"));
        String meta = "<meta charset=GB2312>" + chinese;
        eq(meta, SiteHttpClient.decodeHtml(meta.getBytes("GBK"), null));
        String legacy = "<meta http-equiv='Content-Type' content='text/html; charset=gbk'>" + chinese;
        eq(legacy, SiteHttpClient.decodeHtml(legacy.getBytes("GBK"), "text/html"));
        byte[] utf = chinese.getBytes("UTF-8"); byte[] bom = new byte[utf.length + 3];
        bom[0] = (byte) 239; bom[1] = (byte) 187; bom[2] = (byte) 191; System.arraycopy(utf, 0, bom, 3, utf.length);
        eq(chinese, SiteHttpClient.decodeHtml(bom, "text/html; charset=GBK"));
        eq(chinese, SiteHttpClient.decodeHtml(utf, "text/html; charset=invalid-test-charset"));
        eq(chinese, client(new Fake(PAGE, 200, chinese.getBytes("GBK")).type("text/html; charset=GBK")).fetch(PAGE, access()).html);
        ByteArrayOutputStream zipped = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(zipped)) { gzip.write(utf); }
        Fake compressed = new Fake(PAGE, 200, zipped.toByteArray()); compressed.encoding = "gzip";
        eq(chinese, client(compressed).fetch(PAGE, access()).html);
        rejects(() -> client(new Fake(PAGE, 200, new byte[2000001])).fetch(PAGE, access()));
        Fake declared = new Fake(PAGE, 200, utf); declared.length = 2000001;
        rejects(() -> client(declared).fetch(PAGE, access()));
        rejects(() -> client(new Fake(PAGE, 200, utf).type("application/json")).fetch(PAGE, access()));
        rejects(() -> client(new Fake(PAGE, 403, utf)).fetch(PAGE, access()));
        rejects(() -> client(new Fake(PAGE, 200, new byte[0])).fetch(PAGE, access()));
        Fake request = new Fake(PAGE, 200, utf); client(request).fetch(PAGE, access());
        eq("", request.getRequestProperty("Cookie")); eq("", request.getRequestProperty("Authorization"));
        eq(false, request.getInstanceFollowRedirects());
        eq(true, request.disconnected);
        CookieHandler previous = CookieHandler.getDefault();
        try {
            CookieHandler.setDefault(new CookieManager());
            rejects(() -> client(new Fake(PAGE, 200, utf)).fetch(PAGE, access()));
        } finally { CookieHandler.setDefault(previous); }
    }

    private static void redirectsAndAllowlist() throws Exception {
        JSONObject p = access();
        Map<String, Fake> map = new HashMap<>();
        Fake first = new Fake(PAGE, 302, new byte[0]); first.location = "../two";
        Fake second = new Fake("https://novel.example/book/two", 200, "<h1>成功</h1>".getBytes("UTF-8"));
        map.put(PAGE, first); map.put(second.getURL().toString(), second);
        List<String> opened = new ArrayList<>();
        SiteHttpClient c = new SiteHttpClient(url -> { opened.add(url.toString()); Fake f = map.get(url.toString()); if (f == null) throw new IOException("unexpected URL"); return f; });
        eq(second.getURL().toString(), c.fetch(PAGE, p).url); eq(2, opened.size()); eq(true, first.disconnected);
        first.location = "https://evil.example/steal"; opened.clear();
        rejects(() -> c.fetch(PAGE, p)); eq(1, opened.size());
        first.location = "http://novel.example/plain"; rejects(() -> c.fetch(PAGE, p));
        first.location = "https://user:pass@novel.example/private"; rejects(() -> c.fetch(PAGE, p));
        first.location = PAGE; rejects(() -> c.fetch(PAGE, p));
        first.location = null; rejects(() -> c.fetch(PAGE, p));
        rejects(() -> c.fetch("https://novel.example.evil.example/", p));
        rejects(() -> c.fetch("https://novel.example:444/", p));
        List<String> chain = new ArrayList<>();
        SiteHttpClient looping = new SiteHttpClient(url -> {
            chain.add(url.toString()); Fake f = new Fake(url.toString(), 302, new byte[0]);
            f.location = "/redirect" + chain.size(); return f;
        });
        rejects(() -> looping.fetch(PAGE, p)); eq(4, chain.size());
        p.getJSONObject("site").getJSONArray("allowed_origins").put("https://mirror.example");
        Fake mirrored = new Fake("https://mirror.example/chapter", 200, "<p>mirror</p>".getBytes("UTF-8"));
        first.location = mirrored.getURL().toString(); map.put(first.location, mirrored);
        eq(first.location, c.fetch(PAGE, p).url);
    }

    private static void concurrentCancellation() throws Exception {
        CountDownLatch entered = new CountDownLatch(2);
        Fake a = new Fake("https://novel.example/a", 200, new byte[0]); a.blocking = new Blocking(entered);
        Fake b = new Fake("https://novel.example/b", 200, new byte[0]); b.blocking = new Blocking(entered);
        SiteHttpClient client = new SiteHttpClient(url -> url.getPath().equals("/a") ? a : b);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            JSONObject allowed = access();
            Future<Boolean> one = workers.submit(() -> failsFetch(client, a.getURL().toString(), allowed));
            Future<Boolean> two = workers.submit(() -> failsFetch(client, b.getURL().toString(), allowed));
            check(entered.await(3, TimeUnit.SECONDS), "both concurrent requests entered read");
            client.cancel(); client.cancel();
            eq(true, one.get(3, TimeUnit.SECONDS)); eq(true, two.get(3, TimeUnit.SECONDS));
            eq(true, a.disconnected); eq(true, b.disconnected);
            rejects(() -> client.fetch(PAGE, allowed));
        } finally { client.cancel(); workers.shutdownNow(); }
    }

    private static boolean failsFetch(SiteHttpClient client, String url, JSONObject allowed) {
        try { client.fetch(url, allowed); return false; } catch (IOException expected) { return true; }
    }

    private static SiteHttpClient client(Fake fake) { return new SiteHttpClient(url -> fake); }

    private static final class Blocking extends InputStream {
        final CountDownLatch entered;
        final CountDownLatch released = new CountDownLatch(1);
        Blocking(CountDownLatch entered) { this.entered = entered; }
        @Override public int read() throws IOException {
            entered.countDown();
            try { if (!released.await(5, TimeUnit.SECONDS)) throw new IOException("cancellation did not unblock read"); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("interrupted"); }
            throw new IOException("disconnected");
        }
    }

    private static final class Fake extends HttpsURLConnection {
        final int status;
        final byte[] body;
        String type = "text/html; charset=UTF-8";
        String location;
        String encoding;
        int length = -1;
        volatile boolean disconnected;
        Blocking blocking;
        Fake(String url, int status, byte[] body) throws IOException { super(new URL(url)); this.status = status; this.body = body; }
        Fake type(String value) { type = value; return this; }
        @Override public void connect() { }
        @Override public boolean usingProxy() { return false; }
        @Override public void disconnect() { disconnected = true; if (blocking != null) blocking.released.countDown(); }
        @Override public int getResponseCode() { return status; }
        @Override public InputStream getInputStream() { return blocking == null ? new ByteArrayInputStream(body) : blocking; }
        @Override public int getContentLength() { return length; }
        @Override public String getContentType() { return type; }
        @Override public String getContentEncoding() { return encoding; }
        @Override public String getHeaderField(String key) { return "Location".equalsIgnoreCase(key) ? location : null; }
        @Override public String getCipherSuite() { return "offline-test"; }
        @Override public Certificate[] getLocalCertificates() { return null; }
        @Override public Certificate[] getServerCertificates() { return new Certificate[0]; }
        @Override public Principal getPeerPrincipal() { return null; }
        @Override public Principal getLocalPrincipal() { return null; }
    }

    private static String repeat(String value, int times) { StringBuilder b = new StringBuilder(); for (int i = 0; i < times; i++) b.append(value); return b.toString(); }
    private static void rejects(Checked operation) throws Exception {
        try { operation.run(); } catch (IllegalArgumentException | IOException expected) { assertions++; return; }
        throw new AssertionError("Expected a validation/IO refusal");
    }
    private static void eq(Object expected, Object actual) { check(expected.equals(actual), "expected <" + expected + "> but was <" + actual + ">"); }
    private static void check(boolean value, String message) { assertions++; if (!value) throw new AssertionError(message); }
}
