package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Blocking, profile-driven download worker. It does not own or publish final output files. */
public final class ProfileDownloadTask {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String KIND = "profile-v2";
    private static final String DOWNLOAD_ENGINE_VERSION = "profile-v2-paged-2";
    private static final int MAX_CATALOG_LINK_HOPS = 5;
    private static final int MAX_CHAPTER_PAGES = 100;
    private static final int MAX_CHAPTER_HTML_CHARS = 10000000;
    private static final int MAX_CHAPTER_CONTENT_CHARS = 1000000;

    /** UI callbacks. Callbacks are best-effort and exceptions from listeners are ignored. */
    public interface Listener {
        void onPrepared(DownloadCheckpointStore store, Properties manifest);
        void onProgress(int completed, int total, int failures);
        void onFinished(boolean paused, String message);
    }

    /* Package-private seams keep the tests offline and avoid mocking Android networking. */
    interface PageFetcher {
        TaskPage fetch(String url, JSONObject profile) throws Exception;
        void cancel();
    }

    interface Extractor {
        JSONObject catalog(String html, String pageUrl, JSONObject profile) throws Exception;
        JSONObject chapter(String html, String pageUrl, JSONObject profile) throws Exception;
        String catalogUrl(String html, String pageUrl, JSONObject profile) throws Exception;
    }

    static final class TaskPage {
        final String url;
        final String html;

        TaskPage(String url, String html) {
            this.url = url;
            this.html = html;
        }
    }

    private static final class ChapterEntry {
        final String name;
        final String url;

        ChapterEntry(String name, String url) {
            this.name = name;
            this.url = url;
        }
    }

    private static final class CatalogPage {
        final String url;
        final String html;
        final JSONObject extracted;
        final JSONObject fallbackMetadata;

        CatalogPage(String url, String html, JSONObject extracted, JSONObject fallbackMetadata) {
            this.url = url;
            this.html = html;
            this.extracted = extracted;
            this.fallbackMetadata = fallbackMetadata;
        }
    }

    private static final class CatalogContents {
        final List<ChapterEntry> chapters;
        final JSONObject metadata;

        CatalogContents(List<ChapterEntry> chapters, JSONObject metadata) {
            this.chapters = chapters;
            this.metadata = metadata;
        }
    }

    private static final class ChapterUrlIdentity {
        final String origin;
        final String parentPath;
        final String query;
        final String chapterId;
        final String extension;
        final long page;

        ChapterUrlIdentity(String origin, String parentPath, String query, String chapterId,
                           String extension, long page) {
            this.origin = origin;
            this.parentPath = parentPath;
            this.query = query;
            this.chapterId = chapterId;
            this.extension = extension;
            this.page = page;
        }
    }

    private static final class Prepared {
        final DownloadCheckpointStore store;
        final Properties manifest;
        final List<ChapterEntry> chapters;

        Prepared(DownloadCheckpointStore store, Properties manifest, List<ChapterEntry> chapters) {
            this.store = store;
            this.manifest = manifest;
            this.chapters = chapters;
        }
    }

    private final File checkpointRoot;
    private final JSONObject profileSnapshot;
    private final int concurrency;
    private final Listener listener;
    private final PageFetcher fetcher;
    private final Extractor extractor;
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicBoolean aborted = new AtomicBoolean(false);
    private final AtomicBoolean started = new AtomicBoolean(false);
    private final AtomicBoolean finished = new AtomicBoolean(false);
    private final Object progressLock = new Object();
    private final Object callbackLock = new Object();
    private final Set<String> chapterFailureHints = new HashSet<>();
    private volatile String fatalMessage = "";
    private int progressCompleted;
    private int progressFailures;

    public ProfileDownloadTask(File checkpointRoot, JSONObject profile, int concurrency, Listener listener) {
        this(checkpointRoot, profile, concurrency, listener, defaultFetcher(), defaultExtractor());
    }

    ProfileDownloadTask(File checkpointRoot, JSONObject profile, int concurrency, Listener listener,
                        PageFetcher fetcher, Extractor extractor) {
        if (checkpointRoot == null) throw new IllegalArgumentException("checkpointRoot is null");
        if (profile == null) throw new IllegalArgumentException("profile is null");
        if (concurrency < 1 || concurrency > 32) throw new IllegalArgumentException("concurrency must be 1..32");
        if (fetcher == null || extractor == null) throw new IllegalArgumentException("download dependencies are null");
        this.checkpointRoot = checkpointRoot;
        this.profileSnapshot = deepCopy(profile);
        this.concurrency = concurrency;
        this.listener = listener;
        this.fetcher = fetcher;
        this.extractor = extractor;
    }

