package com.scivicslab.htmlsaurus;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.index.Term;
import org.apache.lucene.queryparser.classic.MultiFieldQueryParser;
import org.apache.lucene.queryparser.classic.ParseException;
import org.apache.lucene.queryparser.classic.QueryParser;
import org.apache.lucene.search.BooleanClause;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.ConstantScoreQuery;
import org.apache.lucene.search.PrefixQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.TermQuery;

/**
 * Turns what a reader typed into a Lucene query. Every search goes through here: the portal's, a
 * project's own, the published site's and the MCP tool's.
 *
 * <p>An ordinary word is looked up in {@link #FIELDS}, taken apart in each field the way the index took
 * that field apart, and a page's score is the sum over the fields weighted by {@link #BOOSTS}.
 *
 * <p>A name such as a document id ({@link DocIdWords}) is not taken apart. It selects, in this order and
 * above every page that only ordinary words select: the pages that have the name, the pages whose id or
 * address has it as a directory's name or begins with it ({@code FrameIpv4_261021}), and the pages that
 * mention it. Nothing else matches it.
 *
 * <p>Lucene's own notation (fields, quotes, {@code OR}, {@code NOT}, {@code *}, {@code ^}) works as the
 * search page's help says.
 */
final class LuceneQueryBuilder {

    /** The fields an ordinary word is looked up in. */
    private static final List<String> FIELDS = List.of("title_idx", "doc_id_idx", "path_tokens", "tags", "body");

    /**
     * How heavily a match in each field counts, against a body match counting one.
     *
     * <p>A title match counts ten, which makes the title the heaviest field. It counted three
     * before, which put it below the document identifier and the path, both of which count five.
     * Measured on a two-page index: searching for {@code widget} put a page in a directory named
     * {@code 020_widget} above a page titled {@code Widget} — 2.67 against 1.09. The order turns
     * over between six and eight; at ten the titled page scores 3.65.
     *
     * <p>Repeating a term in the body does not compete with a title match at either weight. Forty
     * body mentions score 0.17 and four hundred score 0.18, because BM25 saturates term frequency.
     */
    static final Map<String, Float> BOOSTS = Map.of(
        "title_idx", 10.0f,
        "doc_id_idx", 5.0f,
        "path_tokens", 5.0f,
        "tags", 2.0f,
        "body", 1.0f);

    /** The fields that hold whole names; a word matches the names it is or begins ({@link Parser#beginning}). */
    private static final List<String> NAME_FIELDS = List.of("doc_id_idx", "path_tokens");

    // What a name adds to a page's score. The steps are wider than any sum of ordinary matches.
    private static final float HAS_NAME = 1_000_000f;
    private static final float HAS_BEGINNING = 100_000f;
    private static final float MENTIONS = 10_000f;

    private LuceneQueryBuilder() {
    }

    /**
     * @param typed    what the reader typed
     * @param analyzer the analyzer of the index, field by field ({@link SearchIndexer#analyzerFor})
     * @param operator whether a page needs every word ({@code AND}) or one of them ({@code OR})
     */
    static Query build(String typed, Analyzer analyzer, QueryParser.Operator operator) throws ParseException {
        Parser parser = new Parser(analyzer);
        parser.setDefaultOperator(operator);
        // Word by word: Lucene would otherwise hand over "a b" as one text, and want a and b in the same field.
        parser.setSplitOnWhitespace(true);
        return parser.parse(typed);
    }

    /**
     * How a page with this score matched a name: 3 it has the name, 2 its beginning, 1 it mentions the name,
     * 0 not at all. Orders the results of separate searches, whose scores cannot be compared otherwise.
     */
    static int nameRank(float score) {
        return score >= HAS_NAME ? 3 : score >= HAS_BEGINNING ? 2 : score >= MENTIONS ? 1 : 0;
    }

    private static final class Parser extends MultiFieldQueryParser {

        Parser(Analyzer analyzer) {
            super(FIELDS.toArray(String[]::new), analyzer, BOOSTS);
        }

        @Override
        protected Query getFieldQuery(String field, String text, boolean quoted) throws ParseException {
            if (field != null) {
                return NAME_FIELDS.contains(field) ? beginning(field, text) : super.getFieldQuery(field, text, quoted);
            }
            String name = DocIdWords.of(text);
            return name != null ? nameQuery(name) : wordQuery(text, quoted);
        }

        /** A quoted phrase with a distance, {@code "a b"~3}; a name has no words to be apart. */
        @Override
        protected Query getFieldQuery(String field, String text, int slop) throws ParseException {
            if (field == null && DocIdWords.of(text) != null) return getFieldQuery(null, text, true);
            return super.getFieldQuery(field, text, slop);
        }

        /** The word in any of the fields; {@code null}, which drops it, when the text field ignores it ("the"). */
        private Query wordQuery(String text, boolean quoted) throws ParseException {
            if (super.getFieldQuery("body", text, quoted) == null) return null;
            BooleanQuery.Builder any = new BooleanQuery.Builder();
            for (String f : FIELDS) {
                Query q = NAME_FIELDS.contains(f) ? beginning(f, text) : super.getFieldQuery(f, text, quoted);
                if (q != null) any.add(new BoostQuery(q, BOOSTS.get(f)), BooleanClause.Occur.SHOULD);
            }
            return any.build();
        }

        private static Query nameQuery(String name) {
            BooleanQuery.Builder any = new BooleanQuery.Builder();
            any.add(step(new TermQuery(new Term(SearchIndexer.EXACT_ID, name)), HAS_NAME), BooleanClause.Occur.SHOULD);
            BooleanQuery.Builder begins = new BooleanQuery.Builder();
            for (String f : NAME_FIELDS) begins.add(beginning(f, name), BooleanClause.Occur.SHOULD);
            any.add(step(begins.build(), HAS_BEGINNING), BooleanClause.Occur.SHOULD);
            any.add(step(new TermQuery(new Term(SearchIndexer.MENTIONED_IDS, name)), MENTIONS), BooleanClause.Occur.SHOULD);
            return any.build();
        }

        /** The names in {@code field} that are {@code text}, or go on after it with an underscore. */
        private static Query beginning(String field, String text) {
            String name = text.toLowerCase(Locale.ROOT);
            return new BooleanQuery.Builder()
                    .add(new TermQuery(new Term(field, name)), BooleanClause.Occur.SHOULD)
                    .add(new PrefixQuery(new Term(field, name + "_")), BooleanClause.Occur.SHOULD)
                    .build();
        }

        /** {@code FrameIpv4_26*}: the beginning of a name, wherever it ends. */
        @Override
        protected Query getPrefixQuery(String field, String text) throws ParseException {
            if (field != null || !text.contains("_")) return super.getPrefixQuery(field, text);
            String start = DocIdWords.withoutOrder(text).toLowerCase(Locale.ROOT);
            return new BooleanQuery.Builder()
                    .add(step(new PrefixQuery(new Term(SearchIndexer.EXACT_ID, start)), HAS_NAME), BooleanClause.Occur.SHOULD)
                    .add(step(new PrefixQuery(new Term(SearchIndexer.MENTIONED_IDS, start)), MENTIONS), BooleanClause.Occur.SHOULD)
                    .build();
        }

        /** {@code query}'s pages, all lifted by {@code height}, and among themselves in the order it ranks them. */
        private static Query step(Query query, float height) {
            return new BooleanQuery.Builder()
                    .add(new BoostQuery(new ConstantScoreQuery(query), height), BooleanClause.Occur.MUST)
                    .add(query, BooleanClause.Occur.SHOULD)
                    .build();
        }
    }
}
