package com.scivicslab.htmlsaurus;

import com.scivicslab.htmlsaurus.RefreshState.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When the portals start a refresh. */
class RefreshScheduleTest {

    @TempDir
    Path works;

    private Instant now = Instant.parse("2026-12-25T12:00:00Z");
    private final List<Kind> started = new ArrayList<>();
    private final List<Kind> heard = new ArrayList<>();

    private RefreshSchedule portal() throws Exception {
        Clock clock = new Clock() {
            @Override public ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(ZoneId zone) { return this; }
            @Override public Instant instant() { return now; }
        };
        return new RefreshSchedule(new RefreshState(works), Duration.ofHours(6), LocalTime.of(3, 0), clock, started::add, heard::add);
    }

    private void finished(Kind kind, String time) throws Exception {
        Path dir = Files.createDirectories(works.resolve(".html-saurus"));
        Files.writeString(dir.resolve(kind == Kind.PAGES ? "refresh.finished" : "refresh-vectors.finished"), time);
    }

    private List<Kind> startedAt(String time, RefreshSchedule... portals) {
        now = Instant.parse(time);
        started.clear();
        for (RefreshSchedule portal : portals) portal.tick();
        return List.copyOf(started);
    }

    @Test
    void sixHoursAfterTheLastOneFinishedWhicheverPortalAsksAndWhenItStarted() throws Exception {
        finished(Kind.PAGES, "2026-12-25T12:00:00Z");
        RefreshSchedule one = portal();
        assertEquals(List.of(), startedAt("2026-12-25T17:59:00Z", one, portal()));
        assertEquals(List.of(Kind.PAGES), startedAt("2026-12-25T18:00:00Z", one, portal()));
        assertEquals(List.of(), startedAt("2026-12-25T18:29:00Z", one, portal()));
        assertEquals(List.of(Kind.PAGES), startedAt("2026-12-25T18:30:00Z", one, portal()), "it was ended before it finished");
    }

    @Test
    void theVectorsOnceADayAtTheirTime() throws Exception {
        finished(Kind.PAGES, "2026-12-26T02:00:00Z");
        RefreshSchedule portal = portal();
        assertEquals(List.of(), startedAt("2026-12-26T02:59:00Z", portal));
        assertEquals(List.of(Kind.VECTORS), startedAt("2026-12-26T03:01:00Z", portal));
        finished(Kind.VECTORS, "2026-12-26T03:20:00Z");
        assertEquals(List.of(), startedAt("2026-12-26T05:59:00Z", portal));
        finished(Kind.PAGES, "2026-12-27T02:00:00Z");
        assertEquals(List.of(Kind.VECTORS), startedAt("2026-12-27T03:01:00Z", portal));
    }

    @Test
    void everyPortalHearsOfARefreshOnce() throws Exception {
        RefreshSchedule portal = portal();
        finished(Kind.PAGES, "2026-12-25T11:59:00Z");
        portal.tick();
        portal.tick();
        assertEquals(List.of(Kind.PAGES), heard);
    }

    @Test
    void theRefreshIsAProcessOfTheLowestPriority() throws Exception {
        String command = String.join(" ", RefreshSchedule.command(works, Kind.VECTORS));
        assertTrue(command.startsWith("nice -n 19 ionice -c 3 chrt --idle 0 "), command);
        assertTrue(command.endsWith(" refresh --dir " + works + " --vectors"), command);
    }
}
