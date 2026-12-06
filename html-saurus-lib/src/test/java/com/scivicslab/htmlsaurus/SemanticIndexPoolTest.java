package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorSystem;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins how {@link SemanticIndex#computeNeighbours} spreads its work: one actor per range of entries, run on the managed
 * pool of the {@link ActorSystem} it is given, and the same result however many threads that pool has.
 */
class SemanticIndexPoolTest {

    private static List<SemanticIndex.Entry> entries(int count) {
        Random rnd = new Random(7L);
        List<SemanticIndex.Entry> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            float[] v = {rnd.nextFloat(), rnd.nextFloat(), rnd.nextFloat(), rnd.nextFloat()};
            out.add(new SemanticIndex.Entry("p", new SemanticIndexer.DocVec(
                    "/d" + i + ".html", "T" + i, i % 2 == 0 ? "ja" : "en", "s", "id" + i, "/d" + i + ".md", v)));
        }
        return out;
    }

    @Test
    void theResultDoesNotDependOnHowManyThreadsTheWorkIsSpreadOver() {
        List<SemanticIndex.Entry> es = entries(97);
        ActorSystem one = new ActorSystem("neighbours-1", 1);
        int[][] expected;
        try {
            expected = SemanticIndex.computeNeighbours(es, 5, one);
        } finally {
            one.terminate();
        }
        assertEquals(97, expected.length);
        for (int threads : new int[]{2, 5, 16}) {
            ActorSystem system = new ActorSystem("neighbours-" + threads, threads);
            try {
                int[][] got = SemanticIndex.computeNeighbours(es, 5, system);
                for (int i = 0; i < expected.length; i++) {
                    assertArrayEquals(expected[i], got[i], threads + " threads, entry " + i);
                }
            } finally {
                system.terminate();
            }
        }
    }

    @Test
    void theWorkRunsOnThePoolOfTheSystem_andLeavesNoActorBehind() {
        ActorSystem system = new ActorSystem("neighbours-pool", 3);
        try {
            int[][] result = SemanticIndex.computeNeighbours(entries(120), 4, system);
            assertEquals(120, result.length);
            assertTrue(system.getManagedThreadPool().getCompletedTaskCount() > 0, "the ranges ran on the system's pool");
            assertFalse(system.getManagedThreadPool().isShutdown(), "the system's pool is the system's to shut down");
            assertTrue(system.listActorNames().isEmpty(), "the range actors are removed: " + system.listActorNames());
        } finally {
            system.terminate();
        }
    }

    @Test
    void aFailureInsideARangeReachesTheCaller_andLeavesNoActorBehind() {
        List<SemanticIndex.Entry> es = entries(10);
        ActorSystem system = new ActorSystem("neighbours-fail", 2);
        try {
            org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
                    () -> SemanticIndex.computeNeighbours(es, -1, system));   // a negative K fails inside a range
            assertTrue(system.listActorNames().isEmpty(), "the range actors are removed: " + system.listActorNames());
        } finally {
            system.terminate();
        }
    }

    @Test
    void noEntriesNeedNoRange() {
        ActorSystem system = new ActorSystem("neighbours-empty", 2);
        try {
            assertEquals(0, SemanticIndex.computeNeighbours(List.of(), 3, system).length);
            assertTrue(system.listActorNames().isEmpty());
        } finally {
            system.terminate();
        }
    }
}
