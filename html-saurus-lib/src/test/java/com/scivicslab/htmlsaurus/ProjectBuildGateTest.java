package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** {@link ProjectBuildGate}: one actor lane per key, the mailbox is the queue. */
class ProjectBuildGateTest {

    private ActorSystem system;
    private ActorRef<ProjectBuildGate> actor;

    @BeforeEach
    void open() {
        system = new ActorSystem("project-build-gate-test", 8);
        actor = ProjectBuildGate.host(system);
    }

    @AfterEach
    void close() {
        system.terminate();
    }

    @Test
    void laneFor_givesTheSameLaneToTheSameKey_andAnotherToAnotherKey() {
        ProjectBuildGate.Handle a1 = actor.ask(g -> g.laneFor("a")).join();
        ProjectBuildGate.Handle a2 = actor.ask(g -> g.laneFor("a")).join();
        ProjectBuildGate.Handle b = actor.ask(g -> g.laneFor("b")).join();
        assertSame(a1.lane(), a2.lane());
        assertNotSame(a1.lane(), b.lane());
    }

    @Test
    void run_returnsWhatTheWorkReturned() throws Exception {
        ProjectBuildGate.Turn turn = new ProjectBuildGate.Turn(actor, "value");
        assertEquals("done", turn.run(() -> "done"));
    }

    @Test
    void run_throwsACheckedExceptionOfTheWorkAsItWas() {
        ProjectBuildGate.Turn turn = new ProjectBuildGate.Turn(actor, "checked");
        IOException thrown = assertThrows(IOException.class, () -> turn.run(() -> { throw new IOException("disk"); }));
        assertEquals("disk", thrown.getMessage());
    }

    @Test
    void run_throwsARuntimeExceptionOfTheWorkAsItWas() {
        ProjectBuildGate.Turn turn = new ProjectBuildGate.Turn(actor, "unchecked");
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> turn.run(() -> { throw new IllegalStateException("bad"); }));
        assertEquals("bad", thrown.getMessage());
    }

    @Test
    void aFailedTurn_doesNotBlockTheNextTurnOfTheKey() throws Exception {
        ProjectBuildGate.Turn turn = new ProjectBuildGate.Turn(actor, "recover");
        assertThrows(IOException.class, () -> turn.run(() -> { throw new IOException("first"); }));
        assertEquals(2, (int) turn.run(() -> 2));
    }

    @Test
    void ofManyCallersOnOneKey_neverTwoAtOnce_andAllGetTheirs() throws Exception {
        ProjectBuildGate.Turn turn = new ProjectBuildGate.Turn(actor, "one");
        AtomicInteger inside = new AtomicInteger();
        AtomicInteger most = new AtomicInteger();
        // Callers are actors' asks on the managed pool, not threads made here.
        // Each caller is an actor of its own, so only the gate can keep them apart.
        List<CompletableFuture<Integer>> done = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            int n = i;
            ActorRef<Callers> caller = system.actorOf("caller-" + n, new Callers());
            done.add(caller.ask(c -> c.call(turn, n, inside, most), system.getManagedThreadPool()));
        }
        CompletableFuture.allOf(done.toArray(new CompletableFuture[0])).join();
        assertEquals(1, most.get());
        assertEquals(32, done.size());
    }

    @Test
    void turnsOfOneKeyRunInTheOrderOfAsking() throws Exception {
        ProjectBuildGate.Handle handle = actor.ask(g -> g.laneFor("ordered")).join();
        List<Integer> order = new ArrayList<>();   // touched only by the lane: one turn at a time
        List<CompletableFuture<Void>> sent = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            int n = i;
            sent.add(handle.lane().ask(l -> l.<Void>run(() -> { order.add(n); return null; }), handle.pool())
                    .thenApply(v -> (Void) null));
        }
        CompletableFuture.allOf(sent.toArray(new CompletableFuture[0])).join();
        List<Integer> expected = new ArrayList<>();
        for (int i = 0; i < 20; i++) expected.add(i);
        assertEquals(expected, order);
    }

    @Test
    void keysDoNotWaitForEachOther() throws Exception {
        ProjectBuildGate.Handle a = actor.ask(g -> g.laneFor("a")).join();
        ProjectBuildGate.Handle b = actor.ask(g -> g.laneFor("b")).join();
        CompletableFuture<String> bDone = new CompletableFuture<>();
        // a's work holds its lane until b's work has run: it can only end if b did not wait for a.
        CompletableFuture<String> aResult = a.lane().ask(l -> l.run(() -> bDone.get(10, java.util.concurrent.TimeUnit.SECONDS)), a.pool());
        b.lane().ask(l -> l.<String>run(() -> { bDone.complete("b ran"); return "b"; }), b.pool()).join();
        assertEquals("b ran", aResult.join());
    }

    @Test
    void theGateIsALeaf_noFieldHoldsAnActorOrAFuture() {
        for (var f : ProjectBuildGate.class.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(f.getModifiers())) continue;
            if (f.getType() == ActorSystem.class) continue;   // the gate creates lanes in it; nothing else
            assertFalse(f.getType().getName().startsWith("com.scivicslab.pojoactor."), f.getName());
            assertFalse(java.util.concurrent.Future.class.isAssignableFrom(f.getType()), f.getName());
        }
    }

    /** A POJO whose method takes a turn: the work of one caller. */
    static final class Callers {
        int call(ProjectBuildGate.Turn turn, int n, AtomicInteger inside, AtomicInteger most) {
            try {
                return turn.run(() -> {
                    most.accumulateAndGet(inside.incrementAndGet(), Math::max);
                    // Hold the turn long enough for another caller to overlap if the gate let it.
                    CompletableFuture.runAsync(() -> { }, CompletableFuture.delayedExecutor(2, java.util.concurrent.TimeUnit.MILLISECONDS, Runnable::run)).get();
                    inside.decrementAndGet();
                    return n;
                });
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
