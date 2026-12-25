package com.scivicslab.htmlsaurus;

import com.microsoft.playwright.*;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * E2E test for the portal sidebar's Import tab (top-level tab, alongside Projects — Search lives
 * inside the Projects tab). Import has a type dropdown (#import-type: PDF / Word / Text / Web page /
 * Video) rather than sub-tabs. PDF and Word take a server-side file path, not a browser upload;
 * Web page and Video take a URL.
 *
 * <p>Requires an already-running dev-mode portal with at least one project named {@code proj1}
 * that has a {@code docs/} directory:
 * <pre>
 *   java -jar html-saurus-portal-server.jar serve -d &lt;worksDir&gt; -p 8600
 * </pre>
 *
 * <p>Run:
 * <pre>
 *   mvn test-compile exec:java \
 *     -Dexec.mainClass=com.scivicslab.htmlsaurus.ImportTabE2E \
 *     -Dexec.classpathScope=test
 *
 *   # Override URL:
 *   PORTAL_URL=http://localhost:28008 mvn test-compile exec:java \
 *     -Dexec.mainClass=com.scivicslab.htmlsaurus.ImportTabE2E \
 *     -Dexec.classpathScope=test
 * </pre>
 */
public class ImportTabE2E {

    private static final String BASE_URL = System.getenv().getOrDefault("PORTAL_URL", "http://localhost:8600");

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        try (Playwright playwright = Playwright.create()) {
            Browser browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true));
            if (args.length > 0 && args[0].equals("text")) {
                // Only the type picker and the Text import: needs no OCR server.
                runSubTabSwitching(browser);
                runTextImport(browser);
                runLongTextImport(browser);
            } else if (args.length > 0 && args[0].equals("chapters")) {
                // Only the chapter option: needs no OCR server and no model server.
                runChapterOption(browser);
                runBulkChapterOption(browser);
            } else {
                runSubTabSwitching(browser);
                runWordImport(browser);
                runTextImport(browser);
                runLongTextImport(browser);
                runWebImport(browser);
                runPdfImportWithImage(browser);
                runReloadDoesNotLoseState(browser);
                runChapterOption(browser);
                runBulkChapterOption(browser);
            }
        }
        System.out.printf("%nResults: %d passed, %d failed%n", passed, failed);
        if (failed > 0) System.exit(1);
    }

    private static void runSubTabSwitching(Browser browser) {
        withPage("T-0: Projects tab (with the one-line search) visible by default, Import tab hidden", browser, page -> {
            page.navigate(BASE_URL + "/");
            page.waitForLoadState();
            check(page.isVisible("#tab-projects"), "#tab-projects must be visible on load");
            check(page.isVisible("#simple-search-input"), "the one-line search must be inside the Projects tab");
            check(!page.isVisible("#tab-import"), "#tab-import must be hidden on load");
        });

        withPage("T-1: clicking Import tab shows it (PDF sub-panel visible, Word hidden)", browser, page -> {
            page.navigate(BASE_URL + "/");
            page.waitForLoadState();
            page.selectOption("#pane-menu", "import");
            check(page.isVisible("#tab-import"), "#tab-import must be visible after click");
            check(!page.isVisible("#tab-projects"), "#tab-projects must be hidden after click");
            check(page.isVisible("#import-panel-pdf"), "#import-panel-pdf must be visible by default within Import");
            check(!page.isVisible("#import-panel-word"), "#import-panel-word must be hidden by default within Import");
            check(!page.isVisible("#import-panel-web"), "#import-panel-web must be hidden by default within Import");
            check(!page.isVisible("#import-panel-video"), "#import-panel-video must be hidden by default within Import");
        });

        withPage("T-2: each type in the dropdown shows its own panel and hides the others", browser, page -> {
            page.navigate(BASE_URL + "/");
            page.waitForLoadState();
            page.selectOption("#pane-menu", "import");
            String[] types = {"word", "text", "web", "video", "pdf"};
            for (String type : types) {
                page.selectOption("#import-type", type);
                for (String other : types) {
                    boolean shown = page.isVisible("#import-panel-" + other);
                    check(shown == other.equals(type),
                            "selecting " + type + ": #import-panel-" + other
                            + " must be " + (other.equals(type) ? "visible" : "hidden"));
                }
            }
        });

        withPage("T-3: project dropdowns are populated from the project list", browser, page -> {
            page.navigate(BASE_URL + "/");
            page.waitForLoadState();
            page.selectOption("#pane-menu", "import");
            for (String type : new String[] {"pdf", "word", "text", "web", "video"}) {
                page.selectOption("#import-type", type);
                int count = ((Number) page.evalOnSelector(
                        "#import-" + type + "-project", "el => el.options.length")).intValue();
                check(count > 0, "#import-" + type + "-project must have at least one option");
            }
        });
    }

    private static void runWordImport(Browser browser) {
        withPage("W-1: importing a real .docx by server path writes a Markdown file and reports success", browser, page -> {
            try {
                Path docx = Files.createTempFile("e2e-fixture-", ".docx");
                Files.write(docx, buildFixtureDocx());
                page.navigate(BASE_URL + "/");
                page.waitForLoadState();
                page.selectOption("#pane-menu", "import");
                page.selectOption("#import-type", "word");
                page.selectOption("#import-word-project", "proj1");
                page.fill("#import-word-dest", "e2e-import-test");
                page.fill("#import-word-title", "E2E Import Test");
                page.fill("#import-word-path", docx.toAbsolutePath().toString());
                page.click("#import-word-start");
                // CSP has no 'unsafe-eval', so page.waitForFunction() (which evals a predicate in the
                // page) is unusable here — poll from the Java side instead.
                String progressText = "";
                for (int i = 0; i < 100; i++) {
                    progressText = page.textContent("#import-progress");
                    if (progressText.contains("Done:") || progressText.contains("Error")) break;
                    page.waitForTimeout(100);
                }
                check(progressText.contains("Done:"), "progress must report success, got: " + progressText);
            } catch (Exception e) {
                throw new AssertionError("setup/build failed: " + e.getMessage(), e);
            }
        });
    }

    private static void runTextImport(Browser browser) {
        withPage("X-1: importing a text file by server path writes a Markdown file and reports success", browser, page -> {
            try {
                Path txt = Files.createTempFile("e2e-fixture-", ".txt");
                Files.writeString(txt, "SUMMARY: A fixture paragraph that goes on until it is \nwrapped.\n");
                page.navigate(BASE_URL + "/");
                page.waitForLoadState();
                page.selectOption("#pane-menu", "import");
                page.selectOption("#import-type", "text");
                page.selectOption("#import-text-project", "proj1");
                page.fill("#import-text-dest", "e2e-import-test");
                page.fill("#import-text-title", "E2E Text Import Test");
                page.fill("#import-text-path", txt.toAbsolutePath().toString());
                page.click("#import-text-start");
                String progressText = "";
                for (int i = 0; i < 100; i++) {
                    progressText = page.textContent("#import-progress");
                    if (progressText.contains("Done:") || progressText.contains("Error")) break;
                    page.waitForTimeout(100);
                }
                check(progressText.contains("Done:"), "progress must report success, got: " + progressText);
            } catch (java.io.IOException e) {
                throw new AssertionError("setup failed: " + e.getMessage(), e);
            }
        });
    }

    /** The same form with a text longer than the pages per file. */
    private static void runLongTextImport(Browser browser) {
        withPage("X-2: a text longer than the pages per file is written as several files", browser, page -> {
            try {
                Path txt = Files.createTempFile("e2e-long-", ".txt");
                Files.writeString(txt, "One paragraph on a line of its own.\n\n".repeat(100));
                page.navigate(BASE_URL + "/");
                page.waitForLoadState();
                page.selectOption("#pane-menu", "import");
                page.selectOption("#import-type", "text");
                check(page.inputValue("#import-text-pages-per-file").equals("10"), "10 pages per file by default");
                page.selectOption("#import-text-project", "proj1");
                page.fill("#import-text-dest", "e2e-import-test");
                page.fill("#import-text-title", "E2E Long Text");
                page.fill("#import-text-pages-per-file", "2");
                page.fill("#import-text-path", txt.toAbsolutePath().toString());
                page.click("#import-text-start");
                String progressText = "";
                for (int i = 0; i < 100; i++) {
                    progressText = page.textContent("#import-progress");
                    if (progressText.contains("Done:") || progressText.contains("Error")) break;
                    page.waitForTimeout(100);
                }
                check(progressText.contains("(2 file(s))"), "200 lines are four pages, got: " + progressText);
            } catch (java.io.IOException e) {
                throw new AssertionError("setup failed: " + e.getMessage(), e);
            }
        });
    }

    /**
     * Drives the Web page import end to end against a fixture site this test serves itself, so it
     * asserts the whole path — form, fetch, article extraction, image download, file write — without
     * depending on any outside page staying the way it is today. The fixture states one article with
     * a heading, two paragraphs and one image, plus boilerplate the extractor is meant to drop.
     */
    private static void runWebImport(Browser browser) {
        com.sun.net.httpserver.HttpServer site;
        try {
            site = startFixtureSite();
        } catch (Exception e) {
            throw new AssertionError("could not start the fixture web site: " + e.getMessage(), e);
        }
        String articleUrl = "http://localhost:" + site.getAddress().getPort() + "/article";
        try {
            withPage("B-1: importing a web page writes a Markdown file and downloads its image", browser, page -> {
                page.navigate(BASE_URL + "/");
                page.waitForLoadState();
                page.selectOption("#pane-menu", "import");
                page.selectOption("#import-type", "web");
                page.selectOption("#import-web-project", "proj1");
                page.fill("#import-web-dest", "e2e-import-test");
                page.fill("#import-web-filename", "e2e-web-fixture");
                page.fill("#import-web-url", articleUrl);
                page.click("#import-web-start");

                String progressText = "";
                for (int i = 0; i < 100; i++) {
                    progressText = page.textContent("#import-progress");
                    if (progressText.contains("Done:") || progressText.contains("Error")) break;
                    page.waitForTimeout(100);
                }
                check(progressText.contains("Done:"), "progress must report success, got: " + progressText);
                check(progressText.contains("1 image(s)"),
                        "the fixture article has one image — anything else means the image download "
                        + "is not running, got: " + progressText);
                check(progressText.contains("e2e-web-fixture/e2e-web-fixture.md"),
                        "the written file must be named after the Filename field, got: " + progressText);
            });
        } finally {
            site.stop(0);
        }
    }

    /**
     * Serves the two-URL fixture site {@link #runWebImport} imports: {@code /article} and the
     * {@code /pic.png} it refers to. On an ephemeral port, so a stale server from an earlier run
     * cannot answer for this one.
     */
    private static com.sun.net.httpserver.HttpServer startFixtureSite() throws Exception {
        String html = """
            <html><head><title>E2E Fixture Article</title></head>
            <body>
              <nav>Navigation that must not be imported</nav>
              <article>
                <h2>Fixture Heading</h2>
                <p>The first fixture paragraph.</p>
                <figure><img src="/pic.png"><figcaption>A figure</figcaption></figure>
                <p>The second fixture paragraph.</p>
              </article>
              <footer>Footer that must not be imported</footer>
            </body></html>
            """;
        byte[] onePixelPng = java.util.Base64.getDecoder().decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(0), 0);
        server.createContext("/article", ex -> {
            byte[] body = html.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
            ex.sendResponseHeaders(200, body.length);
            try (var out = ex.getResponseBody()) { out.write(body); }
        });
        server.createContext("/pic.png", ex -> {
            ex.getResponseHeaders().add("Content-Type", "image/png");
            ex.sendResponseHeaders(200, onePixelPng.length);
            try (var out = ex.getResponseBody()) { out.write(onePixelPng); }
        });
        server.start();
        return server;
    }

    /**
     * Real regression test for the bug reported against html-saurus: a Marker-imported PDF's
     * figures were referenced in the Markdown ({@code ![](...)}) but the image files were never
     * written, because nothing extracted Marker's {@code images} response field. Drives the actual
     * browser UI (not a raw HTTP call) end to end against the real Marker server, and asserts the
     * completion message reports at least one extracted image — the same message a human reads.
     * Requires the real Marker OCR server (see {@code MarkerOcrClient.DEFAULT_BASE_URL}, or
     * {@code MARKER_SERVER_URL}) to be reachable from wherever this test runs.
     */
    private static void runPdfImportWithImage(Browser browser) {
        withPage("P-1: importing a PDF with a figure via Marker extracts and reports the image", browser, page -> {
            try {
                Path pdf = Files.createTempFile("e2e-fixture-", ".pdf");
                Files.write(pdf, buildFixturePdfWithImage());
                page.navigate(BASE_URL + "/");
                page.waitForLoadState();
                page.selectOption("#pane-menu", "import");
                // PDF is the type dropdown's default option — no need to select it explicitly.
                page.selectOption("#import-pdf-project", "proj1");
                page.fill("#import-pdf-dest", "e2e-import-test-pdf");
                page.fill("#import-pdf-title", "E2E PDF Import Test");
                page.selectOption("#import-pdf-backend", "marker");
                page.fill("#import-pdf-pages-per-file", "1");
                page.fill("#import-pdf-path", pdf.toAbsolutePath().toString());
                page.click("#import-pdf-start");
                // Where an import reports itself moved out of the form: it now has a row of its
                // own under Batch Job, so several can run at once and the form is free
                // immediately (WhereJobControlBelongs_260901_oo01).
                page.selectOption("#pane-menu", "batch");
                // This job's own row, found by the file name it is labelled with: the list holds
                // every import this server has run, so reading the whole panel would let another
                // job's outcome answer for this one.
                String fileName = pdf.getFileName().toString();
                String row = "";
                for (int i = 0; i < 300; i++) {
                    row = rowFor(page, fileName);
                    if (row.contains("Done:") || row.contains("Error")) break;
                    page.waitForTimeout(500);
                }
                check(row.contains("Done:"), "the job's own row must report success, got: " + row);
                check(!row.contains("0 image(s)"),
                        "the fixture PDF has one figure — 0 images means Marker's images field is not "
                        + "being extracted again, got: " + row);
            } catch (Exception e) {
                throw new AssertionError("setup/build failed: " + e.getMessage(), e);
            }
        });
    }

    /**
     * Regression test for the two follow-up requests made right after PdfImportJobActor shipped:
     * reloading the page should not (a) lose the form field values, or (b) look like the job
     * stopped, even though PdfImportJobActor itself already keeps running server-side regardless.
     */
    private static void runReloadDoesNotLoseState(Browser browser) {
        withPage("T-4: Import form field values survive a page reload", browser, page -> {
            page.navigate(BASE_URL + "/");
            page.waitForLoadState();
            page.selectOption("#pane-menu", "import");
            page.fill("#import-pdf-dest", "e2e-reload-test");
            page.fill("#import-pdf-title", "E2E Reload Test");
            page.fill("#import-pdf-path", "/tmp/does-not-need-to-exist-for-this-check.pdf");
            page.reload();
            page.waitForLoadState();
            page.selectOption("#pane-menu", "import");
            check("e2e-reload-test".equals(page.inputValue("#import-pdf-dest")),
                    "destination path must survive reload, got: " + page.inputValue("#import-pdf-dest"));
            check("E2E Reload Test".equals(page.inputValue("#import-pdf-title")),
                    "title must survive reload, got: " + page.inputValue("#import-pdf-title"));
            check(page.inputValue("#import-pdf-path").endsWith("does-not-need-to-exist-for-this-check.pdf"),
                    "PDF path must survive reload, got: " + page.inputValue("#import-pdf-path"));
        });

        withPage("P-2: a running PDF import is still listed, and still finishes, after a reload", browser, page -> {
            try {
                Path pdf = Files.createTempFile("e2e-reload-fixture-", ".pdf");
                // Per-page OCR time varies a lot with other load in the same JVM/host (a prior
                // debug run saw ~1s/page under load from earlier tests, but well under that when
                // run alone) — no fixed page count is both "still running at reload" and "finishes
                // inside a fixed completion budget" for every load condition. Reloading immediately
                // once jobId is observed (see below) shrinks the pre-reload window to near zero, so
                // even a modest page count reliably has pages left; a generous completion budget
                // further down absorbs the rest of the variance.
                Files.write(pdf, buildFixtureMultiPagePdf(12));
                page.navigate(BASE_URL + "/");
                page.waitForLoadState();
                page.selectOption("#pane-menu", "import");
                page.selectOption("#import-pdf-project", "proj1");
                page.fill("#import-pdf-dest", "e2e-reload-import-test");
                page.selectOption("#import-pdf-backend", "yomitoku");
                page.fill("#import-pdf-pages-per-file", "1");
                page.fill("#import-pdf-path", pdf.toAbsolutePath().toString());
                page.click("#import-pdf-start");
                // Wait for startPdfImport()'s "await fetch(start)" to actually resolve and record
                // the job id (its sessionStorage write happens only after that response arrives) —
                // reloading any earlier would abort the in-flight request from the browser's side
                // before that write ever runs, which is not the scenario this test checks (the job
                // itself already starts server-side as soon as the request is received; this test
                // is about the *display* resuming, which depends on the browser having seen jobId).
                // What survives a reload is no longer anything this browser remembered: the job
                // is the server's, so the page asks for the list. That is a stronger property —
                // an import started from another browser shows up here too
                // (WhereJobControlBelongs_260901_oo01).
                page.reload();
                page.waitForLoadState();
                page.selectOption("#pane-menu", "batch");
                check(!page.isDisabled("#import-pdf-start"),
                        "Start must stay enabled — one import no longer blocks the next");
                String fileName = pdf.getFileName().toString();
                String row = "";
                for (int i = 0; i < 300; i++) {
                    row = rowFor(page, fileName);
                    if (row.contains("Done:") || row.contains("Error")) break;
                    page.waitForTimeout(200);
                }
                check(row.contains("Done:"),
                        "the job must still reach completion, and be listed, after the page that "
                        + "started it was reloaded, got: " + row);
            } catch (Exception e) {
                throw new AssertionError("setup/build failed: " + e.getMessage(), e);
            }
        });
    }

    /**
     * The PDF panel's "Split into chapters" checkbox: off by default, remembered across a reload
     * like the other fields, and sent to the server (as {@code splitChapters=true}) only when
     * checked. The start request is answered by the test itself, so no OCR or model server is
     * needed.
     */
    private static void runChapterOption(Browser browser) {
        withPage("T-5: the chapter checkbox is off by default and survives a page reload", browser, page -> {
            page.navigate(BASE_URL + "/");
            page.waitForLoadState();
            page.selectOption("#pane-menu", "import");
            check(!page.isChecked("#import-pdf-chapters"), "the chapter checkbox must be off by default");
            page.check("#import-pdf-chapters");
            page.reload();
            page.waitForLoadState();
            page.selectOption("#pane-menu", "import");
            check(page.isChecked("#import-pdf-chapters"), "the chapter checkbox must stay checked after a reload");
            page.uncheck("#import-pdf-chapters");
            page.reload();
            page.waitForLoadState();
            page.selectOption("#pane-menu", "import");
            check(!page.isChecked("#import-pdf-chapters"), "unchecking must be remembered too");
        });

        withPage("T-6: the start request carries splitChapters only when the checkbox is checked", browser, page -> {
            java.util.List<String> bodies = new java.util.concurrent.CopyOnWriteArrayList<>();
            page.route("**/api/import/pdf/start", route -> {
                bodies.add(route.request().postData());
                route.fulfill(new Route.FulfillOptions().setStatus(200).setContentType("application/json")
                        .setBody("{\"jobId\":\"fake\",\"totalPages\":1}"));
            });
            page.navigate(BASE_URL + "/");
            page.waitForLoadState();
            page.selectOption("#pane-menu", "import");
            page.fill("#import-pdf-path", "/tmp/not-read-because-the-request-is-answered-by-the-test.pdf");
            page.uncheck("#import-pdf-chapters");
            page.click("#import-pdf-start");
            for (int i = 0; i < 40 && bodies.size() < 1; i++) page.waitForTimeout(100);
            check(bodies.size() == 1, "one start request expected, got " + bodies.size());
            check(!bodies.get(0).contains("splitChapters"),
                    "an unchecked box must not send splitChapters, got: " + bodies.get(0));

            // The page empties the path field after a successful start; give it again.
            page.fill("#import-pdf-path", "/tmp/not-read-because-the-request-is-answered-by-the-test.pdf");
            page.check("#import-pdf-chapters");
            page.click("#import-pdf-start");
            for (int i = 0; i < 40 && bodies.size() < 2; i++) page.waitForTimeout(100);
            check(bodies.size() == 2, "a second start request expected, got " + bodies.size());
            check(bodies.get(1).contains("splitChapters=true"),
                    "a checked box must send splitChapters=true, got: " + bodies.get(1));
        });
    }

    /**
     * The same checkbox on the bulk panel ({@code #import-pdf-bulk-chapters}): off by default,
     * remembered across a reload, and sent as {@code splitChapters=true} to the bulk endpoint only
     * when checked.
     */
    private static void runBulkChapterOption(Browser browser) {
        withPage("T-7: the bulk panel's chapter checkbox is off by default, survives a reload, and is sent when checked", browser, page -> {
            java.util.List<String> bodies = new java.util.concurrent.CopyOnWriteArrayList<>();
            page.route("**/api/import/pdf/bulk", route -> {
                bodies.add(route.request().postData());
                route.fulfill(new Route.FulfillOptions().setStatus(200).setContentType("application/json")
                        .setBody("{\"started\":1,\"skipped\":[]}"));
            });
            page.navigate(BASE_URL + "/");
            page.waitForLoadState();
            page.selectOption("#pane-menu", "import");
            page.selectOption("#import-type", "pdf-bulk");
            check(!page.isChecked("#import-pdf-bulk-chapters"), "the bulk chapter checkbox must be off by default");
            check(!page.isChecked("#import-pdf-chapters"), "the single-PDF checkbox is a separate one and must still be off");
            page.check("#import-pdf-bulk-chapters");
            page.reload();
            page.waitForLoadState();
            page.selectOption("#pane-menu", "import");
            page.selectOption("#import-type", "pdf-bulk");
            check(page.isChecked("#import-pdf-bulk-chapters"), "the bulk chapter checkbox must stay checked after a reload");
            check(!page.isChecked("#import-pdf-chapters"), "checking the bulk box must not check the single-PDF one");

            page.fill("#import-pdf-bulk-path", "/tmp/not-read-because-the-request-is-answered-by-the-test");
            page.click("#import-pdf-bulk-start");
            for (int i = 0; i < 40 && bodies.size() < 1; i++) page.waitForTimeout(100);
            check(bodies.size() == 1, "one bulk request expected, got " + bodies.size());
            check(bodies.get(0).contains("splitChapters=true"),
                    "a checked box must send splitChapters=true, got: " + bodies.get(0));

            page.uncheck("#import-pdf-bulk-chapters");
            page.click("#import-pdf-bulk-start");
            for (int i = 0; i < 40 && bodies.size() < 2; i++) page.waitForTimeout(100);
            check(bodies.size() == 2, "a second bulk request expected, got " + bodies.size());
            check(!bodies.get(1).contains("splitChapters"),
                    "an unchecked box must not send splitChapters, got: " + bodies.get(1));
        });
    }

    /**
     * The Batch Job row belonging to one import, by the file name it is labelled with.
     *
     * @param page     the portal page, with the Batch Job tab open
     * @param fileName the imported file's name, as the row's label shows it
     * @return that row's text, or the empty string while it has not appeared
     */
    private static String rowFor(Page page, String fileName) {
        Object text = page.evaluate(
                "(name) => {"
              + "  const rows = Array.from(document.querySelectorAll('.import-job'));"
              + "  const row = rows.find(r => {"
              + "    const label = r.querySelector('.import-job-label');"
              + "    return label && label.textContent.trim() === name;"
              + "  });"
              + "  return row ? row.textContent : '';"
              + "}", fileName);
        return String.valueOf(text);
    }

    /** A plain multi-page PDF (no images), for tests that only care about page-by-page progress. */
    private static byte[] buildFixtureMultiPagePdf(int pages) throws Exception {
        try (org.apache.pdfbox.pdmodel.PDDocument doc = new org.apache.pdfbox.pdmodel.PDDocument();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) {
                var page = new org.apache.pdfbox.pdmodel.PDPage(org.apache.pdfbox.pdmodel.common.PDRectangle.LETTER);
                doc.addPage(page);
                try (var cs = new org.apache.pdfbox.pdmodel.PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                            org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 14);
                    cs.newLineAtOffset(72, 700);
                    cs.showText("Page " + (i + 1) + " test content");
                    cs.endText();
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    /** A single-page PDF with a heading, an embedded raster figure, and a caption paragraph —
     *  enough visual structure for Marker to detect and return a "Picture"/"Figure" block. */
    private static byte[] buildFixturePdfWithImage() throws Exception {
        try (org.apache.pdfbox.pdmodel.PDDocument doc = new org.apache.pdfbox.pdmodel.PDDocument();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            var page = new org.apache.pdfbox.pdmodel.PDPage(org.apache.pdfbox.pdmodel.common.PDRectangle.LETTER);
            doc.addPage(page);

            var img = new java.awt.image.BufferedImage(300, 200, java.awt.image.BufferedImage.TYPE_INT_RGB);
            var g = img.createGraphics();
            g.setColor(java.awt.Color.BLUE);
            g.fillRect(0, 0, 300, 200);
            g.setColor(java.awt.Color.YELLOW);
            g.fillOval(50, 50, 200, 100);
            g.dispose();
            var pdImage = org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(doc, img);

            try (var cs = new org.apache.pdfbox.pdmodel.PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA_BOLD), 16);
                cs.newLineAtOffset(72, 700);
                cs.showText("Figure 1: Test chart caption");
                cs.endText();
                cs.drawImage(pdImage, 72, 450, 300, 200);
                cs.beginText();
                cs.setFont(new org.apache.pdfbox.pdmodel.font.PDType1Font(
                        org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName.HELVETICA), 11);
                cs.newLineAtOffset(72, 420);
                cs.showText("Body text describing the figure above in a normal paragraph.");
                cs.endText();
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] buildFixtureDocx() throws Exception {
        try (org.apache.poi.xwpf.usermodel.XWPFDocument doc = new org.apache.poi.xwpf.usermodel.XWPFDocument();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            var p = doc.createParagraph();
            p.createRun().setText("E2E fixture paragraph.");
            doc.write(out);
            return out.toByteArray();
        }
    }

    // ---- Infrastructure (mirrors PortalSearchE2E.java) -----------------------------------------

    private static void withPage(String testName, Browser browser, java.util.function.Consumer<Page> test) {
        BrowserContext ctx = browser.newContext();
        Page page = ctx.newPage();
        try {
            test.accept(page);
            System.out.println("PASS: " + testName);
            passed++;
        } catch (AssertionError e) {
            System.err.println("FAIL: " + testName + " — " + e.getMessage());
            failed++;
        } finally {
            page.close();
            ctx.close();
        }
    }

    private static void check(boolean condition, String msg) {
        if (!condition) throw new AssertionError(msg);
    }
}
