package com.scivicslab.htmlsaurus;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Frame;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Browser check of the portal's left pane after the Search tab (search scopes) and the dropdown menu of the Revise panel
 * and the two-level Projects list were merged: the menu offers every panel, Search is the one shown first, each panel
 * opens from the menu, the choice survives a reload, and a search category set to Only or Exclude narrows each of the three
 * search types in the right pane, while the simple search in the Projects panel looks in every page.
 *
 * <p>Starts its own portal on a free port over two throw-away projects of a series ({@code guide1}, {@code guide2}) and one
 * project of its own ({@code beta}); every page of these holds the word {@code needle}. A fourth project, {@code books}, has
 * more pages about {@code thimble} than a TF-IDF or embedding search returns. The embedding server is a stub this program
 * starts on the port of {@code EMBEDDING_SERVER_URL}. A {@code main()} program outside the build:
 * <pre>
 *   EMBEDDING_SERVER_URL=http://localhost:9911 java -cp &lt;test-classes and a classpath with Playwright&gt; com.scivicslab.htmlsaurus.MergedPortalE2E [&lt;directory for screenshots&gt;]
 * </pre>
 * Prints one line per check and exits 1 when any fails.
 */
public class MergedPortalE2E {

    static int failures = 0;
    static final HttpClient HTTP = HttpClient.newHttpClient();

