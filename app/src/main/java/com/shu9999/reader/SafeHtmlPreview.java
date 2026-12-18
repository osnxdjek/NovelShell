package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

/** Non-executing sample preview, using exactly the same HTML extraction as reading/downloads. */
public final class SafeHtmlPreview {
    public static final int MAX_SAMPLE_CHARS = 240000;

    private SafeHtmlPreview() {}

    public static JSONObject preview(String html, JSONObject profile) throws Exception {
        if (html == null || html.trim().isEmpty() || html.length() > MAX_SAMPLE_CHARS) {
            throw new IllegalArgumentException("HTML 样本为空或超过 240,000 字符");
        }
        SiteProfileValidator.validate(profile);
        JSONObject sample = profile.getJSONObject("sample");
        String pageUrl = sample.getString("page_url");
        String type = sample.getString("page_type");
        JSONObject result;
        if ("book".equals(type)) {
            result = HtmlProfileExtractor.book(html, pageUrl, profile);
        } else if ("catalog".equals(type)) {
            result = HtmlProfileExtractor.catalog(html, pageUrl, profile);
            JSONArray entries = result.getJSONArray("items");
            if (entries.length() == 0) throw new IllegalArgumentException("catalog selector 未提取到有效标题和站内链接");
            JSONArray shown = new JSONArray();
            for (int i = 0; i < Math.min(entries.length(), 20); i++) {
                JSONObject entry = entries.getJSONObject(i);
                JSONObject item = new JSONObject();
                item.put("name", entry.getString("name"));
                item.put("title", entry.getString("name"));
                item.put("url", entry.getString("url"));
                shown.put(item);
            }
            result.put("item_count", entries.length());
            result.put("items", shown);
        } else {
            result = HtmlProfileExtractor.chapter(html, pageUrl, profile);
            JSONArray paragraphs = new JSONArray();
            for (String line : result.getString("content").split("\n")) if (!line.isEmpty()) paragraphs.put(line);
            result.put("paragraphs", paragraphs);
        }
        result.put("page_type", type);
        result.put("page_url", pageUrl);
        return result;
    }
}
