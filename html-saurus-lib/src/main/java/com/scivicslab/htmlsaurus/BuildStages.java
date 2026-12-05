package com.scivicslab.htmlsaurus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;

/**
 * The three stages that turn a project's Markdown into something a reader can use: the static
 * HTML, the Lucene full-text index, and the embedding vectors.
 *
 * <p>They run in that order because each reads what the one before it wrote — the index reflects
 * the built pages, and the embedding cache is keyed off the index. build-only mode runs whichever
 * of them it was asked for and stops; production mode and portal mode run them and then serve
 * what came out. That is why the stages live in the library and not in a mode.
 */
public final class BuildStages {

    private BuildStages() {}

    /**
     * Set by {@code --no-diagrams}. The figures next to the Markdown are normally rebuilt as part
     * of the HTML stage; this turns that off for a run that only needs the pages.
     */
    private static boolean skipDiagrams = false;

    /** Stops the HTML stage from regenerating the figures beside the Markdown. */
    public static void skipDiagrams(boolean skip) {
        skipDiagrams = skip;
    }

    /** Set by {@code --strict-links} and {@code --ignore-links}; see {@link LinkPolicy}. */
    private static LinkPolicy linkPolicy = LinkPolicy.WARN;

    /** Chooses what the HTML stage does about broken same-site links in the pages it wrote. */
    public static void linkPolicy(LinkPolicy policy) {
        linkPolicy = policy;
    }

    /** Number of semantic neighbours kept per document. */
    public static final int SEMANTIC_TOP_K = 20;

    /**
     * Ensures each project's embedding vector cache ({@code search-embedding/vectors.bin})
     * is present and not older than its {@code search-index/}, (re)building stale ones via
     * the shared embedding server. The model is NOT run in-process: each document's text is
     * sent over HTTP, to {@code quarkus-gpu-broker} when {@code GPU_BROKER_URL} is set and to
     * {@link EmbeddingClient#DEFAULT_BASE_URL} otherwise ({@link EmbeddingClient#defaultBaseUrl}).
     * {@code EMBEDDING_SERVER_URL} overrides both.
     *
     * <p>If the embedding server is unreachable, this logs a warning and returns: stale or
     * missing projects keep whatever cached vectors they already have (possibly none), so the
     * semantic widget shows fewer/no results, while the independent TF-IDF related-docs and
     * the portal itself are unaffected.
     *
     * @param projects Docusaurus project directories whose built indexes are embedded
     */
    public static void ensureSemanticVectors(List<Path> projects) {
        String url = System.getenv("EMBEDDING_SERVER_URL");
        EmbeddingClient embed = new EmbeddingClient(url);
        if (!embed.isReachable()) {
            System.err.println("WARNING: embedding server not reachable at " + embed.baseUrl()
                    + " — semantic vectors not (re)built this run; using any cached vectors. "
                    + "(TF-IDF related-docs unaffected.) Set EMBEDDING_SERVER_URL to override.");
            return;
        }
        System.out.println("Ensuring semantic vectors via " + embed.baseUrl() + " ...");
        SemanticIndexer.ensureVectors(projects, embed);
    }

    /** Builds with {@link SiteBuilder}'s own default page-conversion parallelism. */
    public static boolean build(Path docsDir, Path outDir, boolean production) {
        return build(docsDir, outDir, production, 0);
    }

    /**
     * Builds static HTML from Markdown files in the docs directory.
     *
     * @param docsDir    source directory containing Markdown files
     * @param outDir     target directory for generated HTML files
     * @param production whether to build in production mode
     * @param threads    page-conversion parallelism (see {@link SiteBuilder#threads}); {@code <= 0}
     *                   keeps {@link SiteBuilder}'s own default
     * <p>The site is written beside {@code outDir} (as {@code <outDir>.building}) and put in place
     * when it is complete, so the pages already there are served for as long as the build takes and
     * a failed build leaves them alone. Builds of one {@code outDir} run one after the other.
     *
     * @return {@code false} when the build failed: the pages could not be written, or the
     *         link policy is {@link LinkPolicy#FAIL} and a page holds a broken link
     */
    public static boolean build(Path docsDir, Path outDir, boolean production, int threads) {
        return buildSerially(outDir, into -> buildInto(docsDir, into, production, threads));
    }

