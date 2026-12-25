package com.scivicslab.htmlsaurus;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** The streams of Update All Projects run together, and end together. */
class UpdateStreamsTest {

    @Test
    void everyStreamStartsBeforeAnyHasEnded_andTheirPlacesAreShownTogether() throws Exception {
        Hold first = new Hold();
        Hold last = new Hold();
        List<String> shown = new CopyOnWriteArrayList<>();
        UpdateStreams.run(shown::add, List.of(
                new UpdateStreams.Stream("html", at -> {
                    at.accept("(1/2) a");
                    first.open();
                    assertTrue(last.await(), "the last stream runs while the first has not ended");
                }),
                new UpdateStreams.Stream("embedding", at -> {
                    assertTrue(first.await());
                    at.accept("(2/2) b");
                    last.open();
                })));
        assertEquals("html starting", shown.get(0));
        assertTrue(shown.contains("html (1/2) a | embedding (2/2) b"), shown.toString());
        assertEquals("html done | embedding done", shown.get(shown.size() - 1));
    }

    @Test
    void aStreamThatFailsLetsTheOthersFinish_andItsFailureIsThrown() {
        List<String> shown = new CopyOnWriteArrayList<>();
        List<String> done = new CopyOnWriteArrayList<>();
        IOException e = assertThrows(IOException.class, () -> UpdateStreams.run(shown::add, List.of(
                new UpdateStreams.Stream("html", at -> {
                    throw new IOException("disk full");
                }),
                new UpdateStreams.Stream("index", at -> {
                    Waits.pause(200);
                    done.add("index");
                }))));
        assertEquals("disk full", e.getMessage());
        assertEquals(List.of("index"), done);
        assertEquals("html failed | index done", shown.get(shown.size() - 1));
    }
}
