package com.scivicslab.htmlsaurus;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@link BuildStages#buildChanged} writes the pages of the documents that changed and no other page,
 * and the site it leaves holds the same files as one built from nothing.
 */
@DisplayName("Rebuilding only the pages whose documents changed")
class ChangedPagesTest {

    @TempDir
    Path tmp;

    private Path project;
    private Path docs;
    private Path site;

    @BeforeEach
    void aBuiltProject() throws Exception {
        project = tmp.resolve("doc_Sample");
        docs = project.resolve("docs");
        site = project.resolve("static-html");
        write("docusaurus.config.js", "module.exports = { url: 'https://example.org' };");
        doc("010_guide/010_first/010_first.md", "First");
        doc("010_guide/020_second/020_second.md", "Second");
        doc("010_guide/030_plain.md", "Plain", "![figure](fig.png)");
        write("docs/010_guide/fig.png", "figure 1");
        doc("020_notes/010_note.md", "Note");
        git("init", "-q");
        git("config", "user.email", "test@example.org");
        git("config", "user.name", "Test");
        assertTrue(BuildStages.build(docs, site, false));
        makeOld();
    }

    // ---- which pages are written

    @Test
    @DisplayName("nothing changed: no page is written")
    void nothingChanged() throws Exception {
        assertEquals(Set.of(), rebuilt());
    }

    @Test
    @DisplayName("one document edited: its page alone is written")
    void oneDocumentEdited() throws Exception {
        doc("010_guide/010_first/010_first.md", "First", "New text.");
        assertEquals(Set.of("guide/first/index.html"), rebuilt());
        assertTrue(page("guide/first/index.html").contains("New text."));
        assertSameAsFromNothing();
    }

    @Test
    @DisplayName("a document added: its page is written, and the shared sidebar shows it")
    void documentAdded() throws Exception {
        doc("010_guide/040_added/040_added.md", "Added Later");
        assertEquals(Set.of("guide/added/index.html"), rebuilt());
        assertTrue(page("sidebar.js").contains("Added Later"));
        assertSameAsFromNothing();
    }

    @Test
    @DisplayName("a document removed: its page and its directory are gone, and so is its sidebar entry")
    void documentRemoved() throws Exception {
        Files.delete(docs.resolve("010_guide/020_second/020_second.md"));
        Files.delete(docs.resolve("010_guide/020_second"));
        assertEquals(Set.of(), rebuilt());
        assertFalse(Files.exists(site.resolve("guide/second")));
        assertFalse(page("sidebar.js").contains("Second"));
        assertSameAsFromNothing();
    }

    @Test
    @DisplayName("a document moved with its picture: the old page and the old copies are gone")
    void documentMoved() throws Exception {
        Files.move(docs.resolve("010_guide/030_plain.md"), docs.resolve("020_notes/030_plain.md"));
        Files.move(docs.resolve("010_guide/fig.png"), docs.resolve("020_notes/fig.png"));
        // The picture is new to the directory of the note, which may show it.
        assertEquals(Set.of("notes/note/index.html", "notes/plain/index.html"), rebuilt("guide/plain/index.html"));
        assertFalse(Files.exists(site.resolve("guide/plain")));
        assertFalse(Files.exists(site.resolve("guide/fig.png")));
        assertEquals("figure 1", page("notes/plain/fig.png"));
        assertSameAsFromNothing();
    }

    @Test
    @DisplayName("the id changed: the page moves to its new address")
    void idChanged() throws Exception {
        write("docs/020_notes/010_note.md", "---\nid: Renamed_261225_oo01\ntitle: Note\n---\n\nText.\n");
        assertEquals(Set.of("notes/Renamed_261225_oo01/index.html"), rebuilt("notes/note/index.html"));
        assertFalse(Files.exists(site.resolve("notes/note")));
        assertSameAsFromNothing();
    }

    @Test
    @DisplayName("a picture replaced: both copies are new, and the pages of its directory are written")
    void pictureReplaced() throws Exception {
        write("docs/010_guide/fig.png", "figure 2, larger");
        assertEquals(Set.of("guide/plain/index.html"), rebuilt());
        assertEquals("figure 2, larger", page("guide/fig.png"));
        assertEquals("figure 2, larger", page("guide/plain/fig.png"));
        assertSameAsFromNothing();
    }

