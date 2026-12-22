package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** Bounded, data-only candidates for optional AI-assisted page ad filtering. */
public final class AiAdRulePolicy {
    public static final int MAX_CANDIDATES = 64;
    public static final int MAX_SELECTED_SELECTORS = 12;
    public static final int MAX_SELECTED_URLS = 24;
    private static final Pattern AD_MARKER = Pattern.compile(
            "(?i)(^|[^a-z0-9])(ad|ads|adv|advert|advertisement|advertising|banner|popup|popunder|sponsor|commercial|guanggao|gg)([^a-z0-9]|$)");
    private static final Pattern RESOURCE_AD_MARKER = Pattern.compile(
            "(?i)(^|[./_?&=\\-])(ad|ads|advert|advertisement|banner|popup|popunder|sponsor|commercial|guanggao)(?=$|[./_?&=\\-])");
    private static final Pattern SAFE_CLASS_OR_ID = Pattern.compile("[A-Za-z_][A-Za-z0-9_-]{0,63}");

    private AiAdRulePolicy() {}

    /** Build a small candidate inventory from static samples only. No URL is fetched and no script runs. */
    public static JSONObject collectCandidates(String chapterHtml, String chapterUrl,
                                               String catalogHtml, String catalogUrl) throws Exception {
        Map<String, Candidate> selectors = new TreeMap<>();
        Map<String, ResourceCandidate> resources = new TreeMap<>();
        collectPage(chapterHtml, chapterUrl, "chapter", selectors, resources);
        collectPage(catalogHtml, catalogUrl, "catalog", selectors, resources);

        JSONArray selectorArray = new JSONArray();
        int selectorCount = 0;
        for (Candidate candidate : selectors.values()) {
            if (selectorCount++ >= MAX_CANDIDATES) break;
            selectorArray.put(candidate.toJson());
        }
        JSONArray resourceArray = new JSONArray();
        int resourceCount = 0;
        for (ResourceCandidate candidate : resources.values()) {
            if (resourceCount++ >= MAX_CANDIDATES) break;
            resourceArray.put(candidate.toJson());
        }
        return new JSONObject().put("version", 1).put("hide_candidates", selectorArray)
                .put("resource_candidates", resourceArray);
    }

    /** Merge only user-opted-in, exact WebView subresource requests for the matching sample page. */
    public static JSONObject mergeRenderedResources(JSONObject inventory, String sampleUrl, String pageType,
                                                    List<String> observedUrls) throws Exception {
        if (inventory == null) throw new IllegalArgumentException("缺少静态广告候选清单");
        if (!("chapter".equals(pageType) || "catalog".equals(pageType))) {
            throw new IllegalArgumentException("渲染资源只支持章节或目录样本");
        }
        String page = AiAdRulePolicy.canonicalExactHttpsUrl(sampleUrl);
        if (page == null) throw new IllegalArgumentException("渲染资源样本 URL 无效");
        JSONArray existing = inventory.optJSONArray("resource_candidates");
        if (existing == null) existing = new JSONArray();
        Map<String, JSONObject> byUrl = new LinkedHashMap<>();
        java.util.HashSet<String> usedRuntimeIds = new java.util.HashSet<>();
        for (int i = 0; i < existing.length(); i++) {
            JSONObject sourceItem = existing.optJSONObject(i);
            if (sourceItem != null) {
                JSONObject item = new JSONObject(sourceItem.toString());
                String url = item.optString("url", "");
                if (!url.isEmpty()) byUrl.put(url, item);
                String existingId = item.optString("id", "");
                if (!existingId.isEmpty()) usedRuntimeIds.add(existingId);
            }
        }
        int added = 0;
        for (String observed : RenderedResourceEvidence.boundedUnique(observedUrls)) {
            JSONObject previous = byUrl.get(observed);
            if (previous != null) {
                JSONArray foundOn = previous.optJSONArray("found_on");
                if (foundOn == null) { foundOn = new JSONArray(); previous.put("found_on", foundOn); }
                if (!contains(foundOn, pageType)) foundOn.put(pageType);
                continue;
            }
            if (byUrl.size() >= MAX_CANDIDATES) break;
            JSONArray foundOn = new JSONArray().put(pageType);
            int idNumber = 1;
            String candidateId;
            do { candidateId = "runtime-" + pageType + "-" + String.format(Locale.US, "%02d", idNumber++); }
            while (usedRuntimeIds.contains(candidateId));
            usedRuntimeIds.add(candidateId);
            JSONObject item = new JSONObject().put("id", candidateId).put("url", observed)
                    .put("url_hint", RenderedResourceEvidence.redactedHint(observed))
                    .put("query_present", observed.indexOf('?') >= 0).put("kind", "webview-subresource")
                    .put("indicator", "本机 WebView 在精确样本页观察到的 HTTPS 子资源请求（可能是正常资源）")
                    .put("source", "opted-in-rendered-webview").put("sample_url", page).put("found_on", foundOn);
            byUrl.put(observed, item);
            added++;
        }
        JSONArray merged = new JSONArray();
        for (JSONObject item : byUrl.values()) merged.put(item);
        JSONObject result = new JSONObject(inventory.toString());
        result.put("resource_candidates", merged).put("rendered_resources_added", added);
        return result;
    }

