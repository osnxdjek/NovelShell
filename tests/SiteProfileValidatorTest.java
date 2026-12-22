package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

/** Regression tests for the restricted selector grammar and diagnostics. */
public final class SiteProfileValidatorTest {
    public static void main(String[] args) throws Exception {
        String[] accepted = {"title", "h1", "#article", ".style_h1", "p.style_h1", "#article p"};
        for (String selector : accepted) check(SiteProfileValidator.isSelector(selector), "accepted: " + selector);
        String[] rejected = {"a[href]", "h1.title > a", ".a, .b", "h1:first-child", "#a  p"};
        for (String selector : rejected) check(!SiteProfileValidator.isSelector(selector), "rejected: " + selector);

        JSONObject profile = baseProfile();
        profile.getJSONObject("chapter").put("title", "h1.title > a");
        try {
            SiteProfileValidator.parse(profile.toString());
            throw new AssertionError("invalid chapter selector was accepted");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("chapter.title"), "diagnostic identifies chapter.title");
            check(expected.getMessage().contains("h1.title > a"), "diagnostic includes offending selector");
            check(expected.getMessage().contains("禁止属性、逗号、>、伪类"), "diagnostic includes grammar hint");
        }
        JSONObject generated = baseProfile();
        generated.getJSONObject("book").put("title", "我的老婆怎么能这么可爱");
        generated.getJSONObject("book").put("author", "h1.author");
        JSONArray cleared = SiteProfileValidator.clearInvalidOptionalBookSelectors(generated);
        check(cleared.length() == 1 && "book.title".equals(cleared.getString(0)),
                "clears only invalid optional book selector");
        check(generated.getJSONObject("book").getString("title").isEmpty(), "cleared selector is empty");
        check("h1.author".equals(generated.getJSONObject("book").getString("author")),
                "keeps valid optional book selector");
        SiteProfileValidator.parse(generated.toString());
        System.out.println("SiteProfileValidatorTest: all checks passed");
    }

    private static JSONObject baseProfile() throws Exception {
        JSONObject site = new JSONObject().put("name", "Test").put("home_url", "https://example.com/")
                .put("allowed_origins", new JSONArray().put("https://example.com"));
        JSONObject book = new JSONObject().put("title", "h1").put("author", "").put("description", "")
                .put("catalog_url", "");
        JSONObject catalog = new JSONObject().put("container", "").put("item", "li")
                .put("title", "a").put("url", "a").put("next_page", "");
        JSONObject chapter = new JSONObject().put("title", "h1").put("content", "#article")
                .put("paragraph", "").put("previous", "").put("next", "")
                .put("exclude", new JSONArray());
        JSONObject sample = new JSONObject().put("page_url", "https://example.com/chapter.html")
                .put("page_type", "chapter");
        JSONObject download = new JSONObject().put("enabled", false).put("catalog_url", "")
                .put("max_catalog_pages", 1).put("max_chapters", 1);
        return new JSONObject().put("schema_version", 2).put("site", site).put("book", book)
                .put("catalog", catalog).put("chapter", chapter).put("sample", sample)
                .put("download", download);
    }

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }
}
