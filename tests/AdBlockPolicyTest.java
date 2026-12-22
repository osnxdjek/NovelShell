package com.shu9999.reader;

import java.util.HashSet;
import java.util.Set;

public final class AdBlockPolicyTest {
    private static int checks;

    public static void main(String[] args) {
        check(AdBlockPolicy.isLikelyAdResource("https://www.ttyyuuoo.com/xxgg/app.js?2"), "known ad script host");
        check(AdBlockPolicy.isLikelyAdResource("https://m.xdianding.cc/258d/fc30lle5e5e0.js"), "observed ad script path");
        check(AdBlockPolicy.isObservedAdResource("https://m.xdianding.cc/258d/fc30lle5e5e0.js"), "observed same-site script");
        check(!AdBlockPolicy.isObservedAdResource("https://m.xdianding.cc/258d/chapter.html"), "same-site document is not observed script");
        check(AdBlockPolicy.isLikelyAdResource("https://site.example/ads/banner.jpg"), "ad path segment");
        check(!AdBlockPolicy.isLikelyAdResource("https://site.example/adventure/chapter.html"), "ad substring is not enough");
        check(!AdBlockPolicy.isLikelyAdResource("https://evil-hxsp331.com/image.jpg"), "host suffix boundary");
        check(AdBlockPolicy.isLikelyAdNavigation("https://www.hxsp331.com/go.php"), "known overlay navigation");
        check(AdBlockPolicy.isLikelyAdNavigation("https://cdn.example/click?target=https%3A%2F%2Fevil.example"), "redirect query");
        check(!AdBlockPolicy.isLikelyAdNavigation("https://search.example/s.php?q=novel"), "ordinary search query");
        check("https://example.com".equals(AdBlockPolicy.canonicalOrigin("HTTPS://Example.COM:443/path")), "default https port canonicalization");
        check(AdBlockPolicy.canonicalOrigin("https://user:pass@example.com/a") == null, "credentials rejected");

        Set<String> blocked = new HashSet<>();
        blocked.add("https://jbn8aqf3k.com");
        check(AdBlockPolicy.shouldBlockNavigation("https://jbn8aqf3k.com/a?akey=1", blocked), "cancelled origin quarantine");
        check(AdBlockPolicy.shouldBlockResource("https://jbn8aqf3k.com/a/banner.png", blocked), "cancelled origin resource quarantine");
        check(AdBlockPolicy.shouldBlockResource("http://jbn8aqf3k.com:80/cdn.js", blocked),
                "HTTP :80 resources match the cancelled HTTPS candidate origin");
        check(!AdBlockPolicy.shouldBlockNavigation("https://novel.example/chapter/1.html", blocked), "normal chapter navigation");
        System.out.println("AdBlockPolicyTest: " + checks + " checks passed");
    }

    private static void check(boolean value, String message) {
        checks++;
        if (!value) throw new AssertionError(message);
    }
}
