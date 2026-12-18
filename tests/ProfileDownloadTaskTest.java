package com.shu9999.reader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Offline, dependency-free regression checks. Run this class with the app classes and org.json. */
public final class ProfileDownloadTaskTest {
    private static final String ENTRY = "https://example.test/catalog";
    private static final String PAGE_2 = "https://example.test/catalog?page=2";
    private static final String CH_A = "https://example.test/ch/a";
    private static final String CH_B = "https://example.test/ch/b";
    private static final String CHAPTER_1 = "https://example.test/chapter/123.html";
    private static final String CHAPTER_2 = "https://example.test/chapter/123_2.html";
    private static final String CHAPTER_3 = "https://example.test/chapter/123_3.html";
    private static final String CHAPTER_4 = "https://example.test/chapter/123_4.html";
    private static final String CHAPTER_NEXT = "https://example.test/chapter/456.html";

    public static void main(String[] args) throws Exception {
        testPaginationDeduplicatesAndPreservesOrder();
        testChapterPagesJoinAndRetryAtomically();
        testChapterPaginationRejectsGapsAndRedirects();
        testResumeRetriesOnlyMissingAndFailed();
        testConcurrencyIsBoundedAt32();
        testCancelDisconnectsAndWaitsForWorkers();
        testInvalidManifestMakesNoRequest();
        System.out.println("ProfileDownloadTaskTest: all checks passed");
    }

    private static void testPaginationDeduplicatesAndPreservesOrder() throws Exception {
        File root = tempDirectory("profile-order");
        Fixture fixture = new Fixture();
        fixture.pageHtml.put(PAGE_2, "CAT2");
        fixture.catalogs.put("CAT1", catalog("A", "Alice", "about", item("A", CH_A), PAGE_2));
        fixture.catalogs.put("CAT2", catalog("A", "Alice", "about",
                item("A duplicate", CH_A), item("B", CH_B), ""));
        fixture.chapters.put("BODY_A", chapter("A title", "A body"));
        fixture.chapters.put("BODY_B", chapter("B title", "B body"));
        fixture.pageHtml.put(CH_A, "BODY_A");
        fixture.pageHtml.put(CH_B, "BODY_B");
        RecordingListener listener = new RecordingListener();

        newTask(root, fixture, 1, listener).run(ENTRY, "CAT1", null, null);

        check(listener.finished.get() == 1, "completion callback count");
        check(listener.prepared.get() == 1, "prepared callback count");
        check(!listener.paused, "normal download should not pause");
        check("2".equals(listener.manifest.getProperty("total")), "duplicate chapter URLs should be removed");
        check(CH_A.equals(listener.manifest.getProperty("chapter.1.url")), "chapter A order");
        check(CH_B.equals(listener.manifest.getProperty("chapter.2.url")), "chapter B order");
        check(fixture.requests.equals(list(PAGE_2, CH_A, CH_B)), "catalog and chapter request order: " + fixture.requests);
        check("A title".equals(listener.store.readChapter(1).title), "chapter A saved");
        check("B title".equals(listener.store.readChapter(2).title), "chapter B saved");
        deleteTree(root);
    }

    private static void testResumeRetriesOnlyMissingAndFailed() throws Exception {
        File root = tempDirectory("profile-resume");
        Fixture first = simpleFixture();
        first.failOnce.add(CH_B);
        RecordingListener initial = new RecordingListener();
        newTask(root, first, 1, initial).run(ENTRY, "CAT", null, null);
        check(initial.store.readChapter(1) != null && initial.store.readChapter(1).success,
                "first chapter should be successful on initial run");
        check(initial.store.readChapter(2) != null && !initial.store.readChapter(2).success,
                "second chapter failure should be checkpointed");

        Fixture resumed = simpleFixture();
        RecordingListener continued = new RecordingListener();
        newTask(root, resumed, 2, continued).run(ENTRY, null, initial.store, initial.manifest);
        check(resumed.requestCounts.get(CH_A) == null, "successful chapter must not be fetched again");
        check(Integer.valueOf(1).equals(resumed.requestCounts.get(CH_B)), "failed chapter should be retried once");
        check(continued.store.readChapter(2).success, "retried chapter should replace its failed checkpoint");
        check(continued.finished.get() == 1, "resume completion callback count");
        deleteTree(root);
    }