    static void check(boolean ok, String what, String detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + what + (ok ? "" : ": " + detail));
        if (!ok) failures++;
    }

    static Path project(Path works, String name, String... pages) throws Exception {
        Path dir = works.resolve(name);
        Files.createDirectories(dir.resolve("docs"));
        Files.writeString(dir.resolve("docusaurus.config.js"), "module.exports = {};");
        for (String page : pages) {
            Path md = dir.resolve("docs/" + page + ".md");
            Files.createDirectories(md.getParent());
            Files.writeString(md, "---\ntitle: " + page + "\n---\n\nThe needle is in " + page + ".\n");
        }
        BuildStages.build(dir.resolve("docs"), dir.resolve("static-html"), false);
        BuildStages.reindex(dir.resolve("docs"), dir.resolve("search-index"));
        return dir;
    }

    static String send(String base, String method, String path, String body) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path));
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (body != null) b.header("Content-Type", "application/json");
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).body();
    }

    /** The books: 200 pages that match "thimble" better than beta's one page does. */
    static Path books(Path works) throws Exception {
        Path dir = works.resolve("books");
        Files.createDirectories(dir.resolve("docs"));
        Files.writeString(dir.resolve("docusaurus.config.js"), "module.exports = {};");
        List<SemanticIndexer.DocVec> vectors = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            Files.writeString(dir.resolve("docs/Volume" + i + ".md"), "---\ntitle: Volume" + i + "\n---\n\nthimble thimble thimble\n");
            vectors.add(vector("/Volume" + i + "/", "Volume" + i, 1f, 0f));
        }
        BuildStages.build(dir.resolve("docs"), dir.resolve("static-html"), false);
        BuildStages.reindex(dir.resolve("docs"), dir.resolve("search-index"));
        writeVectors(dir, vectors);
        return dir;
    }

    static SemanticIndexer.DocVec vector(String path, String title, float x, float y) {
        return new SemanticIndexer.DocVec(path, title, "ja", "summary of " + title, title, "/src/" + title + ".md", new float[] {x, y});
    }

    static void writeVectors(Path dir, List<SemanticIndexer.DocVec> vectors) throws Exception {
        SemanticIndexer.writeVectors(dir.resolve(SemanticIndexer.EMBED_DIR).resolve(SemanticIndexer.VECTORS_FILE), vectors);
    }

    /** An embedding server that answers every text with the vector of the books. */
    static HttpServer embeddingStub() throws Exception {
        int port = URI.create(System.getenv("EMBEDDING_SERVER_URL")).getPort();
        HttpServer stub = HttpServer.create(new InetSocketAddress("localhost", port), 0);
        stub.createContext("/v1/embeddings", ex -> {
            ex.getRequestBody().readAllBytes();
            byte[] out = "{\"data\":[{\"index\":0,\"embedding\":[1.0,0.0]}]}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        stub.start();
        return stub;
    }

    public static void main(String[] args) throws Exception {
        Path works = Files.createTempDirectory("merged-portal-e2e");
        List<Path> projects = List.of(project(works, "guide1", "Setup/Install"), project(works, "guide2", "Setup/Daily"),
                project(works, "beta", "Intro", "Thimble"), books(works));
        Files.writeString(works.resolve("beta/docs/Thimble.md"), "---\ntitle: Thimble\n---\n\nA thimble protects the finger that pushes.\n");
        BuildStages.reindex(works.resolve("beta/docs"), works.resolve("beta/search-index"));
        writeVectors(works.resolve("beta"), List.of(vector("/Thimble/", "Thimble", 0.8f, 0.6f)));
        HttpServer embedding = embeddingStub();
        HttpServer http = new PortalServer(works, projects, 0, SemanticIndex.load(projects, 5), 0, BasePath.none(), null, false).start();
        String base = "http://localhost:" + http.getAddress().getPort();
        try (Playwright pw = Playwright.create()) {
            Browser browser = pw.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
            Page page = browser.newPage();
            page.setDefaultTimeout(20_000);
            List<String> errors = new ArrayList<>();
            page.onPageError(e -> errors.add(e.toString()));
            page.navigate(base + "/");
            page.waitForSelector("#pane-menu");

            // The dropdown menu offers every panel, Projects first, and shows the Projects panel on a fresh browser.
            List<String> options = page.locator("#pane-menu option").allInnerTexts();
            check(options.equals(List.of("Projects", "Advanced Search", "Import", "Batch Job", "Export", "Revise")),
                    "the left pane's menu lists Projects first and the five other panels", options.toString());
            check("projects".equals(page.inputValue("#pane-menu")), "Projects is the panel shown on a fresh browser", page.inputValue("#pane-menu"));
            check(page.isVisible("#tab-projects") && !page.isVisible("#tab-advanced-search") && !page.isVisible("#tab-revise"),
                    "only the Projects panel is visible", "projects=" + page.isVisible("#tab-projects"));
            check(page.locator(".tab-btn").count() == 0, "no row of tab buttons is left beside the menu", "" + page.locator(".tab-btn").count());
            check(page.isVisible("#simple-search-input") && !page.isVisible("#search-input"),
                    "the Projects panel starts with the simple search", "");
            page.selectOption("#pane-menu", "advanced-search");
            check(page.isVisible("#tab-advanced-search") && !page.isVisible("#tab-projects"), "Advanced Search opens from the menu", "");
            check(page.isVisible("#search-input") && page.isVisible("#scope-list"), "the Advanced Search panel holds the form and the scopes", "");

            // Each panel opens from the menu; the Projects list is the two-level one.
            page.selectOption("#pane-menu", "projects");
            check(page.isVisible("#tab-projects") && !page.isVisible("#tab-advanced-search"), "Projects opens from the menu", "");
            check(page.locator("details.project-series").count() == 1 && page.locator("details.project-series summary").innerText().startsWith("guide"),
                    "the Projects panel groups guide1 and guide2 as a series and lists beta alone",
                    page.locator("#tab-projects").innerText());
            page.selectOption("#pane-menu", "revise");
            check(page.isVisible("#tab-revise") && !page.isVisible("#tab-projects"), "Revise opens from the menu", "");
            check(page.locator("#tab-revise").innerText().toLowerCase().contains("revis"), "the Revise panel has its content",
                    page.locator("#tab-revise").innerText());
            for (String panel : List.of("import", "batch", "export")) {
                page.selectOption("#pane-menu", panel);
                check(page.isVisible("#tab-" + panel), panel + " opens from the menu", "");
            }

            // The choice is kept for the next visit.
            page.selectOption("#pane-menu", "revise");
            page.reload();
            page.waitForSelector("#pane-menu");
            check("revise".equals(page.inputValue("#pane-menu")) && page.isVisible("#tab-revise"), "a reload keeps the chosen panel", page.inputValue("#pane-menu"));
            // "search" is what a browser stored before the panel became Advanced Search.
            page.evaluate("localStorage.setItem('portal-active-tab', 'search')");
            page.reload();
            page.waitForSelector("#pane-menu");
            check("projects".equals(page.inputValue("#pane-menu")) && page.isVisible("#tab-projects"),
                    "a browser that stored the old Search panel opens Projects", page.inputValue("#pane-menu"));

            // Search scopes through the browser: a ticked category narrows the keyword search in the right pane.
            String scopes = send(base, "GET", "/api/search-scopes", null);
            check(scopes.contains("\"categories\":[]") && scopes.contains("\"rest\""), "/api/search-scopes answers", scopes);
            String added = send(base, "POST", "/api/search-scopes", "{\"name\":\"Install\",\"query\":\"path_idx:\\\\/guide1\\\\/*\"}");
            check(added.contains("\"id\":\"c1\""), "a search category can be added", added);
            page.reload();
            page.selectOption("#pane-menu", "advanced-search");
            page.waitForSelector(".scope-mode");
            check(page.locator(".scope-mode").count() == 2, "the category and Everything else are listed", "" + page.locator(".scope-mode").count());

            String all = searchIn(page, "fulltext", "needle", Map.of());
            check(all.contains("Install") && all.contains("Daily") && all.contains("Intro"), "with no filter every page is found", all);
            String narrowed = searchIn(page, "fulltext", "needle", Map.of("c1", "only"));
            check(narrowed.contains("Install") && !narrowed.contains("Daily") && !narrowed.contains("Intro"),
                    "Only narrows the search to the pages of the category", narrowed);
            String without = searchIn(page, "fulltext", "needle", Map.of("c1", "exclude"));
            check(!without.contains("in Setup/Install") && without.contains("Daily") && without.contains("Intro"),
                    "Exclude leaves the pages of the category out", without);
            check(without.contains("excluding Install"), "the result says what was left out", without);
            String rest = searchIn(page, "fulltext", "needle", Map.of("rest", "only"));
            check(!rest.contains("in Setup/Install") && rest.contains("Daily") && rest.contains("Intro"), "Everything else is the pages no category selects", rest);

            // The books hold more matches than a TF-IDF or embedding search returns; without them the one other page is found.
            send(base, "POST", "/api/search-scopes", "{\"name\":\"Books\",\"query\":\"path_idx:\\\\/books\\\\/*\"}");
            page.reload();
            page.waitForSelector("#scope-mode-c2");
            for (String type : List.of("fulltext", "tfidf", "embedding")) {
                String withBooks = searchIn(page, type, "thimble", Map.of());
                check(withBooks.contains("Volume"), type + " finds the books when nothing is excluded", withBooks);
                String noBooks = searchIn(page, type, "thimble", Map.of("c2", "exclude"));
                check(!noBooks.contains("Volume") && noBooks.contains("Thimble") && noBooks.contains("excluding Books"),
                        type + " with the books excluded finds the page outside them", noBooks);
                // A search from the form on the result page keeps the choice.
                Frame frame = page.frame("doc-frame");
                frame.evaluate("document.querySelector('main').setAttribute('data-old', '1')");
                frame.press("#search-input", "Shift+Enter");
                String again = resultsInFrame(page);
                check(!again.contains("Volume") && again.contains("excluding Books"), type + " again from the result page still leaves the books out", again);
            }
            page.reload();
            page.waitForSelector("#scope-mode-c2");
            check("exclude".equals(page.inputValue("#scope-mode-c2")) && "".equals(page.inputValue("#scope-mode-c1")),
                    "a reload keeps the choice", page.inputValue("#scope-mode-c2"));
            shot(page, args, "advanced-search.png");

            // The simple search looks in every page, whatever is chosen in Advanced Search.
            page.selectOption("#pane-menu", "projects");
            page.click("#simple-search-btn");
            check(page.innerText("#simple-search-status").contains("enter some text"), "an empty simple search asks for text", page.innerText("#simple-search-status"));
            page.fill("#simple-search-input", "one");
            page.press("#simple-search-input", "Enter");
            check("one\n".equals(page.inputValue("#simple-search-input")), "Enter is a newline in the simple search", page.inputValue("#simple-search-input"));
            check("fulltext".equals(page.inputValue("input[name=simple-search-type]:checked")), "Keyword is chosen first", "");
            for (String type : List.of("fulltext", "tfidf", "embedding")) {
                for (boolean keys : new boolean[] {true, false}) {
                    String how = type + (keys ? " with Shift+Enter" : " with the button");
                    blankFrame(page);
                    page.check("input[name=simple-search-type][value=" + type + "]");
                    page.fill("#simple-search-input", "thimble");
                    if (keys) page.press("#simple-search-input", "Shift+Enter"); else page.click("#simple-search-btn");
                    String simple = resultsInFrame(page);
                    check(simple.contains("Volume") && !simple.contains("excluding"), "the simple search looks in every page: " + how, simple);
                    String url = page.frame("doc-frame").url();
                    String route = type.equals("fulltext") ? "/search?" : type.equals("tfidf") ? "/find-related" : "/search-semantic";
                    check(url.contains(route), "it uses the chosen type: " + how, url);
                    check(page.isVisible("#tab-projects"), "the project list stays on screen: " + how, "");
                }
            }
            shot(page, args, "projects.png");
            check(errors.isEmpty(), "no script error on the page", errors.toString());
            browser.close();
        } finally {
            http.stop(0);
            embedding.stop(0);
        }
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void shot(Page page, String[] args, String name) {
        if (args.length > 0) page.screenshot(new Page.ScreenshotOptions().setPath(Path.of(args[0], name)));
    }

    /** Sets the scopes to {@code modes} (the others to No filter), searches in Advanced Search, and returns the text of the results. */
    static String searchIn(Page page, String type, String text, Map<String, String> modes) {
        blankFrame(page);
        page.selectOption("#pane-menu", "advanced-search");
        for (var mode : page.locator(".scope-mode").all()) {
            mode.selectOption(modes.getOrDefault(mode.getAttribute("data-id"), ""));
        }
        page.check("input[name=search-type][value=" + type + "]");
        page.fill("#search-input", text);
        page.click("#search-btn");
        return resultsInFrame(page);
    }

    /** Empties the right pane, so that the results waited for next are not the previous ones. */
    static void blankFrame(Page page) {
        page.evaluate("document.getElementById('doc-frame').src = 'about:blank'");
        for (int i = 0; i < 80; i++) {
            Frame frame = page.frame("doc-frame");
            if (frame == null || frame.url().isEmpty() || frame.url().equals("about:blank")) return;
            page.waitForTimeout(50);
        }
    }

    /** Waits for the results in the right pane and returns their text. */
    static String resultsInFrame(Page page) {
        // Polled from here: the portal's content security policy does not allow the string form of waitForFunction.
        for (int i = 0; i < 100; i++) {
            page.waitForTimeout(200);
            Frame frame = page.frame("doc-frame");
            if (frame == null || !(frame.url().contains("/search") || frame.url().contains("/find-related"))) continue;
            try {
                if (frame.locator("main:not([data-old]) .result-count").count() > 0) return frame.locator("main").innerText();
            } catch (RuntimeException e) {
                // The frame is moving to the next page.
            }
        }
        return "";
    }
}
