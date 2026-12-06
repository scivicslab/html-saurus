package com.scivicslab.htmlsaurus;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * An answer that has been asked for and is not in yet. The one who needs it waits for it with {@link #get()} on its own
 * virtual thread; nothing is attached to the future to run when it completes, so no thread but the waiter's ever touches
 * the answer.
 *
 * <p>The reading of the raw answer into the value ({@code read}) is done by the waiter, after the wait, not by a callback
 * on the future.</p>
 *
 * @param <T> what the waiter gets
 */
final class Pending<T> {

    /** Turns the raw answer into the value, or throws when the answer is not one. */
    @FunctionalInterface
    interface Reading<S, T> {
        T read(S raw) throws Exception;
    }

    private final Reader<T> reader;

    /** Waits on the source for the given time, then reads. */
    @FunctionalInterface
    private interface Reader<T> {
        T get(long timeout, TimeUnit unit) throws Exception;
    }

    private Pending(Reader<T> reader) {
        this.reader = reader;
    }

    /** The answer is the future's own value. */
    static <T> Pending<T> of(CompletableFuture<T> future) {
        return of(future, raw -> raw);
    }

    /** The answer is {@code reading} applied, by the waiter, to the future's value. */
    static <S, T> Pending<T> of(CompletableFuture<S> future, Reading<S, T> reading) {
        return new Pending<>((timeout, unit) -> {
            S raw = unit == null ? future.get() : future.get(timeout, unit);
            return reading.read(raw);
        });
    }

    /** Waits for the answer as long as it takes. */
    T get() throws Exception {
        return reader.get(0, null);
    }

    /** Waits for the answer at most {@code timeout}; throws {@link java.util.concurrent.TimeoutException} after that. */
    T get(long timeout, TimeUnit unit) throws Exception {
        return reader.get(timeout, unit);
    }
}