    @Test
    @DisplayName("a document committed: its page is written, because it states the date of the commit")
    void documentCommitted() throws Exception {
        assertFalse(page("notes/note/index.html").contains("class=\"page-last-updated\""));
        git("add", "docs/020_notes/010_note.md");
        git("commit", "-q", "-m", "first");
        rebuilt();   // the repository had no commit before, so there is nothing to compare with
        assertTrue(page("notes/note/index.html").contains("class=\"page-last-updated\""));
        assertFalse(page("guide/plain/index.html").contains("class=\"page-last-updated\""));

        git("add", "docs/010_guide/030_plain.md");
        git("commit", "-q", "-m", "second");
        makeOld();
        assertEquals(Set.of("guide/plain/index.html"), rebuilt());
        assertTrue(page("guide/plain/index.html").contains("class=\"page-last-updated\""));
        assertSameAsFromNothing();
    }

    @Test
    @DisplayName("the homepage edited: it is written at the root and at its own address")
    void homepage() throws Exception {
        write("docs/020_notes/020_top.md", "---\ntitle: Top\nslug: /\n---\n\nWelcome.\n");
        write("docs/020_notes/top.png", "top");
        rebuilt();
        assertTrue(page("index.html").contains("Welcome."));
        assertEquals("top", page("top.png"));
        assertSameAsFromNothing();

        makeOld();
        write("docs/020_notes/020_top.md", "---\ntitle: Top\nslug: /\n---\n\nWelcome again.\n");
        assertEquals(Set.of("index.html", "notes/top/index.html"), rebuilt());
        assertTrue(page("index.html").contains("Welcome again."));

        Files.delete(docs.resolve("020_notes/020_top.md"));
        Files.delete(docs.resolve("020_notes/top.png"));
        rebuilt();
        assertTrue(page("index.html").contains("Redirecting"));
        assertFalse(Files.exists(site.resolve("top.png")));
        assertSameAsFromNothing();
    }

    @Test
    @DisplayName("a page of an alternate locale: only that one is written")
    void alternateLocale() throws Exception {
        write("docusaurus.config.js", "module.exports = { url: 'https://example.org', "
                + "i18n: { defaultLocale: 'ja', locales: ['ja', 'en'] } };");
        String en = "i18n/en/docusaurus-plugin-content-docs/current/";
        write(en + "010_guide/030_plain.md", "---\ntitle: Plain EN\n---\n\nEnglish.\n");
        write(en + "010_guide/010_first/010_first.md", "---\ntitle: First EN\n---\n\nEnglish.\n");
        BuildStages.buildChanged(docs, site, 1);
        makeOld();
        write(en + "010_guide/030_plain.md", "---\ntitle: Plain EN\n---\n\nBetter English.\n");
        assertEquals(Set.of("en/guide/plain/index.html"), rebuilt());
        assertTrue(page("en/guide/plain/index.html").contains("Better English."));
        assertSameAsFromNothing();
    }

    // ---- when every page is written

    @Test
    @DisplayName("a setting, a section or the blog changed, or there is no record: every page is written")
    void everyPage() throws Exception {
        Set<String> all = pages();
        write("html-saurus.properties", "navbar.primaryItems=1\n");
        assertEquals(all, rebuilt(), "settings");
        assertSameAsFromNothing();

        makeOld();
        doc("030_more/010_x.md", "X");
        all.add("more/x/index.html");
        assertEquals(all, rebuilt(), "a new section");
        assertSameAsFromNothing();

        makeOld();
        write("blog/2026-12-25-post.md", "---\ntitle: Post\n---\n\nHello.\n");
        assertTrue(rebuilt().containsAll(all), "the blog");
        assertSameAsFromNothing();

        makeOld();
        doc("030_more/010_x.md", "X", "Edited.");
        assertEquals(Set.of("more/x/index.html"), rebuilt(), "a document of a site with a blog");
        assertSameAsFromNothing();

        makeOld();
        Files.delete(site.resolve(BuildRecord.FILE));
        assertTrue(rebuilt().containsAll(all), "no record");
    }

    @Test
    @DisplayName("a production site is replaced by a development one, whole")
    void afterProduction() throws Exception {
        assertTrue(BuildStages.build(docs, site, true));
        assertFalse(Files.exists(site.resolve(BuildRecord.FILE)));
        assertFalse(Files.exists(site.resolve("sidebar.js")));
        assertTrue(BuildStages.buildChanged(docs, site, 1));
        assertSameAsFromNothing();
    }

    // ---- what goes wrong

    @Test
    @DisplayName("an update stopped half way is made good by the next one")
    void stoppedHalfWay() throws Exception {
        BuildRecord before = BuildRecord.load(site);
        // What was being written: a page of a document that has gone again since, and a page cut short.
        write("static-html/guide/orphan/index.html", "left behind");
        write("static-html/guide/first/index.html", "damaged");
        before.withUnfinished(Set.of("guide/orphan/index.html", "guide/first/index.html")).save(site);
        assertTrue(BuildStages.buildChanged(docs, site, 1));
        assertFalse(Files.exists(site.resolve("guide/orphan")));
        assertSameAsFromNothing();
    }