    /** Remove exact runtime URLs before sending candidates to an AI provider. */
    public static JSONObject candidatesForModel(JSONObject inventory) throws Exception {
        if (inventory == null) throw new IllegalArgumentException("缺少广告候选清单");
        JSONObject copy = new JSONObject(inventory.toString());
        JSONArray resources = copy.optJSONArray("resource_candidates");
        if (resources == null) return copy;
        JSONArray safeResources = new JSONArray();
        java.util.HashSet<String> runtimeIds = new java.util.HashSet<>();
        for (int i = 0; i < resources.length(); i++) {
            JSONObject item = resources.optJSONObject(i);
            if (item == null) continue;
            if (!"opted-in-rendered-webview".equals(item.optString("source", ""))) {
                safeResources.put(new JSONObject(item.toString()));
                continue;
            }
            String exact = item.optString("url", "");
            String id = item.optString("id", "");
            if (id.isEmpty() || !exact.equals(RenderedResourceEvidence.canonicalCapturedUrl(exact))) continue;
            if (!runtimeIds.add(id)) throw new IllegalArgumentException("本机运行期 candidate_id 重复，候选已拒绝");
            safeResources.put(new JSONObject().put("candidate_id", id)
                    .put("url_hint", RenderedResourceEvidence.redactedHint(exact))
                    .put("query_present", exact.indexOf('?') >= 0)
                    .put("kind", item.optString("kind", "webview-subresource"))
                    .put("indicator", item.optString("indicator", ""))
                    .put("source", "opted-in-rendered-webview")
                    .put("found_on", item.optJSONArray("found_on") == null ? new JSONArray()
                            : new JSONArray(item.getJSONArray("found_on").toString())));
        }
        copy.put("resource_candidates", safeResources);
        return copy;
    }

    /** Keeps only selectors and exact resource URLs derivable from static samples before history persistence. */
    public static JSONObject withoutRuntimeRulesForHistory(JSONObject selectedRules,
                                                            JSONObject staticCandidates) throws Exception {
        if (selectedRules == null || staticCandidates == null) return null;
        JSONObject copy = new JSONObject(selectedRules.toString());
        JSONArray urls = copy.optJSONArray("block_urls");
        JSONArray scopes = copy.optJSONArray("block_url_scopes");
        if (urls == null) return copy;
        if (scopes == null || scopes.length() != urls.length()) {
            throw new IllegalArgumentException("广告规则 URL scope 与候选不匹配，未写入历史");
        }
        Map<String, JSONObject> staticUrls = index(staticCandidates.optJSONArray("resource_candidates"), "url");
        JSONArray safeUrls = new JSONArray();
        JSONArray safeScopes = new JSONArray();
        for (int i = 0; i < urls.length(); i++) {
            String url = urls.optString(i, "");
            JSONObject candidate = staticUrls.get(url);
            if (candidate == null || "opted-in-rendered-webview".equals(candidate.optString("source", ""))) continue;
            safeUrls.put(url);
            safeScopes.put(new JSONObject(scopes.getJSONObject(i).toString()));
        }
        copy.put("block_urls", safeUrls).put("block_url_scopes", safeScopes);
        copy.remove("block_resource_ids");
        return copy;
    }

