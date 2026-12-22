package com.shu9999.reader;

public final class SourceNameTest {
    private static int checks;

    public static void main(String[] args) {
        check("书页".equals(SourceName.resolve("https://shu9999.com/", "AU文学", "AU文学")),
                "legacy built-in logo is renamed");
        check("书页".equals(SourceName.resolve("https://www.shu9999.com/book/1/2.html", "", "")),
                "built-in leaf page uses the renamed fallback");
        check("书页".equals(SourceName.resolve("https://shu9999.com/book/1/2.html", "", "Novel - AU文学")),
                "legacy built-in name in the page title is renamed");
        check("Example".equals(SourceName.resolve("https://example.test/", "Example", "")),
                "unrelated site logo is unchanged");
        System.out.println("SourceNameTest: " + checks + " checks passed");
    }

    private static void check(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }
}
