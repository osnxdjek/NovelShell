package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.NodeTraversor;
import org.jsoup.select.NodeVisitor;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Data-only, bounded HTML extraction shared by previews, reading and downloads. */
public final class HtmlProfileExtractor {
    public static final int MAX_HTML_CHARS = 2000000;
    public static final int MAX_CONTENT_CHARS = 300000;
    public static final int MAX_TITLE_CHARS = 2000;
    public static final int MAX_CATALOG_ITEMS = 20000;
    private static final int MAX_NODES = 120000;
    private static final int MAX_DEPTH = 128;

    private HtmlProfileExtractor() {}

    /** Items are relative to their container, and title/url are relative to each item (including itself). */
    public static JSONObject catalog(String html, String pageUrl, JSONObject profile) throws Exception {
        Document document = parse(html, pageUrl, profile);
        JSONObject rules = profile.getJSONObject("catalog");
        JSONObject book = profile.getJSONObject("book");
        JSONObject result = new JSONObject();
        result.put("title", field(document, book.optString("title"), MAX_TITLE_CHARS));
        result.put("author", field(document, book.optString("author"), MAX_TITLE_CHARS));
        result.put("intro", field(document, book.optString("description"), MAX_CONTENT_CHARS));
        JSONArray items = new JSONArray();
        Set<Element> matches = new LinkedHashSet<>();
        String container = rules.optString("container");
        if (container.isEmpty()) {
            matches.addAll(select(document, rules.optString("item")));
        } else {
            for (Element scope : select(document, container)) {
                matches.addAll(select(scope, rules.optString("item")));
                if (matches.size() > MAX_CATALOG_ITEMS) throw problem("每页目录条目超过 20,000");
            }
        }
        if (matches.size() > MAX_CATALOG_ITEMS) throw problem("每页目录条目超过 20,000");
        Set<String> seen = new LinkedHashSet<>();
        int rejected = 0;
        for (Element item : matches) {
            String name = field(item, rules.optString("title"), MAX_TITLE_CHARS);
            Element link = first(item, rules.optString("url"));
            String href = link == null ? "" : link.attr("href").trim();
            if (href.isEmpty()) continue;
            // In-page navigation anchors (for example xdianding's "jump to bottom") are not chapters.
            if (href.startsWith("#")) continue;
            String url;
            try { url = resolveAllowedUrl(pageUrl, href, profile); }
            catch (IllegalArgumentException unsafe) { rejected++; continue; }
            if (!name.isEmpty() && seen.add(url)) {
                JSONObject entry = new JSONObject();
                entry.put("name", name);
                entry.put("url", url);
                items.put(entry);
            }
        }
        result.put("items", items);
        // A selected but forbidden pagination URL must never masquerade as the last page.
        result.put("next_page", link(document, rules.optString("next_page"), pageUrl, profile, true));
        result.put("rejected_links", rejected);
        return result;
    }

    /** Title and content must each match exactly one element; an empty paragraph rule uses the whole body. */
    public static JSONObject chapter(String html, String pageUrl, JSONObject profile) throws Exception {
        Document document = parse(html, pageUrl, profile);
        JSONObject rules = profile.getJSONObject("chapter");
        Element title = exactlyOne(document, rules.optString("title"), "chapter.title");
        String titleText = text(title, MAX_TITLE_CHARS);
        if (titleText.isEmpty()) throw problem("chapter.title selector 未提取到文本");
        Element original = exactlyOne(document, rules.optString("content"), "chapter.content");
        Element content = original.clone();
        JSONArray exclusions = rules.getJSONArray("exclude");
        for (int i = 0; i < exclusions.length(); i++) {
            for (Element excluded : select(content, exclusions.getString(i))) {
                // Excluding a generic div/.content must not delete the body root itself.
                if (excluded != content) excluded.remove();
            }
        }
        String paragraph = rules.optString("paragraph");
        String body;
        if (paragraph.isEmpty()) {
            body = text(content, MAX_CONTENT_CHARS);
        } else {
            StringBuilder joined = new StringBuilder();
            Set<Element> selected = new LinkedHashSet<>(select(content, paragraph));
            for (Element element : selected) {
                boolean nested = false;
                for (Element ancestor = element.parent(); ancestor != null; ancestor = ancestor.parent()) {
                    if (selected.contains(ancestor)) { nested = true; break; }
                    if (ancestor == content) break;
                }
                if (nested) continue;
                String value = text(element, MAX_CONTENT_CHARS);
                if (!value.isEmpty()) {
                    if (joined.length() > 0) joined.append('\n');
                    joined.append(value);
                    checkLength(joined.length(), MAX_CONTENT_CHARS, "正文");
                }
            }
            body = joined.toString();
        }
        if (body.isEmpty()) throw problem("正文 selector 没有提取到文本");
        JSONObject result = new JSONObject();
        result.put("title", titleText);
        result.put("content", body);
        result.put("previous", link(document, rules.optString("previous"), pageUrl, profile, false));
        result.put("next", link(document, rules.optString("next"), pageUrl, profile, false));
        result.put("catalog_url", catalogLink(document, pageUrl, profile));
        return result;
    }

