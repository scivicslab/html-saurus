package com.scivicslab.htmlsaurus;

import org.apache.lucene.index.DirectoryReader;
import org.apache.lucene.index.FieldInfos;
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
    void aPieceFromInsideAnIdIsNoWordOfIt() throws Exception {
        for (String locale : List.of("ja", "en")) {
            assertEquals(List.of(), search(locale, "261021_oo01"), locale);
            assertEquals(List.of(), search(locale, "261022"), locale);
            assertFalse(search(locale, "oo01").contains("010_FrameIpv4_261021_oo01"), locale);
        }
    }

    /** Reads every term of every field, so that no field can cut ids unnoticed. */
    @Test
    void noFieldOfTheIndexHoldsAPieceOfAnId() throws Exception {
        docs = dir.resolve("ids");
        String id = "Zebra_987654_qq77";
        page("Yak_876543_qq66/010_" + id, id, id + "の題名", "説明は" + id + "に書いた。[" + id + "](../010_" + id + "/010_" + id + ".md)、見出し_概要_765432。実践CMM_765432");
        Path blog = dir.resolve("blog");
        Files.createDirectories(blog);
        Files.writeString(blog.resolve("2026-12-25-post.md"),
                "---\nslug: " + id + "\ntitle: " + id + "\ndate: 2026-12-25\ntags:\n  - " + id + "\n---\n\n" + id + "を見る。\n");
        for (String locale : List.of("ja", "en")) {
            Path index = dir.resolve("ids-" + locale);
            new SearchIndexer(docs, index, locale, false, blog).index();
            Set<String> withId = new TreeSet<>();
            try (var directory = new NIOFSDirectory(index); var reader = DirectoryReader.open(directory)) {
                for (String field : FieldInfos.getIndexedFields(reader)) {
                    var terms = MultiTerms.getTerms(reader, field).iterator();
                    for (var t = terms.next(); t != null; t = terms.next()) {
                        String term = t.utf8ToString();
                        // The bigrams of body_ng and the path of path_idx join whole words; look at each.
                        for (String word : term.split("[ /]")) {
                            for (String piece : List.of("zebra", "987654", "qq77", "yak", "876543", "qq66", "765432", "概要", "実践")) {
                                if (!word.toLowerCase().contains(piece)) continue;
                                withId.add(field);
                                // 実践CMM_765432 may be a word and an id side by side: a citation counts for either reading.
                                // The longest reading, the sentence with the id in it, is not a piece of the id either.
                                if (field.equals(SearchIndexer.MENTIONED_IDS)
                                        && (word.equals("cmm_765432") || word.contains(id.toLowerCase()))) continue;
                                assertTrue(Set.of("zebra_987654_qq77", "010_zebra_987654_qq77", "yak_876543_qq66", "見出し_概要_765432", "実践cmm_765432")
                                        .contains(word.toLowerCase().replace(".md", "")), locale + " " + field + ": " + term);
                            }
                        }
                    }
                }
            }
            assertTrue(withId.containsAll(Set.of("title_idx", "body", "body_ng", "doc_id_idx", "path_tokens", "tags",
                    SearchIndexer.EXACT_ID, SearchIndexer.MENTIONED_IDS)), withId.toString());
        }
    }

    @Test
    void theWordsAroundAnIdAreStillFound() throws Exception {
        page("misc/Around", "Around", "周辺", "手順はFoo_261225_oo01に書いた。イーサネットとFoo_261225_oo02とスイッチ");
        assertEquals(List.of("Around"), search("ja", "手順"));
        assertEquals(List.of("Around"), search("ja", "スイッチ"));
        assertEquals(List.of("Around"), search("ja", "body:Foo_261225_oo02"));
        assertEquals(List.of("Around"), search("ja", "\"イーサネットと Foo_261225_oo02 とスイッチ\""));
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
    void namesStandInTheTextWhereTheSentenceLeavesThem() {
        for (var e : java.util.Map.of(
                "手順はFoo_261225_oo01に書いた。", List.of("foo_261225_oo01"),
                "実践CMM_p001-005、010_Foo_261225_oo01.md", List.of("実践cmm_p001-005", "foo_261225_oo01"),
                "全文検索システムとLucene_p001-005", List.of("全文検索システムとlucene_p001-005"),
                "ask_chatのタイムアウトを指定する", List.of("ask_chat"),
                "見出し_概要を見る", List.of("見出し_概要を見る"),
                "_強調_ と普通の語", List.of()).entrySet()) {
            assertEquals(e.getValue(), DocIdWords.placesIn(e.getKey()).stream().map(DocIdWords.Place::name).toList(), e.getKey());
        }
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
