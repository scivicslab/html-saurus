package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * How the tests wait: a pause or a retry is a message sent through {@link Ticks} to an actor, and the test joins the future
 * that message completes. Nothing here sleeps or loops.
 */
final class Waits {

    private static final ActorSystem SYSTEM = new ActorSystem("test-waits", 2);
    private static final Ticks TICKS = new Ticks(SYSTEM);

    private Waits() {
    }

    /** A look at something that may not be ready yet: {@code null} (or false) says not yet. */
    @FunctionalInterface
    interface Probe<T> {
        T get() throws Exception;
    }

    /** Returns after {@code ms}. */
    static void pause(long ms) {
        try {
            TICKS.pause(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("pause interrupted", e);
        }
    }

    /** Runs {@code action} once, {@code ms} from now, as a message to an actor made for it (so on a virtual thread of the test system). */
    static void later(long ms, Runnable action) {
        String name = "later-" + UUID.randomUUID();
        ActorRef<Runnable> ref = SYSTEM.actorOf(name, action);
        TICKS.after(ref, ms, r -> {
            try {
                r.run();
            } finally {
                SYSTEM.removeActor(name);
            }
        });
    }

    /**
     * Calls {@code probe} now, and again every {@code periodMs} while it answers {@code null}, until it answers
     * something or {@code timeoutMs} has passed.
     *
     * @return the probe's answer, or {@code null} when the time ran out
     */
    static <T> T until(long periodMs, long timeoutMs, Probe<T> probe) {
        CompletableFuture<T> done = new CompletableFuture<>();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        String name = "retry-" + UUID.randomUUID();
        ActorRef<Retry<T>> retry = SYSTEM.actorOf(name, new Retry<>(probe, deadline, periodMs, done));
        retry.tell(r -> r.attempt(retry));
        try {
            return done.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } catch (ExecutionException e) {
            throw new IllegalStateException(e.getCause());
        } finally {
            SYSTEM.removeActor(name);
        }
    }

    /** True once {@code condition} holds, polled by messages every {@code periodMs}; false when {@code timeoutMs} passed first. */
    static boolean untilTrue(long periodMs, long timeoutMs, Probe<Boolean> condition) {
        return until(periodMs, timeoutMs, () -> condition.get() ? Boolean.TRUE : null) != null;
    }

    /** One probe being retried; each attempt is a message, and the next is sent from the previous one. */
    private static final class Retry<T> {
        private final Probe<T> probe;
        private final long deadline;
        private final long periodMs;
        private final CompletableFuture<T> done;

        Retry(Probe<T> probe, long deadline, long periodMs, CompletableFuture<T> done) {
            this.probe = probe;
            this.deadline = deadline;
            this.periodMs = periodMs;
            this.done = done;
        }

        void attempt(ActorRef<Retry<T>> self) {
            try {
                T answer = probe.get();
                if (answer != null) {
                    done.complete(answer);
                } else if (System.nanoTime() - deadline >= 0) {
                    done.complete(null);
                } else {
                    TICKS.after(self, periodMs, r -> r.attempt(self));
                }
            } catch (Exception e) {
                done.completeExceptionally(e);
            }
        }
    }
}
