package com.scivicslab.htmlsaurus;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A project made of {@code docs/} and {@code html-saurus.yaml}, with no Docusaurus files. */
class SiteYamlTest {

    @TempDir Path works;
    Path project;

    @BeforeEach
    void makeProject() throws Exception {
        project = works.resolve("proj");
        for (String dir : List.of("010_Alpha", "020_Beta", "030_Gamma")) {
            Files.createDirectories(project.resolve("docs/" + dir));
            Files.writeString(project.resolve("docs/" + dir + "/page.md"), "# Page of " + dir + "\n");
        }
    }

    private void yaml(String text) throws Exception {
        Files.writeString(project.resolve("html-saurus.yaml"), text);
    }

    private String build() throws Exception {
        assertTrue(BuildStages.build(project.resolve("docs"), project.resolve("static-html"), false, 1));
        try (var pages = Files.walk(project.resolve("static-html"))) {
            Path page = pages.filter(p -> p.toString().contains("Alpha") && p.endsWith("page/index.html"))
                    .findFirst().orElseThrow();
            return Files.readString(page);
        }
    }

    private static String navbar(String html) {
        int from = html.indexOf("<nav class=\"top\">");
        return html.substring(from, html.indexOf("</nav>", from));
    }

    @Test
    @DisplayName("docs/ and an empty html-saurus.yaml make a project that shows every section")
    void emptyFile() throws Exception {
        yaml("");
        assertEquals(List.of(project), Projects.findProjects(works));
        assertEquals(List.of("Alpha", "Beta", "Gamma"), NavTreeBuilder.navbarLabels(project));
        String html = build();
        assertTrue(html.contains("proj</a>"), "the site name is the directory name");
        assertTrue(navbar(html).contains("Gamma"));
    }

    @Test
    @DisplayName("docs/ alone is not a project")
    void noSettingsFile() throws Exception {
        assertEquals(List.of(), Projects.findProjects(works));
    }

    @Test
    @DisplayName("every key reaches the built page")
    void allKeys() throws Exception {
        byte[] icon = {1, 2, 3};
        byte[] logo = {4, 5, 6};
        Files.write(project.resolve("icon.png"), icon);
        Files.write(project.resolve("logo.svg"), logo);
        yaml("""
                title: Comparison
                url: https://example.com/
                favicon: icon.png
                logo: logo.svg
                locales: [ja, en]
                navbar:
                  primaryItems: 1
                  items:
                    - {dir: 030_Gamma, label: Third}
                    - Alpha
                """);
        assertArrayEquals(new String[]{"ja", "en"}, Projects.readI18nConfig(project));
        assertEquals(List.of("Third", "Alpha"), NavTreeBuilder.navbarLabels(project));

        ProjectConfig config = ConfigReader.read(project, false, "ja", "proj");
        assertEquals("https://example.com", config.docusaurus().siteUrl());
        assertEquals(1, config.properties().navPrimaryItems());

        String html = build();
        assertTrue(html.contains("Comparison</a>"));
        assertTrue(html.contains("data:image/png;base64," + Base64.getEncoder().encodeToString(icon)));
        assertTrue(html.contains("data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(logo)));
        String navbar = navbar(html);
        assertTrue(navbar.indexOf("Third") < navbar.indexOf("More"), "one section before More");
        assertTrue(navbar.indexOf("More") < navbar.indexOf("Alpha"));
        assertFalse(navbar.contains("Beta"), "a directory that is not listed is not shown");
    }

    @Test
    @DisplayName("a translated navbar label and site name are taken from i18n/")
    void translatedNavbar() throws Exception {
        yaml("title: Notes\nlocales: [en, ja]\nnavbar:\n  items:\n    - {dir: Alpha, label: First}\n");
        Path navbarJson = project.resolve("i18n/ja/docusaurus-theme-classic/navbar.json");
        Files.createDirectories(navbarJson.getParent());
        Files.writeString(navbarJson, """
                {"title": {"message": "覚え書き"}, "item.label.First": {"message": "最初"}}
                """);
        assertEquals("覚え書き", ConfigReader.read(project, false, "ja", "proj").docusaurus().siteName());
        assertEquals("Notes", ConfigReader.read(project, false, "en", "proj").docusaurus().siteName());
        var tree = new NavTreeBuilder(project.resolve("docs"), new MarkdownConverter(), "ja", "en", null).build();
        assertEquals("最初", tree.children().get(0).label());
    }

    @Test
    @DisplayName("where a Docusaurus configuration exists, html-saurus.yaml is not read")
    void docusaurusWins() throws Exception {
        yaml("title: FromYaml\nurl: https://yaml.example\nlocales: [fr]\nnavbar: {primaryItems: 1, items: [Beta]}\n");
        Files.writeString(project.resolve("docusaurus.config.js"),
                "module.exports = { themeConfig: { navbar: { title: 'FromDocusaurus' } } };");
        assertArrayEquals(new String[0], Projects.readI18nConfig(project));
        ProjectConfig config = ConfigReader.read(project, false, null, "proj");
        assertEquals("FromDocusaurus", config.docusaurus().siteName());
        assertNull(config.docusaurus().siteUrl());
        assertEquals(ConfigReader.DEFAULT_NAV_PRIMARY_ITEMS, config.properties().navPrimaryItems());
        assertTrue(navbar(build()).contains("Gamma"));
    }

    @Test
    @DisplayName("a file that is not YAML is reported and the project still builds")
    void brokenFile() throws Exception {
        yaml("title: [unclosed\nnavbar: }\n");
        var err = new java.io.ByteArrayOutputStream();
        var before = System.err;
        System.setErr(new java.io.PrintStream(err, true));
        try {
            assertEquals(List.of("Alpha", "Beta", "Gamma"), NavTreeBuilder.navbarLabels(project));
        } finally {
            System.setErr(before);
        }
        assertTrue(err.toString().contains("html-saurus.yaml") && err.toString().contains("line 2"), err.toString());
        assertTrue(build().contains("proj</a>"));
    }
}