    /**
     * Runs synchronously on the calling thread. A supplied resume store is used as-is; its
     * frozen chapter list is validated and never rediscovered or reordered.
     */
    public void run(String entryUrl, String renderedHtml, DownloadCheckpointStore resumeStore,
                    Properties resumeManifest) {
        if (!started.compareAndSet(false, true)) return;
        boolean paused = false;
        String message = "下载任务失败。";
        Prepared prepared = null;
        try {
            JSONObject profile = deepCopy(profileSnapshot);
            SiteProfileValidator.validate(profile);
            if (!isV2DownloadEnabled(profile)) throw new IllegalArgumentException("当前站点规则未启用整本下载。");
            requireAllowed(entryUrl, profile, "不可信的入口地址。");
            if (cancelled.get()) {
                paused = true;
                message = "下载已暂停。";
            } else if ((resumeStore == null) != (resumeManifest == null)) {
                throw new IllegalArgumentException("续传清单与存储必须同时提供。");
            } else if (resumeStore != null) {
                prepared = prepareResume(profile, resumeStore, copyProperties(resumeManifest));
                notifyPrepared(prepared);
            } else {
                CatalogPage seed = findCatalogPage(entryUrl, renderedHtml, profile);
                CatalogContents contents = readCatalog(seed, profile);
                prepared = prepareFresh(profile, entryUrl, seed.url, contents);
                notifyPrepared(prepared);
            }

            if (prepared != null) {
                currentTotal = prepared.chapters.size();
                runChapters(profile, prepared);
            }
            paused = cancelled.get();
            if (paused) {
                message = "下载已暂停；已保存章节可继续下载。";
            } else if (!fatalMessage.isEmpty()) {
                message = fatalMessage;
            } else if (prepared != null) {
                synchronized (progressLock) {
                    message = progressFailures == 0
                            ? "下载完成：" + progressCompleted + "/" + prepared.chapters.size() + " 章。"
                            : "下载结束：" + progressCompleted + "/" + prepared.chapters.size()
                                    + " 章已处理，" + progressFailures + " 章失败；"
                                    + failureHintSummary() + "；失败章节可继续重试。";
                }
            }
        } catch (Exception error) {
            paused = cancelled.get();
            message = paused ? "下载已暂停；已保存章节可继续下载。" : safeMessage(error);
        } finally {
            if (cancelled.get()) paused = true;
            finish(paused, message);
        }
    }

    /** Stop new chapter work, disconnect current fetches, and let existing checkpoint writers exit. */
    public void cancel() {
        if (cancelled.compareAndSet(false, true)) safeCancelFetcher();
    }

    private Prepared prepareResume(JSONObject profile, DownloadCheckpointStore store,
                                   Properties supplied) throws Exception {
        if (!isCurrentCheckpoint(supplied)) {
            throw new IllegalArgumentException("旧版断点未记录正文分页；请重新开始下载以获取完整章节。");
        }
        Properties persisted = store.readManifest();
        if (persisted.isEmpty() || !persisted.equals(supplied)) {
            throw new IllegalArgumentException("续传清单与检查点不匹配。");
        }
        List<ChapterEntry> chapters = manifestChapters(supplied, profile);
        String expectedProfile = fingerprint(profile);
        if (!KIND.equals(supplied.getProperty("kind"))
                || !expectedProfile.equals(supplied.getProperty("profileFingerprint"))) {
            throw new IllegalArgumentException("当前规则与续传时的规则不一致。");
        }
        JSONObject storedProfile;
        try {
            storedProfile = new JSONObject(supplied.getProperty("profile", ""));
            SiteProfileValidator.validate(storedProfile);
        } catch (Exception invalid) {
            throw new IllegalArgumentException("续传清单中的站点规则无效。");
        }
        if (!expectedProfile.equals(fingerprint(storedProfile))) {
            throw new IllegalArgumentException("当前规则与续传时的规则不一致。");
        }
        String sourceUrl = supplied.getProperty("sourceUrl", "");
        String storedEntry = supplied.getProperty("entryUrl", "");
        requireAllowed(sourceUrl, profile, "续传目录地址不可信。");
        requireAllowed(storedEntry, profile, "续传入口地址不可信。");
        String key = storeKey(sourceUrl, expectedProfile, chapters);
        if (!key.equals(supplied.getProperty("storeKey", ""))
                || !key.equals(store.getDirectory().getName())) {
            throw new IllegalArgumentException("续传检查点标识无效。");
        }
        String bookKey = hash(sourceUrl);
        if (!bookKey.equals(supplied.getProperty("bookKey", ""))) {
            throw new IllegalArgumentException("续传书目标识无效。");
        }
        return new Prepared(store, supplied, chapters);
    }

