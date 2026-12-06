package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.RejectedExecutionException;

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
        // The thread is written into an actor, and the end of the request is a Hold: no future of ours is completed by another thread.
        ActorRef<java.util.List<Thread>> box = system.actorOf("box", new java.util.ArrayList<Thread>());
        Hold ran = new Hold();
        executor.execute(() -> {
            Thread self = Thread.currentThread();
            box.tell(b -> b.add(self)).join();
            ran.open();
        });
        assertTrue(ran.await());
        Thread t = box.ask(b -> b.get(0)).join();
        assertNotSame(Thread.currentThread(), t);
        assertTrue(t.isVirtual());
    }

    @Test
    void aRequestThatWaits_doesNotHoldUpAnother() throws Exception {
        Hold release = new Hold();
        Hold firstEnded = new Hold();
        Hold secondEnded = new Hold();
        // The first request can end only after the second has run, so it ends only if they run side by side.
        executor.execute(() -> {
            assertTrue(release.await());
            firstEnded.open();
        });
        executor.execute(() -> {
            release.open();
            secondEnded.open();
        });
        assertTrue(firstEnded.await());
        assertTrue(secondEnded.await());
    }

    @Test
    void theActorOfAFinishedRequestIsRemoved_alsoWhenTheRequestFailed() {
        executor.execute(() -> { });
        executor.execute(() -> { throw new IllegalStateException("handler failed"); });
        executor.drain();   // the requests accepted so far have ended
        executor.drain();   // and the removal that follows each end has run
        assertEquals(java.util.List.of(), system.listActorNames().stream().filter(n -> n.startsWith("request-")).toList());
    }

    @Test
    void aRequestThatCannotBeGivenToAnActor_isRejected() {
        ActorSystem other = new ActorSystem("request-actors-closed", 1);
        RequestActors closed = new RequestActors(other);
        other.terminate();
        assertThrows(RejectedExecutionException.class, () -> closed.execute(() -> { }));
    }
}
