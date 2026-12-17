package com.scivicslab.htmlsaurus;

import java.util.Locale;
import java.util.Optional;

/**
 * The paper orientation a reader chooses for a PDF export (PrintOrientationChoice_261217_oo01).
 */
enum PrintOrientation {
    /** Each document keeps the orientation the page builder decided from its tables. */
    AUTO,
    /** Every page is A4 portrait; a table that fits only landscape prints as its cards. */
    PORTRAIT,
    /** Every page is A4 landscape, the cover and the contents included. */
    LANDSCAPE;

    /**
     * @param value the {@code orientation} of a request: {@code auto}, {@code portrait} or {@code landscape};
     *              {@code null} when the request names none
     * @return the orientation, {@link #AUTO} for {@code null}; empty when the value is none of the three
     */
    static Optional<PrintOrientation> parse(Object value) {
        if (value == null) return Optional.of(AUTO);
        if (!(value instanceof String s)) return Optional.empty();
        return switch (s.toLowerCase(Locale.ROOT)) {
            case "auto" -> Optional.of(AUTO);
            case "portrait" -> Optional.of(PORTRAIT);
            case "landscape" -> Optional.of(LANDSCAPE);
            default -> Optional.empty();
        };
    }
}
