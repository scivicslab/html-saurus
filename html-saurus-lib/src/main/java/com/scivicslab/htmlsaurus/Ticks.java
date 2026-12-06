package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;
import com.scivicslab.pojoactor.core.scheduler.Scheduler;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * A clock made of POJO-actor's {@link Scheduler}: a pause is a message that the scheduler sends, when the time has
 * come, to an actor made for it, and the one who pauses waits on the future that message completes. Nothing here
 * sleeps, loops or starts a thread of its own.
 */
final class Ticks implements AutoCloseable {

    private final ActorSystem system;
    private final Scheduler scheduler = new Scheduler(1);

    Ticks(ActorSystem system) {
        this.system = system;
    }

    /**
     * Returns after {@code ms}; call it from an actor's message, where waiting holds only that actor's virtual thread.
     *
     * @throws InterruptedException when the waiting thread is interrupted
     */
    void pause(long ms) throws InterruptedException {
        CompletableFuture<Void> done = new CompletableFuture<>();
        String name = "pause-" + UUID.randomUUID();
        ActorRef<CompletableFuture<Void>> clock = system.actorOf(name, done);
        try {
            after(clock, ms, f -> f.complete(null));
            done.get();
        } catch (ExecutionException e) {
            throw new IllegalStateException("the pause failed", e);
        } finally {
            system.removeActor(name);
        }
    }

    /** Sends {@code message} to {@code target} once, {@code ms} from now; it waits its turn behind the messages already there. */
    <T> void after(ActorRef<T> target, long ms, Consumer<T> message) {
        scheduler.scheduleOnce("tick-" + UUID.randomUUID(), target, message, ms, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        scheduler.close();
    }
}
