package com.scivicslab.htmlsaurus;

import com.scivicslab.htmlsaurus.RefreshState.Kind;
import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;
import com.scivicslab.pojoactor.core.scheduler.Scheduler;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Starts the periodic refresh ({@link ProjectRefresh}) of the works directory when it is due, as a
 * process that uses the processor and the disk only while no other program wants them, and tells the
 * portal when a refresh has finished, whichever portal started it.
 *
 * <p>{@link #tick} runs as a message to this object's own actor. When it is due is decided from
 * {@link RefreshState}, not from when this portal started.
 */
final class RefreshSchedule {

    /** How often it looks whether a refresh is due. */
    static final Duration LOOK = Duration.ofMinutes(5);

    /** How long after its time of day the refresh of the vectors may still start. */
    static final Duration VECTORS_WINDOW = Duration.ofHours(3);

    private static final String ACTOR = "refresh-schedule";

    /** The lowest priority for the processor ({@code nice}, {@code chrt}) and for the disk ({@code ionice}). */
    private static final List<String> LOWEST_PRIORITY =
            List.of("nice", "-n", "19", "ionice", "-c", "3", "chrt", "--idle", "0");

    private final RefreshState state;
    private final Duration interval;
    private final LocalTime vectorsAt;
    private final Clock clock;
    private final Consumer<Kind> start;
    private final Consumer<Kind> finished;
    /** When each kind had last finished as of the last look. */
    private final Map<Kind, Instant> known = new EnumMap<>(Kind.class);

    /**
     * @param interval  the time from the end of one refresh to the start of the next
     * @param vectorsAt the time of day of the refresh of the vectors
     * @param start     starts a refresh
     * @param finished  told of each refresh that has finished since the last look
     */
    RefreshSchedule(RefreshState state, Duration interval, LocalTime vectorsAt, Clock clock,
                    Consumer<Kind> start, Consumer<Kind> finished) throws IOException {
        this.state = state;
        this.interval = interval;
        this.vectorsAt = vectorsAt;
        this.clock = clock;
        this.start = start;
        this.finished = finished;
        for (Kind kind : Kind.values()) known.put(kind, state.finished(kind));
    }

    /** Starts a refresh if one is due. Never throws. */
    void tick() {
        try {
            for (Kind kind : Kind.values()) {
                Instant last = state.finished(kind);
                if (!last.equals(known.put(kind, last))) finished.accept(kind);
            }
            // After an upgrade the new program is to be started by the new portal: with the old one still
            // running, each would find the other's pages out of date.
            if (!SiteBuilder.programIsUnchanged()) return;
            Instant now = clock.instant();
            if (state.claim(Kind.PAGES, now, last -> !now.isBefore(last.plus(interval)))) {
                start.accept(Kind.PAGES);
            } else if (isVectorsTime(now) && state.claim(Kind.VECTORS, now, last -> last.isBefore(now.minus(VECTORS_WINDOW)))) {
                start.accept(Kind.VECTORS);
            }
        } catch (Exception e) {
            System.err.println("Periodic refresh: " + e);
        }
    }

    private boolean isVectorsTime(Instant now) {
        ZonedDateTime here = now.atZone(clock.getZone());
        Duration since = Duration.between(vectorsAt, here.toLocalTime());
        if (since.isNegative()) since = since.plusDays(1);
        return since.compareTo(VECTORS_WINDOW) < 0;
    }

    /** Schedules the refreshes of {@code worksDir}, unless this system cannot run them at the lowest priority. */
    static void start(ActorSystem system, Path worksDir, Duration interval, LocalTime vectorsAt, Consumer<Kind> finished)
            throws IOException {
        for (String program : List.of("nice", "ionice", "chrt")) {
            if (!onPath(program)) {
                System.out.println("Periodic refresh: off, because this system has no " + program);
                return;
            }
        }
        RefreshState state = new RefreshState(worksDir);
        RefreshSchedule schedule = new RefreshSchedule(state, interval, vectorsAt, Clock.systemDefaultZone(),
                kind -> launch(worksDir, kind, state.logFile()), finished);
        ActorRef<RefreshSchedule> self = system.actorOf(ACTOR, schedule);
        long millis = LOOK.toMillis();
        new Scheduler(1).scheduleWithFixedDelay(ACTOR, self, RefreshSchedule::tick, millis, millis, TimeUnit.MILLISECONDS);
        System.out.println("Periodic refresh: " + interval.toMinutes() + " min after the last one; vectors at " + vectorsAt);
    }

    private static boolean onPath(String program) {
        for (String dir : System.getenv().getOrDefault("PATH", "").split(File.pathSeparator)) {
            if (!dir.isEmpty() && Files.isExecutable(Path.of(dir, program))) return true;
        }
        return false;
    }

    private static void launch(Path worksDir, Kind kind, Path log) {
        try {
            new ProcessBuilder(command(worksDir, kind))
                    .redirectErrorStream(true).redirectOutput(log.toFile()).redirectInput(new File("/dev/null")).start();
            System.out.println("Periodic refresh started (" + kind + "); log: " + log);
        } catch (IOException e) {
            System.err.println("Periodic refresh could not start: " + e.getMessage());
        }
    }

    /** This portal's own program, asked for the refresh. The priority programs replace themselves by the next one. */
    static List<String> command(Path worksDir, Kind kind) {
        List<String> command = new ArrayList<>(LOWEST_PRIORITY);
        command.addAll(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx2g", "-XX:+UseSerialGC", "-XX:ActiveProcessorCount=1",
                // Where the locks are that it shares with the portals.
                "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                "-cp", System.getProperty("java.class.path"), PortalServerMain.class.getName(),
                ProjectRefresh.COMMAND, "--dir", worksDir.toString()));
        if (kind == Kind.VECTORS) command.add("--vectors");
        return command;
    }
}
