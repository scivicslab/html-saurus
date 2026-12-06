package com.scivicslab.htmlsaurus;

/** How many are inside at once. A plain object: it is meant to be run as an actor, so that no counter is shared between threads. */
final class Meter {
    private int inside;
    private int most;

    void enter() {
        most = Math.max(most, ++inside);
    }

    void leave() {
        inside--;
    }

    int most() {
        return most;
    }
}
