package com.scivicslab.htmlsaurus;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.function.Predicate;

/**
 * When the periodic refresh of one works directory last began and last finished, and whether one is
 * running. Kept in {@code <works>/.html-saurus/}, because every portal that serves the directory shares
 * it: a refresh by one of them counts for all, and a portal that restarts goes on from what is recorded.
 */
final class RefreshState {

    /** The two refreshes, each with times of its own. Only one refresh of either kind runs at a time. */
    enum Kind {
        /** The search indexes and the pages. */
        PAGES("refresh"),
        /** The embedding vectors. */
        VECTORS("refresh-vectors");

        private final String file;

        Kind(String file) {
            this.file = file;
        }
    }

    /** The least time between two starts: one that a person's build ended, or that failed, is not tried at once. */
    static final Duration RETRY = Duration.ofMinutes(30);

    private final Path dir;

    RefreshState(Path worksDir) {
        this.dir = worksDir.resolve(".html-saurus");
    }

    Path logFile() {
        return dir.resolve("refresh.log");
    }

    /**
     * Whether the caller is to start a refresh now. Answers {@code true} to one caller only, whichever
     * process it is in: it records the start before another can ask.
     *
     * @param due decides from the time the last refresh of this kind finished ({@link Instant#EPOCH}: never)
     */
    boolean claim(Kind kind, Instant now, Predicate<Instant> due) throws IOException {
        try (FileChannel asking = open("refresh.asking"); FileLock turn = asking.tryLock()) {
            if (turn == null) return false;   // another portal is asking
            if (now.isBefore(read(kind, "started").plus(RETRY)) || !due.test(finished(kind))) return false;
            if (isRunning()) return false;
            write(kind, "started", now);
            return true;
        }
    }

    private boolean isRunning() throws IOException {
        try (FileChannel channel = open("refresh.running"); FileLock lock = channel.tryLock()) {
            return lock == null;
        }
    }

    /** Runs {@code work} as the refresh that is running, unless one is already; whether it ran. */
    boolean running(Kind kind, Runnable work) throws IOException {
        try (FileChannel channel = open("refresh.running"); FileLock lock = channel.tryLock()) {
            if (lock == null) return false;
            work.run();
            write(kind, "finished", Instant.now());
            return true;
        }
    }

    Instant finished(Kind kind) throws IOException {
        return read(kind, "finished");
    }

    private FileChannel open(String lockFile) throws IOException {
        Files.createDirectories(dir);
        return FileChannel.open(dir.resolve(lockFile), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    }

    private Instant read(Kind kind, String event) throws IOException {
        try {
            return Instant.parse(Files.readString(file(kind, event)).strip());
        } catch (NoSuchFileException | DateTimeParseException e) {
            return Instant.EPOCH;
        }
    }

    private void write(Kind kind, String event, Instant time) throws IOException {
        Files.writeString(file(kind, event), time + "\n");
    }

    private Path file(Kind kind, String event) {
        return dir.resolve(kind.file + "." + event);
    }
}