    /** Read href from the page-relative download rule first, then the v1 book rule; never guess a URL. */
    public static String catalogUrl(String html, String pageUrl, JSONObject profile) throws Exception {
        return catalogLink(parse(html, pageUrl, profile), pageUrl, profile);
    }

    static JSONObject book(String html, String pageUrl, JSONObject profile) throws Exception {
        Document document = parse(html, pageUrl, profile);
        JSONObject rules = profile.getJSONObject("book");
        String title = field(document, rules.optString("title"), MAX_TITLE_CHARS);
        if (title.isEmpty()) throw problem("book.title selector 未提取到文本");
        JSONObject result = new JSONObject();
        result.put("title", title);
        result.put("author", field(document, rules.optString("author"), MAX_TITLE_CHARS));
        result.put("description", field(document, rules.optString("description"), MAX_CONTENT_CHARS));
        result.put("catalog_url", catalogLink(document, pageUrl, profile));
        return result;
    }

    private static String catalogLink(Document document, String pageUrl, JSONObject profile) throws Exception {
        JSONObject download = profile.optJSONObject("download");
        if (download != null) {
            String selected = link(document, download.optString("catalog_url"), pageUrl, profile, true);
            if (!selected.isEmpty()) return selected;
        }
        String selected = link(document, profile.getJSONObject("book").optString("catalog_url"), pageUrl, profile, true);
        if (!selected.isEmpty()) return selected;
        return explicitCatalogLink(document, pageUrl, profile);
    }

    /** Fallback for common detail-page "all/more chapters" links when older profiles lack that selector. */
    private static String explicitCatalogLink(Document document, String pageUrl, JSONObject profile) {
        for (Element anchor : document.select("a[href]")) {
            String label = text(anchor, 200).replaceAll("\\s+", "")
                    .replaceAll("[>»›→]+$", "").trim();
            if (!("查看更多章节".equals(label) || "更多章节".equals(label)
                    || "查看全部章节".equals(label) || "全部章节".equals(label)
                    || "查看完整目录".equals(label) || "完整目录".equals(label)
                    || "查看全部目录".equals(label) || "全部目录".equals(label)
                    || "章节目录".equals(label))) continue;
            String href = anchor.attr("href").trim();
            if (href.isEmpty() || href.startsWith("#")) continue;
            return resolveAllowedUrl(pageUrl, href, profile);
        }
        return "";
    }

    /** Validate and canonicalize an exact-allowlist HTTPS URL, dropping fragments for stable de-duplication. */
    public static String requireAllowedUrl(String value, JSONObject profile) {
        if (!SiteProfileValidator.isAllowedUrl(profile, value)) throw problem("已阻止非授权 HTTPS URL");
        for (int i = 0; i < value.length(); i++) {
            if (Character.isISOControl(value.charAt(i))) throw problem("URL 包含控制字符");
        }
        try {
            URI uri = new URI(value).normalize();
            String origin = SiteProfileValidator.originOf(value);
            String path = uri.getRawPath();
            return origin + (path == null || path.isEmpty() ? "/" : path)
                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        } catch (Exception invalid) { throw problem("URL 格式无效"); }
    }

    /** Resolve against the actual fetched page URL, not a document-controlled base element. */
    public static String resolveAllowedUrl(String pageUrl, String href, JSONObject profile) {
        String base = requireAllowedUrl(pageUrl, profile);
        if (href == null || href.trim().isEmpty()) throw problem("链接 href 为空");
        String value = href.trim();
        if (value.startsWith("#")) throw problem("已忽略页内锚点链接");
        try { return requireAllowedUrl(new URI(base).resolve(new URI(value)).toString(), profile); }
        catch (IllegalArgumentException invalid) { throw invalid; }
        catch (Exception invalid) { throw problem("链接 href 格式无效"); }
    }

    private static String link(Element root, String selector, String pageUrl, JSONObject profile, boolean strict) {
        Element element = first(root, selector);
        if (element == null || element.attr("href").trim().isEmpty()) return "";
        try { return resolveAllowedUrl(pageUrl, element.attr("href"), profile); }
        catch (IllegalArgumentException unsafe) {
            if (strict) throw problem("selector 选中了不安全的链接：" + selector);
            return "";
        }
    }

