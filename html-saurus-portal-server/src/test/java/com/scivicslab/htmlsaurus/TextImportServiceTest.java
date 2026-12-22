package com.scivicslab.htmlsaurus;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link TextImportService} and {@link TextMarkdown}. The fixture is an excerpt of a
 * Federal Register document as govinfo.gov serves it: one {@code <pre>}, with {@code <bullet>}
 * elements that are never closed.
 */
class TextImportServiceTest {

    private static byte[] excerpt() throws IOException {
        try (var in = TextImportServiceTest.class.getResourceAsStream("/federal-register-excerpt.htm")) {
            return in.readAllBytes();
        }
    }

    private static String markdown() throws IOException {
        return TextImportService.convert(excerpt(), "2026-23529.htm", null).markdown();
    }

    private static void assertHas(String markdown, String expected) {
        assertTrue(markdown.contains(expected), () -> "expected <" + expected + "> in:\n" + markdown);
    }

    @Test
    void theTitleIsThePagesOwn_andTheSourceIsRecorded() throws IOException {
        assertTrue(markdown().startsWith("""
                ---
                title: "Federal Register, Volume 91 Issue 222 (Thursday, November 19, 2026)"
                source_text: "2026-23529.htm"
                ---

                """));
        assertEquals("Mine", TextImportService.convert(excerpt(), "a.htm", " Mine ").title());
        assertEquals("notes", TextImportService.convert("x".getBytes(), "notes.txt", "").title());
    }

    @Test
    void wrappedLinesAreJoined_andMeantLineEndsAreKept() throws IOException {
        String md = markdown();
        assertHas(md, "In this interim final rule (IFR), the Department of Commerce is establishing new rules "
                + "to prevent certain foreign actors from leveraging");
        assertHas(md, "\n\nJeffrey I. Kessler,\n\nUnder Secretary for Industry and Security.\n\n");
    }

    @Test
    void itemNamesAndPartsBecomeHeadings() throws IOException {
        String md = markdown();
        assertHas(md, "\n\n## AGENCY\n\nBureau of Industry and Security, Department of Commerce.\n\n");
        assertHas(md, "\n\n## SUPPLEMENTARY INFORMATION\n\n### I. Background\n\n");
        assertHas(md, "\n\n## PART 732--STEPS FOR USING THE EAR\n\n");
    }

    @Test
    void everyBulletIsOneListItem_andTheTextAfterThemIsNotOneLine() throws IOException {
        String md = markdown();
        assertHas(md, """

                - input data rate
                - input word rate
                - input sample rate
                - maximum total input bus rate
                - maximum DAC clock rate for DAC clock input

                a.6. Electro-optical and \\`\\`optical integrated circuits'', designed for""");
        assertHas(md, "\n- Complex Programmable Logic Devices (CPLDs);\n- Field Programmable Gate Arrays (FPGAs);\n");
    }

    @Test
    void aTableKeepsItsColumns_headerAndBodyInOneBlock() throws IOException {
        String md = markdown();
        assertHas(md, "```text\n                                          Country chart (see Supp. No. 1\n");
        assertHas(md, "\nNS applies to entire entry.............  NS Column 2.\n");
        int open = md.indexOf("```text");
        assertTrue(md.indexOf("NS Column 2.") < md.indexOf("\n```\n", open), "the body is in the header's block");
    }

    @Test
    void whatMarkdownWouldInterpretIsEscaped() throws IOException {
        String md = markdown();
        assertHas(md, "\n\n1\\. The authority citation for ");
        assertHas(md, "\n\n\\$1500: 3A001.c.\n\n\\$3000: ");
        String html = new MarkdownConverter().convertMarkdown(md.substring(md.indexOf("---\n\n") + 5));
        assertTrue(html.contains("<p>* * * * *</p>"), "the omission mark is text, not a rule");
        assertFalse(html.contains("<ol"), "an amendment number is text, not a list");
        assertFalse(html.contains("<em>"), "no stray emphasis");
        assertTrue(html.contains("``optical integrated circuits''"), "quotes are text, not code");
        assertTrue(html.contains("log<sub>2</sub> N"), "a subscript stays a subscript");
        assertTrue(html.contains("10<sup>-14</sup>"), "an exponent stays an exponent");
    }

    @Test
    void aPageMarkInsideASentenceDoesNotCutIt() {
        String md = TextMarkdown.convert("The rule applies to every \nlicense that was\n\n[[Page 74971]]\n\n"
                + "granted before the \ndate.\n\n[[Page 74972]]\n\n    Next.\n");
        assertEquals("The rule applies to every license that was [[Page 74971]] granted before the date."
                + "\n\n[[Page 74972]]\n\nNext.\n", md);
    }

    @Test
    void aLineBrokenInsideACompoundIsJoinedWithoutASpace() {
        assertEquals("export or transfer (in-country) and non-confidential use of a thing.\n",
                TextMarkdown.convert("export or transfer (in-\ncountry) and \nnon-confidential use \nof a \nthing.\n"));
    }

    @Test
    void withoutMarkedWraps_aLineEndIsMeantWhenTheNextWordWouldHaveFitted() {
        String md = TextMarkdown.convert("""
                A paragraph that somebody wrapped by hand at about sixty
                characters goes on here until it reaches its natural end.

                milk
                eggs and ham
                tea
                """);
        assertEquals("A paragraph that somebody wrapped by hand at about sixty characters goes on here until it "
                + "reaches its natural end.\n\nmilk\n\neggs and ham\n\ntea\n", md);
    }

    @Test
    void japaneseLinesAreJoinedWithoutASpace_inWindowsEncodingToo() throws IOException {
        String line = "あ".repeat(45);
        String md = TextImportService.convert((line + "\r\n" + line + "\r\n終わり。\r\n")
                .getBytes(Charset.forName("windows-31j")), "メモ.txt", null).markdown();
        assertHas(md, "\n\n" + line + line + "終わり。\n");
    }

    @Test
    void anAddressHiddenByCloudflareIsWrittenAsTheBrowserShowsIt() throws IOException {
        // Key 0x01, then "a@b.c" XORed with it.
        String md = TextImportService.convert(("<html><body><pre>Mail <a href=\"/cdn-cgi/l/email-protection\">"
                + "<span class=\"__cf_email__\" data-cfemail=\"016041632f62\">[email&#160;protected]</span></a>."
                + "</pre></body></html>").getBytes(StandardCharsets.UTF_8), "m.htm", null).markdown();
        assertHas(md, "Mail a@b.c.");
    }

    @Test
    void anHtmlPageThatIsNotPlainTextIsRefused() {
        byte[] page = "<html><body><h1>T</h1><p>One.</p><pre>code</pre></body></html>".getBytes();
        assertThrows(IOException.class, () -> TextImportService.convert(page, "p.html", null));
    }

    @Test
    void theWebImportGivesTheSameBody_fetchedOverHttp() throws IOException {
        byte[] page = excerpt();
        HttpServer site = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        site.createContext("/", ex -> {
            ex.getResponseHeaders().add("Content-Type", "text/html");
            ex.sendResponseHeaders(200, page.length);
            try (var out = ex.getResponseBody()) { out.write(page); }
        });
        site.start();
        try {
            String web = WebImportService.fetch(
                    "http://localhost:" + site.getAddress().getPort() + "/2026-23529.htm", null).markdown();
            String text = markdown();
            assertEquals(text.substring(text.indexOf("---\n\n")), web.substring(web.indexOf("---\n\n")));
        } finally {
            site.stop(0);
        }
    }
}