    private static void testChapterPagesJoinAndRetryAtomically() throws Exception {
        File root = tempDirectory("profile-paged-chapter");
        Fixture failedFixture = pagedChapterFixture();
        failedFixture.failOnce.add(CHAPTER_2);
        RecordingListener failed = new RecordingListener();
        newTask(root, failedFixture, 1, failed).run(ENTRY, "CAT", null, null);
        DownloadCheckpointStore.ChapterResult failedChapter = failed.store.readChapter(1);
        check(failedChapter != null && !failedChapter.success && failedChapter.content.isEmpty(),
                "a failed continuation must not checkpoint a partial chapter as success");
        check(failed.message.contains("章节分页未完整读取"),
                "continuation errors should identify the failed page chain: " + failed.message);
        check(!failedFixture.requests.contains(CHAPTER_NEXT), "stop when next points to a new chapter id");

        Fixture retryFixture = pagedChapterFixture();
        RecordingListener retried = new RecordingListener();
        newTask(root, retryFixture, 1, retried).run(ENTRY, null, failed.store, failed.manifest);
        DownloadCheckpointStore.ChapterResult saved = retried.store.readChapter(1);
        check(saved != null && saved.success, "complete paged chapter should save after retry");
        check("第一页\n第二页\n第三页".equals(saved.content),
                "all and only same-chapter pages should be joined: " + saved.content);
        check(Integer.valueOf(1).equals(retryFixture.requestCounts.get(CHAPTER_1)), "first page should be fetched once");
        check(Integer.valueOf(1).equals(retryFixture.requestCounts.get(CHAPTER_2)), "second page should be fetched once");
        check(Integer.valueOf(1).equals(retryFixture.requestCounts.get(CHAPTER_3)), "third page should be fetched once");
        check(!retryFixture.requests.contains(CHAPTER_NEXT), "do not fetch the next chapter from chapter.next");
        deleteTree(root);
    }

    private static Fixture pagedChapterFixture() throws Exception {
        Fixture fixture = new Fixture();
        fixture.catalogs.put("CAT", catalog("Book", "Author", "Intro", item("First", CHAPTER_1)));
        fixture.pageHtml.put(CHAPTER_1, "PAGE1");
        fixture.pageHtml.put(CHAPTER_2, "PAGE2");
        fixture.pageHtml.put(CHAPTER_3, "PAGE3");
        fixture.pageHtml.put(CHAPTER_NEXT, "NEXT_BOOK_CHAPTER");
        fixture.chapters.put("PAGE1", chapter("第一章（第1/3页）", "第一页", CHAPTER_2));
        fixture.chapters.put("PAGE2", chapter("第一章（第2/3页）", "第二页", CHAPTER_3));
        fixture.chapters.put("PAGE3", chapter("第一章（第3/3页）", "第三页", CHAPTER_NEXT));
        fixture.chapters.put("NEXT_BOOK_CHAPTER", chapter("第二章", "不应拼入", ""));
        return fixture;
    }

    private static void testChapterPaginationRejectsGapsAndRedirects() throws Exception {
        assertBrokenPagedChapter(CHAPTER_4, null, "a page-number gap must fail the whole chapter");
        assertBrokenPagedChapter(CHAPTER_1, null, "a continuation cycle must fail the whole chapter");
        assertBrokenPagedChapter(CHAPTER_3, CHAPTER_NEXT,
                "a continuation redirect to another chapter must fail the whole chapter");
        File root = tempDirectory("profile-self-page");
        Fixture fixture = new Fixture();
        fixture.catalogs.put("CAT", catalog("Book", "Author", "Intro", item("First", CHAPTER_1)));
        fixture.pageHtml.put(CHAPTER_1, "PAGE1");
        fixture.chapters.put("PAGE1", chapter("第一章", "第一页", CHAPTER_1));
        RecordingListener listener = new RecordingListener();
        newTask(root, fixture, 1, listener).run(ENTRY, "CAT", null, null);
        DownloadCheckpointStore.ChapterResult saved = listener.store.readChapter(1);
        check(saved != null && !saved.success && saved.content.isEmpty(),
                "a first-page self-link must fail rather than masquerade as end-of-chapter");
        deleteTree(root);
    }

