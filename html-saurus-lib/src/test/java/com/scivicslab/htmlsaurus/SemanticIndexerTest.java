package com.scivicslab.htmlsaurus;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for the pure (no network) helpers of {@link SemanticIndexer}:
 * chunking and mean-pooling; and for the progress it reports, against a stub
 * that answers in place of the embedding server.
 */
class SemanticIndexerTest {

    @Test
    void chunk_shortText_returnsSingleChunk() {
        List<String> chunks = SemanticIndexer.chunk("a short paragraph");
        assertEquals(1, chunks.size());
        assertEquals("a short paragraph", chunks.get(0));
    }

    @Test
    void chunk_longText_splitsIntoChunksUnderLimit() {
        // 2500 space-separated tokens, well over CHUNK_CHARS.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 1000; i++) sb.append("word ");
        List<String> chunks = SemanticIndexer.chunk(sb.toString());
        assertTrue(chunks.size() >= 2, "expected multiple chunks");
        for (String c : chunks) {
            assertTrue(c.length() <= SemanticIndexer.CHUNK_CHARS,
                    "chunk longer than CHUNK_CHARS: " + c.length());
        }
    }

    @Test
    void chunk_blankText_returnsEmpty() {
        assertTrue(SemanticIndexer.chunk("   ").isEmpty());
        assertTrue(SemanticIndexer.chunk(null).isEmpty());
    }

    @Test
    void meanPool_unitVectors_producesUnitLengthVector() {
        float[] a = {1f, 0f};
        float[] b = {0f, 1f};
        float[] pooled = SemanticIndexer.meanPool(List.of(a, b));
        assertNotNull(pooled);
        double norm = Math.sqrt(pooled[0] * pooled[0] + pooled[1] * pooled[1]);
        assertEquals(1.0, norm, 1e-6);
        // Symmetric inputs -> equal components.
        assertEquals(pooled[0], pooled[1], 1e-6);
    }

    @Test
    void meanPool_inconsistentDimensions_returnsNull() {
        assertNull(SemanticIndexer.meanPool(List.of(new float[]{1f, 0f}, new float[]{1f})));
    }

    @Test
    void writeReadVectors_roundTrip_preservesAllFields(@TempDir Path dir) throws IOException {
        Path file = dir.resolve(SemanticIndexer.EMBED_DIR).resolve(SemanticIndexer.VECTORS_FILE);
        var d1 = new SemanticIndexer.DocVec("/a.html", "Title A", "ja", "summary a", "idA", "/src/a.md",
                new float[]{0.1f, 0.2f, 0.3f});
        var d2 = new SemanticIndexer.DocVec("/b.html", "タイトルB", "en", "概要 b", "idB", "/src/b.md",
                new float[]{0.4f, 0.5f, 0.6f});
        SemanticIndexer.writeVectors(file, List.of(d1, d2));

        List<SemanticIndexer.DocVec> back = SemanticIndexer.readVectors(file);
        assertNotNull(back);
        assertEquals(2, back.size());
        assertEquals("/a.html", back.get(0).path());
        assertEquals("タイトルB", back.get(1).title());
        assertEquals("en", back.get(1).locale());
        assertEquals("概要 b", back.get(1).summary());
        assertArrayEquals(new float[]{0.1f, 0.2f, 0.3f}, back.get(0).vec(), 0f);
    }

    @Test
    void readVectors_missingFile_returnsNull() {
        assertNull(SemanticIndexer.readVectors(Path.of("/no/such/vectors.bin")));
    }