    private Prepared prepareFresh(JSONObject profile, String entryUrl, String sourceUrl,
                                  CatalogContents contents) throws Exception {
        List<ChapterEntry> chapters = contents.chapters;
        JSONObject download = profile.getJSONObject("download");
        int maxChapters = download.getInt("max_chapters");
        if (chapters.isEmpty()) throw new IllegalArgumentException("目录中没有可下载章节。");
        if (chapters.size() > maxChapters) throw new IllegalArgumentException("章节数量超过规则上限，目录未完整收取。");
        String profileHash = fingerprint(profile);
        String key = storeKey(sourceUrl, profileHash, chapters);
        DownloadCheckpointStore store = new DownloadCheckpointStore(new File(checkpointRoot, key));
        Properties manifest = makeManifest(profile, entryUrl, sourceUrl, key, chapters, contents.metadata);
        if (store.exists()) {
            Properties existing = store.readManifest();
            Prepared old = prepareResume(profile, store, existing);
            if (!sameChapterList(chapters, old.chapters)) {
                throw new IllegalArgumentException("同一检查点中的目录清单不一致。");
            }
            manifest = existing;
        } else {
            store.writeManifest(manifest);
        }
        return new Prepared(store, manifest, chapters);
    }

    private CatalogPage findCatalogPage(String entryUrl, String renderedHtml, JSONObject profile) throws Exception {
        TaskPage current = renderedHtml == null || renderedHtml.trim().isEmpty()
                ? fetch(entryUrl, profile) : new TaskPage(entryUrl, renderedHtml);
        JSONObject firstMetadata = null;
        JSONObject fallbackMetadata = null;
        CatalogPage best = null;
        int bestCount = -1;
        boolean bestHasNextPage = false;
        int followedLinks = 0;
        Set<String> visitedPages = new HashSet<>();

        while (true) {
            requireAllowed(current.url, profile, "目录页面地址不可信。");
            String currentKey = canonicalUrl(current.url);
            if (!visitedPages.add(currentKey)) break;

            JSONObject parsed;
            try {
                parsed = extractor.catalog(current.html, current.url, profile);
            } catch (Exception invalidRules) {
                throw new IllegalArgumentException("目录规则无法解析此页面；请检查 catalog.container/item/title/url。");
            }
            if (firstMetadata == null) firstMetadata = parsed;
            int count = itemArray(parsed).length();
            boolean hasNextPage = !parsed.optString("next_page", "").trim().isEmpty();
            if (count > 0 && (fallbackMetadata == null || count > bestCount)) fallbackMetadata = parsed;
            if (count > 0 && (best == null || count > bestCount
                    || (count == bestCount && hasNextPage && !bestHasNextPage))) {
                best = new CatalogPage(current.url, current.html, parsed, null);
                bestCount = count;
                bestHasNextPage = hasNextPage;
            }

            String catalogUrl;
            try {
                catalogUrl = extractor.catalogUrl(current.html, current.url, profile);
            } catch (Exception unsafe) {
                throw new IllegalArgumentException("目录链接 selector 指向不可信或无法解析的目标。");
            }
            if (catalogUrl == null || catalogUrl.trim().isEmpty()) break;
            requireAllowed(catalogUrl, profile, "目录链接不可信，已停止下载。");
            String targetKey = canonicalUrl(catalogUrl);
            if (targetKey.equals(currentKey) || visitedPages.contains(targetKey)) break;
            if (followedLinks >= MAX_CATALOG_LINK_HOPS) {
                throw new IllegalArgumentException("目录入口链接层级超过 5 层，无法确认完整目录。");
            }
            current = fetch(catalogUrl, profile);
            followedLinks++;
        }

        if (best == null || bestCount < 1) {
            throw new IllegalArgumentException("目录规则未提取到章节；检查 catalog.container/item/title/url 和 download.catalog_url。");
        }
        if (fallbackMetadata == null) fallbackMetadata = firstMetadata == null ? best.extracted : firstMetadata;
        return new CatalogPage(best.url, best.html, best.extracted, fallbackMetadata);
    }

