package com.scivicslab.htmlsaurus;

import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.MultiTerms;
import org.apache.lucene.store.NIOFSDirectory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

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
    void theBeginningOfAnIdFindsTheIdsThatGoOnFromIt() throws Exception {
        for (String locale : List.of("ja", "en")) {
            for (String typed : List.of("FrameIpv4_261021", "path_tokens:FrameIpv4_261021", "FrameIpv4",
                    "doc_id_idx:FrameIpv4", "doc_id_idx:Frame*")) {
                assertEquals(Set.of("010_FrameIpv4_261021_oo01", "030_FrameIpv4_261021_oo02"),
                        Set.copyOf(search(locale, typed)), locale + " " + typed);
            }
        }
        assertEquals(List.of("010_FrameIpv4_261021_oo01", "020_Routing_261022_oo01", "030_FrameIpv4_261021_oo02"),
                search("ja", "FrameIpv4_2610*").stream().sorted().toList(), "and with a *, those that cite one");
        assertEquals(33, search("ja", "path_tokens:net OR path_tokens:misc").size(), "a directory's name");
    }

    @Test
    void aPieceFromInsideAnIdDoesNotFindTheId() throws Exception {
        for (String locale : List.of("ja", "en")) {
            for (String typed : List.of("261021_oo01", "261022", "doc_id_idx:oo01", "path_tokens:261021")) {
                assertEquals(List.of(), search(locale, typed), locale + " " + typed);
            }
        }
    }

    @Test
    void theFieldsOfIdsHoldWholeNames() throws Exception {
        page("実践CMM/010_実践CMM_p001-005", "実践CMM_p001-005", "実践CMM", "本文");
        for (String locale : List.of("ja", "en")) {
            assertEquals(List.of("010_実践CMM_p001-005"), search(locale, "実践CMM_p001-005"), locale);
            try (var directory = new NIOFSDirectory(dir.resolve("index-" + locale)); var reader = DirectoryReader.open(directory)) {
                for (String field : List.of("doc_id_idx", "path_tokens", SearchIndexer.EXACT_ID)) {
                    Set<String> terms = new TreeSet<>();
                    var it = MultiTerms.getTerms(reader, field).iterator();
                    for (var t = it.next(); t != null; t = it.next()) terms.add(t.utf8ToString());
                    assertTrue(terms.containsAll(Set.of("frameipv4_261021_oo01", "実践cmm_p001-005")), field + " " + terms);
                    assertTrue(terms.stream().allMatch(t -> t.contains("_") || Set.of("net", "misc", "実践cmm").contains(t)), field + " " + terms);
                }
            }
        }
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
    void emphasisIsStrippedButAnIdKeepsItsUnderscores() {
        assertEquals("a Foo_261225_oo01 b c d_e_f g", SearchIndexer.stripMarkdown("_a_ Foo_261225_oo01 __b__ *c* _d_e_f_ **g**"));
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
