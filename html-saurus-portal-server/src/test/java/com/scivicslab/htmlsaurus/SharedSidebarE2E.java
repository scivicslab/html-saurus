package com.scivicslab.htmlsaurus;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Browser check of the sidebar that all pages of a development build share ({@code sidebar.js}), and of a Rebuild
 * that makes the pages of changed documents only (ChangedPagesOnlyRebuild_261225_oo01).
 *
 * <p>Starts its own portal on a free port over a throw-away project. A {@code main()} program outside the build:
 * <pre>
 *   java -cp &lt;test-classes and a classpath with Playwright&gt; com.scivicslab.htmlsaurus.SharedSidebarE2E
 * </pre>
 */
public class SharedSidebarE2E {

    private static final String PROJECT = "/doc_shared/";

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        Path works = Files.createTempDirectory("shared-sidebar-e2e-");
        Path docs = works.resolve("doc_shared/docs");
        Files.createDirectories(docs.getParent().resolve("static"));
        Files.writeString(docs.getParent().resolve("docusaurus.config.js"), "module.exports = { title: 'Shared' };\n");
        for (String section : List.of("alpha", "beta")) {
            for (String chapter : List.of("one", "two")) {
                write(docs.resolve(section + "/" + chapter + "/first.md"), section + " " + chapter + " first");
                write(docs.resolve(section + "/" + chapter + "/second.md"), section + " " + chapter + " second");
            }
        }
        int port;
        try (var socket = new java.net.ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        Process portal = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), "com.scivicslab.htmlsaurus.PortalServerMain",
                "serve", "-d", works.toString(), "-p", String.valueOf(port), "--refresh-hours", "0")
                .redirectErrorStream(true).redirectOutput(works.resolve("portal.log").toFile()).start();
        try (Playwright playwright = Playwright.create(); Browser browser = playwright.chromium().launch()) {
            String base = "http://localhost:" + port + PROJECT;
            waitFor(base + "sidebar.js");
            BrowserContext context = browser.newContext();
            Page page = context.newPage();
            List<String> errors = new ArrayList<>();
            page.onPageError(errors::add);

            page.navigate(base + "alpha/one/second/");
            check("S-1: the page is marked in the sidebar, and only it",
                    page.locator("nav.side a.active").allTextContents().equals(List.of("alpha one second")));
            check("S-2: the directory of the page is open, the other one is not",
                    link(page, "alpha one first").isVisible() && !link(page, "alpha two first").isVisible());
            check("S-3: a page of a section shows the entries of that section only", link(page, "beta one first").count() == 0);

            page.locator("nav.side .cat-header[data-cat]").nth(1).click();
            check("S-4: a click opens the other directory", link(page, "alpha two first").isVisible());
            link(page, "alpha two first").click();
            check("S-5: its link leads to the page", page.url().equals(base + "alpha/two/first/")
                    && page.locator("nav.side a.active").allTextContents().equals(List.of("alpha two first")));
            check("S-6: the directories stay open on the next page", link(page, "alpha one first").isVisible());

            check("B-1: what to rebuild", page.locator("#rebuild-stage option").allTextContents()
                    .equals(List.of("HTML", "HTML (full)", "All")));
            Path untouched = works.resolve("doc_shared/static-html/alpha/one/first/index.html");
            var before = Files.getLastModifiedTime(untouched);
            write(docs.resolve("alpha/two/third.md"), "alpha two third");
            Files.delete(docs.resolve("alpha/two/second.md"));
            page.locator("#rebuild-btn").click();
            Path added = works.resolve("doc_shared/static-html/alpha/two/third/index.html");
            for (int i = 0; i < 100 && !Files.exists(added); i++) page.waitForTimeout(100);
            page.waitForTimeout(1000);
            page.navigate(base + "alpha/one/first/");
            check("B-2: a page that was not made again shows the added document, and not the removed one",
                    before.equals(Files.getLastModifiedTime(untouched))
                    && link(page, "alpha two third").isVisible() && link(page, "alpha two second").count() == 0);
            link(page, "alpha two third").click();
            check("B-3: and its link leads to the new page", page.locator("h1").first().textContent().contains("alpha two third"));
            check("B-4: the page of the removed document is gone",
                    !Files.exists(works.resolve("doc_shared/static-html/alpha/two/second")));

            page.setViewportSize(390, 800);
            page.navigate(base + "beta/one/first/");
            check("M-1: on a phone the sidebar is out of sight", !inView(page));
            page.locator("#menu-toggle").click();
            page.waitForTimeout(500);
            check("M-2: the menu button brings it in, with the page marked",
                    inView(page) && page.locator("nav.side a.active").allTextContents().equals(List.of("beta one first")));
            link(page, "beta one second").click();
            check("M-3: its links work there", page.url().equals(base + "beta/one/second/"));
            check("E-1: no script error on any page: " + errors, errors.isEmpty());
        } finally {
            portal.destroy();
        }
        System.out.printf("%nResults: %d passed, %d failed%n", passed, failed);
        if (failed > 0) System.exit(1);
    }

    private static com.microsoft.playwright.Locator link(Page page, String title) {
        return page.locator("nav.side li > a[title='" + title + "']");
    }

    private static boolean inView(Page page) {
        return (Boolean) page.evaluate("() => { var r = document.getElementById('sidebar').getBoundingClientRect(); return r.right > 1 && getComputedStyle(document.getElementById('sidebar')).display !== 'none'; }");
    }

    private static void write(Path file, String title) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "---\ntitle: " + title + "\n---\n\n# " + title + "\n\nText.\n");
    }

    private static void waitFor(String url) throws Exception {
        for (int i = 0; i < 300; i++) {
            try {
                var connection = (java.net.HttpURLConnection) java.net.URI.create(url).toURL().openConnection();
                if (connection.getResponseCode() == 200) return;
            } catch (java.io.IOException e) {
                // not up yet
            }
            Thread.sleep(200);
        }
        throw new IllegalStateException("no answer from " + url);
    }

    private static void check(String what, boolean ok) {
        System.out.println((ok ? "PASS: " : "FAIL: ") + what);
        if (ok) passed++; else failed++;
    }
}
