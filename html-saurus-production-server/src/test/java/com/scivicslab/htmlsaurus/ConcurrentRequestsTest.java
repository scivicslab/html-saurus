package com.scivicslab.htmlsaurus;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A request that is slow must not hold up the others. The slow request here reads a named pipe, which blocks until
 * something opens the pipe for writing; the request after it asks for an ordinary page.
 */
class ConcurrentRequestsTest {

    @TempDir
    Path tempDir;

    private HttpServer server;
    private Path pipe;
    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void start() throws Exception {
        Path staticDir = tempDir.resolve("static-html");
        Files.createDirectories(staticDir.resolve("a"));
        Files.writeString(staticDir.resolve("a/index.html"), "<html><body><p>fast</p></body></html>");
        pipe = staticDir.resolve("slow.bin");
        Process mkfifo = new ProcessBuilder("mkfifo", pipe.toString()).start();
        assumeTrue(mkfifo.onExit().get().exitValue() == 0, "mkfifo is needed to make a request that blocks");
        server = new SearchServer(staticDir, tempDir.resolve("search-index"), 0).start();
    }

    @AfterEach
    void stop() throws Exception {
        // Let the blocked read end, so no handler is left waiting on the pipe.
        if (pipe != null && Files.exists(pipe)) {
            try {
                Files.writeString(pipe, "x");
            } catch (Exception ignored) {
                // the read may already have ended
            }
        }
        if (server != null) server.stop(0);
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + server.getAddress().getPort() + path);
    }

    @Test
    void aRequestThatBlocks_doesNotHoldUpTheNextRequest() throws Exception {
        // Three slow requests, so that whichever executor the server has, one of them is in a handler when the next
        // request arrives; the half second lets them be accepted first.
        // Each slow request is made by an actor of its own, whose turn waits on the answer.
        com.scivicslab.pojoactor.core.ActorSystem callers = new com.scivicslab.pojoactor.core.ActorSystem("callers", 2);
        try {
            slowRequestsDoNotHoldUp(callers);
        } finally {
            callers.terminate();
        }
    }

    private void slowRequestsDoNotHoldUp(com.scivicslab.pojoactor.core.ActorSystem callers) throws Exception {
        List<CompletableFuture<HttpResponse<String>>> slow = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            slow.add(callers.actorOf("slow-" + i, new Object()).ask(o -> {
                try {
                    return client.send(HttpRequest.newBuilder(uri("/slow.bin")).GET().build(), HttpResponse.BodyHandlers.ofString());
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }));
        }
        Waits.pause(500);
        HttpResponse<String> fast = client.send(
                HttpRequest.newBuilder(uri("/a/")).timeout(Duration.ofSeconds(5)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, fast.statusCode());
        assertTrue(fast.body().contains("fast"));
        for (var s : slow) assertFalse(s.isDone(), "the slow request is still waiting on the pipe");
    }
}
