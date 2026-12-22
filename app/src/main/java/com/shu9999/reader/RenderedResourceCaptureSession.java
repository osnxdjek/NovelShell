package com.shu9999.reader;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** One explicit, bounded, memory-only rendered-resource capture tied to one exact sample URL. */
public final class RenderedResourceCaptureSession {
    public static final long MAX_CAPTURE_DURATION_MS = 120000L;
    private final LinkedHashMap<String, Boolean> urls = new LinkedHashMap<>();
    private String targetUrl = "";
    private String pageType = "";
    private boolean armed;
    private boolean started;
    private boolean complete;
    private int totalBytes;
    private long generation;
    private long armedAtMillis;

    /** Arms only when the current top-level WebView URL exactly matches a chapter/catalog sample. */
    public synchronized boolean arm(String currentUrl, String chapterUrl, String catalogUrl, boolean trusted) {
        String current = AiAdRulePolicy.canonicalExactHttpsUrl(currentUrl);
        String chapter = AiAdRulePolicy.canonicalExactHttpsUrl(chapterUrl);
        String catalog = AiAdRulePolicy.canonicalExactHttpsUrl(catalogUrl);
        String type = current != null && current.equals(chapter) ? "chapter"
                : current != null && current.equals(catalog) ? "catalog" : "";
        clearInternal();
        generation++;
        if (!trusted || current == null || type.isEmpty()) return false;
        targetUrl = current;
        pageType = type;
        armed = true;
        armedAtMillis = System.currentTimeMillis();
        return true;
    }

    /** Only exact top-level sample load can start the armed capture; redirect/mismatch invalidates it. */
    public synchronized boolean onMainPageStarted(String url, boolean trusted) {
        String canonical = AiAdRulePolicy.canonicalExactHttpsUrl(url);
        if (expired() || !armed || !trusted || canonical == null || !canonical.equals(targetUrl)) {
            clearInternal();
            generation++;
            return false;
        }
        urls.clear();
        totalBytes = 0;
        started = true;
        complete = false;
        generation++;
        return true;
    }

    /** Called only for API21+ WebResourceRequest callbacks where isForMainFrame()==false. */
    public synchronized void record(String resourceUrl, boolean isMainFrame, String currentPageUrl) {
        if (expired()) { clearInternal(); generation++; return; }
        if (isMainFrame || !armed || !started || complete) return;
        String current = AiAdRulePolicy.canonicalExactHttpsUrl(currentPageUrl);
        if (current == null || !current.equals(targetUrl)) {
            clearInternal();
            generation++;
            return;
        }
        String canonical = RenderedResourceEvidence.canonicalCapturedUrl(resourceUrl);
        if (canonical == null || urls.containsKey(canonical) || urls.size() >= RenderedResourceEvidence.MAX_URLS) return;
        int bytes = canonical.getBytes(StandardCharsets.UTF_8).length;
        if (totalBytes + bytes > RenderedResourceEvidence.MAX_TOTAL_BYTES) return;
        urls.put(canonical, Boolean.TRUE);
        totalBytes += bytes;
    }

    /** Completes capture only on the exact authorized sample page. A stale finish before the armed reload starts is ignored. */
    public synchronized int onMainPageFinished(String url, boolean trusted) {
        String canonical = AiAdRulePolicy.canonicalExactHttpsUrl(url);
        if (expired() || !armed || !trusted || canonical == null || !canonical.equals(targetUrl)) {
            if (!complete) { clearInternal(); generation++; }
            return -1;
        }
        // stopLoading() can race with a queued finish callback from the old load. Do not let
        // that callback cancel an armed capture before the user-requested reload starts.
        if (!started) return -1;
        armed = false;
        complete = true;
        return urls.size();
    }

    /** Any observed top-level URL change invalidates a still-running capture. */
    public synchronized boolean invalidateIfPageChanged(String currentUrl) {
        if (!armed && !started) return false;
        if (expired()) { clearInternal(); generation++; return true; }
        String canonical = AiAdRulePolicy.canonicalExactHttpsUrl(currentUrl);
        if (canonical != null && canonical.equals(targetUrl)) return false;
        clearInternal();
        generation++;
        return true;
    }

    /** Returns a copy only after successful exact-page completion; no cross-page reuse. */
    public synchronized List<String> snapshot(String sampleUrl, String currentUrl) {
        String sample = AiAdRulePolicy.canonicalExactHttpsUrl(sampleUrl);
        String current = AiAdRulePolicy.canonicalExactHttpsUrl(currentUrl);
        if (expired() || !complete || sample == null || current == null || !sample.equals(targetUrl) || !current.equals(targetUrl)) {
            if (expired()) { clearInternal(); generation++; }
            return new ArrayList<>();
        }
        return new ArrayList<>(urls.keySet());
    }

    public synchronized boolean isCompleteFor(String sampleUrl, String currentUrl) {
        String sample = AiAdRulePolicy.canonicalExactHttpsUrl(sampleUrl);
        String current = AiAdRulePolicy.canonicalExactHttpsUrl(currentUrl);
        if (expired()) { clearInternal(); generation++; return false; }
        return complete && sample != null && current != null && sample.equals(targetUrl) && current.equals(targetUrl);
    }

    /** True only while the exact sample load is collecting resources before explicit sealing. */
    public synchronized boolean isCapturingFor(String pageUrl) {
        String page = AiAdRulePolicy.canonicalExactHttpsUrl(pageUrl);
        if (expired()) { clearInternal(); generation++; return false; }
        return armed && started && !complete && page != null && page.equals(targetUrl);
    }

    public synchronized void clear() {
        clearInternal();
        generation++;
    }

    public synchronized boolean isArmed() { return armed; }
    public synchronized boolean isComplete() { return complete; }
    public synchronized boolean isExpired() { return expired(); }
    public synchronized long generation() { return generation; }
    public synchronized String pageType() { return pageType; }
    public synchronized String targetUrl() { return targetUrl; }
    public synchronized int size() { return urls.size(); }

    private boolean expired() {
        return armedAtMillis > 0 && System.currentTimeMillis() - armedAtMillis > MAX_CAPTURE_DURATION_MS;
    }

    private void clearInternal() {
        urls.clear();
        totalBytes = 0;
        targetUrl = "";
        pageType = "";
        armed = false;
        started = false;
        complete = false;
        armedAtMillis = 0L;
    }
}
