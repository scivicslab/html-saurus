package com.scivicslab.htmlsaurus;

import java.util.function.BiFunction;

/**
 * One blocking translation call to the translation server, for the page translation when no GPU broker is set.
 *
 * <p>A plain POJO hosted as an actor of its own per block, so the call runs on the actor's virtual thread and blocks run
 * side by side. It is a leaf: it asks no actor and waits on none (the wait is on the socket). The caller gets the
 * translation as the future of its {@code ask}.</p>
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
