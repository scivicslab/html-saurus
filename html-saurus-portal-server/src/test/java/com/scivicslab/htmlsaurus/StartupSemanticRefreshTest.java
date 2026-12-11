package com.scivicslab.htmlsaurus;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The vectors built after the portal started are the ones it answers from.
 *
 * <p>The portal starts serving before it builds the vectors, so that full-text search is there at
 * once. It read the vectors only when it started, and the ones it built afterwards waited for the
 * next start. A portal whose projects are copied afresh at every start (the Documents tool of
 * k8s-pups copies the sources into its Pod and leaves the vectors behind) therefore never had any.
 */
@Tag("S1")
class StartupSemanticRefreshTest {

    @TempDir
    Path tempDir;

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    @Test
    void theVectorsBuiltAfterTheStartAreServedWithoutARestart() throws Exception {
        Path proj = tempDir.resolve("proj");
        Files.createDirectories(proj.resolve("docs"));
        Files.writeString(proj.resolve("docusaurus.config.js"), "module.exports = {};");
        Files.writeString(proj.resolve("docs/intro.md"), "---\ntitle: Intro\n---\n\nContent.\n");
        BuildStages.build(proj.resolve("docs"), proj.resolve("static-html"), false);

        // As in a fresh Pod: no vectors yet when the portal starts.
        PortalServer ps = new PortalServer(tempDir, List.of(proj), 0, SemanticIndex.load(List.of(proj), 20), 0);
        HttpServer http = ps.start();
        try {
            String base = "http://localhost:" + http.getAddress().getPort();
            assertFalse(get(base + "/api/related-semantic?path=/proj/other/").contains("built-after-start"));

            // The build of the vectors, as the embedding server would leave them.
            PortalServerMain.refreshSemanticVectors(ps, List.of(proj), projects -> {
                try {
                    SemanticIndexer.writeVectors(
                            proj.resolve(SemanticIndexer.EMBED_DIR).resolve(SemanticIndexer.VECTORS_FILE),
                            List.of(new SemanticIndexer.DocVec("/built-after-start/", "A", "en", "sa", "idA", "/src/a.md",
                                            new float[]{1f, 0f, 0f}),
                                    new SemanticIndexer.DocVec("/other/", "B", "en", "sb", "idB", "/src/b.md",
                                            new float[]{0.9f, 0.1f, 0f})));
                } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });

            String after = get(base + "/api/related-semantic?path=/proj/other/");
            assertTrue(after.contains("built-after-start"),
                    "the vectors built after the start must be served without a restart: " + after);
        } finally {
            http.stop(0);
        }
    }

    private static String get(String url) throws Exception {
        return CLIENT.send(HttpRequest.newBuilder(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString()).body();
    }
}
