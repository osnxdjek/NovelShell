package com.shu9999.reader;

import java.util.List;

public final class RenderedResourceCaptureSessionTest {
    private static int checks;
    public static void main(String[] args) {
        final String chapter = "https://reader.example/book/chapter.html";
        final String catalog = "https://reader.example/book/catalog.html";
        final String resource = "https://cdn.example/ads/banner.js";
        RenderedResourceCaptureSession session = new RenderedResourceCaptureSession();

        check(!session.arm("https://reader.example/book/other.html", chapter, catalog, true),
                "capture cannot arm for a non-sample current page");
        check(!session.arm(chapter, chapter, catalog, false), "untrusted page cannot be captured");
        check(session.arm(chapter, chapter, catalog, true), "exact trusted chapter sample arms");
        check("chapter".equals(session.pageType()), "capture records its exact chapter page type");
        session.record(resource, false, chapter);
        check(session.size() == 0, "subresources are ignored before exact main-page start");
        check(session.onMainPageFinished(chapter, true) == -1 && session.isArmed(),
                "queued finish from the prior load cannot cancel a capture before its reload starts");
        check(session.onMainPageStarted(chapter, true), "exact sample reload starts capture");
        check(session.isCapturingFor(chapter), "capture remains active through the post-load observation window");
        session.record("https://reader.example/book/chapter.html", true, chapter);
        session.record(resource, true, chapter);
        check(session.size() == 0, "main-frame requests are never collected");
        session.record(resource, false, chapter);
        session.record("https://cdn.example/track.js?token=private", false, chapter);
        check(session.size() == 2, "safe HTTPS non-main URLs, including query-bearing URLs, remain local");
        check(session.onMainPageFinished(chapter, true) == 2, "exact page completion seals capture");
        check(!session.isCapturingFor(chapter), "sealed capture stops accepting delayed resources");
        List<String> exact = session.snapshot(chapter, chapter);
        check(exact.size() == 2 && exact.contains(resource)
                        && exact.contains("https://cdn.example/track.js?token=private"),
                "completed exact-page snapshot returns local exact URLs for candidate-ID mapping");
        check(session.snapshot(catalog, chapter).isEmpty(), "chapter evidence cannot be reused as catalog evidence");
        check(session.snapshot(chapter, catalog).isEmpty(), "evidence cannot be read from a different current page");

        session.clear();
        check(!session.isComplete() && session.snapshot(chapter, chapter).isEmpty(),
                "clear removes all memory-only evidence");
        check(session.arm(chapter, chapter, catalog, true), "session can be armed again");
        check(!session.onMainPageStarted("https://outside.example/redirect", false),
                "redirect or unexpected navigation invalidates capture");
        session.record(resource, false, chapter);
        check(session.snapshot(chapter, chapter).isEmpty(), "invalidated session cannot collect or expose stale resources");

        check(session.arm(catalog, chapter, catalog, true), "exact catalog sample arms independently");
        check("catalog".equals(session.pageType()), "capture records its exact catalog page type");
        check(session.onMainPageStarted(catalog, true), "catalog reload starts capture");
        session.record(resource, false, catalog);
        check(session.onMainPageFinished(catalog, true) == 1, "catalog capture completes separately");
        check(session.snapshot(catalog, catalog).size() == 1, "catalog evidence is scoped to catalog URL");
        check(session.invalidateIfPageChanged("https://reader.example/book/other.html"),
                "SPA/top-level URL change invalidates retained capture");
        check(session.snapshot(catalog, catalog).isEmpty(), "changed page cannot retain stale capture");

        check(session.arm(chapter, chapter, catalog, true), "empty-observation session arms");
        check(session.onMainPageStarted(chapter, true), "empty-observation exact page starts");
        check(session.onMainPageFinished(chapter, true) == 0, "zero safe resources is still a completed observation");
        check(session.isCompleteFor(chapter, chapter) && session.snapshot(chapter, chapter).isEmpty(),
                "completed empty observation is distinguished from missing/invalid observation");

        check(session.arm(chapter, chapter, catalog, true), "chapter session can be rearmed after catalog session");
        check(session.onMainPageStarted(chapter, true), "rearmed chapter load starts");
        session.record(resource, false, "https://reader.example/book/other.html");
        check(session.snapshot(chapter, chapter).isEmpty(),
                "late request callback from a different top-level page is rejected and clears the session");

        System.out.println("RenderedResourceCaptureSessionTest: " + checks + " checks passed");
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
}