    /** Writes a whole site into the directory it is given; {@code false} when the site could not be written. */
    @FunctionalInterface
    interface SiteWriter {
        boolean writeInto(Path dir) throws IOException;
    }

    /** The turn-taking and the swap, with the writing of the site left to {@code writer}. */
    static boolean buildSerially(Path outDir, SiteWriter writer) {
        Path target = outDir.toAbsolutePath().normalize();
        // One build of a site at a time: a second request waits for its turn instead of walking
        // over the files the first is writing (the turn is an actor's queue, not a lock).
        ProjectBuildGate.Turn turn = new ProjectBuildGate.Turn(BuildGates.gate(), "html:" + target);
        long ticket;
        try {
            ticket = turn.enter();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("Build failed: interrupted while waiting for another build of " + target);
            return false;
        }
        try {
            return buildAndSwap(target, writer);
        } finally {
            turn.leave(ticket);
        }
    }

    /** The file that keeps a half-built or retired site out of {@code git add}; it holds {@code *}. */
    static final String IGNORE_FILE = ".gitignore";

    /** Makes {@code dir} ignore everything in it, itself included, whatever the repository around it says. */
    private static void ignoreInGit(Path dir) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(IGNORE_FILE), "*\n");
    }

    /** Name of the directory a site is written into while it is built, beside the site's own. */
    static Path stagingDir(Path outDir) {
        return outDir.resolveSibling(outDir.getFileName() + ".building");
    }

    /** Name the old site is moved to for the instant it is replaced. */
    private static Path retiredDir(Path outDir) {
        return outDir.resolveSibling(outDir.getFileName() + ".old");
    }

    /**
     * Writes the whole site, every locale, into {@link #stagingDir}, checks its links there, and only
     * when that succeeded puts it in place of {@code outDir}. Until then {@code outDir} is untouched,
     * so a reader keeps getting the old pages for as long as the build takes, and a build that fails
     * leaves the old site standing. Only the two renames at the end are visible to a reader.
     */
    private static boolean buildAndSwap(Path outDir, SiteWriter writer) {
        Path staging = stagingDir(outDir);
        Path retired = retiredDir(outDir);
        try {
            deleteTree(staging);   // what a build that was killed left behind
            deleteTree(retired);   // what a swap that was killed left behind
        } catch (IOException e) {
            System.err.println("Build failed: cannot clear " + staging + ": " + e.getMessage());
            return false;
        }
        boolean built = false;
        try {
            // The repository around the site ignores static-html/ by that name only; this directory
            // has another, so it says so itself until it is put in place.
            ignoreInGit(staging);
            built = writer.writeInto(staging);
            if (!built) return false;
            Files.deleteIfExists(staging.resolve(IGNORE_FILE));
            swap(staging, outDir, retired);
            return true;
        } catch (IOException e) {
            System.err.println("Build failed: " + e.getMessage());
            return false;
        } finally {
            try {
                deleteTree(staging);   // gone after a swap; a failed build's pages are not kept
            } catch (IOException e) {
                System.err.println("WARNING: cannot remove " + staging + ": " + e.getMessage());
            }
        }
    }

    /** Puts {@code staging} in place of {@code outDir}, then removes the old site. */
    private static void swap(Path staging, Path outDir, Path retired) throws IOException {
        boolean hadOld = Files.exists(outDir);
        if (hadOld) {
            Files.move(outDir, retired);
            ignoreInGit(retired);   // it is deleted next, which takes a while for a large site
        }
        try {
            Files.move(staging, outDir);
        } catch (IOException e) {
            if (hadOld) Files.move(retired, outDir);   // put the old site back
            throw e;
        }
        if (hadOld) {
            try {
                deleteTree(retired);
            } catch (IOException e) {
                System.err.println("WARNING: new site is in place, but " + retired + " could not be removed: " + e.getMessage());
            }
        }
    }

    /** Deletes a directory tree if it exists. */
    static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(dir, new java.nio.file.SimpleFileVisitor<>() {
            @Override
            public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
            @Override
            public java.nio.file.FileVisitResult postVisitDirectory(Path d, IOException exc) throws IOException {
                Files.delete(d);
                return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
    }

    /** The actor that gives out the turns; made when the first build asks for it. */
    private static final class BuildGates {
        private static final ActorSystem SYSTEM = new ActorSystem("html-build-gate", 1);
        private static final ActorRef<ProjectBuildGate> GATE = ProjectBuildGate.host(SYSTEM);
        static ActorRef<ProjectBuildGate> gate() { return GATE; }
    }

    private static boolean buildInto(Path docsDir, Path outDir, boolean production, int threads) {
        try {
            // Figures first: the .png a page embeds is regenerated from its .jsh when out of date,
            // so a document and its diagrams are never out of step (DiagramBuilder).
            if (!skipDiagrams) DiagramBuilder.rebuild(docsDir);
            // The .md a page is built from is regenerated from its .lisp when out of date, for the
            // same reason (RuleFileBuilder).
            if (!skipDiagrams) RuleFileBuilder.rebuild(docsDir);
            Path projectDir = docsDir.getParent();
            String[] i18n = Projects.readI18nConfig(projectDir);
            String defaultLocale = i18n.length > 0 ? i18n[0] : null;

            // Collect locales that have actual docs (default + alternates with i18n content)
            List<String> availableLocales = new ArrayList<>();
            if (defaultLocale != null) availableLocales.add(defaultLocale);
            for (int i = 1; i < i18n.length; i++) {
                Path localeDocs = projectDir.resolve(
                    "i18n/" + i18n[i] + "/docusaurus-plugin-content-docs/current");
                if (Projects.hasMarkdownFiles(localeDocs)) availableLocales.add(i18n[i]);
            }
            List<String> localeList = List.copyOf(availableLocales);

            // Build default locale
            SiteBuilder defaultBuilder = new SiteBuilder(docsDir, outDir, production, defaultLocale, defaultLocale, localeList);
            if (threads > 0) defaultBuilder.threads(threads);
            defaultBuilder.build();
            System.out.println("  build done : " + docsDir);

            // Build each alternate locale
            for (int i = 1; i < localeList.size(); i++) {
                String locale = localeList.get(i);
                Path localeDocs = projectDir.resolve(
                    "i18n/" + locale + "/docusaurus-plugin-content-docs/current");
                Path localeOut = outDir.resolve(locale);
                SiteBuilder localeBuilder = new SiteBuilder(localeDocs, localeOut, production, locale, defaultLocale, localeList);
                if (threads > 0) localeBuilder.threads(threads);
                localeBuilder.build();
                System.out.println("  build done : " + localeDocs);
            }
            if (linkPolicy == LinkPolicy.IGNORE) return true;
            boolean strict = linkPolicy == LinkPolicy.FAIL;
            int broken = reportBrokenLinks(outDir, projectDir, strict ? 0 : 20);
            if (strict && broken != 0) {
                System.err.println("Build failed: " + (broken < 0 ? "the link check could not run"
                        : broken + " broken internal link(s), and --" + LinkPolicy.FAIL_OPTION + " is set"));
                return false;
            }
            return true;
        } catch (IOException e) {
            System.err.println("Build failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Prints the same-site references in a built site that resolve to nothing, and returns how many
     * there are. The build only warns: a site that already carries broken links must still build,
     * and {@code links --strict} is what turns the count into a failing exit status.
     *
     * @param outDir      the directory the build wrote
     * @param projectRoot the repository being built, which locates the {@code doc_*} repositories
     *                    that the document ids are checked against
     * @param limit       how many findings to print; {@code <= 0} prints all of them
     * @return the number of broken references found, or {@code -1} when the site could not be read
     */
    public static int reportBrokenLinks(Path outDir, Path projectRoot, int limit) {
        List<LinkChecker.Finding> findings;
        try {
            findings = LinkChecker.checkInternal(outDir, projectRoot);
        } catch (IOException e) {
            System.err.println("Link check failed: " + e.getMessage());
            return -1;
        }
        if (findings.isEmpty()) {
            System.out.println("  links ok   : " + outDir);
            return 0;
        }
        System.err.println("WARNING: " + findings.size() + " broken internal link(s) in " + outDir);
        int shown = limit > 0 ? Math.min(limit, findings.size()) : findings.size();
        for (LinkChecker.Finding f : findings.subList(0, shown)) {
            System.err.println("  " + f.kind() + "  " + f.page() + "  ->  " + f.href());
        }
        if (shown < findings.size()) {
            System.err.println("  ... " + (findings.size() - shown) + " more; run the links command to list all.");
        }
        return findings.size();
    }

    /**
     * Rebuilds search indexes for all locales of a project.
     * Indexes the default locale into {@code search-index/} and each alternate locale
     * (when it has Markdown content) into {@code search-index/<locale>/}.
     *
     * @param projectDir root directory of the project
     * @param production whether to use production-mode clean URLs in the index
     */
    public static void reindexAll(Path projectDir, boolean production) {
        String[] i18n = Projects.readI18nConfig(projectDir);
        String defaultLocale = i18n.length > 0 ? i18n[0] : null;
        Path baseIndexDir = projectDir.resolve("search-index");

        // Index default locale, with the blog posts that sit beside its docs
        reindex(projectDir.resolve("docs"), baseIndexDir, defaultLocale, defaultLocale, production,
                projectDir.resolve("blog"));

        // Index alternate locales
        for (int i = 1; i < i18n.length; i++) {
            String locale = i18n[i];
            Path localeDocs = projectDir.resolve(
                "i18n/" + locale + "/docusaurus-plugin-content-docs/current");
            if (Projects.hasMarkdownFiles(localeDocs)) {
                reindex(localeDocs, baseIndexDir.resolve(locale), locale, defaultLocale, production,
                        projectDir.resolve("i18n/" + locale + "/docusaurus-plugin-content-blog"));
            }
        }
    }

    /**
     * Builds a Lucene full-text search index from Markdown files.
     *
     * @param docsDir  source directory containing Markdown files
     * @param indexDir target directory for the Lucene index
     */
    public static void reindex(Path docsDir, Path indexDir) {
        reindex(docsDir, indexDir, null, false);
    }

    /**
     * Builds a Lucene full-text search index from Markdown files for a specific locale.
     *
     * @param docsDir    source directory containing Markdown files
     * @param indexDir   target directory for the Lucene index
     * @param locale     locale code (e.g. {@code "ja"}, {@code "en"}), or {@code null} for Japanese default
     * @param production whether to use production-mode clean URLs
     */
    public static void reindex(Path docsDir, Path indexDir, String locale, boolean production) {
        reindex(docsDir, indexDir, locale, production, null);
    }

    /**
     * Builds the index for one locale from its docs and its blog posts.
     *
     * @param blogDir the locale's blog directory, or {@code null} when the project has no blog
     */
    public static void reindex(Path docsDir, Path indexDir, String locale, boolean production, Path blogDir) {
        reindex(docsDir, indexDir, locale, "ja", production, blogDir);
    }

    /**
     * Builds the index for one locale, told which locale the site writes at the root.
     *
     * @param defaultLocale the project's default locale, whose pages carry no locale segment
     */
    public static void reindex(Path docsDir, Path indexDir, String locale, String defaultLocale,
                        boolean production, Path blogDir) {
        try {
            Files.createDirectories(indexDir);
            new SearchIndexer(docsDir, indexDir, locale, defaultLocale, production, blogDir).index();
            System.out.println("  index done : " + indexDir);
        } catch (IOException e) {
            System.err.println("Index failed: " + e.getMessage());
        }
    }
}
