package com.scivicslab.htmlsaurus;

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.AnalyzerWrapper;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.analysis.core.KeywordAnalyzer;
import org.apache.lucene.analysis.core.KeywordTokenizer;
import org.apache.lucene.analysis.core.LowerCaseFilter;
import org.apache.lucene.analysis.ja.JapaneseAnalyzer;
import org.apache.lucene.analysis.miscellaneous.PerFieldAnalyzerWrapper;
import org.apache.lucene.analysis.shingle.ShingleFilter;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.*;
import org.apache.lucene.index.*;
import org.apache.lucene.store.NIOFSDirectory;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Builds a Lucene full-text search index from Markdown files in a Docusaurus {@code docs/} directory.
 *
 * <p>Uses a {@link JapaneseAnalyzer} for Japanese content and {@link StandardAnalyzer} for other
 * locales (e.g., English). Each Markdown file is indexed with its title, document ID (from
 * frontmatter), body text, and a summary snippet for display in search results.
 *
 * <p>The {@code path} field stores the clean URL path (numeric prefixes stripped, locale prefix
 * included for non-default locales).
 */
public class SearchIndexer {

    /** The names a page has (its id, its file's name) as whole words, in the form of {@link DocIdWords#normalize}. */
    static final String EXACT_ID = "doc_id_exact";
    /** The names a page mentions in its text or its description, in the same form. */
    static final String MENTIONED_IDS = "id_refs";

    /** Raised when the fields change; an index of another version is rebuilt by the next refresh, and serves until then. */
    private static final String FORMAT = "4";
    /** The key under which an index states what it was made from; see {@link #sourceState}. */
    private static final String SOURCE_STATE = "source-state";

    private final Path docsDir;
    private final Path indexDir;
    private final String locale;
    private final boolean production;
    /** The blog posts' directory, indexed alongside the docs; null when the project has no blog. */
    private final Path blogDir;
    /**
     * The locale the site writes at the root. Pages of every other locale live under a directory
     * named after it, so this is what decides whether an address carries a locale segment.
     */
    private final String defaultLocale;

    /**
     * Creates an indexer for the default (Japanese) locale in dev mode.
     *
     * @param docsDir  source directory containing Markdown files to index
     * @param indexDir target directory for the Lucene index
     */
    public SearchIndexer(Path docsDir, Path indexDir) {
        this(docsDir, indexDir, null, false);
    }

    /**
     * Creates an indexer with explicit locale and production-mode settings.
     *
     * @param docsDir    source directory containing Markdown files to index
     * @param indexDir   target directory for the Lucene index
     * @param locale     BCP 47 locale code (e.g. {@code "ja"}, {@code "en"}), or {@code null} for Japanese default
     * @param production if {@code true}, generates clean URLs ({@code /page/}); otherwise {@code .html} URLs
     */
    public SearchIndexer(Path docsDir, Path indexDir, String locale, boolean production) {
        this(docsDir, indexDir, locale, production, null);
    }

    /**
     * Creates an indexer that also indexes the blog posts under {@code blogDir}. A post is indexed
     * like a page, and its address begins with {@code blog}, which {@code path_tokens} holds, so a
     * search can ask for the posts alone or leave them out without any field of its own.
     *
     * @param blogDir directory holding the blog posts, or {@code null} when there is no blog
     */
    public SearchIndexer(Path docsDir, Path indexDir, String locale, boolean production, Path blogDir) {
        this(docsDir, indexDir, locale, "ja", production, blogDir);
    }

    /**
     * Creates an indexer that knows which locale the site writes at the root.
     *
     * @param defaultLocale the project's default locale; pages of this locale carry no locale
     *                      segment in their address, pages of any other do
     */
    public SearchIndexer(Path docsDir, Path indexDir, String locale, String defaultLocale,
                          boolean production, Path blogDir) {
        this.docsDir = docsDir;
        this.indexDir = indexDir;
        this.locale = locale;
        this.defaultLocale = defaultLocale;
        this.production = production;
        this.blogDir = blogDir;
    }

