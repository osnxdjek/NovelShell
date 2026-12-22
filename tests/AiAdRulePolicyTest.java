package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

/** Offline contract checks for static AI ad-rule candidate collection and validation. */
public final class AiAdRulePolicyTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        testStaticSamplesDoNotExecuteScripts();
        testSelectorEvidenceMarkerAndProtectedBody();
        testDifferentSelectorsKeepIndependentPageScopes();
        testBookAndDownloadSelectorsAreProtected();
        testUnknownStatusAndExactResourceUrls();
        testRuntimeUrlsAreRedactedAndSelectedById();
        testRuntimeIdsDoNotCollideAcrossSamples();
        testRuntimeUrlsAreRemovedButStaticRulesRemainInHistory();
        System.out.println("AiAdRulePolicyTest: " + checks + " checks passed");
    }

    private static void testStaticSamplesDoNotExecuteScripts() throws Exception {
        String chapter = "<html><head>"
                + "<script>window.injected='<div id=\"ad-from-script\">bad</div>'; throw new Error();</script>"
                + "<script src=\"/ads/static.js\"></script></head><body>"
                + "<main id=\"chapter-body\"><div class=\"ad-banner\">ad</div>"
                + "<img src=\"/images/ad.png\"></main>"
                + "<img src=\"http://outside.example/should-not-be-a-candidate.png\">"
                + "</body></html>";
        String catalog = "<html><body><div class=\"sponsor-box\">sponsored</div>"
                + "<link rel=\"stylesheet\" href=\"/ads/banner.css\">"
                + "<iframe class=\"ad-frame\" src=\"/frame.html\"></iframe></body></html>";

        JSONObject candidates = AiAdRulePolicy.collectCandidates(
                chapter, "https://site.example/chapter/1.html",
                catalog, "https://site.example/catalog.html");
        JSONArray selectors = candidates.getJSONArray("hide_candidates");
        JSONArray resources = candidates.getJSONArray("resource_candidates");
        check(find(selectors, "selector", ".ad-banner") != null, "ad marker class is observed");
        check(find(selectors, "selector", ".sponsor-box") != null, "sponsor marker class is observed");
        check(find(selectors, "selector", "#ad-from-script") == null,
                "script text is not executed into a selector candidate");
        check(find(resources, "url", "https://site.example/ads/static.js") != null,
                "script URL with an explicit ad path token is offered");
        check(find(resources, "url", "https://site.example/images/ad.png") != null,
                "static image src is resolved from the local sample");
        check(find(resources, "url", "https://site.example/ads/banner.css") != null,
                "stylesheet URL with an explicit ad path token is offered");
        check(find(resources, "url", "https://site.example/frame.html") != null,
                "iframe under an observed ad-marker class is offered");
        check(find(resources, "url", "https://site.example/static.js") == null,
                "ordinary unmarked scripts are not offered for blocking");
        check(find(resources, "url", "http://outside.example/should-not-be-a-candidate.png") == null,
                "non-HTTPS resource is not a candidate");
    }

    private static void testSelectorEvidenceMarkerAndProtectedBody() throws Exception {
        String safeHtml = "<html><body><main id=\"content\"><p>正文</p></main>"
                + "<aside class=\"ad-banner\">ad</aside></body></html>";
        JSONObject candidates = AiAdRulePolicy.collectCandidates(
                safeHtml, "https://site.example/chapter.html", "", "https://site.example/catalog.html");
        JSONObject profile = profile("#content");

        JSONObject accepted = AiAdRulePolicy.validateSelection(
                rules("ready", new JSONArray().put(".ad-banner"), new JSONArray()),
                candidates, profile, safeHtml, "");
        check(accepted.getJSONArray("hide_selectors").length() == 1
                        && ".ad-banner".equals(accepted.getJSONArray("hide_selectors").getString(0)),
                "observed ad-marker selector is accepted when outside protected content");
        JSONArray scopes = accepted.getJSONArray("hide_selector_scopes");
        check(scopes.length() == 1 && ".ad-banner".equals(scopes.getJSONObject(0).getString("selector"))
                        && scopes.getJSONObject(0).getJSONArray("page_types").length() == 1
                        && "chapter".equals(scopes.getJSONObject(0).getJSONArray("page_types").getString(0)),
                "each DOM selector retains only the page type where it was observed");
        check(find(candidates.getJSONArray("hide_candidates"), "selector", "#content") == null,
                "ordinary non-marker selector is not offered as a candidate");
        expectFailure("unobserved/non-marker selector is rejected", new Action() {
            @Override public void run() throws Exception {
                AiAdRulePolicy.validateSelection(
                        rules("ready", new JSONArray().put("#content"), new JSONArray()),
                        candidates, profile, safeHtml, "");
            }
        });

        String overlapHtml = "<html><body><article id=\"content\"><div class=\"ad-banner\">ad</div>"
                + "</article></body></html>";
        JSONObject overlapCandidates = AiAdRulePolicy.collectCandidates(
                overlapHtml, "https://site.example/chapter.html", "", "https://site.example/catalog.html");
        expectFailure("selector overlapping protected正文 is rejected", new Action() {
            @Override public void run() throws Exception {
                AiAdRulePolicy.validateSelection(
                        rules("ready", new JSONArray().put(".ad-banner"), new JSONArray()),
                        overlapCandidates, profile, overlapHtml, "");
            }
        });
    }

    private static void testDifferentSelectorsKeepIndependentPageScopes() throws Exception {
        String chapter = "<main id='content'>正文</main><aside class='chapter-ad'>广告</aside>";
        String catalog = "<main id='content'>目录</main><aside class='catalog-ad'>广告</aside>";
        JSONObject profile = profile("#content");
        JSONObject candidates = AiAdRulePolicy.collectCandidates(chapter, "https://site.example/chapter.html",
                catalog, "https://site.example/catalog.html");
        JSONObject selected = AiAdRulePolicy.validateSelection(
                rules("ready", new JSONArray().put(".chapter-ad").put(".catalog-ad"), new JSONArray()),
                candidates, profile, chapter, catalog);
        JSONArray scopes = selected.getJSONArray("hide_selector_scopes");
        check(scopes.length() == 2
                        && "chapter".equals(scopes.getJSONObject(0).getJSONArray("page_types").getString(0))
                        && "catalog".equals(scopes.getJSONObject(1).getJSONArray("page_types").getString(0)),
                "selectors observed on different page types remain separately scoped");
    }

    private static void testUnknownStatusAndExactResourceUrls() throws Exception {
        String html = "<html><body><main id=\"content\">正文</main>"
                + "<div class=\"ad-banner\">ad</div>"
                + "<script src=\"/static/ad.js?slot=1\"></script></body></html>";
        JSONObject candidates = AiAdRulePolicy.collectCandidates(
                html, "https://site.example/chapter.html", "", "https://site.example/catalog.html");
        JSONObject profile = profile("#content");
        String observed = "https://site.example/static/ad.js?slot=1";

        JSONObject unknown = AiAdRulePolicy.validateSelection(
                rules("unknown", new JSONArray(), new JSONArray()),
                candidates, profile, html, "");
        check("unknown".equals(unknown.getString("status"))
                        && unknown.getJSONArray("hide_selectors").length() == 0,
                "unknown status is allowed only with no executable rules");
        expectFailure("unknown status cannot carry a selector or URL", new Action() {
            @Override public void run() throws Exception {
                AiAdRulePolicy.validateSelection(
                        rules("unknown", new JSONArray().put(".ad-banner"), new JSONArray().put(observed)),
                        candidates, profile, html, "");
            }
        });

        JSONObject ready = AiAdRulePolicy.validateSelection(
                rules("ready", new JSONArray(), new JSONArray().put(observed)),
                candidates, profile, html, "");
        check(observed.equals(ready.getJSONArray("block_urls").getString(0)),
                "exact observed HTTPS URL is accepted");
        check("chapter".equals(ready.getJSONArray("block_url_scopes").getJSONObject(0)
                        .getJSONArray("page_types").getString(0)),
                "resource URL scope is derived from the exact observed chapter evidence");
        expectFailure("external URL is rejected when not observed", new Action() {
            @Override public void run() throws Exception {
                AiAdRulePolicy.validateSelection(
                        rules("ready", new JSONArray(), new JSONArray().put("https://outside.example/ad.js")),
                        candidates, profile, html, "");
            }
        });
        expectFailure("URL with credentials is rejected", new Action() {
            @Override public void run() throws Exception {
                AiAdRulePolicy.validateSelection(
                        rules("ready", new JSONArray(), new JSONArray().put(
                                "https://user:pass@site.example/static/ad.js?slot=1")),
                        candidates, profile, html, "");
            }
        });
        expectFailure("URL with a fragment is rejected", new Action() {
            @Override public void run() throws Exception {
                AiAdRulePolicy.validateSelection(
                        rules("ready", new JSONArray(), new JSONArray().put(observed + "#fragment")),
                        candidates, profile, html, "");
            }
        });
        expectFailure("unobserved exact HTTPS URL is rejected", new Action() {
            @Override public void run() throws Exception {
                AiAdRulePolicy.validateSelection(
                        rules("ready", new JSONArray(), new JSONArray().put(
                                "https://site.example/static/other.js")),
                        candidates, profile, html, "");
            }
        });
        check(AiAdRulePolicy.canonicalExactHttpsUrl("https://site.example:0/a.js") == null,
                "port zero cannot alias default HTTPS origin");
        check(AiAdRulePolicy.canonicalExactHttpsUrl("https://site.example:65536/a.js") == null,
                "out-of-range ports are rejected");
    }

    private static void testBookAndDownloadSelectorsAreProtected() throws Exception {
        String html = "<html><body><main id=\"content\">正文</main><aside class=\"ad-banner\">ad</aside></body></html>";
        JSONObject candidates = AiAdRulePolicy.collectCandidates(html, "https://site.example/chapter.html", "", "https://site.example/catalog.html");
        JSONObject profile = profile("#content");
        profile.put("book", new JSONObject().put("title", ".ad-banner"));
        expectFailure("book title selector is protected from AI hide rules", new Action() {
            @Override public void run() throws Exception {
                AiAdRulePolicy.validateSelection(rules("ready", new JSONArray().put(".ad-banner"), new JSONArray()),
                        candidates, profile, html, "");
            }
        });
        profile.put("book", new JSONObject());
        profile.put("download", new JSONObject().put("catalog_url", ".ad-banner"));
        expectFailure("download table-of-contents selector is protected from AI hide rules", new Action() {
            @Override public void run() throws Exception {
                AiAdRulePolicy.validateSelection(rules("ready", new JSONArray().put(".ad-banner"), new JSONArray()),
                        candidates, profile, html, "");
            }
        });
    }

    private static void testRuntimeUrlsAreRedactedAndSelectedById() throws Exception {
        String chapterUrl = "https://site.example/chapter.html?sample_session=metadata-secret";
        String rawUrl = "https://opx.example/tg.htm?channel=private-secret-987";
        JSONObject inventory = AiAdRulePolicy.collectCandidates(
                "<main id='content'>正文</main>", chapterUrl, "", "https://site.example/catalog.html");
        JSONObject merged = AiAdRulePolicy.mergeRenderedResources(inventory, chapterUrl, "chapter",
                java.util.Collections.singletonList(rawUrl));
        JSONObject modelView = AiAdRulePolicy.candidatesForModel(merged);
        String modelJson = modelView.toString();
        check(!modelJson.contains("private-secret-987") && !modelJson.contains("channel=")
                        && !modelJson.contains("sample_session") && !modelJson.contains("metadata-secret"),
                "runtime URL and duplicate sample URL query keys/values are absent from AI candidate JSON");
        JSONObject modelCandidate = modelView.getJSONArray("resource_candidates").getJSONObject(0);
        check(!modelCandidate.has("url") && modelCandidate.has("candidate_id")
                        && !modelCandidate.has("sample_url")
                        && "https://opx.example/tg.htm?[query omitted]".equals(modelCandidate.getString("url_hint")),
                "AI receives only an opaque candidate ID, page type, and query-redacted URL hint");
        String id = modelCandidate.getString("candidate_id");
        JSONObject selected = AiAdRulePolicy.validateSelection(
                new JSONObject().put("version", 1).put("status", "ready")
                        .put("hide_selectors", new JSONArray()).put("block_urls", new JSONArray())
                        .put("block_resource_ids", new JSONArray().put(id)),
                merged, profile("#content"), "<main id='content'>正文</main>", "");
        check(rawUrl.equals(selected.getJSONArray("block_urls").getString(0)),
                "the validated local ID maps to the exact raw URL only on-device");
        expectFailure("AI cannot return a guessed raw runtime URL", new Action() {
            @Override public void run() throws Exception {
                AiAdRulePolicy.validateSelection(
                        new JSONObject().put("version", 1).put("status", "ready")
                                .put("hide_selectors", new JSONArray()).put("block_urls", new JSONArray().put(rawUrl))
                                .put("block_resource_ids", new JSONArray()),
                        merged, profile("#content"), "<main id='content'>正文</main>", "");
            }
        });
    }

    private static void testRuntimeIdsDoNotCollideAcrossSamples() throws Exception {
        String chapterUrl = "https://site.example/chapter.html";
        String catalogUrl = "https://site.example/catalog.html";
        String chapterResource = "https://ads.example/chapter/ad.htm?channel=chapter-secret";
        String catalogResource = "https://cdn.example/catalog/banner.js?slot=catalog-secret";
        JSONObject inventory = AiAdRulePolicy.collectCandidates(
                "<main id='content'>正文</main>", chapterUrl,
                "<ul id='contents'>目录</ul>", catalogUrl);
        inventory = AiAdRulePolicy.mergeRenderedResources(inventory, chapterUrl, "chapter",
                java.util.Collections.singletonList(chapterResource));
        inventory = AiAdRulePolicy.mergeRenderedResources(inventory, catalogUrl, "catalog",
                java.util.Collections.singletonList(catalogResource));
        JSONObject modelView = AiAdRulePolicy.candidatesForModel(inventory);
        JSONArray candidates = modelView.getJSONArray("resource_candidates");
        JSONObject chapterCandidate = candidates.getJSONObject(0);
        JSONObject catalogCandidate = candidates.getJSONObject(1);
        String chapterId = chapterCandidate.getString("candidate_id");
        String catalogId = catalogCandidate.getString("candidate_id");
        check(!chapterId.equals(catalogId), "chapter and catalog capture IDs are globally unique within one analysis");
        check(!modelView.toString().contains("chapter-secret") && !modelView.toString().contains("catalog-secret"),
                "query values remain absent from both-page AI evidence");
        JSONObject accepted = AiAdRulePolicy.validateSelection(
                new JSONObject().put("version", 1).put("status", "ready")
                        .put("hide_selectors", new JSONArray()).put("block_urls", new JSONArray())
                        .put("block_resource_ids", new JSONArray().put(chapterId).put(catalogId)),
                inventory, profile("#content"), "<main id='content'>正文</main>", "<ul id='contents'>目录</ul>");
        JSONArray urls = accepted.getJSONArray("block_urls");
        JSONArray scopes = accepted.getJSONArray("block_url_scopes");
        check(urls.length() == 2 && chapterResource.equals(urls.getString(0))
                        && catalogResource.equals(urls.getString(1)),
                "each candidate ID maps to its own original exact URL");
        check("chapter".equals(scopes.getJSONObject(0).getJSONArray("page_types").getString(0))
                        && "catalog".equals(scopes.getJSONObject(1).getJSONArray("page_types").getString(0)),
                "runtime ID mapping preserves exact chapter/catalog scope");

        String sharedResource = "https://shared-cdn.example/banner.js?slot=shared";
        JSONObject shared = AiAdRulePolicy.collectCandidates(
                "<main id='content'>正文</main>", chapterUrl, "<ul id='contents'>目录</ul>", catalogUrl);
        shared = AiAdRulePolicy.mergeRenderedResources(shared, chapterUrl, "chapter",
                java.util.Collections.singletonList(sharedResource));
        shared = AiAdRulePolicy.mergeRenderedResources(shared, catalogUrl, "catalog",
                java.util.Collections.singletonList(sharedResource));
        JSONObject sharedCandidate = find(shared.getJSONArray("resource_candidates"), "url", sharedResource);
        check(sharedCandidate != null && sharedCandidate.getJSONArray("found_on").length() == 2,
                "the same runtime URL observed on both samples retains both page types");
        JSONObject sharedAccepted = AiAdRulePolicy.validateSelection(
                new JSONObject().put("version", 1).put("status", "ready")
                        .put("hide_selectors", new JSONArray()).put("block_urls", new JSONArray())
                        .put("block_resource_ids", new JSONArray().put(sharedCandidate.getString("id"))),
                shared, profile("#content"), "<main id='content'>正文</main>", "<ul id='contents'>目录</ul>");
        check(sharedAccepted.getJSONArray("block_url_scopes").getJSONObject(0).getJSONArray("page_types").length() == 2,
                "selected shared runtime resource is scoped to both observed sample pages");
    }

    private static void testRuntimeUrlsAreRemovedButStaticRulesRemainInHistory() throws Exception {
        String chapterUrl = "https://site.example/chapter.html";
        String staticUrl = "https://site.example/ads/banner.js";
        String runtimeUrl = "https://opx.example/tg.htm?channel=do-not-persist";
        String chapterHtml = "<main id='content'>正文</main><aside class='ad-banner'>广告</aside>"
                + "<script src='/ads/banner.js'></script>";
        JSONObject statics = AiAdRulePolicy.collectCandidates(chapterHtml, chapterUrl, "",
                "https://site.example/catalog.html");
        JSONObject merged = AiAdRulePolicy.mergeRenderedResources(statics, chapterUrl, "chapter",
                java.util.Collections.singletonList(runtimeUrl));
        JSONObject modelView = AiAdRulePolicy.candidatesForModel(merged);
        String runtimeId = modelView.getJSONArray("resource_candidates").getJSONObject(1).getString("candidate_id");
        JSONObject selectedInput = rules("ready", new JSONArray().put(".ad-banner"), new JSONArray().put(staticUrl));
        selectedInput.put("block_resource_ids", new JSONArray().put(runtimeId));
        JSONObject selected = AiAdRulePolicy.validateSelection(selectedInput, merged, profile("#content"), chapterHtml, "");
        JSONObject history = AiAdRulePolicy.withoutRuntimeRulesForHistory(selected, statics);
        check(history.getJSONArray("hide_selectors").length() == 1
                        && ".ad-banner".equals(history.getJSONArray("hide_selectors").getString(0)),
                "static DOM selector suggestions remain available for history review");
        check(history.getJSONArray("block_urls").length() == 1
                        && staticUrl.equals(history.getJSONArray("block_urls").getString(0)),
                "static exact URLs remain available for history review");
        check(history.getJSONArray("block_url_scopes").length() == 1
                        && !history.toString().contains(runtimeUrl)
                        && !history.toString().contains("do-not-persist")
                        && !history.has("block_resource_ids"),
                "runtime-only URL, query, and candidate ID are excluded from history");
        JSONObject restored = AiAdRulePolicy.validateSelection(history, statics, profile("#content"), chapterHtml, "");
        check(restored.getJSONArray("block_urls").length() == 1
                        && "chapter".equals(restored.getJSONArray("block_url_scopes").getJSONObject(0)
                        .getJSONArray("page_types").getString(0)),
                "static-only history rules can be revalidated and their scopes are recomputed");
    }

    private static JSONObject profile(String contentSelector) {
        return new JSONObject().put("chapter", new JSONObject().put("content", contentSelector));
    }

    private static JSONObject rules(String status, JSONArray selectors, JSONArray urls) {
        return new JSONObject().put("version", 1).put("status", status)
                .put("hide_selectors", selectors).put("block_urls", urls).put("block_resource_ids", new JSONArray());
    }

    private static JSONObject find(JSONArray values, String key, String expected) {
        for (int i = 0; i < values.length(); i++) {
            JSONObject value = values.optJSONObject(i);
            if (value != null && expected.equals(value.optString(key, ""))) return value;
        }
        return null;
    }

    private interface Action { void run() throws Exception; }

    private static void expectFailure(String label, Action action) throws Exception {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            checks++;
            return;
        }
        throw new AssertionError(label);
    }

    private static void check(boolean value, String label) {
        checks++;
        if (!value) throw new AssertionError(label);
    }
}
