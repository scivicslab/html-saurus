package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** {@link RequestActors}: every request is the one message of an actor of its own. */
class RequestActorsTest {

    private ActorSystem system;
    private RequestActors executor;

    @BeforeEach
    void open() {
        system = new ActorSystem("request-actors-test", 2);
        executor = new RequestActors(system);
    }

    @AfterEach
    void close() {
        system.terminate();
    }

    @Test
    void aRequestRunsOnAVirtualThreadThatIsNotTheCallers() throws Exception {
        CompletableFuture<Thread> ran = new CompletableFuture<>();
        executor.execute(() -> ran.complete(Thread.currentThread()));
        Thread t = ran.get(10, TimeUnit.SECONDS);
        assertNotSame(Thread.currentThread(), t);
        assertTrue(t.isVirtual());
    }

    @Test
    void aRequestThatWaits_doesNotHoldUpAnother() throws Exception {
        CompletableFuture<String> release = new CompletableFuture<>();
        CompletableFuture<String> first = new CompletableFuture<>();
        CompletableFuture<String> second = new CompletableFuture<>();
        // The first request can end only after the second has run, so it ends only if they run side by side.
        executor.execute(() -> first.complete(release.join()));
        executor.execute(() -> {
            release.complete("second ran");
            second.complete("done");
        });
        assertEquals("second ran", first.get(10, TimeUnit.SECONDS));
        assertEquals("done", second.get(10, TimeUnit.SECONDS));
    }

    @Test
    void theActorOfAFinishedRequestIsRemoved_alsoWhenTheRequestFailed() throws Exception {
        CompletableFuture<Void> ended = new CompletableFuture<>();
        executor.execute(() -> ended.complete(null));
        executor.execute(() -> { throw new IllegalStateException("handler failed"); });
        ended.get(10, TimeUnit.SECONDS);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!system.listActorNames().isEmpty() && System.nanoTime() < deadline) {
            CompletableFuture.runAsync(() -> { },
                    CompletableFuture.delayedExecutor(10, TimeUnit.MILLISECONDS, Runnable::run)).join();
        }
        assertEquals(java.util.List.of(), system.listActorNames());
    }

    @Test
    void aRequestThatCannotBeGivenToAnActor_isRejected() {
        ActorSystem other = new ActorSystem("request-actors-closed", 1);
        RequestActors closed = new RequestActors(other);
        other.terminate();
        assertThrows(RejectedExecutionException.class, () -> closed.execute(() -> { }));
    }
}
