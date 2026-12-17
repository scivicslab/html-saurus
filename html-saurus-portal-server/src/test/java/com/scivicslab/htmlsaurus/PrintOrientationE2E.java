package com.scivicslab.htmlsaurus;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Download;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.options.Media;
import com.microsoft.playwright.options.WaitForSelectorState;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;

/**
 * E2E test for the paper orientation a reader chooses by hand (PrintOrientationChoice_261217_oo01): presses the
 * {@code Print} buttons of a document's page and prints that page, then makes a PDF from the Export tab with each
 * {@code Orientation}, and reads the size of every page of the PDFs that came out.
 *
 * <p>Requires an already-running dev-mode portal over a <b>copy</b> of a doc project (see
 * {@code RunningE2ETests_260902_oo01}) whose directory {@code EXPORT_DIR} holds a document with a table that fits only
 * A4 landscape ({@code WIDE_PAGE}) and a document that fits portrait ({@code NARROW_PAGE}), and a Chrome on the
 * portal's machine for printing. The test machine needs a Chromium that Playwright can drive.
 * <pre>
 *   java -Dhtml-saurus.chrome=/path/to/chrome -jar html-saurus.jar serve -d &lt;copy of works&gt; -p 18431
 * </pre>
 *
 * <p>Run (see {@code PrintOrientationE2E_261217_oo01} for what each setting does):
 * <pre>
 *   PORTAL_URL=http://localhost:18431 EXPORT_PROJECT=doc_Tiny EXPORT_DIR=A \
 *   WIDE_PAGE=/doc_Tiny/A/wide/ NARROW_PAGE=/doc_Tiny/A/narrow/ EXPORT_OUT=/tmp/orientation-out \
 *   BROWSER_PATH=/path/to/chromium \
 *   mvn test-compile exec:java -Dexec.mainClass=com.scivicslab.htmlsaurus.PrintOrientationE2E -Dexec.classpathScope=test
 * </pre>
 *
 * <p>The PDFs are saved in {@code EXPORT_OUT}: {@code page-<name>.pdf} for a printed page of a document and
 * {@code export-<orientation>.pdf} for an export.
 */
public class PrintOrientationE2E {

