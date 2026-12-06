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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every caller of {@code BuildStages.build} treats {@code false} as a failure: the scan of the works
 * directory and the whole-portal update answer with the failure, and start-up logs it and goes on.
 */
@Tag("S1")
class BuildFailureCallersTest {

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

    private static final String BROKEN = "See <a href=\"/x/nowhere/\">nothing</a>.";

    private HttpResponse<String> send(HttpServer http, String method, String path) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + http.getAddress().getPort() + path));
        return CLIENT.send("POST".equals(method) ? b.POST(HttpRequest.BodyPublishers.noBody()).build() : b.build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    @DisplayName("scan-works-dir: a new project whose build fails is a 500, is not listed, and does not stop a good one")
    void scanReportsFailedNewProject() throws Exception {
        Path known = project("known", "No links.");
        BuildStages.build(known.resolve("docs"), known.resolve("static-html"), false);
        BuildStages.reindex(known.resolve("docs"), known.resolve("search-index"));
        PortalServer ps = new PortalServer(tempDir, List.of(known), 0, null, 0);
        HttpServer http = ps.start();
        project("aaa-bad", BROKEN);
        project("zzz-good", "No links.");
        BuildStages.linkPolicy(LinkPolicy.FAIL);
        try {
            HttpResponse<String> r = send(http, "POST", "/api/scan-works-dir");
            assertEquals(500, r.statusCode(), r.body());
            assertTrue(r.body().contains("\"status\":\"failed\""), r.body());
            assertTrue(r.body().contains("aaa-bad"), r.body());
            assertFalse(r.body().contains("zzz-good"), r.body());
            String page = send(http, "GET", "/").body();
            assertFalse(page.contains(">aaa-bad<"), "a project with no pages must not be listed");
            assertTrue(page.contains(">zzz-good<"), "a project that built is still added");
        } finally {
            BuildStages.linkPolicy(LinkPolicy.WARN);
            http.stop(0);
        }
    }

    @Test
    @DisplayName("update-all-projects: a project whose build fails makes the job end in error, naming it")
    void updateAllReportsFailedProject() throws Exception {
        Path bad = project("bad", BROKEN);
        Path good = project("good", "No links.");
        for (Path p : List.of(bad, good)) {
            BuildStages.build(p.resolve("docs"), p.resolve("static-html"), false);
            BuildStages.reindex(p.resolve("docs"), p.resolve("search-index"));
        }
        PortalServer ps = new PortalServer(tempDir, List.of(bad, good), 0, null, 0);
        HttpServer http = ps.start();
        BuildStages.linkPolicy(LinkPolicy.FAIL);
        try {
            HttpResponse<String> started = send(http, "POST", "/api/update-all-projects-async");
            assertEquals(202, started.statusCode(), started.body());
            Matcher m = Pattern.compile("\"jobId\":\"([^\"]+)\"").matcher(started.body());
            assertTrue(m.find(), started.body());
            String last = "";
            String jobId = m.group(1);
            Waits.untilTrue(100, 30_000, () -> !send(http, "GET", "/api/build-status?jobId=" + jobId).body().contains("\"state\":\"running\""));
            last = send(http, "GET", "/api/build-status?jobId=" + jobId).body();
            assertTrue(last.contains("\"state\":\"error\""), last);
            assertTrue(last.contains("bad"), last);
        } finally {
            BuildStages.linkPolicy(LinkPolicy.WARN);
            http.stop(0);
        }
    }

    @Test
    @DisplayName("start-up: a missing site whose build fails is reported false, an existing one is left alone")
    void startUpBuildReportsFailure() throws Exception {
        Path bad = project("bad", BROKEN);
        Path good = project("good", "No links.");
        BuildStages.linkPolicy(LinkPolicy.FAIL);
        try {
            assertFalse(PortalServerMain.buildMissingSite(bad, bad.resolve("static-html"), 0));
            assertFalse(Files.exists(bad.resolve("static-html")), "a failed first build leaves no half site");
            assertTrue(PortalServerMain.buildMissingSite(good, good.resolve("static-html"), 0));
            assertTrue(Files.exists(good.resolve("static-html")));
            Files.createDirectories(bad.resolve("static-html"));
            assertTrue(PortalServerMain.buildMissingSite(bad, bad.resolve("static-html"), 0), "an existing site is not rebuilt");
        } finally {
            BuildStages.linkPolicy(LinkPolicy.WARN);
        }
    }
}
