package com.scivicslab.htmlsaurus;

import com.scivicslab.htmlsaurus.RefreshState.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One start for all the portals of a works directory. */
class RefreshStateTest {

    @TempDir
    Path works;

    @Test
    void oneOfThePortalsThatAskStartsTheRefresh() throws Exception {
        Instant now = Instant.parse("2026-12-25T12:00:00Z");
        assertTrue(new RefreshState(works).claim(Kind.PAGES, now, last -> true));
        assertFalse(new RefreshState(works).claim(Kind.PAGES, now.plusSeconds(1), last -> true), "just started");
        assertTrue(new RefreshState(works).claim(Kind.VECTORS, now, last -> true), "the other kind has times of its own");
        assertTrue(new RefreshState(works).claim(Kind.PAGES, now.plus(RefreshState.RETRY), last -> true), "it did not finish");
    }

    @Test
    void theTimeOfTheLastFinishIsKept() throws Exception {
        assertEquals(Instant.EPOCH, new RefreshState(works).finished(Kind.PAGES));
        Instant before = Instant.now();
        assertTrue(new RefreshState(works).running(Kind.PAGES, () -> { }));
        assertFalse(new RefreshState(works).finished(Kind.PAGES).isBefore(before));
        assertEquals(Instant.EPOCH, new RefreshState(works).finished(Kind.VECTORS));
    }
}
