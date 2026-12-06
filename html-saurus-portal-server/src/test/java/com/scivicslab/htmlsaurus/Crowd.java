package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorSystem;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Many callers at once, for a test: each call is made by an actor of its own, whose turn waits on the answer, so the
 * calls reach the actor under test from many virtual threads together. Nothing here starts a thread.
 */
final class Crowd {

    private Crowd() {
    }

    /** Makes {@code callers} calls at once and returns their answers, in the order the callers were made. */
    static <T> List<T> call(int callers, Supplier<T> call) throws Exception {
        return each(callers, i -> call.get());
    }

    /** Like {@link #call}, but each call is told which caller it is, from 0. */
    static <T> List<T> each(int callers, java.util.function.IntFunction<T> call) throws Exception {
        ActorSystem system = new ActorSystem("crowd", 2);
        try {
            List<CompletableFuture<T>> answers = new ArrayList<>();
            for (int i = 0; i < callers; i++) {
                int n = i;
                answers.add(system.actorOf("caller-" + n, new Object()).ask(o -> call.apply(n)));
            }
            List<T> out = new ArrayList<>();
            for (CompletableFuture<T> a : answers) out.add(a.get(30, TimeUnit.SECONDS));
            return out;
        } finally {
            system.terminate();
        }
    }
}