    @Test
    void ensureVectors_reportsEachProjectAndEachDocument(@TempDir Path works) throws Exception {
        List<Path> projects = List.of(indexedProject(works, "one", 1), indexedProject(works, "three", 3));
        HttpServer stub = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        stub.createContext("/v1/embeddings", ex -> {
            ex.getRequestBody().readAllBytes();
            byte[] out = "{\"data\":[{\"index\":0,\"embedding\":[1.0,0.0]}]}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        stub.start();
        try {
            EmbeddingClient embed = new EmbeddingClient("http://localhost:" + stub.getAddress().getPort());
            List<String> seen = new ArrayList<>();
            BuildStages.VectorProgress progress = (number, project, done, total) ->
                    seen.add(number + " " + project.getFileName() + " " + done + "/" + total);

            SemanticIndexer.ensureVectors(projects, embed, progress);
            assertEquals(List.of("1 one 0/0", "1 one 0/1", "1 one 1/1",
                    "2 three 0/0", "2 three 0/3", "2 three 1/3", "2 three 2/3", "2 three 3/3"), seen);
            assertEquals(3, SemanticIndexer.readVectors(projects.get(1).resolve(SemanticIndexer.EMBED_DIR)
                    .resolve(SemanticIndexer.VECTORS_FILE)).size());

            // Up to date now: each project is passed by, and no document is embedded again.
            seen.clear();
            SemanticIndexer.ensureVectors(projects, embed, progress);
            assertEquals(List.of("1 one 0/0", "2 three 0/0"), seen);
        } finally {
            stub.stop(0);
        }
    }

    /** Answers in place of the embedding server, and keeps what it was asked. */
    private static final class Stub implements AutoCloseable {
        final List<String> asked = new CopyOnWriteArrayList<>();
        final AtomicBoolean refuses = new AtomicBoolean();
        /** Set to make a request wait until as many as the barrier counts are here together. */
        volatile CyclicBarrier together;
        private final HttpServer server;

        Stub() throws IOException {
            server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
            server.createContext("/v1/embeddings", ex -> {
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                asked.add(body);
                boolean ok = !(refuses.get() && body.contains("Text 1."));
                if (together != null) {
                    try {
                        together.await(10, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        ok = false;
                    }
                }
                byte[] out = "{\"data\":[{\"index\":0,\"embedding\":[1.0,0.0]}]}".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(ok ? 200 : 503, out.length);
                ex.getResponseBody().write(out);
                ex.close();
            });
            server.start();
        }

        void ensure(Path project) {
            SemanticIndexer.ensureVectors(List.of(project),
                    new EmbeddingClient("http://localhost:" + server.getAddress().getPort()), (n, p, done, total) -> { });
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }

    private static List<SemanticIndexer.DocVec> vectorsOf(Path project) {
        return SemanticIndexer.readVectors(project.resolve(SemanticIndexer.EMBED_DIR).resolve(SemanticIndexer.VECTORS_FILE));
    }

    @Test
    void ensureVectors_needsNoIndex_andTakesTheTextTheIndexStores(@TempDir Path works) throws Exception {
        Path project = works.resolve("doc_X");
        Path english = project.resolve("i18n/en/docusaurus-plugin-content-docs/current");
        Files.createDirectories(project.resolve("docs/010_A"));
        Files.createDirectories(project.resolve("blog"));
        Files.createDirectories(english);
        Files.writeString(project.resolve("docusaurus.config.js"),
                "module.exports = { i18n: { defaultLocale: 'ja', locales: ['ja', 'en'] } };");
        Files.writeString(project.resolve("docs/010_A/010_A.md"), "---\nid: A_1\ntitle: 甲\n---\n\n# 甲\n\n本文の **強調** と `code`。\n");
        Files.writeString(project.resolve("docs/B.md"), "---\ntitle: B\ndescription: |\n  短い\n  要約\n---\n\nBody of B.\n");
        Files.writeString(project.resolve("docs/Empty.md"), "---\ntitle: Empty\n---\n");
        Files.writeString(project.resolve("blog/2026-01-02-post.md"), "---\ntitle: Post\ntags:\n  - x\n---\n\nA [link](/a/) here.\n");
        Files.writeString(english.resolve("B.md"), "---\ntitle: B en\n---\n\nEnglish body.\n");

        try (Stub stub = new Stub()) {
            stub.ensure(project);
            assertFalse(Files.exists(project.resolve("search-index")), "no index has been made");

            BuildStages.reindexAll(project, false);
            List<String> stored = new ArrayList<>();
            List<String> embedded = new ArrayList<>();
            for (String locale : List.of("ja", "en")) {
                Path index = project.resolve("search-index").resolve(locale.equals("ja") ? "" : locale);
                try (var dir = new org.apache.lucene.store.NIOFSDirectory(index);
                     var reader = org.apache.lucene.index.DirectoryReader.open(dir)) {
                    for (int i = 0; i < reader.maxDoc(); i++) {
                        var d = reader.storedFields().document(i);
                        if (d.get("body").isBlank()) continue;
                        String description = d.get("description");
                        String text = description.isBlank() ? d.get("body") : description;
                        stored.add(String.join("|", d.get("path"), d.get("title"), locale, text,
                                d.get("doc_id") == null ? "" : d.get("doc_id"), d.get("src_path")));
                        embedded.add("{\"input\":[\"" + EmbeddingClient.jsonEscape(text) + "\"]");
                    }
                }
            }
            assertEquals(4, stored.size());
            // Every text here is short enough to be its own summary.
            assertEquals(stored, vectorsOf(project).stream().map(v -> String.join("|", v.path(), v.title(), v.locale(),
                    v.summary(), v.docId(), v.srcPath())).toList());
            assertEquals(embedded.stream().sorted().toList(),
                    stub.asked.stream().map(b -> b.substring(0, b.indexOf(",\"model\""))).sorted().toList());
        }
    }

    @Test
    void ensureVectors_isRepeatedWhenTheMarkdownChanges_notWhenTheIndexIsRewritten(@TempDir Path works) throws Exception {
        Path project = indexedProject(works, "p", 2);
        try (Stub stub = new Stub()) {
            stub.ensure(project);
            assertEquals(2, stub.asked.size());

            BuildStages.reindexAll(project, false);
            stub.ensure(project);
            assertEquals(2, stub.asked.size(), "the index is not what the vectors are made from");

            Files.writeString(project.resolve("docs/Page2.md"), "---\ntitle: Page2\n---\n\nOther text.\n");
            stub.ensure(project);
            assertEquals(4, stub.asked.size());

            Files.delete(project.resolve("docs/Page2.md"));
            stub.ensure(project);
            assertEquals(1, vectorsOf(project).size(), "a deleted document leaves the vectors");
        }
    }

    @Test
    void ensureVectors_triesAgainWhenADocumentFailed(@TempDir Path works) throws Exception {
        Path project = indexedProject(works, "p", 3);
        try (Stub stub = new Stub()) {
            stub.refuses.set(true);
            stub.ensure(project);
            assertEquals(2, vectorsOf(project).size());
            stub.refuses.set(false);
            stub.ensure(project);
            assertEquals(3, vectorsOf(project).size());
            int asked = stub.asked.size();
            stub.ensure(project);
            assertEquals(asked, stub.asked.size(), "complete now");
        }
    }

    @Test
    void ensureVectors_keepsVectorsFromBeforeTheStateWasRecorded_unlessADocumentIsNewer(@TempDir Path works) throws Exception {
        Path project = indexedProject(works, "p", 1);
        try (Stub stub = new Stub()) {
            stub.ensure(project);
            Path vectors = project.resolve(SemanticIndexer.EMBED_DIR).resolve(SemanticIndexer.VECTORS_FILE);
            Files.delete(vectors.resolveSibling(SemanticIndexer.STATE_FILE));
            stub.ensure(project);
            assertEquals(1, stub.asked.size());

            Files.setLastModifiedTime(vectors, java.nio.file.attribute.FileTime.fromMillis(1000));
            stub.ensure(project);
            assertEquals(2, stub.asked.size());
        }
    }

    @Test
    void ensureVectors_sendsSeveralDocumentsAtTheSameTime(@TempDir Path works) throws Exception {
        int parallel = SemanticIndexer.PARALLEL_DOCUMENTS;
        Path project = indexedProject(works, "p", 2 * parallel);
        try (Stub stub = new Stub()) {
            // Answered only when so many are waiting together: one at a time would answer none.
            stub.together = new CyclicBarrier(parallel);
            stub.ensure(project);
            assertEquals(2 * parallel, vectorsOf(project).size());
        }
    }

    private static Path indexedProject(Path works, String name, int documents) throws Exception {
        Path project = works.resolve(name);
        Files.createDirectories(project.resolve("docs"));
        Files.writeString(project.resolve("docusaurus.config.js"), "module.exports = {};");
        for (int i = 1; i <= documents; i++) {
            Files.writeString(project.resolve("docs/Page" + i + ".md"), "---\ntitle: Page" + i + "\n---\n\nText " + i + ".\n");
        }
        BuildStages.build(project.resolve("docs"), project.resolve("static-html"), false);
        BuildStages.reindexAll(project, false);
        return project;
    }
}
