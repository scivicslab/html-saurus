package com.scivicslab.htmlsaurus;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies where a site-root link written in a page's body leads, per locale.
 *
 * <p>A page of an alternate locale that writes {@code [x](/guides/x)} means that locale's
 * {@code /guides/x}, as Docusaurus resolves it: the reader of the English page must not land on the
 * default-locale page.
 */
@Tag("S1")
class LocaleBodyLinkTest {

    private static final String CONFIG =
        "module.exports = { i18n: { defaultLocale: 'ja', locales: ['ja', 'en'] } };";

    private static final String BODY = """
        ---
        title: Intro
        ---

        [page](/guides/target)
        [anchored](/guides/target#part)
        [already localized](/en/guides/target)
        [default locale on purpose](/ja/guides/target)
        [static file](/pdf/paper.pdf)
        [other host](//example.org/guides/target)
        [external](https://example.org/guides/target)
        [relative](../target)

        <table>
        <tr><td>

        [in a table](/guides/target)
        [static in a table](/pdf/paper.pdf)

        </td></tr>
        </table>
        """;

    @TempDir
    Path tempDir;

    private String jaHtml;
    private String enHtml;

    @BeforeEach
    void buildBothLocales() throws IOException {
        Path proj = tempDir.resolve("proj");
        Path jaDocs = proj.resolve("docs");
        Path enDocs = proj.resolve("i18n/en/docusaurus-plugin-content-docs/current");
        Files.createDirectories(jaDocs);
        Files.createDirectories(enDocs);
        Files.createDirectories(proj.resolve("static/pdf"));
        Files.writeString(proj.resolve("docusaurus.config.js"), CONFIG);
        Files.writeString(proj.resolve("static/pdf/paper.pdf"), "pdf");
        Files.writeString(jaDocs.resolve("intro.md"), BODY);
        Files.writeString(enDocs.resolve("intro.md"), BODY);

        BuildStages.build(jaDocs, proj.resolve("static-html"), true);

        jaHtml = Files.readString(proj.resolve("static-html/intro/index.html"));
        enHtml = Files.readString(proj.resolve("static-html/en/intro/index.html"));
    }

    @Test
    @DisplayName("Alternate locale: a site-root link leads to the same locale's page")
    void alternateLocale_siteRootLinkGetsLocale() {
        assertTrue(enHtml.contains("href=\"/en/guides/target\">page<"), "link to a page");
        assertTrue(enHtml.contains("href=\"/en/guides/target#part\">anchored<"), "link with a fragment");
    }

    @Test
    @DisplayName("Alternate locale: a link that already names a locale is left as written")
    void alternateLocale_localizedLinkUnchanged() {
        assertTrue(enHtml.contains("href=\"/en/guides/target\">already localized<"), "own locale");
        assertTrue(enHtml.contains("href=\"/ja/guides/target\">default locale on purpose<"), "another locale");
    }

    @Test
    @DisplayName("Alternate locale: links that do not address a page of the site are left as written")
    void alternateLocale_nonPageLinksUnchanged() {
        assertTrue(enHtml.contains("href=\"/pdf/paper.pdf\">static file<"), "file under static/");
        assertTrue(enHtml.contains("href=\"//example.org/guides/target\">other host<"), "protocol-relative");
        assertTrue(enHtml.contains("href=\"https://example.org/guides/target\""), "external");
        assertTrue(enHtml.contains("href=\"../target\">relative<"), "relative");
    }

    @Test
    @DisplayName("Alternate locale: a link inside an HTML table follows the same rule")
    void alternateLocale_linkInsideHtmlTable() {
        assertTrue(enHtml.contains("href=\"/en/guides/target\">in a table<"), "link to a page");
        assertTrue(enHtml.contains("href=\"/pdf/paper.pdf\">static in a table<"), "file under static/");
    }

    @Test
    @DisplayName("Default locale: a site-root link is left as written")
    void defaultLocale_siteRootLinkUnchanged() {
        assertTrue(jaHtml.contains("href=\"/guides/target\">page<"), "link to a page");
        assertTrue(jaHtml.contains("href=\"/guides/target#part\">anchored<"), "link with a fragment");
        assertTrue(jaHtml.contains("href=\"/guides/target\">in a table<"), "link inside an HTML table");
    }
}