    private static Document parse(String html, String pageUrl, JSONObject profile) {
        SiteProfileValidator.validate(profile);
        requireAllowedUrl(pageUrl, profile);
        if (html == null || html.trim().isEmpty()) throw problem("HTML 为空");
        if (html.length() > MAX_HTML_CHARS) throw problem("HTML 超过 2,000,000 字符");
        Document document = Jsoup.parse(html, pageUrl);
        final int[] nodes = {0};
        NodeTraversor.traverse(new NodeVisitor() {
            @Override public void head(Node node, int depth) {
                if (++nodes[0] > MAX_NODES) throw problem("HTML 节点数超过 120,000");
                if (depth > MAX_DEPTH) throw problem("HTML 嵌套层级超过 128");
            }
            @Override public void tail(Node node, int depth) { }
        }, document);
        // jsoup parses only. No fetching, WebView, script evaluation, event dispatch, or CSS execution.
        document.select("script,style,noscript,iframe,object,embed,template,base").remove();
        return document;
    }

    private static Element exactlyOne(Element root, String selector, String field) {
        List<Element> values = select(root, selector);
        if (values.size() != 1) throw problem(field + " selector 必须恰好匹配 1 个节点，实际 " + values.size());
        return values.get(0);
    }

    private static String field(Element root, String selector, int max) {
        Element element = first(root, selector);
        return element == null ? "" : text(element, max);
    }

    private static Element first(Element root, String selector) {
        List<Element> values = select(root, selector);
        return values.isEmpty() ? null : values.get(0);
    }

    private static List<Element> select(Element root, String selector) {
        ArrayList<Element> result = new ArrayList<>();
        if (!SiteProfileValidator.isSelector(selector)) throw problem("不允许的 CSS selector");
        if (selector == null || selector.isEmpty()) return result;
        String[] parts = selector.split(" ");
        // Deliberately match the validator's tiny CSS subset instead of enabling jsoup extensions.
        // Ancestors above root are never considered, and root itself may match (item=a/title=a/url=a).
        for (Element candidate : root.getAllElements()) if (matches(candidate, root, parts)) result.add(candidate);
        return result;
    }

    private static boolean matches(Element element, Element root, String[] parts) {
        if (!compound(element, parts[parts.length - 1])) return false;
        Element current = element;
        for (int i = parts.length - 2; i >= 0; i--) {
            if (current == root) return false;
            current = current.parent();
            while (current != null && !compound(current, parts[i])) {
                if (current == root) return false;
                current = current.parent();
            }
            if (current == null) return false;
        }
        return true;
    }

    private static boolean compound(Element element, String part) {
        int position = 0;
        while (position < part.length() && part.charAt(position) != '#' && part.charAt(position) != '.') position++;
        if (position > 0 && !element.normalName().equalsIgnoreCase(part.substring(0, position))) return false;
        while (position < part.length()) {
            char marker = part.charAt(position++);
            int start = position;
            while (position < part.length() && part.charAt(position) != '#' && part.charAt(position) != '.') position++;
            String name = part.substring(start, position);
            if (marker == '#' ? !element.id().equals(name) : !element.classNames().contains(name)) return false;
        }
        return true;
    }

    private static String text(Element element, final int max) {
        final StringBuilder output = new StringBuilder();
        NodeTraversor.traverse(new NodeVisitor() {
            private boolean pendingSpace;
            private void newline() {
                pendingSpace = false;
                if (output.length() > 0 && output.charAt(output.length() - 1) != '\n') output.append('\n');
            }
            @Override public void head(Node node, int depth) {
                if (node instanceof Element) {
                    Element tag = (Element) node;
                    if (tag.isBlock() || "br".equals(tag.normalName())) newline();
                } else if (node instanceof TextNode) {
                    String raw = ((TextNode) node).getWholeText();
                    for (int i = 0; i < raw.length(); i++) {
                        char c = raw.charAt(i);
                        if (c == '\r' || c == '\n' || c == '\t' || c == '\f' || c == ' ' || c == '\u00a0') {
                            pendingSpace = true;
                        } else if (!Character.isISOControl(c)) {
                            if (pendingSpace && output.length() > 0 && output.charAt(output.length() - 1) != '\n') output.append(' ');
                            pendingSpace = false;
                            output.append(c);
                            checkLength(output.length(), max, max == MAX_TITLE_CHARS ? "标题" : "正文");
                        }
                    }
                }
            }
            @Override public void tail(Node node, int depth) {
                if (node instanceof Element && ((Element) node).isBlock()) newline();
            }
        }, element);
        int end = output.length();
        while (end > 0 && output.charAt(end - 1) == '\n') end--;
        checkLength(end, max, max == MAX_TITLE_CHARS ? "标题" : "正文");
        return output.substring(0, end);
    }

    private static void checkLength(int length, int max, String field) {
        if (length > max) throw problem(field + "超过 " + max + " 字符");
    }

    private static IllegalArgumentException problem(String message) { return new IllegalArgumentException(message); }
}