    private static final String BASE_URL = System.getenv().getOrDefault("PORTAL_URL", "http://localhost:18431");
    private static final String PROJECT = System.getenv().getOrDefault("EXPORT_PROJECT", "doc_Tiny");
    private static final String DIRECTORY = System.getenv().getOrDefault("EXPORT_DIR", "A");
    private static final String WIDE_PAGE = System.getenv().getOrDefault("WIDE_PAGE", "/doc_Tiny/A/wide/");
    private static final String NARROW_PAGE = System.getenv().getOrDefault("NARROW_PAGE", "/doc_Tiny/A/narrow/");
    private static final Path OUT = Path.of(System.getenv().getOrDefault("EXPORT_OUT", "/tmp/orientation-out"));
    private static final String BROWSER_PATH = System.getenv("BROWSER_PATH");
    private static final int EXPORT_TIMEOUT_MS = 15 * 60 * 1000;

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        Files.createDirectories(OUT);
        Playwright.CreateOptions options = new Playwright.CreateOptions()
                .setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1"));
        try (Playwright playwright = Playwright.create(options)) {
            BrowserType.LaunchOptions launch = new BrowserType.LaunchOptions().setHeadless(true);
            if (BROWSER_PATH != null && !BROWSER_PATH.isBlank()) launch.setExecutablePath(Path.of(BROWSER_PATH));
            Browser browser = playwright.chromium().launch(launch);
            checkThePullDownListOfADocumentPage(browser);
            checkTheExportTab(browser);
        }
        System.out.printf("%nResults: %d passed, %d failed%n", passed, failed);
        if (failed > 0) System.exit(1);
    }

    private static void check(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("  ok   " + name);
        } else {
            failed++;
            System.out.println("  FAIL " + name + (detail.isEmpty() ? "" : ": " + detail));
        }
    }

    // ---- The Print buttons of a document's page --------------------------------------------------------------------

    private static void checkThePullDownListOfADocumentPage(Browser browser) throws IOException {
        System.out.println("The Print pull-down list of a document's page");
        BrowserContext context = browser.newContext();
        Page page = context.newPage();
        page.setDefaultTimeout(60_000);

        page.navigate(BASE_URL + WIDE_PAGE);
        Locator select = page.locator(".copy-bar #code-raptor-btn + select#print-orientation");
        check("P-1 the pull-down list sits beside the code-raptor button", select.count() == 1,
                "lists: " + page.locator("#print-orientation").count() + ", bars under the title: " + page.locator("main > h1 + .print-orientation").count());
        check("P-2 its three entries are auto, portrait and landscape, and auto names what the page was built with",
                entries(page).equals(List.of("Print: auto (landscape)", "Print: portrait", "Print: landscape")), entries(page).toString());
        check("P-3 nothing chosen yet: auto is the chosen one", chosen(page).equals("auto"), chosen(page));
        check("P-4 with auto, the page with the wide table prints on A4 landscape",
                isLandscape(print(page, "wide-auto")), sizes(OUT.resolve("page-wide-auto.pdf")));

        page.emulateMedia(new Page.EmulateMediaOptions().setMedia(Media.PRINT));
        check("P-5 with auto, the wide table prints as a table",
                page.locator("main table.needs-landscape").isVisible() && !page.locator("main table.needs-landscape + .table-cards").isVisible(), "");
        check("P-6 the pull-down list is not printed", !page.locator(".copy-bar").isVisible(), "");
        page.emulateMedia(new Page.EmulateMediaOptions().setMedia(Media.SCREEN));

        select.selectOption("portrait");
        check("P-7 choosing portrait makes it the chosen one", chosen(page).equals("portrait"), chosen(page));
        check("P-8 with portrait, the same page prints on A4 portrait",
                isPortrait(print(page, "wide-portrait")), sizes(OUT.resolve("page-wide-portrait.pdf")));
        page.emulateMedia(new Page.EmulateMediaOptions().setMedia(Media.PRINT));
        check("P-9 with portrait, the wide table prints as its cards",
                !page.locator("main table.needs-landscape").isVisible() && page.locator("main table.needs-landscape + .table-cards").isVisible(), "");
        page.emulateMedia(new Page.EmulateMediaOptions().setMedia(Media.SCREEN));

        page.reload();
        check("P-10 the choice is kept when the page is opened again", chosen(page).equals("portrait"), chosen(page));
        check("P-11 and the page opened again still prints on A4 portrait",
                isPortrait(print(page, "wide-portrait-reopened")), sizes(OUT.resolve("page-wide-portrait-reopened.pdf")));

        page.navigate(BASE_URL + NARROW_PAGE);
        check("P-12 the choice belongs to one document: another document is still auto, built portrait",
                chosen(page).equals("auto") && !entries(page).isEmpty() && entries(page).get(0).equals("Print: auto (portrait)"),
                chosen(page) + " / " + entries(page));
        check("P-13 with auto, the narrow page prints on A4 portrait",
                isPortrait(print(page, "narrow-auto")), sizes(OUT.resolve("page-narrow-auto.pdf")));
        page.locator("#print-orientation").selectOption("landscape");
        check("P-14 with landscape, the narrow page prints on A4 landscape",
                isLandscape(print(page, "narrow-landscape")), sizes(OUT.resolve("page-narrow-landscape.pdf")));

        page.navigate(BASE_URL + WIDE_PAGE);
        page.locator("#print-orientation").selectOption("auto");
        page.reload();
        check("P-15 choosing auto forgets the choice", chosen(page).equals("auto"), chosen(page));
        check("P-16 and the page prints on A4 landscape again",
                isLandscape(print(page, "wide-auto-again")), sizes(OUT.resolve("page-wide-auto-again.pdf")));
        context.close();
    }

    /** @return the value the pull-down list shows; empty when the page has no such list */
    private static String chosen(Page page) {
        Locator select = page.locator("#print-orientation");
        return select.count() == 1 ? select.inputValue() : "";
    }

    /** @return the texts of the pull-down list's entries without the printer mark in front */
    private static List<String> entries(Page page) {
        List<String> texts = new ArrayList<>();
        for (String t : page.locator("#print-orientation option").allInnerTexts()) texts.add(t.substring(t.indexOf("Print:")).trim());
        return texts;
    }

    /** Prints the page the way the browser's print dialog does when a page names its own paper size. */
    private static Path print(Page page, String name) {
        Path pdf = OUT.resolve("page-" + name + ".pdf");
        page.pdf(new Page.PdfOptions().setPath(pdf).setPreferCSSPageSize(true));
        return pdf;
    }

    // ---- The Orientation of the Export tab -------------------------------------------------------------------------

    private static void checkTheExportTab(Browser browser) throws IOException {
        System.out.println("The Orientation of the Export tab");
        BrowserContext context = browser.newContext(new Browser.NewContextOptions().setAcceptDownloads(true));
        Page page = context.newPage();
        page.setDefaultTimeout(60_000);
        page.navigate(BASE_URL + "/");
        page.selectOption("#pane-menu", "export");
        List<String> values = new ArrayList<>();
        for (Locator option : page.locator("#export-orientation option").all()) values.add(option.getAttribute("value"));
        check("X-1 Orientation offers auto, portrait and landscape", values.equals(List.of("auto", "portrait", "landscape")), values.toString());
        check("X-2 auto is chosen before anything is touched", "auto".equals(page.locator("#export-orientation").inputValue()),
                page.locator("#export-orientation").inputValue());

        Path auto = export(page, "auto");
        if (auto != null) {
            check("X-4 auto: the cover is portrait", isPortrait(firstPage(auto)), sizes(auto));
            check("X-5 auto: portrait pages and landscape pages are mixed", count(auto, true) >= 1 && count(auto, false) >= 1, sizes(auto));
        }
        Path portrait = export(page, "portrait");
        if (portrait != null) {
            check("X-6 portrait: every page is portrait", count(portrait, true) == 0, sizes(portrait));
        }
        Path landscape = export(page, "landscape");
        if (landscape != null) {
            check("X-7 landscape: every page is landscape, the cover and the contents included", count(landscape, false) == 0, sizes(landscape));
        }
        context.close();
    }

    /** Chooses an orientation, makes the PDF and downloads it; {@code null} when the export did not finish. */
    private static Path export(Page page, String orientation) {
        page.selectOption("#pane-menu", "export");
        page.waitForSelector("#export-project option", new Page.WaitForSelectorOptions().setState(WaitForSelectorState.ATTACHED));
        page.selectOption("#export-project", PROJECT);
        page.waitForSelector("#export-dir option:nth-child(2)", new Page.WaitForSelectorOptions().setState(WaitForSelectorState.ATTACHED));
        page.selectOption("#export-dir", DIRECTORY);
        page.selectOption("#export-orientation", orientation);
        Response answer = page.waitForResponse(r -> r.url().contains("/api/export/pdf/start"), () -> page.click("#export-start"));
        String sent = answer.request().postData();
        check("X-3 " + orientation + ": the press sends the chosen orientation",
                sent != null && sent.contains("\"orientation\":\"" + orientation + "\""), String.valueOf(sent));
        Matcher matcher = Pattern.compile("\"jobId\"\\s*:\\s*\"([^\"]+)\"").matcher(answer.text());
        if (!matcher.find()) {
            check(orientation + ": the export started", false, answer.status() + " " + answer.text());
            return null;
        }
        String row = "#export-jobs .import-job[data-job-id=\"" + matcher.group(1) + "\"]";
        String line = waitUntilTheExportEnds(page, row);
        System.out.println("  job line (" + orientation + "): " + line);
        check(orientation + ": the export finished", line.startsWith("Done"), line);
        if (!line.startsWith("Done")) return null;
        Download download = page.waitForDownload(() -> page.locator(row + " a.btn").first().click());
        Path pdf = OUT.resolve("export-" + orientation + ".pdf");
        download.saveAs(pdf);
        return pdf;
    }

    /** The line of the job is read again every two seconds: the portal's content security policy forbids waitForFunction. */
    private static String waitUntilTheExportEnds(Page page, String row) {
        long deadline = System.currentTimeMillis() + EXPORT_TIMEOUT_MS;
        String line = "";
        while (System.currentTimeMillis() < deadline) {
            Locator lines = page.locator(row + " .import-job-line");
            if (lines.count() > 0) {
                line = lines.first().innerText();
                if (line.startsWith("Done") || line.startsWith("Error") || line.startsWith("Stopped")) return line;
            }
            page.waitForTimeout(2000);
        }
        return line;
    }

    // ---- Reading the size of the pages of a PDF --------------------------------------------------------------------

    /** @return for each page of the PDF, whether it is wider than it is tall */
    private static List<Boolean> landscapeOfEachPage(Path pdf) throws IOException {
        List<Boolean> result = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(pdf.toFile())) {
            for (PDPage p : document.getPages()) {
                PDRectangle box = p.getMediaBox();
                boolean turned = p.getRotation() % 180 != 0;
                result.add(turned ? box.getHeight() > box.getWidth() : box.getWidth() > box.getHeight());
            }
        }
        return result;
    }

    private static boolean isLandscape(Path pdf) throws IOException {
        List<Boolean> pages = landscapeOfEachPage(pdf);
        return !pages.isEmpty() && !pages.contains(false);
    }

    private static boolean isPortrait(Path pdf) throws IOException {
        List<Boolean> pages = landscapeOfEachPage(pdf);
        return !pages.isEmpty() && !pages.contains(true);
    }

    /** @return a one-page copy of the answer for the first page only, as the list of that page */
    private static Path firstPage(Path pdf) throws IOException {
        Path first = OUT.resolve("first-of-" + pdf.getFileName());
        try (PDDocument document = Loader.loadPDF(pdf.toFile()); PDDocument one = new PDDocument()) {
            one.importPage(document.getPage(0));
            one.save(first.toFile());
        }
        return first;
    }

    private static long count(Path pdf, boolean landscape) throws IOException {
        return landscapeOfEachPage(pdf).stream().filter(l -> l == landscape).count();
    }

    /** @return the pages of a PDF as P (portrait) and L (landscape), for the detail of a failed check */
    private static String sizes(Path pdf) {
        try {
            StringBuilder sb = new StringBuilder();
            for (boolean l : landscapeOfEachPage(pdf)) sb.append(l ? 'L' : 'P');
            return pdf.getFileName() + " pages: " + sb;
        } catch (IOException e) {
            return pdf.getFileName() + ": " + e;
        }
    }
}
