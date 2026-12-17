package com.scivicslab.htmlsaurus;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** A reader chooses the paper orientation of a document's page by hand (PrintOrientationChoice_261217_oo01). */
class PrintOrientationChoiceTest {

    private static String script() {
        return PageScripts.render(BasePath.none());
    }

    private static String css() throws Exception {
        try (InputStream in = PageRenderer.class.getResourceAsStream("page.css")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void theScriptRewritesTheStyleThePageRendererWrites() {
        assertEquals("hs-page-size", PageRenderer.PAGE_SIZE_STYLE_ID);
        String js = script();
        assertTrue(js.contains("document.getElementById('" + PageRenderer.PAGE_SIZE_STYLE_ID + "')"), "the same id on both sides");
        assertTrue(js.contains("style.textContent = '@page { size: A4 ' + orientation + '; margin: 16mm; }'"), "the @page rule is rewritten");
    }

    @Test
    void autoIsWhatThePageWasBuiltWith() {
        String js = script();
        assertTrue(js.contains("var built = main.classList.contains('print-landscape') ? 'landscape' : 'portrait'"));
        assertTrue(js.contains("var orientation = choice === 'auto' ? built : choice"));
    }

    @Test
    void theChoiceIsMadeInThePullDownListThePageRendererWrites() {
        assertEquals("print-orientation", PageRenderer.PRINT_ORIENTATION_SELECT_ID);
        String js = script();
        assertTrue(js.contains("document.getElementById('" + PageRenderer.PRINT_ORIENTATION_SELECT_ID + "')"), "the same id on both sides");
        assertTrue(js.contains("select.addEventListener('change'"));
        assertFalse(js.contains("createElement('button')") && js.contains("print-orientation button"), "no buttons under the title");
    }

    @Test
    void theChoiceIsKeptPerDocument_andAutoForgetsIt() {
        String js = script();
        assertTrue(js.contains("var key = 'hs-print-orientation:' + location.pathname"));
        assertTrue(js.contains("if (choice === 'auto') localStorage.removeItem(key); else localStorage.setItem(key, choice)"));
    }

    @Test
    void portraitChosenByHandPrintsTheCardsOfATableThatNeedsLandscape() throws Exception {
        assertTrue(script().contains("main.classList.toggle('hs-force-portrait', choice === 'portrait')"));
        String print = css().substring(css().indexOf("@media print"));
        assertTrue(print.contains(".hs-force-portrait table." + PrintWidthEstimator.NEEDS_LANDSCAPE_CLASS + " { display: none !important; }"));
        assertTrue(print.contains(".hs-force-portrait table." + PrintWidthEstimator.NEEDS_LANDSCAPE_CLASS + " + .table-cards { display: block !important; }"));
    }

    @Test
    void thePullDownListIsNotPrinted() throws Exception {
        String print = css().substring(css().indexOf("@media print"));
        assertTrue(print.contains(".copy-bar { display: none; }"));
        assertFalse(css().contains(".print-orientation"), "the bar of buttons under the title is gone");
    }
}