    @Test
    @DisplayName("a page that is missing from the site is written")
    void missingPage() throws Exception {
        Files.delete(site.resolve("guide/first/index.html"));
        assertTrue(BuildStages.buildChanged(docs, site, 1));
        assertSameAsFromNothing();
    }

    @Test
    @DisplayName("of two documents with one address, removing the shown one brings the other back")
    void sharedAddress() throws Exception {
        write("docs/020_notes/050_a.md", "---\nid: same\ntitle: A\n---\n\nText A.\n");
        write("docs/020_notes/060_b.md", "---\nid: same\ntitle: B\n---\n\nText B.\n");
        rebuilt();
        assertTrue(page("notes/same/index.html").contains("Text B."));
        Files.delete(docs.resolve("020_notes/060_b.md"));
        rebuilt();
        assertTrue(page("notes/same/index.html").contains("Text A."));
        assertSameAsFromNothing();
    }

    @Test
    @DisplayName("a record that cannot be read counts as none")
    void damagedRecord() throws Exception {
        Files.write(site.resolve(BuildRecord.FILE), new byte[] {0, 0, 0, 1, 0});
        assertNull(BuildRecord.load(site));
        assertTrue(BuildStages.buildChanged(docs, site, 1));
        assertSameAsFromNothing();
    }

    // ---- helpers

    /** Runs the update; the pages with a new time, after checking that {@code gone} went and nothing else did. */
    private Set<String> rebuilt(String... gone) throws IOException {
        Set<String> before = pages();
        assertTrue(BuildStages.buildChanged(docs, site, 1));
        Set<String> written = new TreeSet<>();
        for (String page : pages()) {
            if (Files.getLastModifiedTime(site.resolve(page)).toInstant().isAfter(OLD.toInstant().plusSeconds(1))) written.add(page);
        }
        // The redirect at the root and the pages of the blog are not made from a document.
        written.removeIf(this::isRedirect);
        for (String page : gone) assertTrue(before.contains(page) && !pages().contains(page), page);
        return written;
    }

    private static final FileTime OLD = FileTime.from(java.time.Instant.now().minus(Duration.ofDays(1)));

    /** Gives every page of the site an old time, so that a page written afterwards shows. */
    private void makeOld() throws IOException {
        for (String page : pages()) Files.setLastModifiedTime(site.resolve(page), OLD);
    }

    private Set<String> pages() throws IOException {
        Set<String> pages = new TreeSet<>(contentOf(site).keySet());
        pages.removeIf(p -> !p.endsWith(".html"));
        pages.removeIf(this::isRedirect);
        return pages;
    }

    private boolean isRedirect(String page) {
        try {
            return page.endsWith("index.html") && page(page).contains("Redirecting");
        } catch (IOException e) {
            return false;
        }
    }

    /** The site and one built from nothing hold the same files, but for links to neighbours and build times. */
    private void assertSameAsFromNothing() throws IOException {
        Path fresh = tmp.resolve("fresh");
        assertTrue(BuildStages.build(docs, fresh, false));
        Map<String, String> expected = contentOf(fresh);
        Map<String, String> actual = contentOf(site);
        assertEquals(expected.keySet(), actual.keySet());
        for (String file : expected.keySet()) assertEquals(expected.get(file), actual.get(file), file);
    }

    private static Map<String, String> contentOf(Path dir) throws IOException {
        Map<String, String> files = new TreeMap<>();
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                String name = dir.relativize(p).toString();
                if (name.endsWith(BuildRecord.FILE)) continue;
                files.put(name, Files.readString(p)
                        .replaceAll("(?s)<nav class=\"page-nav\">.*?</nav>\n", "")
                        .replaceAll("<lastBuildDate>.*?</lastBuildDate>|<pubDate>.*?</pubDate>|\"date_published\": \"[^\"]*\"", "")
                        .replaceAll("data-section=\"[^\"]*\"( title=\"[^\"]*\")?>[^<]*</a>", "")
                        .replaceAll("<a href=\"[^\"]*\"( class=\"[^\"]*\")? *\n", ""));
            }
        }
        return files;
    }

    private String page(String name) throws IOException {
        return Files.readString(site.resolve(name));
    }

    private void doc(String path, String title, String... body) throws IOException {
        write("docs/" + path, "---\ntitle: " + title + "\n---\n\n" + String.join("\n", body) + "\n");
    }

    private void write(String path, String text) throws IOException {
        Path file = project.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private void git(String... arguments) throws Exception {
        List<String> command = new java.util.ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        ExternalProcess.Result r = ExternalProcess.run(command, project, Duration.ofSeconds(30));
        assertTrue(r.succeeded(), r.output());
    }
}
