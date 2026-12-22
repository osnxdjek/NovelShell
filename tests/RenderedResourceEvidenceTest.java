package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Offline privacy and cap checks for optional rendered-resource evidence. */
public final class RenderedResourceEvidenceTest {
    private static int checks;

    public static void main(String[] args) throws Exception {
        check("https://cdn.example/ad.js".equals(RenderedResourceEvidence.canonicalCapturedUrl(
                "https://cdn.example:443/ad.js")), "default HTTPS port is canonicalized");
        check(RenderedResourceEvidence.canonicalCapturedUrl("http://cdn.example/ad.js") == null,
                "HTTP resources are not sent as AI evidence");
        String sensitive = "https://cdn.example/ad.js?access_token=hidden-secret-value";
        check(sensitive.equals(RenderedResourceEvidence.canonicalCapturedUrl(sensitive)),
                "query-bearing exact URL may be held locally for a user-reviewed exact block");
        check(!RenderedResourceEvidence.redactedHint(sensitive).contains("access_token")
                        && !RenderedResourceEvidence.redactedHint(sensitive).contains("hidden-secret-value"),
                "query keys and values are absent from the model/review hint");
        check("https://cdn.example/ad.js?[query omitted]".equals(
                        RenderedResourceEvidence.redactedHint("https://cdn.example/ad.js?channel=book")),
                "channel query values are represented only as an omitted-query marker");
        String sampleAd = "https://opx.lwbf5665.com:8501/tg.htm?channel=private-value";
        check(sampleAd.equals(RenderedResourceEvidence.canonicalCapturedUrl(sampleAd)),
                "a short readable subdomain and query-bearing ad URL can be captured locally");
        check("https://opx.lwbf5665.com:8501/tg.htm?[query omitted]".equals(
                        RenderedResourceEvidence.redactedHint(sampleAd)),
                "trial URL hint retains host/path but removes its query values");
        check(RenderedResourceEvidence.canonicalCapturedUrl("https://cdn.example/ad.js/%252561pi_key/x") == null,
                "percent-encoded path is excluded rather than decoded into possible credentials");
        check(RenderedResourceEvidence.canonicalCapturedUrl("https://token.example/ad.js") == null,
                "credential-like hostname is excluded");
        check(RenderedResourceEvidence.canonicalCapturedUrl("https://cdn.example/assets/abc123.js") == null,
                "opaque mixed alphanumeric path segment is excluded");

        ArrayList<String> many = new ArrayList<>();
        for (int i = 0; i < 80; i++) many.add("https://cdn.example/r" + alphaId(i) + ".js");
        many.add(0, "https://cdn.example/ra.js");
        List<String> bounded = RenderedResourceEvidence.boundedUnique(many);
        check(bounded.size() == RenderedResourceEvidence.MAX_URLS, "runtime evidence is capped at 64 unique URLs");
        check(bounded.get(0).equals("https://cdn.example/ra.js"), "first-seen resource order is stable");
        ArrayList<String> large = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            StringBuilder path = new StringBuilder("https://large.example/r").append(alphaId(i));
            for (int j = 0; j < 50; j++) path.append('/').append(repeat('x', 23));
            large.add(path.toString());
        }
        List<String> byteBounded = RenderedResourceEvidence.boundedUnique(large);
        int totalBytes = 0;
        for (String item : byteBounded) totalBytes += item.getBytes("UTF-8").length;
        check(totalBytes <= RenderedResourceEvidence.MAX_TOTAL_BYTES, "aggregate UTF-8 byte cap is enforced");

        JSONObject staticInventory = AiAdRulePolicy.collectCandidates(
                "<main id='content'>text</main>", "https://site.example/chapter.html",
                "", "https://site.example/catalog.html");
        JSONObject merged = AiAdRulePolicy.mergeRenderedResources(staticInventory,
                "https://site.example/chapter.html", "chapter", Arrays.asList(
                         "https://cdn.example/jstnt.js", "https://cdn.example/jstnt.js?access_token=hidden",
                        "https://cdn.example/track.js?channel=private"));
        JSONArray resources = merged.getJSONArray("resource_candidates");
        check(resources.length() == 3 && merged.optInt("rendered_resources_added") == 3,
                "query-bearing runtime requests are kept only in local inventory");
        JSONObject candidate = resources.getJSONObject(1);
        check("webview-subresource".equals(candidate.getString("kind"))
                        && "opted-in-rendered-webview".equals(candidate.getString("source")),
                "runtime candidate is clearly labeled as WebView evidence");
        check("https://site.example/chapter.html".equals(candidate.getString("sample_url"))
                        && "chapter".equals(candidate.getJSONArray("found_on").getString(0)),
                "runtime candidate remains bound to exact sample URL and page type");
        JSONObject modelView = AiAdRulePolicy.candidatesForModel(merged);
        check(!modelView.toString().contains("access_token=hidden") && !modelView.toString().contains("channel=private"),
                "query keys and values are removed before AI sees runtime candidates");
        JSONObject firstRuntime = resources.getJSONObject(0);
        JSONObject accepted = AiAdRulePolicy.validateSelection(
                new JSONObject().put("version", 1).put("status", "ready")
                        .put("hide_selectors", new JSONArray()).put("block_urls", new JSONArray())
                        .put("block_resource_ids", new JSONArray().put(firstRuntime.getString("id"))),
                merged, new JSONObject(), "", "");
        check(accepted.getJSONArray("block_urls").length() == 1,
                "AI may select only the exact runtime URL that was included in evidence");

        System.out.println("RenderedResourceEvidenceTest: " + checks + " checks passed");
    }

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }

    private static String repeat(char value, int count) {
        StringBuilder out = new StringBuilder(count);
        for (int i = 0; i < count; i++) out.append(value);
        return out.toString();
    }

    private static String alphaId(int value) {
        StringBuilder out = new StringBuilder();
        int current = value;
        do {
            out.append((char) ('a' + current % 26));
            current = current / 26 - 1;
        } while (current >= 0);
        return out.reverse().toString();
    }
}