    private static void assertBrokenPagedChapter(String secondNext, String redirectSecondPage, String message)
            throws Exception {
        File root = tempDirectory("profile-broken-page");
        Fixture fixture = new Fixture();
        fixture.catalogs.put("CAT", catalog("Book", "Author", "Intro", item("First", CHAPTER_1)));
        fixture.pageHtml.put(CHAPTER_1, "PAGE1");
        fixture.pageHtml.put(CHAPTER_2, "PAGE2");
        fixture.pageHtml.put(CHAPTER_3, "PAGE3");
        fixture.pageHtml.put(CHAPTER_4, "PAGE4");
        fixture.chapters.put("PAGE1", chapter("第一章", "第一页", CHAPTER_2));
        fixture.chapters.put("PAGE2", chapter("第一章", "第二页", secondNext));
        fixture.chapters.put("PAGE3", chapter("第一章", "第三页", ""));
        if (redirectSecondPage != null) fixture.finalUrls.put(CHAPTER_2, redirectSecondPage);
        RecordingListener listener = new RecordingListener();
        newTask(root, fixture, 1, listener).run(ENTRY, "CAT", null, null);
        DownloadCheckpointStore.ChapterResult saved = listener.store.readChapter(1);
        check(saved != null && !saved.success && saved.content.isEmpty(), message);
        if (CHAPTER_4.equals(secondNext)) check(!fixture.requests.contains(CHAPTER_4), "do not fetch a skipped page suffix");
        if (CHAPTER_1.equals(secondNext)) check(Integer.valueOf(1).equals(fixture.requestCounts.get(CHAPTER_1)),
                "do not fetch a previous page when a continuation cycles");
        deleteTree(root);
    }

    private static void testConcurrencyIsBoundedAt32() throws Exception {
        File root = tempDirectory("profile-concurrency");
        final Fixture fixture = new Fixture();
        JSONArray items = new JSONArray();
        for (int i = 0; i < 48; i++) {
            String url = "https://example.test/ch/" + i;
            items.put(item("Chapter " + i, url));
            fixture.pageHtml.put(url, "BODY_" + i);
            fixture.chapters.put("BODY_" + i, chapter("Title " + i, "Body " + i));
        }
        fixture.catalogs.put("CAT", catalog("Book", "Author", "Intro", items, ""));
        fixture.blockChapterRequests = true;
        fixture.first32 = new CountDownLatch(32);
        fixture.release = new CountDownLatch(1);
        RecordingListener listener = new RecordingListener();
        ProfileDownloadTask task = newTask(root, fixture, 32, listener);
        Thread runner = new Thread(new Runnable() {
            @Override public void run() { task.run(ENTRY, "CAT", null, null); }
        }, "profile-test-runner");
        runner.start();
        check(fixture.first32.await(8, TimeUnit.SECONDS), "32 workers should reach the blocked fetch gate");
        check(fixture.maxActive.get() == 32, "in-flight request cap should be exactly 32");
        fixture.release.countDown();
        runner.join(15000L);
        check(!runner.isAlive(), "bounded worker task should finish");
        check(listener.finished.get() == 1, "concurrency completion callback count");
        deleteTree(root);
    }

    private static void testCancelDisconnectsAndWaitsForWorkers() throws Exception {
        File root = tempDirectory("profile-cancel");
        final Fixture fixture = new Fixture();
        fixture.catalogs.put("CAT", catalog("Book", "Author", "Intro", item("A", CH_A), ""));
        fixture.pageHtml.put(CH_A, "BODY_A");
        fixture.chapters.put("BODY_A", chapter("A", "body"));
        fixture.blockChapterRequests = true;
        fixture.first32 = new CountDownLatch(1);
        fixture.release = new CountDownLatch(1);
        RecordingListener listener = new RecordingListener();
        final ProfileDownloadTask task = newTask(root, fixture, 4, listener);
        Thread runner = new Thread(new Runnable() {
            @Override public void run() { task.run(ENTRY, "CAT", null, null); }
        }, "profile-cancel-runner");
        runner.start();
        check(fixture.first32.await(5, TimeUnit.SECONDS), "chapter request should start before cancellation");
        task.cancel();
        runner.join(8000L);
        check(!runner.isAlive(), "cancel must wait until worker exits then finish");
        check(listener.finished.get() == 1 && listener.paused, "cancel should finish once as paused");
        check(listener.store.readChapter(1) == null, "cancelled in-flight fetch should not write a partial chapter");
        deleteTree(root);
    }

