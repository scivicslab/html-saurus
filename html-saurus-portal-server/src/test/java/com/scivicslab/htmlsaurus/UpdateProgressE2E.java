package com.scivicslab.htmlsaurus;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.assertions.LocatorAssertions;
import com.microsoft.playwright.assertions.PlaywrightAssertions;
import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Browser check that a running update says where it is: beside the button that started it, on the left pane's menu and in
 * the Batch Job list, for Update All Projects and for the update of one project.
 *
 * <p>Starts its own portal over two throw-away projects of one and three pages. The embedding server is a stub on the port
 * of {@code EMBEDDING_SERVER_URL} that keeps a chosen request waiting, so the update stands still while it is looked at.
 * A {@code main()} program outside the build:
 * <pre>
 *   EMBEDDING_SERVER_URL=http://localhost:9912 java -cp &lt;test-classes and a classpath with Playwright&gt; com.scivicslab.htmlsaurus.UpdateProgressE2E
 * </pre>
 * Prints one line per check and exits 1 when any fails.
 */
public class UpdateProgressE2E {

    static int failures = 0;

    /** Waits for the element's text to match, then reports the text it has. */
    static void expect(Page page, String selector, String regex, String what) {
        boolean ok = true;
        try {
            PlaywrightAssertions.assertThat(page.locator(selector)).hasText(Pattern.compile(regex),
                    new LocatorAssertions.HasTextOptions().setTimeout(12_000));
        } catch (AssertionError e) {
            ok = false;
        }
        System.out.println((ok ? "PASS " : "FAIL ") + what + ": " + page.textContent(selector));
        if (!ok) failures++;
    }

    static Path project(Path works, String name, int pages) throws Exception {
        Path dir = works.resolve(name);
        Files.createDirectories(dir.resolve("docs"));
        Files.writeString(dir.resolve("docusaurus.config.js"), "module.exports = {};");
        for (int i = 1; i <= pages; i++) {
            Files.writeString(dir.resolve("docs/Page" + i + ".md"), "---\ntitle: Page" + i + "\n---\n\nText " + i + ".\n");
        }
        BuildStages.build(dir.resolve("docs"), dir.resolve("static-html"), false);
        BuildStages.reindexAll(dir, false);
        return dir;
    }

    public static void main(String[] args) throws Exception {
        Path works = Files.createTempDirectory("update-progress-e2e");
        List<Path> projects = List.of(project(works, "doc_Alpha", 1), project(works, "doc_Beta", 3));

        AtomicInteger untilHeld = new AtomicInteger(3);   // Alpha's page, one of Beta's, then the one that waits
        AtomicReference<Hold> hold = new AtomicReference<>(new Hold());
        HttpServer stub = HttpServer.create(
                new InetSocketAddress("localhost", URI.create(System.getenv("EMBEDDING_SERVER_URL")).getPort()), 0);
        stub.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());   // the request that waits holds no other
        stub.createContext("/", ex -> {
            ex.getRequestBody().readAllBytes();
            if (ex.getRequestURI().getPath().equals("/v1/embeddings") && untilHeld.decrementAndGet() == 0) hold.get().await();
            byte[] out = "{\"data\":[{\"index\":0,\"embedding\":[1.0,0.0]}]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        stub.start();
        HttpServer http = new PortalServer(works, projects, 0, SemanticIndex.load(projects, 5), 0, BasePath.none(), null, false).start();
        try (Playwright pw = Playwright.create()) {
            Browser browser = pw.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
            Page page = browser.newPage();
            page.onPageError(e -> {
                System.out.println("FAIL page error: " + e);
                failures++;
            });
            page.navigate("http://localhost:" + http.getAddress().getPort() + "/");
            page.selectOption("#pane-menu", "projects");
            String menu = "#pane-option-batch";

            // The first project's pages and index are kept waiting: the embedding goes on to the last document all the same.
            Hold others = new Hold();
            var busy = new com.scivicslab.pojoactor.core.ActorSystem("busy", 1);
            for (String dir : List.of("html:static-html", "index:search-index")) {
                String[] d = dir.split(":");
                busy.actorOf(d[0], d).tell(x -> BuildStages.inTurn(x[0],
                        projects.get(0).resolve(x[1]).toAbsolutePath().normalize(), others::await));
            }
            Waits.pause(500);
            page.click("#update-all-projects-btn");
            expect(page, "#update-all-projects-status", "^html \\(1/2\\) doc_Alpha \\| index \\(1/2\\) doc_Alpha \\| "
                    + "embedding \\(2/2\\) doc_Beta, 2/3 documents - \\d+s$",
                    "Update All Projects embeds while the first project's pages and index are not finished");
            page.screenshot(new Page.ScreenshotOptions().setPath(Path.of("/tmp/update-progress.png")));
            others.open();
            expect(page, "#update-all-projects-status", "^html done \\| index done \\| "
                    + "embedding \\(2/2\\) doc_Beta, 2/3 documents - \\d+s$",
                    "Update All Projects says where each of the three is");
            expect(page, menu, "^Batch Job \\(1\\)$", "the menu counts it");
            page.selectOption("#pane-menu", "batch");
            expect(page, "#import-jobs", "html done \\| index done \\| embedding \\(2/2\\) doc_Beta, 2/3 documents", "the Batch Job list says the same");
            hold.get().open();
            busy.terminate();
            expect(page, "#update-all-projects-status", "^2 project\\(s\\) updated", "it finishes");
            expect(page, menu, "^Batch Job$", "the menu counts it no more");

            // One project, its vectors gone so that they are made again.
            page.selectOption("#pane-menu", "projects");
            Files.deleteIfExists(projects.get(1).resolve(SemanticIndexer.EMBED_DIR).resolve(SemanticIndexer.VECTORS_FILE));
            hold.set(new Hold());
            untilHeld.set(3);
            page.evaluate("() => { document.getElementById('action-doc_Beta').value = 'embedding';"
                    + " doAction('doc_Beta', document.createElement('button')); }");
            expect(page, "#status-doc_Beta", "^embedding \\(1/1\\) doc_Beta, 2/3 documents - \\d+s$",
                    "the update of one project says which document it is on");
            expect(page, menu, "^Batch Job \\(1\\)$", "the menu counts it");
            hold.get().open();
            expect(page, "#status-doc_Beta", "^embedding done", "it finishes");
        } finally {
            http.stop(0);
            stub.stop(0);
        }
        System.out.println(failures == 0 ? "All checks passed" : failures + " check(s) failed");
        System.exit(failures == 0 ? 0 : 1);
    }
}
