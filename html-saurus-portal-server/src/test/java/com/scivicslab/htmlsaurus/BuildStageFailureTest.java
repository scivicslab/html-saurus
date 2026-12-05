package com.scivicslab.htmlsaurus;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * {@code POST /api/build-html/<project>} says what the build did. A build that reports failure
 * (here: a broken link under {@code --fail-on-broken-links}) must not be answered with
 * {@code "status":"ok"}, because the caller then believes the pages it asked for are being served.
 */
@Tag("S1")
class BuildStageFailureTest {

    @TempDir
    Path tempDir;

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    private Path project(String name, String body) throws IOException {
        Path proj = tempDir.resolve(name);
        Files.createDirectories(proj.resolve("docs"));
        Files.writeString(proj.resolve("docusaurus.config.js"), "module.exports = {};");
        Files.writeString(proj.resolve("docs/intro.md"),
                "---\ntitle: Intro\nid: intro\n---\n\n# Intro\n\n" + body + "\n");
        return proj;
    }

    private HttpResponse<String> post(Path proj, String stage) throws Exception {
        PortalServer ps = new PortalServer(tempDir, List.of(proj), 0, null, 0);
        HttpServer http = ps.start();
        try {
            return CLIENT.send(HttpRequest.newBuilder(URI.create("http://localhost:"
                            + http.getAddress().getPort() + "/api/build-" + stage + "/" + proj.getFileName()))
                    .POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString());
        } finally {
            http.stop(0);
        }
    }

    @Test
    @DisplayName("A build that fails is a 500 with a JSON that says it failed, and the old pages stay")
    void failedBuildIsNotOk() throws Exception {
        Path proj = project("broken", "See <a href=\"/broken/nowhere/\">nothing</a>.");
        Files.createDirectories(proj.resolve("static-html"));
        Files.writeString(proj.resolve("static-html/old.html"), "old");
        BuildStages.linkPolicy(LinkPolicy.FAIL);
        try {
            for (String stage : List.of("html", "all")) {
                HttpResponse<String> r = post(proj, stage);
                assertEquals(500, r.statusCode(), stage + ": " + r.body());
                assertTrue(r.body().contains("\"status\":\"failed\""), r.body());
                assertTrue(r.body().contains("\"stage\":\"" + stage + "\""), r.body());
                assertFalse(r.body().contains("\"status\":\"ok\""), r.body());
            }
        } finally {
            BuildStages.linkPolicy(LinkPolicy.WARN);
        }
        assertEquals("old", Files.readString(proj.resolve("static-html/old.html")));
    }

    @Test
    @DisplayName("A build that succeeds is still a 200 with status ok")
    void goodBuildIsOk() throws Exception {
        Path proj = project("clean", "No links here.");
        BuildStages.linkPolicy(LinkPolicy.FAIL);
        try {
            HttpResponse<String> r = post(proj, "html");
            assertEquals(200, r.statusCode(), r.body());
            assertTrue(r.body().contains("\"status\":\"ok\""), r.body());
        } finally {
            BuildStages.linkPolicy(LinkPolicy.WARN);
        }
        assertTrue(Files.exists(proj.resolve("static-html/intro/index.html"))
                || Files.exists(proj.resolve("static-html/index.html")));
    }
}
