package com.scivicslab.htmlsaurus;

import java.util.function.BiFunction;

/**
 * One blocking translation call to the translation server, for the page translation when no GPU broker is set.
 *
 * <p>A plain POJO hosted as one actor, and called with {@code askNow}: each call runs on a virtual thread of its own, so
 * blocks run side by side. It is a leaf with no state: it asks no actor and waits on none (the wait is on the socket).
 * The caller gets the translation as the future of its {@code askNow}.</p>
 */
final class TranslateCall {

    private final BiFunction<String, String, String> translator;

    TranslateCall(BiFunction<String, String, String> translator) {
        this.translator = translator;
    }

    /** @return the translation; fails the {@code ask} when the server gave none */
    String translate(String text, String lang) {
        String result = translator.apply(text, lang);
        if (result == null) {
            throw new IllegalStateException("translation failed");
        }
        return result;
    }
}
