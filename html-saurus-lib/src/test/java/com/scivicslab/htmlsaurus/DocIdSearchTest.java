package com.scivicslab.htmlsaurus;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A document id is one word to the index and to the query, and ordinary words are searched as before. */
class DocIdSearchTest {

    @TempDir
    Path dir;

    private Path docs;

    @BeforeEach
    void writeDocuments() throws IOException {
        docs = dir.resolve("docs");
        page("net/010_FrameIpv4_261021_oo01", "FrameIpv4_261021_oo01", "フレームとIPv4", "イーサネットのフレームを説明する。");
        page("net/020_Routing_261022_oo01", "Routing_261022_oo01", "経路制御", "| 文書 |\n|---|\n| FrameIpv4_261021_oo01 |\n");
        page("net/030_FrameIpv4_261021_oo02", "FrameIpv4_261021_oo02", "フレームの続き", "続きを説明する。");
        for (int i = 0; i < 30; i++) {
            page("misc/Note" + i + "_261021_oo01", "Note" + i + "_261021_oo01", "oo01 261021 の記録 " + i, "oo01 と 261021 と 4 を書いた。");
        }
    }

    private void page(String directory, String id, String title, String body) throws IOException {
        Path md = docs.resolve(directory).resolve(Path.of(directory).getFileName() + ".md");
        Files.createDirectories(md.getParent());
        Files.writeString(md, "---\nid: " + id + "\ntitle: " + title + "\n---\n\n" + body + "\n");
    }

    private SearchIndexer indexer(String locale) {
        return new SearchIndexer(docs, dir.resolve("index-" + locale), locale, false);
    }

    /** The names of the files found, in order. */
    private List<String> search(String locale, String query) throws Exception {
        indexer(locale).index();
        try (var searcher = new LuceneSearcher(dir.resolve("index-" + locale), locale)) {
            return searcher.search(query, 100).stream()
                    .map(h -> Path.of(h.srcPath()).getFileName().toString().replace(".md", "")).toList();
        }
    }

    @Test
    void anIdFindsItsDocumentThenThoseThatCiteItAndNothingElse() throws Exception {
        for (String locale : List.of("ja", "en")) {
            for (String typed : List.of("FrameIpv4_261021_oo01", "frameipv4_261021_OO01", "010_FrameIpv4_261021_oo01",
                    "FrameIpv4_261021_oo01.md", "\"FrameIpv4_261021_oo01\"")) {
                assertEquals(List.of("010_FrameIpv4_261021_oo01", "020_Routing_261022_oo01"), search(locale, typed), locale + " " + typed);
            }
        }
    }

    @Test
    void aPartOfAnIdFindsTheIdsThatHaveIt() throws Exception {
        for (String typed : List.of("FrameIpv4_261021", "FrameIpv4_2610*", "path_tokens:FrameIpv4_261021", "FrameIpv4")) {
            List<String> found = search("ja", typed);
            assertTrue(found.containsAll(List.of("010_FrameIpv4_261021_oo01", "030_FrameIpv4_261021_oo02")), typed + " " + found);
            assertFalse(found.stream().anyMatch(f -> f.startsWith("Note")), typed + " " + found);
        }
        assertEquals(31, search("ja", "261021_oo01").size(), "the date at the front is part of the id, not a number of order");
    }

    @Test
    void anIdAndAWordNeedBothInAProjectsOwnSearch() throws Exception {
        assertEquals(List.of("010_FrameIpv4_261021_oo01"), search("ja", "FrameIpv4_261021_oo01 イーサネット"));
        assertEquals(List.of("020_Routing_261022_oo01"), search("ja", "FrameIpv4_261021_oo01 NOT イーサネット"));
    }

    @Test
    void wordsTheTextIgnoresDoNotEmptyTheResult() throws Exception {
        page("misc/Queue", "Queue", "The queue of jobs", "How to look at the queue of jobs.");
        assertEquals(List.of("Queue"), search("en", "the queue of jobs"));
    }

    @Test
    void namesAreTakenFromTextAsItIsWritten() {
        assertTrue(DocIdWords.in("手順はFoo_261225_oo01に書いた。").contains("foo_261225_oo01"));
        assertTrue(DocIdWords.in("[x](../010_Foo_261225_oo01/010_Foo_261225_oo01.md)").contains("foo_261225_oo01"));
        assertTrue(DocIdWords.in("See Foo_261225_oo01.").contains("foo_261225_oo01"));
        assertTrue(DocIdWords.in("実践CMM_p001-005").contains("実践cmm_p001-005"));
        assertEquals(Set.of(), DocIdWords.in("_emphasis_ and __strong__ and " + "a_".repeat(50_000) + "b"));
        assertNull(DocIdWords.of("word"));
        assertNull(DocIdWords.of("_word_"));
    }

    @Test
    void anIndexIsUpToDateUntilADocumentIsChangedAddedOrRemoved() throws Exception {
        SearchIndexer indexer = indexer("ja");
        assertFalse(indexer.isUpToDate(), "there is none");
        indexer.index();
        assertTrue(indexer.isUpToDate());

        page("net/New_261225_oo01", "New_261225_oo01", "新しい文書", "本文");
        assertFalse(indexer.isUpToDate(), "added");
        indexer.index();
        assertTrue(indexer.isUpToDate());

        Files.writeString(docs.resolve("net/New_261225_oo01/New_261225_oo01.md"), "changed text");
        assertFalse(indexer.isUpToDate(), "changed");
        indexer.index();

        Files.delete(docs.resolve("net/New_261225_oo01/New_261225_oo01.md"));
        assertFalse(indexer.isUpToDate(), "removed");
        assertFalse(new SearchIndexer(docs, dir.resolve("index-ja"), "en", false).isUpToDate(), "another language");
    }

    @Test
    void onlyTheIndexesThatAreOutOfDateAreRebuilt() throws Exception {
        Files.writeString(dir.resolve("docusaurus.config.js"), "module.exports = {};");
        assertEquals(1, BuildStages.reindexChanged(dir));
        assertEquals(0, BuildStages.reindexChanged(dir));
        page("net/New_261225_oo01", "New_261225_oo01", "新しい文書", "本文");
        assertEquals(1, BuildStages.reindexChanged(dir));
    }
}
