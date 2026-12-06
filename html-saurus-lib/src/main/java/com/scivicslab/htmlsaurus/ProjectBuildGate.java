package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;

/**
 * Lets one piece of long work at a time run for a key: an export's rebuild of one project's HTML, or a scan of the works
 * directory.
 *
 * <p>Every key has its own actor, a {@link Lane}, and the actor's mailbox is the queue: work sent to a lane runs in the
 * order it was sent, one at a time, on the lane actor's own virtual thread. The work waits on git, on files and on other
 * actors, so it is not put on the managed thread pool, which is for computation: the parts of it that compute (the page
 * conversions, the neighbour search) ask the pool themselves. No ticket, no hand-completed future and no
 * waiting on the gate itself: the only wait is the caller's {@code join()} on the future that {@code ask} returned.</p>
 *
 * <p>The gate is the one place that creates lanes ({@link #laneFor}); it does nothing else, and it runs none of the work.</p>
 */
final class ProjectBuildGate {

    /** The name of the actor in the portal's {@link ActorSystem}. */
    static final String ACTOR = "project-build-gate";

    private static final String LANE_PREFIX = ACTOR + ":";

    /** A piece of work that may throw a checked exception. */
    @FunctionalInterface
    interface Work<R> {
        R run() throws Exception;
    }

    /** The queue of one key. Stateless: the order comes from the actor's mailbox. */
    static final class Lane {
        /** Runs {@code work}; a checked exception it throws crosses the actor's boundary wrapped in a {@link Failure}. */
        <R> R run(Work<R> work) {
            try {
                return work.run();
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Exception e) {
                throw new Failure(e);
            }
        }
    }

    /** Carries a checked exception out of a lane's message. */
    private static final class Failure extends RuntimeException {
        Failure(Exception cause) {
            super(cause);
        }
    }

    private final ActorSystem system;

    private ProjectBuildGate(ActorSystem system) {
        this.system = system;
    }

    /** The lane of {@code key}, created by its first caller. */
    ActorRef<Lane> laneFor(String key) {
        String name = LANE_PREFIX + key;
        ActorRef<Lane> lane = system.getActor(name);
        if (lane == null) {
            lane = system.actorOf(name, new Lane());
        }
        return lane;
    }

    /** Puts one gate into {@code system} as the actor named {@link #ACTOR}. */
    static ActorRef<ProjectBuildGate> host(ActorSystem system) {
        return system.actorOf(ACTOR, new ProjectBuildGate(system));
    }

    /** The turns of one key, as the work asks for them. Holds no state of its own, so one may be shared. */
    static final class Turn {
        private final ActorRef<ProjectBuildGate> gate;
        private final String key;

        Turn(ActorRef<ProjectBuildGate> gate, String key) {
            this.gate = gate;
            this.key = key;
        }

        /**
         * Runs {@code work} when every piece of work sent to this key before it has finished, and returns what it returned.
         * A checked exception the work throws is thrown here as it was.
         */
        <R> R run(Work<R> work) throws Exception {
            ActorRef<Lane> lane = gate.ask(g -> g.laneFor(key)).join();
            try {
                return lane.ask(l -> l.run(work)).join();
            } catch (java.util.concurrent.CompletionException e) {
                for (Throwable t = e; t != null; t = t.getCause()) {
                    if (t instanceof Failure f) throw (Exception) f.getCause();
                }
                if (e.getCause() instanceof RuntimeException r) throw r;
                if (e.getCause() instanceof Error err) throw err;
                throw e;
            }
        }
    }
}
