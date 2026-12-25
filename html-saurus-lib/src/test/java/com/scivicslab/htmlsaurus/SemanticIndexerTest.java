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