    private static void testInvalidManifestMakesNoRequest() throws Exception {
        File root = tempDirectory("profile-bad-manifest");
        Fixture fixture = simpleFixture();
        RecordingListener listener = new RecordingListener();
        DownloadCheckpointStore store = new DownloadCheckpointStore(new File(root, "invalid"));
        Properties invalid = new Properties();
        invalid.setProperty("kind", "not-profile-v2");
        newTask(root, fixture, 2, listener).run(ENTRY, null, store, invalid);
        check(fixture.requests.isEmpty(), "invalid manifest must fail before any request");
        check(listener.finished.get() == 1, "invalid manifest completion callback count");
        check(listener.prepared.get() == 0, "invalid manifest must not emit onPrepared");
        deleteTree(root);
    }

    private static ProfileDownloadTask newTask(File root, Fixture fixture, int concurrency,
                                               RecordingListener listener) throws Exception {
        return new ProfileDownloadTask(root, profile(), concurrency, listener, fixture, fixture);
    }

    private static Fixture simpleFixture() throws Exception {
        Fixture fixture = new Fixture();
        fixture.catalogs.put("CAT", catalog("Book", "Author", "Intro", item("A", CH_A), item("B", CH_B)));
        fixture.pageHtml.put(CH_A, "BODY_A");
        fixture.pageHtml.put(CH_B, "BODY_B");
        fixture.chapters.put("BODY_A", chapter("A", "body A"));
        fixture.chapters.put("BODY_B", chapter("B", "body B"));
        return fixture;
    }

    private static JSONObject profile() throws Exception {
        return new JSONObject("{" +
                "\"schema_version\":2," +
                "\"site\":{\"name\":\"Fixture\",\"home_url\":\"https://example.test/\",\"allowed_origins\":[\"https://example.test\"]}," +
                "\"book\":{\"title\":\"h1\",\"author\":\"\",\"description\":\"\",\"catalog_url\":\"\"}," +
                "\"catalog\":{\"container\":\"\",\"item\":\"a\",\"title\":\"a\",\"url\":\"a\",\"next_page\":\"a.next\"}," +
                "\"chapter\":{\"title\":\"h1\",\"content\":\".body\",\"paragraph\":\".body p\",\"previous\":\"\",\"next\":\"\",\"exclude\":[]}," +
                "\"sample\":{\"page_url\":\"https://example.test/sample\",\"page_type\":\"chapter\"}," +
                "\"download\":{\"enabled\":true,\"catalog_url\":\"a.catalog\",\"max_catalog_pages\":10,\"max_chapters\":100}" +
                "}");
    }

    private static JSONObject catalog(String title, String author, String intro, JSONObject... values) throws Exception {
        String next = "";
        JSONObject[] items = values;
        if (values.length > 0 && "__NEXT__".equals(values[values.length - 1].optString("__next", ""))) {
            next = values[values.length - 1].optString("url", "");
            items = new JSONObject[values.length - 1];
            System.arraycopy(values, 0, items, 0, items.length);
        }
        return catalog(title, author, intro, items, next);
    }

    private static JSONObject catalog(String title, String author, String intro,
                                      JSONObject item, String next) throws Exception {
        return catalog(title, author, intro, new JSONObject[]{item}, next);
    }

    private static JSONObject catalog(String title, String author, String intro,
                                      JSONObject item1, JSONObject item2, String next) throws Exception {
        return catalog(title, author, intro, new JSONObject[]{item1, item2}, next);
    }

    private static JSONObject catalog(String title, String author, String intro,
                                      JSONArray items, String next) throws Exception {
        JSONObject result = metadata(title, author, intro);
        result.put("items", items);
        result.put("next_page", next);
        result.put("rejected_links", 0);
        return result;
    }

    private static JSONObject catalog(String title, String author, String intro,
                                      JSONObject[] items, String next) throws Exception {
        JSONArray array = new JSONArray();
        for (JSONObject item : items) array.put(item);
        return catalog(title, author, intro, array, next);
    }

    private static JSONObject metadata(String title, String author, String intro) throws Exception {
        JSONObject result = new JSONObject();
        result.put("title", title);
        result.put("author", author);
        result.put("intro", intro);
        return result;
    }

    private static JSONObject item(String name, String url) throws Exception {
        JSONObject result = new JSONObject();
        result.put("name", name);
        result.put("url", url);
        return result;
    }

    private static JSONObject chapter(String title, String content) throws Exception {
        return chapter(title, content, "");
    }

