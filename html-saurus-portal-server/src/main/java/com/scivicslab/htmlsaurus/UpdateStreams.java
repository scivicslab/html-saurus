package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;

/**
 * Runs the streams of a long job at the same time, each on an actor of its own, and shows where they are as one
 * text: {@code html (3/29) doc_A | index (9/29) doc_B | embedding (1/29) doc_C, 5/80 documents}.
 */
final class UpdateStreams {

    /** The work of one stream; it says where it is through the consumer it is given. */
    @FunctionalInterface
    interface Work {
        void run(Consumer<String> at) throws Exception;
    }

    /** One stream, with the name it is shown under. */
    record Stream(String name, Work work) {
    }

    /** Where each stream is, kept by one actor so that the streams do not overwrite one another's place. */
    private static final class Places {
        private final Map<String, String> places = new LinkedHashMap<>();
        private final Consumer<String> display;

        Places(Consumer<String> display) {
            this.display = display;
        }

        void set(String stream, String place) {
            places.put(stream, place);
            List<String> shown = new ArrayList<>();
            places.forEach((name, at) -> shown.add(name + " " + at));
            display.accept(String.join(" | ", shown));
        }
    }

    private UpdateStreams() {
    }

    /**
     * Starts every stream and returns when all have ended. One that fails does not stop the others.
     *
     * @param display told the places of all streams, each time one of them changes
     * @throws Exception what the first stream to have failed, in the order of the list, threw
     */
    static void run(Consumer<String> display, List<Stream> streams) throws Exception {
        ActorSystem system = new ActorSystem("update-streams", 1);
        try {
            ActorRef<Places> places = system.actorOf("places", new Places(display));
            for (Stream stream : streams) {
                places.tell(p -> p.set(stream.name(), "starting"));
            }
            List<CompletableFuture<Void>> running = new ArrayList<>();
            for (Stream stream : streams) {
                running.add(system.actorOf(stream.name(), stream).tell(s -> {
                    try {
                        s.work().run(at -> places.tell(p -> p.set(s.name(), at)));
                        places.tell(p -> p.set(s.name(), "done"));
                    } catch (Exception e) {
                        places.tell(p -> p.set(s.name(), "failed"));
                        throw new CompletionException(e);
                    }
                }));
            }
            Throwable failure = null;
            for (CompletableFuture<Void> stream : running) {
                try {
                    stream.join();
                } catch (CompletionException e) {
                    if (failure == null) failure = e;
                }
            }
            places.ask(p -> null).join();   // the last place has been shown
            while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
            if (failure instanceof Error e) throw e;
            if (failure != null) throw (Exception) failure;
        } finally {
            system.terminate();
        }
    }
}