    /**
     * The path a reader sees for a page: the project's name, then the page's path. It is the path the
     * portal puts in every search result, so a search scope written against it selects what the
     * reader can see, across projects. The project is the directory that holds {@code docs/}.
     */
    private String servedPath(String href) {
        Path project = docsDir.toAbsolutePath().normalize().getParent();
        String name = project == null || project.getFileName() == null ? "" : project.getFileName().toString();
        return "/" + name + href;
    }

    /** Whether this locale is the one written at the root, and so carries no locale segment. */
    private boolean isDefaultLocale() {
        return locale == null || locale.equals(defaultLocale);
    }

    /**
     * Rebuilds the search index from scratch. Walks all {@code .md} files in the docs directory
     * and creates a Lucene index with fields: path, title, title_idx, body, summary, doc_id,
     * doc_id_idx, path_tokens.
     *
     * @throws IOException if file I/O or index writing fails
     */
    /**
     * Whether {@code indexDir} holds an index this build of Lucene can read, counting the
     * per-locale indexes in its immediate subdirectories.
     *
     * <p>An index is derived data: the Markdown under {@code docs/} is the source, and the index
     * is rebuilt from it whenever it is missing. "Present" is a poor stand-in for "usable",
     * though. A Lucene major-version upgrade leaves every existing index unreadable — Lucene 10
     * refuses a Lucene 9 index with {@code IndexFormatTooOldException} — and an interrupted write
     * leaves a corrupt one. In both cases the directory is still there, so a presence check sees
     * nothing wrong while every query throws. Callers that would rebuild a missing index should
     * ask this instead, and rebuild on {@code false}.
     */
    static boolean isUsableIndex(Path indexDir) {
        if (!Files.isDirectory(indexDir)) return false;
        if (!opens(indexDir)) return false;
        try (var entries = Files.list(indexDir)) {
            return entries.filter(Files::isDirectory).allMatch(SearchIndexer::opens);
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Removes the index files directly in {@code dir} when this Lucene cannot open them.
     *
     * <p>{@code OpenMode.CREATE} does not make {@code IndexWriter} ignore what is already there:
     * it reads the latest {@code segments_N} first, and an index written by an older Lucene (the
     * {@code Lucene99} codec after the upgrade to Lucene 10) makes it throw before anything is
     * written. The index is derived from the Markdown, so the unreadable files are deleted and
     * the index is written anew. Subdirectories are per-locale indexes, rebuilt by their own call.
     */
    static void clearUnreadableIndex(Path dir) throws IOException {
        if (!Files.isDirectory(dir) || opens(dir)) return;
        try (var entries = Files.list(dir)) {
            for (Path p : entries.filter(Files::isRegularFile).toList()) Files.delete(p);
        }
    }

    /** Whether a Lucene reader can be opened on this one directory. */
    private static boolean opens(Path dir) {
        try (var d = new NIOFSDirectory(dir); var r = DirectoryReader.open(d)) {
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void index() throws IOException {
        // Taken before the files are read: one that changes meanwhile leaves the index out of date.
        String state = sourceState();
        var config = new IndexWriterConfig(analyzerFor(locale));
        config.setOpenMode(IndexWriterConfig.OpenMode.CREATE);
        clearUnreadableIndex(indexDir);

        try (var dir = new NIOFSDirectory(indexDir);
             var writer = new IndexWriter(dir, config)) {

            for (Path file : markdownFiles(docsDir).keySet()) indexFile(writer, file);
            for (Path file : markdownFiles(blogDir).keySet()) indexBlogPost(writer, file);
            writer.setLiveCommitData(Map.of(SOURCE_STATE, state).entrySet());
        }
    }

    /** Whether the index was made from the files as they are now, by this version of the indexer. */
    boolean isUpToDate() throws IOException {
        if (!opens(indexDir)) return false;
        try (var dir = new NIOFSDirectory(indexDir)) {
            return sourceState().equals(SegmentInfos.readLatestCommit(dir).getUserData().get(SOURCE_STATE));
        }
    }

    /** What an index is made from, as one text: the state of every document, and the settings. */
    private String sourceState() throws IOException {
        return digest(String.join(" ", FORMAT, String.valueOf(locale), String.valueOf(defaultLocale),
                String.valueOf(production), documentState()));
    }

    /** The path, size and time of every document, as one text; it changes when a document does. */
    String documentState() throws IOException {
        var files = new java.util.TreeMap<String, String>();
        for (Path root : java.util.Arrays.asList(docsDir, blogDir)) {
            markdownFiles(root).forEach((file, a) ->
                    files.put(file.toAbsolutePath().toString(), a.size() + " " + a.lastModifiedTime()));
        }
        return files.toString();
    }

    /** When the document changed last was changed, in milliseconds; 0 when there is none. */
    long newestDocument() throws IOException {
        long newest = 0;
        for (Path root : java.util.Arrays.asList(docsDir, blogDir)) {
            for (BasicFileAttributes a : markdownFiles(root).values()) {
                newest = Math.max(newest, a.lastModifiedTime().toMillis());
            }
        }
        return newest;
    }

    /** The Markdown files under {@code root}, hidden ones left out, in the order of the walk; none when there is no such directory. */
    private static Map<Path, BasicFileAttributes> markdownFiles(Path root) throws IOException {
        var files = new java.util.LinkedHashMap<Path, BasicFileAttributes>();
        if (root == null || !Files.isDirectory(root)) return files;
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return !dir.equals(root) && HiddenPaths.isHidden(dir)
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (file.toString().endsWith(".md") && !HiddenPaths.isHidden(file)) {
                    files.put(file, attrs.isSymbolicLink() ? Files.readAttributes(file, BasicFileAttributes.class) : attrs);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return files;
    }

    static String digest(String all) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(all.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The analyzer of every field, for writing the index of {@code locale} and for reading queries on it.
     * The fields of ids and names hold each as one term; the title and the text are ordinary prose.
     */
    static Analyzer analyzerFor(String locale) {
        Analyzer base = locale == null || locale.equals("ja") ? new JapaneseAnalyzer() : new StandardAnalyzer();
        return new PerFieldAnalyzerWrapper(base,
                Map.of("doc_id_idx", wholeNameAnalyzer(),
                       "path_tokens", wholeNameAnalyzer(),
                       "date", wholeNameAnalyzer(),
                       // One term as it stands: split into words, a pattern would never match.
                       EXACT_ID, new KeywordAnalyzer(),
                       MENTIONED_IDS, new KeywordAnalyzer(),
                       "path_idx", new KeywordAnalyzer(),
                       "body_ng", shingleAnalyzer(base)));
    }

    /**
     * Wraps the given base analyzer with a ShingleFilter(2,2) to produce bigrams alongside
     * unigrams. "外部ネットワーク" → ["外部", "ネットワーク", "外部 ネットワーク"], so compound
     * terms become distinct tokens and MoreLikeThis can discriminate "外部ネットワーク" from
     * "外部状態機械" even though both share the unigram "外部".
     */
    static Analyzer shingleAnalyzer(Analyzer base) {
        return new AnalyzerWrapper(base.getReuseStrategy()) {
            @Override
            protected Analyzer getWrappedAnalyzer(String fieldName) { return base; }

            @Override
            protected TokenStreamComponents wrapComponents(String fieldName, TokenStreamComponents components) {
                ShingleFilter shingle = new ShingleFilter(components.getTokenStream(), 2, 2);
                shingle.setOutputUnigrams(true);
                return new TokenStreamComponents(components.getSource(), shingle);
            }
        };
    }

    /** The whole value as one term, in lower case. */
    static Analyzer wholeNameAnalyzer() {
        return new Analyzer() {
            @Override
            protected TokenStreamComponents createComponents(String fieldName) {
                Tokenizer whole = new KeywordTokenizer();
                return new TokenStreamComponents(whole, new LowerCaseFilter(whole));
            }

            @Override
            protected TokenStream normalize(String fieldName, TokenStream in) {
                return new LowerCaseFilter(in);
            }
        };
    }

    /**
     * One page or blog post as read from its Markdown: what the full-text index stores of it, and
     * what {@link SemanticIndexer} embeds.
     *
     * @param href      its address within the project
     * @param body      its Markdown, without the front matter and the title
     * @param plainText its body without the notation ({@link #stripMarkdown})
     */
    record Text(Path file, String href, String title, String docId, String description, String body, String plainText) {}

    Path indexDir() {
        return indexDir;
    }

    /** The locale of the documents, {@code ja} when the project names none. */
    String localeName() {
        return locale == null || locale.isBlank() ? "ja" : locale;
    }

    /** Every page and blog post, read from the Markdown as the index reads it. */
    List<Text> texts() throws IOException {
        List<Text> texts = new ArrayList<>();
        for (Path file : markdownFiles(docsDir).keySet()) texts.add(readPage(file));
        for (Path file : markdownFiles(blogDir).keySet()) texts.add(readPost(file).text());
        return texts;
    }

    /** Reads a page: the title, the id and the description from the front matter, and the text of the body. */
    private Text readPage(Path mdFile) throws IOException {
        // The formula source is indexed as the LaTeX the page shows, so that a search for what the reader
        // sees finds the page (FormulaSource).
        String source = FormulaSource.readAsLatex(mdFile);

        // Extract title, id, and metadata from frontmatter
        String title = "";
        String docId = "";
        String description = "";
        String body = source;
        if (source.startsWith("---")) {
            int end = source.indexOf("\n---", 3);
            if (end != -1) {
                String fm = source.substring(3, end);
                body = source.substring(end + 4).stripLeading();
                String[] fmLines = fm.split("\n", -1);
                for (int li = 0; li < fmLines.length; li++) {
                    String line = fmLines[li];
                    if (line.startsWith("title:")) {
                        title = line.substring(6).trim().replaceAll("^\"|\"$", "");
                    } else if (line.startsWith("id:")) {
                        docId = line.substring(3).trim().replaceAll("^\"|\"$", "");
                    } else if (line.startsWith("description:")) {
                        String val = line.substring(12).trim();
                        if (val.startsWith("|") || val.startsWith(">")) {
                            // YAML block scalar: the value is the following indented (or blank) lines.
                            StringBuilder sb = new StringBuilder();
                            int j = li + 1;
                            while (j < fmLines.length
                                    && (fmLines[j].isBlank() || fmLines[j].startsWith(" ") || fmLines[j].startsWith("\t"))) {
                                if (sb.length() > 0) sb.append("\n");
                                sb.append(fmLines[j].strip());
                                j++;
                            }
                            description = sb.toString().strip();
                            li = j - 1;
                        } else {
                            description = val.replaceAll("^\"|\"$", "");
                        }
                    }
                }
            }
        }
        // Fall back to leading # heading
        if (body.startsWith("# ")) {
            int nl = body.indexOf('\n');
            String headingTitle = (nl >= 0 ? body.substring(2, nl) : body.substring(2)).trim();
            body = nl >= 0 ? body.substring(nl + 1).stripLeading() : "";
            if (title.isBlank()) title = headingTitle;
        }

        String plainText = stripMarkdown(body);

        // The same method the page writer uses, so a hit leads to the page that was written.
        String localePrefix = isDefaultLocale() ? "" : locale + "/";
        String href = "/" + localePrefix + SiteBuilder.cleanBaseFor(docsDir.relativize(mdFile), docId) + "/";
        return new Text(mdFile, href, title, docId, description, body, plainText);
    }

    /** Adds one page to the index. */
    private void indexFile(IndexWriter writer, Path mdFile) throws IOException {
        Text page = readPage(mdFile);
        String href = page.href();
        String title = page.title();
        String docId = page.docId();
        String description = page.description();
        String plainText = page.plainText();
        String relStr = docsDir.relativize(mdFile).toString().replace('\\', '/');

        Document doc = new Document();
        doc.add(new StoredField("path", href));
        // Whole-string copy of the served path (project name + path), so a search-scope query can match it
        // (the stored "path" cannot be searched).
        doc.add(new StringField("path_idx", servedPath(href), Field.Store.NO));
        doc.add(new StoredField("title", title));
        // Absolute source path of the .md file, so search results can carry the full path.
        doc.add(new StoredField("src_path", mdFile.toAbsolutePath().toString()));
        // Authored short summary from frontmatter (preferred over a body snippet at search time).
        doc.add(new StoredField("description", description));
        doc.add(new TextField("title_idx", title, Field.Store.NO));
        doc.add(new TextField("body", plainText, Field.Store.YES));
        doc.add(new TextField("body_ng", plainText, Field.Store.NO));
        if (!docId.isBlank()) {
            doc.add(new StoredField("doc_id", docId));
            doc.add(new TextField("doc_id_idx", docId, Field.Store.NO));
        }

        String fileName = SiteBuilder.stripExtension(mdFile.getFileName().toString());
        addName(doc, docId);
        addName(doc, fileName);
        // The page of a directory is dir/dir.md or dir/index.md; any other file has only its own name.
        if (fileName.equals("index")) addName(doc, mdFile.getParent().getFileName().toString());
        // From the source: the plain text has lost its tables.
        for (String name : DocIdWords.in(description + "\n" + page.body())) {
            doc.add(new StringField(MENTIONED_IDS, name, Field.Store.NO));
        }

        // Each directory's name and the file's, whole.
        // Segments like "020_DocumentationStandard_260401_oo01" are indexed both as-is and
        // with the numeric prefix stripped, so searching either form finds the document.
        for (String seg : relStr.split("/")) {
            String s = seg.endsWith(".md") ? seg.substring(0, seg.length() - 3) : seg;
            if (s.isBlank()) continue;
            doc.add(new TextField("path_tokens", s, Field.Store.NO));
            String stripped = DocIdWords.withoutOrder(s);
            if (!stripped.equals(s)) {
                doc.add(new TextField("path_tokens", stripped, Field.Store.NO));
            }
        }

        writer.addDocument(doc);
    }

    private static void addName(Document doc, String name) {
        if (!name.isBlank()) doc.add(new StringField(EXACT_ID, DocIdWords.normalize(name), Field.Store.NO));
    }

    /** A blog post: its text, and what only a post has. */
    private record Post(Text text, String slug, String date, List<String> tags) {}

    /** Reads a blog post, its address computed from the slug the blog publishes it under. */
    private Post readPost(Path mdFile) throws IOException {
        String source = Files.readString(mdFile);
        String rawFm = "";
        String body = source;
        if (source.startsWith("---")) {
            int end = source.indexOf("\n---", 3);
            if (end != -1) {
                rawFm = source.substring(3, end);
                body = source.substring(end + 4).stripLeading();
            }
        }

        String title = "";
        String date = "";
        List<String> tags = new ArrayList<>();
        boolean inTags = false;
        for (String line : rawFm.split("\n", -1)) {
            if (line.startsWith("title:")) {
                title = line.substring(6).trim().replaceAll("^[\"']|[\"']$", "");
            } else if (line.startsWith("date:")) {
                date = line.substring(5).trim();
            } else if (line.startsWith("tags:")) {
                inTags = true;
            } else if (inTags && line.strip().startsWith("- ")) {
                tags.add(line.strip().substring(2).trim());
            } else if (!line.isBlank() && !line.startsWith(" ") && !line.startsWith("-")) {
                inTags = false;
            }
        }
        if (title.isBlank() && body.startsWith("# ")) {
            int nl = body.indexOf('\n');
            title = (nl >= 0 ? body.substring(2, nl) : body.substring(2)).trim();
            body = nl >= 0 ? body.substring(nl + 1).stripLeading() : "";
        }
        if (title.isBlank()) {
            title = mdFile.getFileName().toString().replaceAll("\\.md$", "")
                          .replaceFirst("^\\d{4}-\\d{2}-\\d{2}-", "");
        }

        String slug = BlogBuilder.blogSlug(mdFile, rawFm);
        String localePrefix = isDefaultLocale() ? "" : locale + "/";
        String href = "/" + localePrefix + "blog/" + slug + "/";
        return new Post(new Text(mdFile, href, title, "", "", body, stripMarkdown(body)), slug, date, tags);
    }

    /**
     * Indexes a single blog post. A post carries the same fields as a page: its address computed
     * from the slug the blog itself publishes it under, that address's two words in
     * {@code path_tokens}, its tags in {@code tags} and the day it was posted in {@code date}.
     */
    private void indexBlogPost(IndexWriter writer, Path mdFile) throws IOException {
        Post post = readPost(mdFile);
        String href = post.text().href();
        String title = post.text().title();
        String plainText = post.text().plainText();

        Document doc = new Document();
        doc.add(new StoredField("path", href));
        // Whole-string copy of the served path (project name + path), so a search-scope query can match it
        // (the stored "path" cannot be searched).
        doc.add(new StringField("path_idx", servedPath(href), Field.Store.NO));
        doc.add(new StoredField("title", title));
        doc.add(new StoredField("src_path", mdFile.toAbsolutePath().toString()));
        doc.add(new StoredField("description", ""));
        doc.add(new TextField("title_idx", title, Field.Store.NO));
        doc.add(new TextField("body", plainText, Field.Store.YES));
        doc.add(new TextField("body_ng", plainText, Field.Store.NO));
        for (String tag : post.tags()) {
            doc.add(new TextField("tags", tag, Field.Store.NO));
        }
        if (!post.date().isBlank()) {
            doc.add(new TextField("date", post.date(), Field.Store.NO));
        }
        doc.add(new TextField("path_tokens", "blog", Field.Store.NO));
        doc.add(new TextField("path_tokens", post.slug(), Field.Store.NO));
        addName(doc, post.slug());
        for (String name : DocIdWords.in(post.text().body())) doc.add(new StringField(MENTIONED_IDS, name, Field.Store.NO));
        writer.addDocument(doc);
    }

    /**
     * Strips Markdown notation (fence lines, links, emphasis, headings, etc.) and raw HTML tags,
     * keeping the text they contain, to produce the plain text that is both indexed and quoted in
     * search result summaries.
     *
     * <p>The text inside code fences and inline code spans is kept: many pages name a piece of
     * software only in a command line or a package list (for example {@code module load
     * java/11.0.3}), and dropping it made those pages unfindable by that name. HTML tags written
     * directly in the Markdown are removed with their attributes but not their text, so a table
     * written as {@code <table>} markup is indexed and quoted as its cell text rather than as
     * markup.
     */
    static String stripMarkdown(String md) {
        String s = md;
        s = s.replaceAll("(?m)^\\s*```.*$", " ");                  // code fence lines (content kept)
        s = s.replaceAll("(?s):::\\w+.*?:::", " ");                // admonitions
        s = s.replaceAll("`([^`]+)`", "$1");                       // inline code (content kept)
        s = s.replaceAll("(?s)<!--.*?-->", " ");                   // HTML comments
        s = s.replaceAll("</?[A-Za-z][^<>]*>", " ");               // HTML tags (text kept)
        s = s.replaceAll("!?\\[([^\\]]*)\\]\\([^)]*\\)", "$1");   // links / images
        s = s.replaceAll("\\*{1,3}([^*\n]+)\\*{1,3}", "$1");       // bold / italic
        // The same with underscores, which mark nothing inside a word: Foo_261225_oo01 keeps its own.
        s = s.replaceAll("(?<![\\p{L}\\p{N}_])_{1,3}(?=[^\\s_])([^\n]*?[^\\s_])_{1,3}(?![\\p{L}\\p{N}_])", "$1");
        s = s.replaceAll("(?m)^#{1,6}\\s+", "");                  // headings
        s = s.replaceAll("(?m)^>+\\s*", "");                       // blockquotes
        s = s.replaceAll("(?m)^[|].*[|]\\s*$", " ");              // table rows
        s = s.replaceAll("\\s+", " ").trim();
        return s;
    }
}
