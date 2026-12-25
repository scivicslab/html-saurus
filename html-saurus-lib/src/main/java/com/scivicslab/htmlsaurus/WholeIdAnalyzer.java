package com.scivicslab.htmlsaurus;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.List;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.AnalyzerWrapper;
import org.apache.lucene.analysis.TokenFilter;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;

/**
 * Takes text apart into words with another analyzer, but leaves every name in it whole ({@link DocIdWords}):
 * {@code FrameIpv4_261021_oo01} is the one term {@code frameipv4_261021_oo01}, at its place among the words.
 *
 * <p>The other analyzer reads the text with the names blanked out, so it has no part of one to cut.
 */
final class WholeIdAnalyzer extends AnalyzerWrapper {

    private final Analyzer words;

    WholeIdAnalyzer(Analyzer words) {
        super(PER_FIELD_REUSE_STRATEGY);
        this.words = words;
    }

    @Override
    protected Analyzer getWrappedAnalyzer(String fieldName) {
        return words;
    }

    @Override
    protected TokenStreamComponents wrapComponents(String fieldName, TokenStreamComponents components) {
        NameInserter names = new NameInserter(components.getTokenStream());
        return new TokenStreamComponents(reader -> {
            StringWriter text = new StringWriter();
            try {
                reader.transferTo(text);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            names.names = DocIdWords.placesIn(text.toString());
            StringBuilder rest = new StringBuilder(text.getBuffer());
            for (DocIdWords.Place p : names.names) {
                for (int i = p.start(); i < p.end(); i++) rest.setCharAt(i, ' ');
            }
            components.getSource().accept(new StringReader(rest.toString()));
        }, names);
    }

    /** Puts the names back among the words, where they stood. */
    private static final class NameInserter extends TokenFilter {

        private final CharTermAttribute term = addAttribute(CharTermAttribute.class);
        private final OffsetAttribute offset = addAttribute(OffsetAttribute.class);
        private List<DocIdWords.Place> names = List.of();
        private int next;
        /** The word that was read but stands after a name still to be given out. */
        private State held;
        private int heldStart;
        private boolean wordsEnded;

        NameInserter(TokenStream words) {
            super(words);
        }

        @Override
        public boolean incrementToken() throws IOException {
            if (held == null && !wordsEnded) {
                if (input.incrementToken()) {
                    held = captureState();
                    heldStart = offset.startOffset();
                } else {
                    wordsEnded = true;
                }
            }
            if (next < names.size() && (held == null || names.get(next).start() < heldStart)) {
                DocIdWords.Place name = names.get(next++);
                clearAttributes();
                term.append(name.name());
                offset.setOffset(name.start(), name.end());
                return true;
            }
            if (held == null) return false;
            restoreState(held);
            held = null;
            return true;
        }

        @Override
        public void reset() throws IOException {
            super.reset();
            next = 0;
            held = null;
            wordsEnded = false;
        }
    }
}