    /** Validate AI output against exact locally observed candidates and the protected reading selectors. */
    public static JSONObject validateSelection(JSONObject raw, JSONObject candidates,
                                                JSONObject profile, String chapterHtml,
                                                String catalogHtml) throws Exception {
        if (raw == null || candidates == null || profile == null) throw new IllegalArgumentException("AI 广告规则缺少候选数据");
        // Derived scope fields are accepted only so saved history can be revalidated. They are
        // always recomputed below from the local candidate inventory; model-supplied values are ignored.
        requireKeysWithOptional(raw, new String[]{"version", "status", "hide_selectors", "block_urls"},
                new String[]{"block_resource_ids", "hide_page_types", "hide_selector_scopes", "block_url_scopes"}, "ad_rules");
        if (raw.optInt("version", -1) != 1) throw new IllegalArgumentException("广告候选规则版本无效");
        String status = raw.optString("status", "");
        if (!"ready".equals(status) && !"unknown".equals(status)) throw new IllegalArgumentException("广告候选状态无效");

        Map<String, JSONObject> selectorEvidence = index(candidates.optJSONArray("hide_candidates"), "selector");
        Map<String, JSONObject> urlEvidence = index(candidates.optJSONArray("resource_candidates"), "url");
        Map<String, JSONObject> runtimeEvidence = indexRuntimeIds(candidates.optJSONArray("resource_candidates"));
        JSONArray selectedSelectors = raw.optJSONArray("hide_selectors");
        JSONArray selectedUrls = raw.optJSONArray("block_urls");
        JSONArray selectedRuntimeIds = raw.optJSONArray("block_resource_ids");
        if (selectedRuntimeIds == null) selectedRuntimeIds = new JSONArray(); // pre-1.5 histories contain no ID field
        if (selectedSelectors == null || selectedUrls == null) {
            throw new IllegalArgumentException("广告规则必须包含 hide_selectors 和 block_urls 数组");
        }
        if (selectedSelectors.length() > MAX_SELECTED_SELECTORS
                || selectedUrls.length() + selectedRuntimeIds.length() > MAX_SELECTED_URLS) {
            throw new IllegalArgumentException("广告规则候选数量超过安全上限");
        }
        JSONArray acceptedSelectors = new JSONArray();
        JSONArray selectorScopes = new JSONArray();
        java.util.HashSet<String> uniqueSelectors = new java.util.HashSet<>();
        java.util.LinkedHashSet<String> selectedPageTypes = new java.util.LinkedHashSet<>();
        for (int i = 0; i < selectedSelectors.length(); i++) {
            String selector = selectedSelectors.optString(i, "");
            if (!SiteProfileValidator.isSelector(selector) || !selectorEvidence.containsKey(selector)) {
                throw new IllegalArgumentException("AI 返回未在样本中观察到的 selector，已拒绝");
            }
            if (!uniqueSelectors.add(selector)) throw new IllegalArgumentException("AI 广告 selector 不能重复");
            validateDomSafety(selector, chapterHtml, catalogHtml, profile);
            JSONArray pages = selectorEvidence.get(selector).optJSONArray("found_on");
            JSONArray selectorPageTypes = new JSONArray();
            if (pages != null) for (int j = 0; j < pages.length(); j++) {
                String pageType = pages.optString(j, "");
                if (("chapter".equals(pageType) || "catalog".equals(pageType))
                        && !contains(selectorPageTypes, pageType)) {
                    selectedPageTypes.add(pageType);
                    selectorPageTypes.put(pageType);
                }
            }
            if (selectorPageTypes.length() == 0) throw new IllegalArgumentException("AI 广告 selector 缺少本地样本页面证据");
            selectorScopes.put(new JSONObject().put("selector", selector).put("page_types", selectorPageTypes));
            acceptedSelectors.put(selector);
        }
        JSONArray acceptedUrls = new JSONArray();
        JSONArray urlScopes = new JSONArray();
        java.util.HashSet<String> uniqueUrls = new java.util.HashSet<>();
        for (int i = 0; i < selectedUrls.length(); i++) {
            String url = selectedUrls.optString(i, "");
            if (!url.equals(canonicalExactHttpsUrl(url)) || !urlEvidence.containsKey(url)) {
                throw new IllegalArgumentException("AI 返回未在样本资源属性中观察到的精确 URL，已拒绝");
            }
            if ("opted-in-rendered-webview".equals(urlEvidence.get(url).optString("source", ""))) {
                throw new IllegalArgumentException("运行期 URL 只能通过脱敏 candidate_id 选择，原始 URL 不得回显给 AI");
            }
            if (!uniqueUrls.add(url)) throw new IllegalArgumentException("AI 广告资源 URL 不能重复");
            acceptedUrls.put(url);
            JSONArray pages = urlEvidence.get(url).optJSONArray("found_on");
            JSONArray urlPageTypes = new JSONArray();
            if (pages != null) for (int j = 0; j < pages.length(); j++) {
                String pageType = pages.optString(j, "");
                if (("chapter".equals(pageType) || "catalog".equals(pageType))
                        && !contains(urlPageTypes, pageType)) {
                    selectedPageTypes.add(pageType);
                    urlPageTypes.put(pageType);
                }
            }
            if (urlPageTypes.length() == 0) throw new IllegalArgumentException("AI 广告 URL 缺少本地样本页面证据");
            urlScopes.put(new JSONObject().put("url", url).put("page_types", urlPageTypes));
        }
        java.util.HashSet<String> uniqueRuntimeIds = new java.util.HashSet<>();
        for (int i = 0; i < selectedRuntimeIds.length(); i++) {
            String id = selectedRuntimeIds.optString(i, "");
            JSONObject evidence = runtimeEvidence.get(id);
            if (evidence == null || !"opted-in-rendered-webview".equals(evidence.optString("source", ""))) {
                throw new IllegalArgumentException("AI 返回未观察到的运行期 candidate_id，已拒绝");
            }
            if (!uniqueRuntimeIds.add(id)) throw new IllegalArgumentException("运行期 candidate_id 不能重复");
            String url = evidence.optString("url", "");
            if (!url.equals(RenderedResourceEvidence.canonicalCapturedUrl(url))) {
                throw new IllegalArgumentException("本机运行期资源 URL 不再符合安全规则");
            }
            if (!uniqueUrls.add(url)) throw new IllegalArgumentException("AI 广告资源 URL 不能重复");
            acceptedUrls.put(url);
            JSONArray pages = evidence.optJSONArray("found_on");
            JSONArray urlPageTypes = new JSONArray();
            if (pages != null) for (int j = 0; j < pages.length(); j++) {
                String pageType = pages.optString(j, "");
                if (("chapter".equals(pageType) || "catalog".equals(pageType))
                        && !contains(urlPageTypes, pageType)) {
                    selectedPageTypes.add(pageType);
                    urlPageTypes.put(pageType);
                }
            }
            if (urlPageTypes.length() == 0) throw new IllegalArgumentException("运行期 AI 广告 URL 缺少本地样本页面证据");
            urlScopes.put(new JSONObject().put("url", url).put("page_types", urlPageTypes));
        }
        if ("unknown".equals(status) && (acceptedSelectors.length() != 0 || acceptedUrls.length() != 0)) {
            throw new IllegalArgumentException("unknown 状态不能包含可执行候选");
        }
        JSONArray pageTypes = new JSONArray();
        for (String pageType : selectedPageTypes) pageTypes.put(pageType);
        return new JSONObject().put("version", 1).put("status", status)
                .put("hide_selectors", acceptedSelectors).put("block_urls", acceptedUrls)
                .put("hide_page_types", pageTypes).put("hide_selector_scopes", selectorScopes)
                .put("block_url_scopes", urlScopes);
    }

