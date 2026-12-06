package com.scivicslab.htmlsaurus;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Verifies which {@code $...$} spans {@link MathProtector} hides from the Markdown parser, and
 * that a very long inline formula is handled without recursing once per character.
 */
@Tag("MarkdownConverter_260510_oo01")
@DisplayName("MathProtector — inline math detection")
class MathProtectorTest {

    /** Text that contains no formula comes back from protect() unchanged. */
    private static void assertNoMath(String text) {
        assertEquals(text, new MathProtector().protect(text));
    }

    /** Text whose every dollar sign belongs to a formula has no dollar sign left after protect(),
     *  and restore() gives the original text back. */
    private static void assertAllMath(String text) {
        MathProtector protector = new MathProtector();
        String hidden = protector.protect(text);
        assertNotEquals(text, hidden);
        assertFalse(hidden.contains("$"), hidden);
        assertEquals(text, protector.restore(hidden));
    }

    @Test
    @DisplayName("prices such as $5 and $10 are not math")
    void protect_prices_leftAsText() {
        assertNoMath("It costs $5 and $10.");
    }

    @Test
    @DisplayName("an escaped dollar does not open a formula")
    void protect_escapedOpeningDollar_leftAsText() {
        assertNoMath("a \\$x$ b");
    }

    @Test
    @DisplayName("an escaped dollar inside a formula does not close it")
    void protect_escapedDollarInside_oneFormula() {
        assertAllMath("$a\\$b$");
    }

    @Test
    @DisplayName("a dollar followed by white space does not open a formula")
    void protect_spaceAfterOpeningDollar_leftAsText() {
        assertNoMath("$ a$");
    }

    @Test
    @DisplayName("a dollar followed by a digit does not close a formula")
    void protect_digitAfterClosingDollar_leftAsText() {
        assertNoMath("$a$5");
    }

    @Test
    @DisplayName("two formulas on one line are both hidden")
    void protect_twoFormulas_bothHidden() {
        assertAllMath("$x_1$ and $y^*$");
    }

    @Test
    @DisplayName("a 480,000-character inline formula is hidden without a stack overflow")
    void protect_veryLongFormula_noStackOverflow() throws InterruptedException {
        // Shaped like the OCR output of Principia Mathematica that stopped a whole site build:
        // one line, one pair of dollars, thousands of backslash commands in between.
        String line = "\\*\\*50\\*1.  $= " + "\\cdot \\mathsf{gray} \\cdot xRy ".repeat(16_000) + "z$";
        com.scivicslab.pojoactor.core.ActorSystem system = new com.scivicslab.pojoactor.core.ActorSystem("math-protector-test", 1);
        try {
            var worker = system.actorOf("worker", new MathProtector());
            String protectedText = worker.ask(p -> p.protect(line), system.getManagedThreadPool())
                    .get(60, java.util.concurrent.TimeUnit.SECONDS);
            assertFalse(protectedText.contains("$"), "the formula was not hidden");
            assertEquals(line, worker.ask(p -> p.restore(protectedText), system.getManagedThreadPool())
                    .get(60, java.util.concurrent.TimeUnit.SECONDS));
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new AssertionError("protect() failed: " + e, e);
        } finally {
            system.terminate();
        }
    }
}
