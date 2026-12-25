package com.scivicslab.htmlsaurus;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The words that search treats as one name and never takes apart: letters and digits joined by
 * underscores, such as the document id {@code SearchIndexFreshnessAndId_261225_oo01}. The index
 * ({@link SearchIndexer}) and the query ({@link LuceneQueryBuilder}) both take the form of a name from
 * {@link #normalize}, so that they agree on it.
 */
final class DocIdWords {

    /** A run of these is a candidate; the forms overlap, because where a name ends depends on what surrounds it. */
    private static final Pattern[] RUNS = {
        Pattern.compile("[\\p{L}\\p{M}\\p{N}_.-]+"),
        // A period ends a sentence as often as it joins a file name to its extension.
        Pattern.compile("[\\p{L}\\p{M}\\p{N}_-]+"),
        // Japanese is written without spaces, so a name in a sentence ends where the letters change.
        Pattern.compile("[A-Za-z0-9_-]+"),
    };

    /** What a typed word may consist of to be a name: file names also have these marks ({@code 世界史概観（下）_p061-070}). */
    private static final Pattern TYPED = Pattern.compile("[\\p{L}\\p{M}\\p{N}_.！？（）・-]+");

    /** Longer than any name: encoded data, which nobody searches for and Lucene would refuse as one term. */
    private static final int LONGEST = 250;

    /**
     * The number that orders a file among its neighbours. At most three digits, so that the date an id
     * was cut off to ({@code 261225_oo01}) stays.
     */
    private static final Pattern ORDER = Pattern.compile("^\\d{1,3}_+(?=.)");

    private DocIdWords() {
    }

    /** The name {@code word} is, in the form the index holds, or {@code null} when it is an ordinary word. */
    static String of(String word) {
        String bare = trim(word);
        return bare.contains("_") && bare.length() <= LONGEST && TYPED.matcher(bare).matches() ? normalize(bare) : null;
    }

    /** Lower case, without the number that orders a file among its neighbours and without {@code .md}. */
    static String normalize(String name) {
        String s = trim(name);
        if (s.endsWith(".md")) s = s.substring(0, s.length() - ".md".length());
        return withoutOrder(s).toLowerCase(Locale.ROOT);
    }

    static String withoutOrder(String name) {
        return ORDER.matcher(name).replaceFirst("");
    }

    /** Every name that occurs in {@code text}, normalized. */
    static Set<String> in(String text) {
        Set<String> names = new LinkedHashSet<>();
        for (Pattern run : RUNS) {
            for (Matcher m = run.matcher(text); m.find(); ) {
                String name = of(m.group());
                if (name != null) names.add(name);
            }
        }
        return names;
    }

    /** Without the marks at either end that emphasise a word or end a sentence. */
    private static String trim(String word) {
        return word.replaceAll("^[_.-]+|[_.-]+$", "");
    }
}