    private static boolean contains(JSONArray array, String value) {
        if (array == null) return false;
        for (int i = 0; i < array.length(); i++) if (value.equals(array.optString(i, ""))) return true;
        return false;
    }

    /** A stable exact URL key. Only absolute HTTPS URLs without credentials or fragments are accepted. */
    public static String canonicalExactHttpsUrl(String value) {
        try {
            URI uri = new URI(value == null ? "" : value.trim()).normalize();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getFragment() != null || uri.getRawPath() == null
                    || uri.toString().length() > 2048) return null;
            String host = uri.getHost().toLowerCase(Locale.US);
            if (uri.getPort() == 0 || uri.getPort() > 65535) return null;
            int port = uri.getPort() == 443 ? -1 : uri.getPort();
            StringBuilder result = new StringBuilder("https://").append(host);
            if (port > 0) result.append(':').append(port);
            result.append(uri.getRawPath());
            if (uri.getRawQuery() != null) result.append('?').append(uri.getRawQuery());
            return new URI(result.toString()).toASCIIString();
        } catch (Exception ignored) { return null; }
    }

    private static void collectPage(String html, String pageUrl, String page,
                                    Map<String, Candidate> selectors,
                                    Map<String, ResourceCandidate> resources) throws Exception {
        if (html == null || html.isEmpty() || html.length() > 240000) return;
        Document document = Jsoup.parse(html, pageUrl == null ? "" : pageUrl);
        for (Element element : document.getAllElements()) {
            String id = element.id();
            if (isAdMarker(id) && SAFE_CLASS_OR_ID.matcher(id).matches()) {
                addSelectorCandidate("#" + id, element, page, selectors);
            }
            for (String className : element.classNames()) {
                if (isAdMarker(className) && SAFE_CLASS_OR_ID.matcher(className).matches()) {
                    addSelectorCandidate("." + className, element, page, selectors);
                }
            }

            String tag = element.normalName();
            String rawResource = null;
            String kind = "";
            if ("script".equals(tag) || "img".equals(tag) || "iframe".equals(tag)
                    || "source".equals(tag)) {
                rawResource = element.attr("src");
                kind = tag;
            } else if ("link".equals(tag) && element.attr("rel").toLowerCase(Locale.US).contains("stylesheet")) {
                rawResource = element.attr("href");
                kind = "stylesheet";
            }
            String exact = resolveExactHttps(pageUrl, rawResource);
            String indicator = exact == null ? "" : resourceAdIndicator(element, exact);
            if (exact != null && !indicator.isEmpty()) {
                ResourceCandidate old = resources.get(exact);
                if (old == null) resources.put(exact, new ResourceCandidate(exact, kind, page, indicator));
                else old.addPage(page);
            }
        }
    }

    private static boolean isAdMarker(String value) {
        return value != null && value.length() <= 64 && AD_MARKER.matcher(value).find();
    }

    private static String resourceAdIndicator(Element element, String exactUrl) {
        for (Element current = element; current != null; current = current.parent()) {
            if (isAdMarker(current.id())) return "DOM id marker";
            for (String className : current.classNames()) if (isAdMarker(className)) return "DOM class marker";
        }
        try {
            URI uri = new URI(exactUrl);
            String searchable = uri.getHost() + uri.getRawPath()
                    + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
            return RESOURCE_AD_MARKER.matcher(searchable).find() ? "resource URL ad token" : "";
        } catch (Exception ignored) { return ""; }
    }

    private static void addSelectorCandidate(String selector, Element element, String page,
                                             Map<String, Candidate> selectors) {
        if (!SiteProfileValidator.isSelector(selector) || selector.length() > 80) return;
        Candidate candidate = selectors.get(selector);
        if (candidate == null) {
            String text = element.text();
            if (text.length() > 160) text = text.substring(0, 160);
            String attrs = element.normalName() + (element.id().isEmpty() ? "" : "#" + element.id())
                    + (element.className().isEmpty() ? "" : "." + element.className().replace(' ', '.'));
            candidate = new Candidate(selector, attrs, text);
            selectors.put(selector, candidate);
        }
        candidate.addPage(page);
    }

    private static String resolveExactHttps(String pageUrl, String raw) {
        if (raw == null || raw.trim().isEmpty() || raw.length() > 2048 || pageUrl == null) return null;
        try {
            URI base = new URI(pageUrl);
            URI resolved = base.resolve(new URI(raw.trim())).normalize();
            return canonicalExactHttpsUrl(resolved.toString());
        } catch (Exception ignored) { return null; }
    }

    private static Map<String, JSONObject> index(JSONArray array, String key) {
        Map<String, JSONObject> result = new LinkedHashMap<>();
        if (array == null) return result;
        for (int i = 0; i < array.length(); i++) {
            JSONObject value = array.optJSONObject(i);
            if (value != null) {
                String item = value.optString(key, "");
                if (!item.isEmpty()) result.put(item, value);
            }
        }
        return result;
    }

    private static Map<String, JSONObject> indexRuntimeIds(JSONArray array) {
        Map<String, JSONObject> result = new LinkedHashMap<>();
        if (array == null) return result;
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item == null || !"opted-in-rendered-webview".equals(item.optString("source", ""))) continue;
            String id = item.optString("id", "");
            String url = item.optString("url", "");
            if (id.isEmpty() || !url.equals(RenderedResourceEvidence.canonicalCapturedUrl(url))) {
                throw new IllegalArgumentException("本机运行期 candidate_id 或精确 URL 无效");
            }
            if (result.put(id, item) != null) throw new IllegalArgumentException("本机运行期 candidate_id 重复");
        }
        return result;
    }

    private static void validateDomSafety(String selector, String chapterHtml, String catalogHtml,
                                          JSONObject profile) throws Exception {
        int totalMatches = 0;
        JSONArray protectedSelectors = new JSONArray();
        JSONObject chapter = profile.optJSONObject("chapter");
        JSONObject catalog = profile.optJSONObject("catalog");
        if (chapter != null) for (String key : new String[]{"content", "title", "previous", "next"}) {
            String value = chapter.optString(key, "");
            if (!value.isEmpty()) protectedSelectors.put(value);
        }
        if (catalog != null) for (String key : new String[]{"container", "item", "title", "url", "next_page"}) {
            String value = catalog.optString(key, "");
            if (!value.isEmpty()) protectedSelectors.put(value);
        }
        JSONObject book = profile.optJSONObject("book");
        if (book != null) for (String key : new String[]{"title", "author", "description", "catalog_url"}) {
            String value = book.optString(key, "");
            if (!value.isEmpty()) protectedSelectors.put(value);
        }
        JSONObject download = profile.optJSONObject("download");
        if (download != null) {
            String value = download.optString("catalog_url", "");
            if (!value.isEmpty()) protectedSelectors.put(value);
        }
        totalMatches += checkDocument(selector, chapterHtml, protectedSelectors);
        totalMatches += checkDocument(selector, catalogHtml, protectedSelectors);
        if (totalMatches == 0) throw new IllegalArgumentException("AI 广告 selector 在静态样本中没有命中");
        if (totalMatches > 24) throw new IllegalArgumentException("AI 广告 selector 命中范围过大，已拒绝");
    }

    private static int checkDocument(String candidateSelector, String html, JSONArray protectedSelectors) throws Exception {
        if (html == null || html.isEmpty()) return 0;
        Document document = Jsoup.parse(html);
        Elements matches;
        try { matches = document.select(candidateSelector); }
        catch (Exception e) { throw new IllegalArgumentException("广告 selector 无法解析"); }
        int count = matches.size();
        for (Element candidate : matches) {
            if (candidate.normalName().equals("html") || candidate.normalName().equals("body")) {
                throw new IllegalArgumentException("广告 selector 不得匹配页面根节点");
            }
            for (int i = 0; i < protectedSelectors.length(); i++) {
                String protectedSelector = protectedSelectors.optString(i, "");
                if (protectedSelector.isEmpty()) continue;
                Elements protectedNodes;
                try { protectedNodes = document.select(protectedSelector); }
                catch (Exception ignored) { continue; }
                for (Element protectedNode : protectedNodes) {
                    if (candidate == protectedNode || isAncestor(candidate, protectedNode)
                            || isAncestor(protectedNode, candidate)) {
                        throw new IllegalArgumentException("广告 selector 与正文、标题、目录或导航规则重叠，已拒绝");
                    }
                }
            }
        }
        return count;
    }

    private static boolean isAncestor(Element possibleAncestor, Element node) {
        if (possibleAncestor == null || node == null) return false;
        for (Element parent = node.parent(); parent != null; parent = parent.parent()) {
            if (parent == possibleAncestor) return true;
        }
        return false;
    }

    private static void requireKeys(JSONObject object, String[] allowed, String label) {
        java.util.HashSet<String> names = new java.util.HashSet<>();
        Collections.addAll(names, allowed);
        java.util.Iterator<String> iterator = object.keys();
        while (iterator.hasNext()) if (!names.contains(iterator.next())) throw new IllegalArgumentException(label + " 包含未知字段");
        for (String key : allowed) if (!object.has(key)) throw new IllegalArgumentException(label + " 缺少字段 " + key);
    }

    private static void requireKeysWithOptional(JSONObject object, String[] required, String[] optional, String label) {
        java.util.HashSet<String> names = new java.util.HashSet<>();
        Collections.addAll(names, required);
        Collections.addAll(names, optional);
        java.util.Iterator<String> iterator = object.keys();
        while (iterator.hasNext()) if (!names.contains(iterator.next())) throw new IllegalArgumentException(label + " 包含未知字段");
        for (String key : required) if (!object.has(key)) throw new IllegalArgumentException(label + " 缺少字段 " + key);
    }

    private static final class Candidate {
        final String selector, node, text;
        final java.util.TreeSet<String> pages = new java.util.TreeSet<>();
        Candidate(String selector, String node, String text) { this.selector = selector; this.node = node; this.text = text; }
        void addPage(String value) { pages.add(value); }
        JSONObject toJson() throws Exception {
            JSONArray foundOn = new JSONArray(); for (String value : pages) foundOn.put(value);
            return new JSONObject().put("selector", selector).put("node", node).put("sample_text", text).put("found_on", foundOn);
        }
    }

    private static final class ResourceCandidate {
        final String url, kind, indicator;
        final java.util.TreeSet<String> pages = new java.util.TreeSet<>();
        ResourceCandidate(String url, String kind, String page, String indicator) {
            this.url = url; this.kind = kind; this.indicator = indicator; addPage(page);
        }
        void addPage(String value) { pages.add(value); }
        JSONObject toJson() throws Exception {
            JSONArray foundOn = new JSONArray(); for (String value : pages) foundOn.put(value);
            return new JSONObject().put("url", url).put("kind", kind).put("indicator", indicator).put("found_on", foundOn);
        }
    }
}
