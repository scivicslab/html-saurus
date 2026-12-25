package com.scivicslab.htmlsaurus;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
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

    /** An underscore next to a Japanese letter: the letter belongs to the name. */
    private static final Pattern JOINED_TO_JAPANESE = Pattern.compile("[^\\x00-\\x7F]_|_[^\\x00-\\x7F]");
    /** Particles and endings: the sentence around a name. */
    private static final Pattern HIRAGANA = Pattern.compile("\\p{InHiragana}");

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

    /** A name, normalized, and where it stands in a text. */
    record Place(int start, int end, String name) {
    }

    /**
     * The names in {@code text} in order, none overlapping another. Letters without a space between them
     * are one name ({@code 実践CMM_p001-005}); only where hiragana ties a Latin name to a sentence
     * ({@code 手順はFoo_261225_oo01に書いた}) is the name the Latin part alone. A text that is nothing but
     * a name, as a title can be, is that name ({@code 全文検索システムとLucene_p001-005}).
     */
    static List<Place> placesIn(String text) {
        List<Place> places = new ArrayList<>();
        String all = text.strip();
        if (RUNS[1].matcher(all).matches() && !HIRAGANA.matcher(all.substring(all.lastIndexOf('_') + 1)).find()) {
            addPlace(places, text.indexOf(all), all);
            return places;
        }
        for (Matcher m = RUNS[1].matcher(text); m.find(); ) {
            String run = m.group();
            if (HIRAGANA.matcher(run).find() && !JOINED_TO_JAPANESE.matcher(trim(run)).find()) {
                for (Matcher latin = RUNS[2].matcher(run); latin.find(); ) addPlace(places, m.start() + latin.start(), latin.group());
            } else {
                addPlace(places, m.start(), run);
            }
        }
        return places;
    }

    private static void addPlace(List<Place> places, int at, String run) {
        String name = of(run);
        if (name == null) return;
        String word = trim(run);
        int start = at + run.indexOf(word);
        places.add(new Place(start, start + word.length(), name));
    }

    /** Without the marks at either end that emphasise a word or end a sentence. */
    private static String trim(String word) {
        return word.replaceAll("^[_.-]+|[_.-]+$", "");
    }
}