    private CatalogContents readCatalog(CatalogPage seed, JSONObject profile) throws Exception {
        JSONObject rules = profile.getJSONObject("download");
        int maxPages = rules.getInt("max_catalog_pages");
        int maxChapters = rules.getInt("max_chapters");
        ArrayList<ChapterEntry> chapters = new ArrayList<>();
        Set<String> chapterUrls = new HashSet<>();
        Set<String> visitedPages = new HashSet<>();
        CatalogPage page = seed;
        JSONObject metadata = new JSONObject();
        for (int pageNo = 1; pageNo <= maxPages; pageNo++) {
            requireAllowed(page.url, profile, "目录页面地址不可信。");
            String pageKey = canonicalUrl(page.url);
            if (!visitedPages.add(pageKey)) throw new IllegalArgumentException("目录分页出现循环，已停止下载。");
            JSONObject catalog = page.extracted == null
                    ? extractor.catalog(page.html, page.url, profile) : page.extracted;
            checkRejectedLinks(catalog);
            if (pageNo == 1) {
                try {
                    for (String field : new String[]{"title", "author", "intro"}) {
                        String value = catalog.optString(field, "");
                        if (value.trim().isEmpty() && seed.fallbackMetadata != null) {
                            value = seed.fallbackMetadata.optString(field, "");
                        }
                        metadata.put(field, value);
                    }
                } catch (Exception ignored) { }
            }
            JSONArray items = itemArray(catalog);
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null) throw new IllegalArgumentException("目录章节格式无效。");
                String url = item.optString("url", "");
                requireAllowed(url, profile, "目录包含不可信章节链接，已停止下载。");
                String name = cleanText(item.optString("name", item.optString("title", "")), 500);
                if (chapterUrls.add(canonicalUrl(url))) {
                    if (name.isEmpty()) name = "第" + (chapters.size() + 1) + "章";
                    chapters.add(new ChapterEntry(name, url));
                    if (chapters.size() > maxChapters) {
                        throw new IllegalArgumentException("章节数量超过规则上限，目录未完整收取。");
                    }
                }
            }
            String next = catalog.optString("next_page", "");
            if (next == null || next.trim().isEmpty()) return new CatalogContents(chapters, metadata);
            requireAllowed(next, profile, "下一目录页不可信，已停止下载。");
            if (visitedPages.contains(canonicalUrl(next))) {
                throw new IllegalArgumentException("目录分页出现循环，已停止下载。");
            }
            if (pageNo == maxPages) {
                throw new IllegalArgumentException("目录超过分页上限，未收齐全部章节。");
            }
            page = fetchCatalog(next, profile);
        }
        throw new IllegalArgumentException("目录超过分页上限，未收齐全部章节。");
    }

    private CatalogPage fetchCatalog(String url, JSONObject profile) throws Exception {
        TaskPage page = fetch(url, profile);
        return new CatalogPage(page.url, page.html, null, null);
    }

    private void runChapters(final JSONObject profile, final Prepared prepared) {
        final int total = prepared.chapters.size();
        final boolean[] successful = new boolean[total];
        int initialSuccesses = 0;
        for (int i = 0; i < total; i++) {
            DownloadCheckpointStore.ChapterResult result = prepared.store.readChapter(i + 1);
            if (result != null && result.success) {
                successful[i] = true;
                initialSuccesses++;
            }
        }
        synchronized (progressLock) {
            progressCompleted = initialSuccesses;
            progressFailures = 0;
        }
        notifyProgress();

        final AtomicInteger cursor = new AtomicInteger(0);
        int workersCount = Math.min(concurrency, Math.max(1, total - initialSuccesses));
        Thread[] workers = new Thread[workersCount];
        for (int worker = 0; worker < workersCount; worker++) {
            workers[worker] = new Thread(new Runnable() {
                @Override public void run() {
                    while (!shouldStop()) {
                        int index = cursor.getAndIncrement();
                        if (index >= total) return;
                        if (successful[index] || shouldStop()) continue;
                        downloadChapter(profile, prepared, index);
                    }
                }
            }, "profile-download-" + worker);
            workers[worker].start();
        }
        boolean interrupted = false;
        for (Thread worker : workers) {
            while (worker.isAlive()) {
                try {
                    worker.join();
                } catch (InterruptedException e) {
                    interrupted = true;
                    cancel();
                }
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private void downloadChapter(JSONObject profile, Prepared prepared, int index) {
        ChapterEntry entry = prepared.chapters.get(index);
        String title = entry.name.isEmpty() ? "第" + (index + 1) + "章" : entry.name;
        boolean success = false;
        String content = "";
        try {
            requireAllowed(entry.url, profile, "章节链接不可信。");
            ChapterUrlIdentity entryIdentity = chapterUrlIdentity(entry.url);
            if (entryIdentity != null && entryIdentity.page != 1) {
                throw new IllegalArgumentException("章节入口是续页而不是首屏，未保存不完整章节。");
            }
            boolean pagedChapter = entryIdentity != null;
            String nextUrl = entry.url;
            String firstPageTitle = "";
            StringBuilder combined = new StringBuilder();
            Set<String> visitedPages = new HashSet<>();
            TaskPage prefetched = null;
            long totalHtmlChars = 0;
            int pageCount = 0;
            while (true) {
                if (shouldStop()) return;
                TaskPage page = prefetched == null ? fetch(nextUrl, profile) : prefetched;
                prefetched = null;
                if (!visitedPages.add(canonicalUrl(page.url))) {
                    throw new IllegalArgumentException("章节续页出现循环，未保存不完整章节。");
                }
                if (pagedChapter) {
                    ChapterUrlIdentity currentIdentity = chapterUrlIdentity(page.url);
                    if (!sameChapterIdentity(entryIdentity, currentIdentity)
                            || currentIdentity.page != pageCount + 1L) {
                        throw new IllegalArgumentException("章节续页页面与连续页码不一致，未保存不完整章节。");
                    }
                }
                totalHtmlChars += page.html.length();
                if (totalHtmlChars > MAX_CHAPTER_HTML_CHARS) {
                    throw new IllegalArgumentException("单章页面累计超过 10,000,000 字符，未保存不完整正文。");
                }
                JSONObject result = extractor.chapter(page.html, page.url, profile);
                validateExtractedLinks(result, profile);
                String extractedTitle = cleanText(result.optString("title", ""), 500);
                if (pageCount == 0 && !extractedTitle.isEmpty()) {
                    title = extractedTitle;
                    firstPageTitle = extractedTitle;
                } else if (!extractedTitle.isEmpty() && !firstPageTitle.isEmpty()
                        && !sameChapterTitle(firstPageTitle, extractedTitle)) {
                    throw new IllegalArgumentException("章节续页标题不一致，未保存不完整章节。");
                }
                String pageContent = result.optString("content", "");
                if (pageContent.trim().isEmpty()) throw new IllegalArgumentException("章节页面没有提取到正文。");
                long combinedLength = (long) combined.length() + (combined.length() > 0 ? 1 : 0) + pageContent.length();
                if (combinedLength > MAX_CHAPTER_CONTENT_CHARS) {
                    throw new IllegalArgumentException("单章正文超过 1,000,000 字符，未保存不完整正文。");
                }
                if (combined.length() > 0) combined.append('\n');
                combined.append(pageContent);
                pageCount++;

                String candidate = result.optString("next", "");
                if (candidate == null || candidate.trim().isEmpty() || !pagedChapter) break;
                if (visitedPages.contains(canonicalUrl(candidate))) {
                    throw new IllegalArgumentException("章节续页出现循环，未保存不完整章节。");
                }
                int progression = chapterPageProgression(page.url, candidate);
                if (progression == 0) break;
                if (progression < 0) {
                    throw new IllegalArgumentException("章节续页链接不连续，未保存不完整章节。");
                }
                if (pageCount >= MAX_CHAPTER_PAGES) {
                    throw new IllegalArgumentException("章节超过 100 个续页，未保存不完整正文。");
                }
                TaskPage continuation;
                try { continuation = fetch(candidate, profile); }
                catch (Exception fetchFailure) {
                    throw new IOException("章节续页页面读取失败", fetchFailure);
                }
                if (chapterPageProgression(page.url, continuation.url) != 1) {
                    throw new IllegalArgumentException("章节续页跳转目标与链接不一致，未保存不完整章节。");
                }
                nextUrl = continuation.url;
                prefetched = continuation;
            }
            content = combined.toString();
            success = true;
        } catch (Exception failure) {
            // Do not persist exception strings, page fragments, response headers, or credentials.
            success = false;
            content = "";
            synchronized (progressLock) { chapterFailureHints.add(chapterFailureHint(failure)); }
        }
        if (shouldStop()) return;
        try {
            prepared.store.saveChapter(index + 1, title, content, success);
        } catch (IOException persistenceFailure) {
            fatalMessage = "检查点写入失败；请检查存储空间后继续。";
            aborted.set(true);
            safeCancelFetcher();
            return;
        }
        synchronized (progressLock) {
            progressCompleted++;
            if (!success) progressFailures++;
        }
        notifyProgress();
    }

    private TaskPage fetch(String url, JSONObject profile) throws Exception {
        if (shouldStop()) throw new IOException("download cancelled");
        requireAllowed(url, profile, "请求地址不可信。");
        TaskPage page = fetcher.fetch(url, profile);
        if (page == null || page.url == null || page.html == null) throw new IOException("empty response");
        requireAllowed(page.url, profile, "服务器跳转到未授权地址，已停止下载。");
        return page;
    }

    private void validateExtractedLinks(JSONObject result, JSONObject profile) {
        for (String key : new String[]{"previous", "next", "catalog_url"}) {
            String url = result.optString(key, "");
            if (url != null && !url.trim().isEmpty()) {
                requireAllowed(url, profile, "章节页面包含不可信链接，已停止下载。");
            }
        }
    }

    private List<ChapterEntry> manifestChapters(Properties manifest, JSONObject profile) {
        int total;
        try { total = Integer.parseInt(manifest.getProperty("total", "")); }
        catch (Exception e) { throw new IllegalArgumentException("续传目录总数无效。"); }
        int max = profile.optJSONObject("download").optInt("max_chapters", 0);
        if (total < 1 || total > max) throw new IllegalArgumentException("续传目录总数超出规则上限。");
        ArrayList<ChapterEntry> result = new ArrayList<>(total);
        Set<String> urls = new HashSet<>();
        for (int i = 1; i <= total; i++) {
            String url = manifest.getProperty("chapter." + i + ".url", "");
            String name = cleanText(manifest.getProperty("chapter." + i + ".title", ""), 500);
            requireAllowed(url, profile, "续传目录包含不可信章节地址。");
            if (!urls.add(url)) throw new IllegalArgumentException("续传目录含重复章节地址。");
            result.add(new ChapterEntry(name, url));
        }
        return result;
    }

    private Properties makeManifest(JSONObject profile, String entryUrl, String sourceUrl, String key,
                                    List<ChapterEntry> chapters, JSONObject metadata) throws Exception {
        Properties manifest = new Properties();
        manifest.setProperty("kind", KIND);
        manifest.setProperty("downloadEngineVersion", DOWNLOAD_ENGINE_VERSION);
        manifest.setProperty("profile", profile.toString());
        manifest.setProperty("profileFingerprint", fingerprint(profile));
        manifest.setProperty("entryUrl", entryUrl);
        manifest.setProperty("sourceUrl", sourceUrl);
        manifest.setProperty("title", cleanText(metadata.optString("title", ""), 500));
        manifest.setProperty("author", cleanText(metadata.optString("author", ""), 500));
        manifest.setProperty("intro", cleanText(metadata.optString("intro", ""), 4000));
        manifest.setProperty("sourceName", profile.optJSONObject("site").optString("name", ""));
        manifest.setProperty("total", Integer.toString(chapters.size()));
        manifest.setProperty("bookKey", hash(sourceUrl));
        manifest.setProperty("storeKey", key);
        for (int i = 0; i < chapters.size(); i++) {
            ChapterEntry chapter = chapters.get(i);
            manifest.setProperty("chapter." + (i + 1) + ".url", chapter.url);
            manifest.setProperty("chapter." + (i + 1) + ".title", chapter.name.isEmpty()
                    ? "第" + (i + 1) + "章" : chapter.name);
        }
        return manifest;
    }

    private void notifyPrepared(Prepared prepared) {
        if (listener == null) return;
        synchronized (callbackLock) {
            try { listener.onPrepared(prepared.store, copyProperties(prepared.manifest)); }
            catch (Throwable ignored) { }
        }
    }

    private void notifyProgress() {
        if (listener == null) return;
        synchronized (callbackLock) {
            int completed;
            int failures;
            synchronized (progressLock) {
                completed = progressCompleted;
                failures = progressFailures;
            }
            try { listener.onProgress(completed, currentTotal, failures); }
            catch (Throwable ignored) { }
        }
    }

    private volatile int currentTotal;

    private void finish(boolean paused, String message) {
        if (!finished.compareAndSet(false, true)) return;
        if (listener != null) {
            synchronized (callbackLock) {
                try { listener.onFinished(paused, message == null ? "下载任务结束。" : message); }
                catch (Throwable ignored) { }
            }
        }
    }

    private boolean shouldStop() { return cancelled.get() || aborted.get(); }

    private String failureHintSummary() {
        synchronized (progressLock) {
            if (chapterFailureHints.size() == 1) return chapterFailureHints.iterator().next();
            if (chapterFailureHints.isEmpty()) return "请检查章节规则和网络";
            return "失败原因不止一种，请检查正文规则、续页链接和网络访问";
        }
    }

    private static String chapterFailureHint(Exception failure) {
        String detail = failure == null ? "" : failure.getMessage();
        if (detail != null && detail.contains("章节续页")) {
            return "章节分页未完整读取；请检查 chapter.next 是否指向同一章的连续续页";
        }
        if (detail != null && detail.contains("selector")) {
            return "正文提取规则未命中；请检查 chapter.title、chapter.content 和 paragraph";
        }
        if (failure instanceof IOException) {
            return "网络读取失败；请确认章节页可直接匿名打开并重试";
        }
        if (detail != null && detail.contains("不可信")) {
            return "发现站外章节链接，已按安全规则停止该章";
        }
        return "正文结构不符合当前规则；请检查章节样本和提取规则";
    }

    private void safeCancelFetcher() {
        try { fetcher.cancel(); } catch (Throwable ignored) { }
    }

    private static void requireAllowed(String url, JSONObject profile, String message) {
        if (!SiteProfileValidator.isAllowedUrl(profile, url)) throw new IllegalArgumentException(message);
    }

    private static boolean isV2DownloadEnabled(JSONObject profile) {
        JSONObject download = profile.optJSONObject("download");
        Object version = profile.opt("schema_version");
        return version instanceof Number && "2".equals(version.toString())
                && download != null && Boolean.TRUE.equals(download.opt("enabled"));
    }

    private static JSONArray itemArray(JSONObject catalog) {
        JSONArray items = catalog == null ? null : catalog.optJSONArray("items");
        return items == null ? new JSONArray() : items;
    }

    private static void checkRejectedLinks(JSONObject catalog) {
        if (catalog == null) throw new IllegalArgumentException("目录解析失败。");
        if (catalog.optInt("rejected_links", 0) > 0) {
            throw new IllegalArgumentException("目录含未授权链接，已停止下载。");
        }
    }

    private static String safeMessage(Exception error) {
        String detail = error == null ? "" : error.getMessage();
        if (detail != null && ("请在目录页启动下载。".equals(detail)
                || "目录超过分页上限，未收齐全部章节。".equals(detail)
                || "目录分页出现循环，已停止下载。".equals(detail)
                || "章节数量超过规则上限，目录未完整收取。".equals(detail)
                || "目录包含不可信章节链接，已停止下载。".equals(detail)
                || "下一目录页不可信，已停止下载。".equals(detail)
                || "当前站点规则未启用整本下载。".equals(detail)
                || "当前规则与续传时的规则不一致。".equals(detail)
                || "续传清单与检查点不匹配。".equals(detail)
                || detail.startsWith("目录规则无法解析")
                || detail.startsWith("目录规则未提取到章节")
                || detail.startsWith("目录链接 selector")
                || detail.startsWith("目录入口链接层级")
                || detail.startsWith("目录含未授权链接")
                || detail.startsWith("旧版断点未记录")
                || detail.startsWith("章节续页")
                || detail.startsWith("单章页面累计")
                || detail.startsWith("单章正文")
                || detail.startsWith("章节超过 100 个续页"))) return detail;
        if (detail != null && detail.contains("selector")) {
            return "站点规则与当前页面结构不匹配；请检查目录与正文 selector，并用完整目录页重新预览。";
        }
        if (error instanceof IOException) {
            if (detail != null && detail.startsWith("页面返回 HTTP ")) {
                String status = detail.substring("页面返回 HTTP ".length()).trim();
                if (status.matches("[1-5][0-9]{2}")) return "站点返回 HTTP " + status + "；请确认页面可匿名读取。";
            }
            if (detail != null && (detail.contains("不是 HTML") || detail.contains("超过 2 MB")
                    || detail.contains("HTML 为空") || detail.contains("重定向"))) {
                return "站点未返回可用的静态 HTML；请检查页面限制、跳转和响应类型。";
            }
            return "读取站点页面失败；请检查网络及页面能否匿名访问。";
        }
        if (error instanceof IllegalArgumentException) {
            return "站点规则或目录页格式不匹配；请检查 HTTPS allowlist 和完整目录样本。";
        }
        return "下载准备失败；请检查站点规则和目录链接。";
    }

    private static boolean sameChapterList(List<ChapterEntry> a, List<ChapterEntry> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!a.get(i).url.equals(b.get(i).url) || !a.get(i).name.equals(b.get(i).name)) return false;
        }
        return true;
    }

    private static Properties copyProperties(Properties source) {
        Properties copy = new Properties();
        if (source != null) copy.putAll(source);
        return copy;
    }

    private static JSONObject deepCopy(JSONObject value) {
        try { return new JSONObject(value.toString()); }
        catch (Exception e) { throw new IllegalArgumentException("profile JSON is invalid"); }
    }

    private static String cleanText(String value, int maxChars) {
        if (value == null) return "";
        StringBuilder result = new StringBuilder(Math.min(value.length(), maxChars));
        for (int i = 0; i < value.length() && result.length() < maxChars; i++) {
            char c = value.charAt(i);
            if (!Character.isISOControl(c) || c == '\n' || c == '\t') result.append(c);
        }
        return result.toString().trim();
    }

    private static String canonicalUrl(String url) {
        try {
            URI normalized = new URI(url).normalize();
            String value = normalized.toString();
            int fragment = value.indexOf('#');
            return fragment < 0 ? value : value.substring(0, fragment);
        } catch (Exception ignored) { return url; }
    }

    private static int chapterPageProgression(String currentUrl, String nextUrl) {
        if (currentUrl == null || nextUrl == null || canonicalUrl(currentUrl).equals(canonicalUrl(nextUrl))) return 0;
        ChapterUrlIdentity current = chapterUrlIdentity(currentUrl);
        ChapterUrlIdentity next = chapterUrlIdentity(nextUrl);
        if (current == null || next == null || !current.origin.equals(next.origin)
                || !current.parentPath.equals(next.parentPath) || !current.query.equals(next.query)
                || !current.chapterId.equals(next.chapterId) || !current.extension.equals(next.extension)) return 0;
        return next.page == current.page + 1 ? 1 : -1;
    }

    private static boolean sameChapterIdentity(ChapterUrlIdentity first, ChapterUrlIdentity next) {
        return first != null && next != null && first.origin.equals(next.origin)
                && first.parentPath.equals(next.parentPath) && first.query.equals(next.query)
                && first.chapterId.equals(next.chapterId) && first.extension.equals(next.extension);
    }

    private static ChapterUrlIdentity chapterUrlIdentity(String value) {
        try {
            URI uri = new URI(value).normalize();
            String origin = SiteProfileValidator.originOf(value);
            String path = uri.getRawPath();
            if (origin == null || path == null || path.isEmpty()) return null;
            int slash = path.lastIndexOf('/');
            String parent = slash < 0 ? "" : path.substring(0, slash + 1);
            String filename = slash < 0 ? path : path.substring(slash + 1);
            int dot = filename.lastIndexOf('.');
            if (dot <= 0 || dot == filename.length() - 1) return null;
            String stem = filename.substring(0, dot);
            String extension = filename.substring(dot);
            String chapterId = stem;
            long page = 1;
            int underscore = stem.lastIndexOf('_');
            if (underscore > 0) {
                String suffix = stem.substring(underscore + 1);
                if (asciiDigits(suffix)) {
                    page = Long.parseLong(suffix);
                    if (page < 2) return null;
                    chapterId = stem.substring(0, underscore);
                }
            }
            if (!asciiDigits(chapterId)) return null;
            return new ChapterUrlIdentity(origin, parent, uri.getRawQuery() == null ? "" : uri.getRawQuery(),
                    chapterId, extension, page);
        } catch (Exception ignored) { return null; }
    }

    private static boolean asciiDigits(String value) {
        if (value == null || value.isEmpty()) return false;
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) < '0' || value.charAt(i) > '9') return false;
        }
        return true;
    }

    private static boolean sameChapterTitle(String first, String next) {
        String firstBase = cleanText(first, 500)
                .replaceAll("[（(]\\s*第?\\s*[0-9]+\\s*[/／]\\s*[0-9]+\\s*页\\s*[）)]$", "").trim();
        String nextBase = cleanText(next, 500)
                .replaceAll("[（(]\\s*第?\\s*[0-9]+\\s*[/／]\\s*[0-9]+\\s*页\\s*[）)]$", "").trim();
        return firstBase.equals(nextBase);
    }

    private static String storeKey(String sourceUrl, String profileFingerprint, List<ChapterEntry> chapters) {
        StringBuilder value = new StringBuilder(DOWNLOAD_ENGINE_VERSION).append('\n')
                .append(sourceUrl).append('\n').append(profileFingerprint).append('\n');
        for (ChapterEntry chapter : chapters) value.append(chapter.url.length()).append(':').append(chapter.url)
                .append(chapter.name.length()).append(':').append(chapter.name).append('\n');
        return hash(value.toString());
    }

    static boolean isCurrentCheckpoint(Properties manifest) {
        return manifest != null && DOWNLOAD_ENGINE_VERSION.equals(manifest.getProperty("downloadEngineVersion", ""));
    }

    static String fingerprint(JSONObject profile) {
        return hash(canonicalJson(profile));
    }

    private static String canonicalJson(Object value) {
        if (value instanceof JSONObject) {
            JSONObject object = (JSONObject) value;
            ArrayList<String> keys = new ArrayList<>();
            java.util.Iterator<String> iterator = object.keys();
            while (iterator.hasNext()) keys.add(iterator.next());
            Collections.sort(keys);
            StringBuilder result = new StringBuilder("{");
            for (int i = 0; i < keys.size(); i++) {
                if (i > 0) result.append(',');
                String key = keys.get(i);
                result.append(JSONObject.quote(key)).append(':').append(canonicalJson(object.opt(key)));
            }
            return result.append('}').toString();
        }
        if (value instanceof JSONArray) {
            JSONArray array = (JSONArray) value;
            StringBuilder result = new StringBuilder("[");
            for (int i = 0; i < array.length(); i++) {
                if (i > 0) result.append(',');
                result.append(canonicalJson(array.opt(i)));
            }
            return result.append(']').toString();
        }
        if (value == null || value == JSONObject.NULL) return "null";
        if (value instanceof String) return JSONObject.quote((String) value);
        return value.toString();
    }

    private static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF8));
            StringBuilder result = new StringBuilder(digest.length * 2);
            for (byte b : digest) result.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
            return result.toString();
        } catch (Exception e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }

    private static PageFetcher defaultFetcher() {
        return new PageFetcher() {
            private final SiteHttpClient client = new SiteHttpClient();
            private volatile boolean stopped;

            @Override public TaskPage fetch(String url, JSONObject profile) throws Exception {
                if (stopped) throw new IOException("download cancelled");
                SiteHttpClient.Page page = client.fetch(url, profile);
                return page == null ? null : new TaskPage(page.url, page.html);
            }

            @Override public void cancel() {
                stopped = true;
                try { client.cancel(); } catch (Throwable ignored) { }
            }
        };
    }

    private static Extractor defaultExtractor() {
        return new Extractor() {
            @Override public JSONObject catalog(String html, String pageUrl, JSONObject profile) throws Exception {
                return HtmlProfileExtractor.catalog(html, pageUrl, profile);
            }
            @Override public JSONObject chapter(String html, String pageUrl, JSONObject profile) throws Exception {
                return HtmlProfileExtractor.chapter(html, pageUrl, profile);
            }
            @Override public String catalogUrl(String html, String pageUrl, JSONObject profile) throws Exception {
                return HtmlProfileExtractor.catalogUrl(html, pageUrl, profile);
            }
        };
    }
}
