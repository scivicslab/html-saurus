package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;

import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * The {@link Executor} an {@code HttpServer} needs, made of actors: every request is run as the one message of an actor of
 * its own, on that actor's virtual thread, and the actor is removed when the request has ended.
 *
 * <p>No thread of its own is created here, and nothing is shared between two requests: a handler that waits on actors and
 * sockets holds only its own virtual thread.</p>
 */
public final class RequestActors implements Executor {

    /** One request: the runnable the server hands over, and the actor that ends with it. */
    private static final class Request {
        private final Runnable work;
        private final ActorSystem system;
        private final String name;

        Request(Runnable work, ActorSystem system, String name) {
            this.work = work;
            this.system = system;
            this.name = name;
        }

        /** Runs the request, then removes its own actor: the end of the request is the end of this message. */
        void run() {
            try {
                work.run();
            } finally {
                system.removeActor(name);
            }
        }
    }

    private static final String PREFIX = "request-";
    private static final long DRAIN_SECONDS = 30;

    private final ActorSystem system;

    public RequestActors(ActorSystem system) {
        this.system = system;
    }

    /**
     * Returns when every request that was accepted before this call has run to its end, the access log's line included.
     * Each request actor is asked for nothing: its answer comes after the request's own message, in the mailbox's order.
     */
    public void drain() {
        for (String name : system.listActorNames()) {
            if (!name.startsWith(PREFIX)) continue;
            ActorRef<Request> request = system.getActor(name);
            if (request == null) continue;   // it ended and was removed meanwhile
            try {
                request.ask(r -> Boolean.TRUE).orTimeout(DRAIN_SECONDS, TimeUnit.SECONDS).join();
            } catch (CompletionException e) {
                // a request that failed or was removed while we waited has ended, which is all drain asks for
            }
        }
    }

    @Override
    public void execute(Runnable command) {
        if (!system.isAlive()) {
            throw new RejectedExecutionException("the actor system has been terminated");
        }
        String name = PREFIX + UUID.randomUUID();
        ActorRef<Request> request;
        try {
            request = system.actorOf(name, new Request(command, system, name));
        } catch (RuntimeException e) {
            throw new RejectedExecutionException("the request could not be given to an actor", e);
        }
        request.tell(Request::run);
    }
}