    private static JSONObject chapter(String title, String content, String next) throws Exception {
        JSONObject result = new JSONObject();
        result.put("title", title);
        result.put("content", content);
        result.put("previous", "");
        result.put("next", next);
        result.put("catalog_url", "");
        return result;
    }

    private static List<String> list(String... values) {
        ArrayList<String> list = new ArrayList<>();
        Collections.addAll(list, values);
        return list;
    }

    private static File tempDirectory(String prefix) throws IOException {
        File base = File.createTempFile(prefix, "-test");
        if (!base.delete() || !base.mkdir()) throw new IOException("cannot create test directory");
        return base;
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static final class RecordingListener implements ProfileDownloadTask.Listener {
        final AtomicInteger prepared = new AtomicInteger();
        final AtomicInteger finished = new AtomicInteger();
        volatile boolean paused;
        volatile DownloadCheckpointStore store;
        volatile Properties manifest;
        volatile String message = "";

        @Override public void onPrepared(DownloadCheckpointStore value, Properties properties) {
            prepared.incrementAndGet();
            store = value;
            manifest = properties;
        }

        @Override public void onProgress(int completed, int total, int failures) { }

        @Override public void onFinished(boolean isPaused, String message) {
            paused = isPaused;
            this.message = message;
            finished.incrementAndGet();
        }
    }

    private static final class Fixture implements ProfileDownloadTask.PageFetcher,
            ProfileDownloadTask.Extractor {
        final Map<String, String> pageHtml = Collections.synchronizedMap(new HashMap<String, String>());
        final Map<String, JSONObject> catalogs = Collections.synchronizedMap(new HashMap<String, JSONObject>());
        final Map<String, JSONObject> chapters = Collections.synchronizedMap(new HashMap<String, JSONObject>());
        final Map<String, String> finalUrls = Collections.synchronizedMap(new HashMap<String, String>());
        final Map<String, Integer> requestCounts = Collections.synchronizedMap(new HashMap<String, Integer>());
        final Set<String> failOnce = Collections.synchronizedSet(new HashSet<String>());
        final List<String> requests = Collections.synchronizedList(new ArrayList<String>());
        final AtomicInteger active = new AtomicInteger();
        final AtomicInteger maxActive = new AtomicInteger();
        volatile boolean cancelled;
        volatile boolean blockChapterRequests;
        volatile CountDownLatch first32 = new CountDownLatch(0);
        volatile CountDownLatch release = new CountDownLatch(0);

        @Override public ProfileDownloadTask.TaskPage fetch(String url, JSONObject profile) throws Exception {
            if (cancelled) throw new IOException("cancelled");
            requests.add(url);
            synchronized (requestCounts) {
                Integer count = requestCounts.get(url);
                requestCounts.put(url, count == null ? 1 : count + 1);
            }
            int current = active.incrementAndGet();
            updateMax(maxActive, current);
            try {
                if (url.contains("/ch/") && blockChapterRequests) {
                    first32.countDown();
                    if (!release.await(10, TimeUnit.SECONDS) || cancelled) throw new IOException("cancelled");
                }
                synchronized (failOnce) {
                    if (failOnce.remove(url)) throw new IOException("fixture failure");
                }
                String html = pageHtml.containsKey(url) ? pageHtml.get(url) : url;
                return new ProfileDownloadTask.TaskPage(finalUrls.containsKey(url) ? finalUrls.get(url) : url, html);
            } finally {
                active.decrementAndGet();
            }
        }

        @Override public void cancel() {
            cancelled = true;
            release.countDown();
        }

        @Override public JSONObject catalog(String html, String pageUrl, JSONObject profile) throws Exception {
            JSONObject result = catalogs.get(html);
            return result == null ? emptyCatalog() : result;
        }

        @Override public JSONObject chapter(String html, String pageUrl, JSONObject profile) {
            JSONObject result = chapters.get(html);
            if (result == null) throw new IllegalArgumentException("no chapter fixture");
            return result;
        }

        @Override public String catalogUrl(String html, String pageUrl, JSONObject profile) { return ""; }

        private static JSONObject emptyCatalog() throws Exception {
            JSONObject result = new JSONObject();
            result.put("items", new JSONArray());
            result.put("next_page", "");
            result.put("rejected_links", 0);
            return result;
        }

        private static void updateMax(AtomicInteger max, int value) {
            int prior;
            do {
                prior = max.get();
                if (prior >= value) return;
            } while (!max.compareAndSet(prior, value));
        }
    }
}
