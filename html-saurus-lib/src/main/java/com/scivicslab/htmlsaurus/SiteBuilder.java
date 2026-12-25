package com.scivicslab.htmlsaurus;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CompletableFuture;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;

/**
 * Converts a Docusaurus-compatible {@code docs/} directory into a static HTML site.
 *
 * <p>Produces a self-contained set of HTML files with a left navigation sidebar,
 * top navbar, right-side table of contents, full-text search integration,
 * and copy-to-clipboard buttons (plain text and Markdown).
 *
 * <p>Supports CommonMark with GFM extensions (tables, strikethrough), heading anchors,
 * Docusaurus-style admonitions ({@code :::note}), Mermaid diagrams, KaTeX math,
 * and theme switching.
 */
public class SiteBuilder {

    private final Path docsDir;
    private final Path outDir;
    private final MarkdownConverter converter;
    private final NavTreeBuilder navBuilder;

    /** Everything the project's own files say about rendering; read once in the constructor. */
    private final ProjectConfig config;
    private final boolean production;
    /**
     * Locale code of this build (e.g., "ja", "en"), or null if i18n is not configured.
     * When equal to defaultLocale (or null), this is the default-language build served at the root path.
     */
    private final String currentLocale;
    /** Default locale from docusaurus.config, or null if i18n is not configured. */
    private final String defaultLocale;
    /** All available locale codes in display order (including currentLocale); empty if i18n is not configured. */
    private final List<String> allLocales;
    /** The pages that feeds and the sitemap list, in the order of the source files; filled when every page is written. */
    private final List<PageInfo> builtPages = new ArrayList<>();

    private final PageRenderer pageRenderer;

    /** Writes the visible name of each ## 参考資料 entry from its data-doc-id. */
    private final ReferenceLabels referenceLabels;

    /** Default parallelism of {@link #build}'s page conversion (slices, one actor each), overridable
     *  via {@link #threads}/{@code --threads} -- deliberately not {@code Runtime.availableProcessors()}
     *  (see {@code BuildParallelization_260822_oo01}: a shared machine should not be saturated by
     *  a default no one chose). */
    private static final int DEFAULT_BUILD_THREADS = 4;
    private int buildThreads = DEFAULT_BUILD_THREADS;

    /** Holds metadata about each built page for feed and sitemap generation. */
    record PageInfo(String title, String absoluteUrl, String summary, String isoDate) {}

    /** Overrides how many pages {@link #build} converts at a time (default {@value #DEFAULT_BUILD_THREADS}). */
    public SiteBuilder threads(int n) {
        this.buildThreads = n;
        return this;
    }

    /**
     * Creates a SiteBuilder using the parent directory name as the site name (development mode, no i18n).
     *
     * @param docsDir source directory containing Markdown files
     * @param outDir  target directory for generated HTML
     */
    public SiteBuilder(Path docsDir, Path outDir) {
        this(docsDir, outDir, docsDir.getParent().getFileName().toString(), false, null, null, List.of());
    }

    /**
     * Creates a SiteBuilder with a production flag and no i18n.
     *
     * @param docsDir    source directory containing Markdown files
     * @param outDir     target directory for generated HTML
     * @param production {@code true} to omit copy buttons and source path footer
     */
    public SiteBuilder(Path docsDir, Path outDir, boolean production) {
        this(docsDir, outDir, docsDir.getParent().getFileName().toString(), production, null, null, List.of());
    }

    /**
     * Creates a SiteBuilder with locale information for the language switcher dropdown.
     *
     * @param docsDir       source directory containing Markdown files
     * @param outDir        target directory for generated HTML
     * @param production    {@code true} to omit copy buttons and source path footer
     * @param currentLocale locale code of this build (e.g., "ja"), or null if no i18n
     * @param defaultLocale default locale from docusaurus.config (e.g., "ja"), or null
     * @param allLocales    all available locale codes in display order; empty if no i18n
     */
    public SiteBuilder(Path docsDir, Path outDir, boolean production,
                       String currentLocale, String defaultLocale, List<String> allLocales) {
        this(docsDir, outDir, docsDir.getParent().getFileName().toString(),
             production, currentLocale, defaultLocale, allLocales);
    }

    /**
     * Full constructor.
     *
     * @param docsDir       source directory containing Markdown files
     * @param outDir        target directory for generated HTML
     * @param siteName      display name shown in the top navbar
     * @param production    {@code true} to omit copy buttons and source path footer
     * @param currentLocale locale code of this build (e.g., "ja"), or null if no i18n
     * @param defaultLocale default locale from docusaurus.config (e.g., "ja"), or null
     * @param allLocales    all available locale codes in display order; empty if no i18n
     */
    public SiteBuilder(Path docsDir, Path outDir, String siteName, boolean production,
                       String currentLocale, String defaultLocale, List<String> allLocales) {
        this.docsDir = docsDir;
        this.outDir = outDir;
        this.production = production;
        this.currentLocale = currentLocale;
        this.defaultLocale = defaultLocale;
        this.allLocales = allLocales != null ? allLocales : List.of();
        Path projectRoot = ConfigReader.findProjectRoot(docsDir);
        this.config = ConfigReader.read(projectRoot, production, currentLocale, siteName);
        // Pages of an alternate locale link to that locale's pages (see MarkdownConverter).
        boolean alternateLocale = currentLocale != null && defaultLocale != null && !currentLocale.equals(defaultLocale);
        this.converter = new MarkdownConverter(alternateLocale ? currentLocale : null, this.allLocales,
                                               projectRoot.resolve("static"));
        // For alternate locales, use the default-locale docs dir as fallback so untranslated
        // pages still appear in the sidebar (Docusaurus standard behaviour).
        Path fallbackDocsDir = null;
        if (currentLocale != null && defaultLocale != null && !currentLocale.equals(defaultLocale)) {
            Path defaultDocs = projectRoot.resolve("docs");
            if (Files.isDirectory(defaultDocs)) fallbackDocsDir = defaultDocs;
        }
        this.navBuilder = new NavTreeBuilder(docsDir, converter, currentLocale, defaultLocale, fallbackDocsDir);
        this.pageRenderer = new PageRenderer(production, config, projectDirName(projectRoot), sourceRoot(projectRoot),
                                             currentLocale, defaultLocale, this.allLocales);
        this.referenceLabels = ReferenceLabels.forProject(projectRoot);
    }

    /**
     * Builds the entire static site into an emptied output directory: every document is converted to
     * HTML, the other files are copied, and {@code index.html} leads to the first page.
     *
     * @throws IOException if file I/O fails
     */
    public void build() throws IOException {
        cleanOutputDirectory();
        write(null);
    }

    /**
     * Brings the site in the output directory up to date with the documents: writes the pages of the
     * documents that were added or changed since the last build, and removes what the removed and moved
     * ones left. The sidebar is one file for all pages, so it is current on the pages left as they are;
     * their links to the previous and the next page may not be.
     *
     * @return the pages written, as paths in the site such as {@code guide/intro/index.html}; or
     *         {@code null}, with nothing written, when only {@link #build} gives a correct site: there
     *         is no record of the last build, or something that every page shows has changed
     * @throws IOException if file I/O fails
     */
    Set<String> update() throws IOException {
        BuildRecord previous = production ? null : BuildRecord.load(outDir);
        return previous == null ? null : write(previous);
    }

    /**
     * Writes the outputs that differ from {@code previous}, or all of them when it is null.
     *
     * @return the pages written, or null when {@code previous} is of no use; see {@link #update}
     */
    private Set<String> write(BuildRecord previous) throws IOException {
        SiteNode root = navBuilder.build();
        BlogBuilder blogBuilder = new BlogBuilder(outDir, converter, currentLocale, defaultLocale, this);
        BlogContent blog = collectBlogPosts(blogBuilder, root);
        String fingerprint = fingerprint(root);
        if (previous != null && !previous.fingerprint().equals(fingerprint)) return null;

        // The date of a page is that of its file's last commit, so a commit changes the page and not the file.
        String head = production ? "" : GitHistory.head(docsDir);
        Set<String> committed = previous == null ? Set.of()
                : GitHistory.changedBetween(docsDir, previous.head(), head);
        if (committed == null) return null;

        // The state of the files is taken before any is read: one saved meanwhile is found changed next time.
        Map<String, BuildRecord.Stamp> assets = new TreeMap<>();
        Map<String, BuildRecord.Stamp> documents = new TreeMap<>();
        scanSources(assets, documents);
        Set<String> changedDirs = previous == null ? Set.of() : directoriesThatDiffer(previous.assets(), assets);
        Set<String> dirty = new HashSet<>();
        Map<String, BuildRecord.Doc> docs = new LinkedHashMap<>();
        for (Map.Entry<String, BuildRecord.Stamp> e : documents.entrySet()) {
            String path = e.getKey();
            BuildRecord.Doc known = previous == null ? null : previous.docs().get(path);
            if (known != null && known.stamp().equals(e.getValue()) && !committed.contains(path)
                    && !changedDirs.contains(BuildRecord.directoryOf(path))) {
                docs.put(path, known);
            } else {
                dirty.add(path);
                docs.put(path, examine(path, e.getValue()));
            }
        }
        BuildRecord now = new BuildRecord(fingerprint, head, assets, docs, Set.of());

        Map<String, BuildRecord.Output> wanted = now.outputs();
        Set<String> toWrite = new LinkedHashSet<>(wanted.keySet());
        if (previous != null) {
            Map<String, BuildRecord.Output> present = previous.outputs();
            toWrite.removeIf(out -> {
                BuildRecord.Output o = wanted.get(out);
                boolean rendered = o.kind() != BuildRecord.Kind.COPY;
                return o.equals(present.get(out)) && !(rendered && dirty.contains(o.source()))
                        && !previous.unfinished().contains(out) && Files.exists(outDir.resolve(out));
            });
            Set<String> stale = new TreeSet<>(present.keySet());
            stale.addAll(previous.unfinished());
            stale.removeAll(wanted.keySet());
            stale.remove("index.html");   // the redirect takes its place below
            // Said before the first change, so that a build that is stopped half way is made good by the next.
            Set<String> touched = new HashSet<>(stale);
            touched.addAll(toWrite);
            touched.addAll(previous.unfinished());
            previous.withUnfinished(touched).save(outDir);
            for (String out : stale) remove(out);
        }

        List<SiteNode> pageOrder = flattenOrder(root.children());
        Set<String> pages = new LinkedHashSet<>();
        List<Path[]> mdFiles = new ArrayList<>();
        for (String out : toWrite) {
            BuildRecord.Output o = wanted.get(out);
            if (o.kind() == BuildRecord.Kind.COPY) {
                copyInto(docsDir.resolve(o.source()), outDir.resolve(out));
            } else {
                pages.add(out);
                if (o.kind() == BuildRecord.Kind.PAGE) {
                    mdFiles.add(new Path[] {docsDir.resolve(o.source()), Path.of(o.source())});
                }
            }
        }
        List<PageInfo> infos = convertMarkdownFiles(mdFiles, root, pageOrder);
        for (int i = 0; i < infos.size(); i++) {
            PageInfo info = infos.get(i);
            docs.computeIfPresent(mdFiles.get(i)[1].toString().replace('\\', '/'), (path, d) ->
                    new BuildRecord.Doc(d.stamp(), d.base(), d.homepage(), d.siblings(), info));
        }
        if (production) writeSearchPage(root);
        String homepage = now.homepage();
        if (homepage == null) {
            writeRootRedirect(root);
        } else if (pages.contains("index.html")) {
            convertPageAsRoot(docsDir.resolve(homepage), Path.of(homepage), root, pageOrder);
        }
        if (!production) {
            writeFile(outDir.resolve(PageRenderer.SIDEBAR_FILE), pageRenderer.renderSidebarFile(root));
        }
        builtPages.clear();
        for (BuildRecord.Doc d : docs.values()) {
            if (d.info() != null) builtPages.add(d.info());
        }
        writeFeeds();

        // A changed post changes the fingerprint, so an update never has blog pages to write.
        if (previous == null && !blog.posts().isEmpty()) {
            blogBuilder.buildBlog(blog.posts(), blog.byTag(), root);
        }
        if (!production) now.save(outDir);
        return pages;
    }

    /** What the program is: pages written by another build of html-saurus are out of date. */
    private static final String PROGRAM = programStamp();

    private static String programStamp() {
        try {
            Path code = Path.of(SiteBuilder.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            BuildRecord.Stamp stamp = stampOf(Files.readAttributes(code, BasicFileAttributes.class));
            return stamp.size() + ":" + stamp.modified();
        } catch (Exception e) {
            return "unknown";
        }
    }

    /**
     * Notes which build of html-saurus is running. Called when a server starts: noted at the first
     * build instead, it would be that of a newer jar put in place while the server was running.
     */
    static void noteProgram() {
        // Initialising the class is what reads it.
    }

    /** Whether the program's file is still the one that is running. */
    static boolean programIsUnchanged() {
        return PROGRAM.equals(programStamp());
    }

    /**
     * What every page depends on, as one text: the program, the project's settings, the names of the
     * sections in the top bar, the files under {@code static/} and the blog.
     */
    private String fingerprint(SiteNode root) throws IOException {
        if (production) return "";
        Path projectRoot = ConfigReader.findProjectRoot(docsDir);
        StringBuilder sb = new StringBuilder(PROGRAM);
        sb.append('\n').append(config).append('\n').append(BasePath.current().prefix())
          .append('\n').append(projectDirName(projectRoot)).append('\n').append(sourceRoot(projectRoot))
          .append('\n').append(currentLocale).append('\n').append(defaultLocale).append('\n').append(allLocales);
        for (SiteNode section : root.children()) {
            if (section.isDir()) sb.append("\nsection ").append(dirNameForSection(section));
        }
        appendListing(sb, projectRoot.resolve("static"));
        appendListing(sb, blogDirectory());
        try {
            return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Appends every file under {@code dir}, sorted, with its size and time. */
    private static void appendListing(StringBuilder sb, Path dir) throws IOException {
        sb.append("\ndir ").append(dir.getFileName());
        if (!Files.isDirectory(dir)) return;
        Map<String, BuildRecord.Stamp> files = new TreeMap<>();
        Files.walkFileTree(dir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                files.put(dir.relativize(file).toString(), stampOf(attrs));
                return FileVisitResult.CONTINUE;
            }
        });
        files.forEach((path, stamp) -> sb.append('\n').append(path).append(' ').append(stamp));
    }

    private static BuildRecord.Stamp stampOf(BasicFileAttributes attrs) {
        return new BuildRecord.Stamp(attrs.size(), attrs.lastModifiedTime().to(java.util.concurrent.TimeUnit.NANOSECONDS));
    }

    /** The directories holding a file that only one of the two lists has, or has in another state. */
    private static Set<String> directoriesThatDiffer(Map<String, BuildRecord.Stamp> before,
                                                     Map<String, BuildRecord.Stamp> after) {
        Set<String> dirs = new HashSet<>();
        before.forEach((path, stamp) -> {
            if (!stamp.equals(after.get(path))) dirs.add(BuildRecord.directoryOf(path));
        });
        after.forEach((path, stamp) -> {
            if (!before.containsKey(path)) dirs.add(BuildRecord.directoryOf(path));
        });
        return dirs;
    }

    /** Reads from a document where its page goes and which files beside it the page needs. */
    private BuildRecord.Doc examine(String path, BuildRecord.Stamp stamp) throws IOException {
        Path file = docsDir.resolve(path);
        Path rel = Path.of(path);
        String source = Files.readString(file);
        String base = cleanBaseFor(rel, converter.parseFrontmatter(source)[2]);
        // A same-name page whose id does not rename its directory is written into the very
        // directory the files are copied to, so there is nothing to copy for it.
        String mirrored = cleanRelPath(rel.getParent() == null ? "" : rel.getParent().toString().replace('\\', '/'));
        List<String> siblings = base.equals(mirrored) ? List.of() : List.copyOf(referencedSiblings(file));
        return new BuildRecord.Doc(stamp, base, hasRootSlug(source), siblings, null);
    }

    /** Removes one output, and the directories that hold nothing after it. */
    private void remove(String out) throws IOException {
        Path file = outDir.resolve(out);
        if (Files.isDirectory(file)) return;
        Files.deleteIfExists(file);
        for (Path dir = file.getParent(); dir != null && !dir.equals(outDir); dir = dir.getParent()) {
            try {
                Files.deleteIfExists(dir);
            } catch (DirectoryNotEmptyException e) {
                return;
            }
        }
    }

    /** Puts a file in place whole: a reader who asks for it meanwhile gets the old one. */
    private static void writeFile(Path file, String text) throws IOException {
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.createDirectories(file.getParent());
        Files.writeString(temp, text);
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** As {@link #writeFile}, with the content of {@code source}. A name that a page's directory has is left. */
    private static void copyInto(Path source, Path dest) throws IOException {
        if (Files.isDirectory(dest)) return;
        Files.createDirectories(dest.getParent());
        Path temp = dest.resolveSibling(dest.getFileName() + ".tmp");
        Files.copy(source, temp, StandardCopyOption.REPLACE_EXISTING);
        Files.move(temp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** The blog posts of one project, in display order, and the same posts grouped by tag. */
    private record BlogContent(List<BlogBuilder.BlogPost> posts,
                               Map<String, List<BlogBuilder.BlogPost>> byTag) {}

    /**
     * Empties the output directory, as {@code yarn build} does, and recreates it. A {@code .gitignore}
     * at the root of the output directory is kept: it is not a page, and {@link BuildStages} puts one
     * there so that the directory a site is built in is never offered to {@code git add}.
     */
    private void cleanOutputDirectory() throws IOException {
        if (Files.exists(outDir)) {
            Files.walkFileTree(outDir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (!file.equals(outDir.resolve(BuildStages.IGNORE_FILE))) Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }
                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) throws IOException {
                    if (!dir.equals(outDir)) Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        }
        Files.createDirectories(outDir);
    }

    /**
     * Reads the project's blog posts and adds a Blog section to {@code root}, so that every page
     * built afterwards carries it in the navbar. Returns empty content when the project has no
     * blog directory.
     */
    private BlogContent collectBlogPosts(BlogBuilder blogBuilder, SiteNode root) throws IOException {
        List<BlogBuilder.BlogPost> blogPosts = new ArrayList<>();
        Map<String, List<BlogBuilder.BlogPost>> blogByTag = new LinkedHashMap<>();
        Path blogSrcDir = blogDirectory();
        if (!Files.exists(blogSrcDir) || !Files.isDirectory(blogSrcDir)) {
            return new BlogContent(blogPosts, blogByTag);
        }

        try (var topStream = Files.list(blogSrcDir)) {
            topStream.forEach(entry -> {
                try {
                    if (!Files.isDirectory(entry) && entry.toString().endsWith(".md")) {
                        blogPosts.add(blogBuilder.parseBlogPost(entry));
                    } else if (Files.isDirectory(entry)) {
                        Path idx = entry.resolve("index.md");
                        if (Files.exists(idx)) {
                            blogPosts.add(blogBuilder.parseBlogPost(idx));
                        } else {
                            try (var inner = Files.list(entry)) {
                                inner.filter(p -> !Files.isDirectory(p) && p.toString().endsWith(".md"))
                                     .findFirst().ifPresent(p -> {
                                         try { blogPosts.add(blogBuilder.parseBlogPost(p)); }
                                         catch (IOException e) { System.err.println("WARN: blog parse error: " + p); }
                                     });
                            }
                        }
                    }
                } catch (IOException e) { System.err.println("WARN: blog scan error: " + entry); }
            });
        }
        blogPosts.sort(Comparator.<BlogBuilder.BlogPost, LocalDate>comparing(
                p -> p.date() != null ? p.date() : LocalDate.EPOCH).reversed());
        for (BlogBuilder.BlogPost p : blogPosts) {
            for (String t : p.tags()) blogByTag.computeIfAbsent(t, k -> new ArrayList<>()).add(p);
        }
        root.children().add(blogBuilder.buildBlogNavNode(blogPosts, blogByTag));
        return new BlogContent(blogPosts, blogByTag);
    }

    /** Where this locale's blog posts are; the directory need not exist. */
    private Path blogDirectory() {
        Path projectRoot = ConfigReader.findProjectRoot(docsDir);
        boolean isNonDefaultLocale = currentLocale != null && !currentLocale.equals(defaultLocale);
        return isNonDefaultLocale
                ? projectRoot.resolve("i18n/" + currentLocale + "/docusaurus-plugin-content-blog")
                : projectRoot.resolve("blog");
    }

    /** Walks the docs directory once and notes the state of every document and of every other file. */
    private void scanSources(Map<String, BuildRecord.Stamp> assets, Map<String, BuildRecord.Stamp> documents)
            throws IOException {
        Files.walkFileTree(docsDir, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (HiddenPaths.isHidden(file)) return FileVisitResult.CONTINUE;   // no page, no copy
                String path = docsDir.relativize(file).toString().replace('\\', '/');
                // What a symbolic link stands for is read and copied, so its state is the one that counts.
                BuildRecord.Stamp stamp = stampOf(attrs.isSymbolicLink()
                        ? Files.readAttributes(file, BasicFileAttributes.class) : attrs);
                (path.endsWith(".md") ? documents : assets).put(path, stamp);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return !dir.equals(docsDir) && HiddenPaths.isHidden(dir)
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }
        });
    }

    /**
     * Converts every Markdown file, at most {@code buildThreads} at a time: the files are cut into {@code buildThreads}
     * contiguous slices, one actor per slice, and each actor converts its slice one file after another on its own virtual
     * thread. A conversion is not only computation: it waits on a {@code git} process for the page's last-modified date and
     * on files, so it is not given to the managed thread pool, which is for computation (see
     * {@code BuildParallelization_260822_oo01}). The slices bound how many {@code git} processes run together.
     *
     * @return the pages' entries in the feeds, one per file in the same order; null for a site without feeds
     */
    private List<PageInfo> convertMarkdownFiles(List<Path[]> mdFiles, SiteNode root, List<SiteNode> pageOrder) {
        List<PageInfo> infos = new ArrayList<>(mdFiles.size());
        if (mdFiles.isEmpty()) return infos;
        ActorSystem buildSystem = new ActorSystem("site-builder", 1);
        try {
            int slices = Math.max(1, Math.min(buildThreads, mdFiles.size()));
            List<CompletableFuture<List<PageInfo>>> futures = new ArrayList<>(slices);
            for (int s = 0; s < slices; s++) {
                int from = (int) ((long) mdFiles.size() * s / slices);
                int to = (int) ((long) mdFiles.size() * (s + 1) / slices);
                List<PageConverter> pages = new ArrayList<>(to - from);
                for (Path[] pair : mdFiles.subList(from, to)) {
                    pages.add(new PageConverter(this, pair[0], pair[1], root, pageOrder));
                }
                ActorRef<Slice> slice = buildSystem.actorOf("slice-" + s, new Slice(pages));
                futures.add(slice.ask(Slice::convert));
            }
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
            // Each page reports its own entry; collecting them here, in file order, shares no list between the actors.
            for (CompletableFuture<List<PageInfo>> f : futures) infos.addAll(f.join());
            return infos;
        } finally {
            buildSystem.terminate();
        }
    }

    /**
     * Writes the root {@code index.html} of a site without a homepage: a redirect to the first page of
     * the nav tree. A document carrying {@code slug: /} is the homepage and is rendered there instead
     * ({@link #convertPageAsRoot}), because a browser may block a meta refresh.
     */
    private void writeRootRedirect(SiteNode root) throws IOException {
        String h = root.href();
        String homeTarget = h != null ? (h.startsWith("/") ? h.substring(1) : h) : null;
        if (homeTarget == null || homeTarget.toLowerCase().startsWith("javascript:")) return;
        String targetEsc = escapeHtml(homeTarget);
        String indexHtml = "<!DOCTYPE html><html><head><meta charset=\"UTF-8\">"
            + "<meta http-equiv=\"refresh\" content=\"0;url=" + targetEsc + "\">"
            + "<title>Redirecting...</title></head><body>"
            + "<p>Redirecting to <a href=\"" + targetEsc + "\">" + targetEsc + "</a>...</p>"
            + "</body></html>\n";
        writeFile(outDir.resolve("index.html"), indexHtml);
    }

    /** Marks where {@code SearchServer} writes the rendered results into the search page. */
    static final String SEARCH_RESULTS_MARKER = "<!--html-saurus:search-results-->";

    /**
     * Writes {@code search/index.html}: the site's own page, carrying its navbar, sidebar, colours
     * and footer, with {@link #SEARCH_RESULTS_MARKER} where the results belong.
     *
     * <p>The page is built here rather than assembled when the request arrives because the server
     * holds only the built site, not the machinery that renders a page. It answers a search by
     * reading this file and putting the results in place of the marker, so a reader who searches
     * stays on a page that looks like the site around it.
     */
    private void writeSearchPage(SiteNode root) throws IOException {
        // renderPage writes the title as the page's h1 already; a second one here showed twice.
        String content = SEARCH_RESULTS_MARKER + "\n";
        String html = pageRenderer.renderSearchPage("Search", content, root, "../", "/search/");
        Path outFile = outDir.resolve("search").resolve("index.html");
        Files.createDirectories(outFile.getParent());
        Files.writeString(outFile, html);
        System.out.println("  " + outFile);
    }

    /** Writes sitemap, RSS and JSON feeds, which need the site's own URL to state absolute links. */
    private void writeFeeds() throws IOException {
        if (config.docusaurus().siteUrl() == null || builtPages.isEmpty()) return;
        FeedGenerator feedGenerator = new FeedGenerator(outDir, config.docusaurus().siteUrl(), config.docusaurus().siteName(),
                currentLocale, defaultLocale, builtPages);
        feedGenerator.generateSitemap();
        feedGenerator.generateRssFeed();
        feedGenerator.generateJsonFeed();
    }

    /** The pages of one slice, converted one after another: {@link #build}'s fan-out is bounded by the number of slices,
     *  {@link #buildThreads}, not by a pool -- see {@code BuildParallelization_260822_oo01}. */
    private static final class Slice {
        private final List<PageConverter> pages;

        Slice(List<PageConverter> pages) {
            this.pages = pages;
        }

        List<PageInfo> convert() {
            List<PageInfo> infos = new ArrayList<>(pages.size());
            for (PageConverter page : pages) {
                infos.add(page.convert());
            }
            return infos;
        }
    }

    /** One Markdown file's conversion. */
    private static final class PageConverter {
        private final SiteBuilder builder;
        private final Path mdFile;
        private final Path rel;
        private final SiteNode root;
        private final List<SiteNode> pageOrder;

        PageConverter(SiteBuilder builder, Path mdFile, Path rel, SiteNode root, List<SiteNode> pageOrder) {
            this.builder = builder;
            this.mdFile = mdFile;
            this.rel = rel;
            this.root = root;
            this.pageOrder = pageOrder;
        }

        PageInfo convert() {
            try {
                return builder.convertPage(mdFile, rel, root, pageOrder);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /**
     * Converts a single Markdown file to a full HTML page with navbar, sidebar, and TOC.
     *
     * @param mdFile the source Markdown file
     * @param rel    relative path from the docs root
     * @param root   the site navigation tree
     * @throws IOException if file I/O fails
     */
    private PageInfo convertPage(Path mdFile, Path rel, SiteNode root, List<SiteNode> pageOrder) throws IOException {
        String source = FormulaSource.readAsLatex(mdFile);
        String[] fm = converter.parseFrontmatter(source);
        String title = fm[0].isBlank()
            ? stripNumericPrefix(stripExtension(mdFile.getFileName().toString())) : fm[0];
        String body = fm[1];
        String fmId = fm[2]; // frontmatter id (may be empty)
        String contentHtml = referenceLabels.apply(converter.convertMarkdown(body));

        // Detect same-name pattern: dir/dir.md (Docusaurus convention).
        // Also used below to fix relative asset paths in dev mode.
        // Covers both Pattern 1 (only .md, no subdirs) and Pattern 2 (same-name .md + subdirs),
        // and index.md. In each case the URL is the parent directory path, not the file path.
        boolean isSameName = isDirectoryIndex(rel);

        String cleanBase = cleanBaseFor(rel, fmId);
        // The page is the index of its own directory, and the files beside its Markdown source are
        // copied into that directory, so a relative src or href in the body resolves as written.
        String relStr = cleanBase + "/index.html";
        Path outFile = outDir.resolve(relStr);

        long depth = cleanBase.split("/").length;
        String prefix = "../".repeat((int) depth);
        if (prefix.isEmpty()) prefix = "./";

        String currentPath = "/" + cleanBase + "/";

        // Determine which top-level section this page belongs to
        String topSection = rel.getNameCount() > 1
            ? "/" + stripNumericPrefix(rel.getName(0).toString()) : null;

        String rawRelPath = rel.toString().replace('\\', '/');

        // Compute prev/next navigation from DFS page order
        String prevHref = null, prevLabel = null, nextHref = null, nextLabel = null;
        int pageIdx = -1;
        for (int i = 0; i < pageOrder.size(); i++) {
            SiteNode n = pageOrder.get(i);
            String nUrl = n.isDir() ? n.catLink() : n.href();
            if (currentPath.equals(nUrl)) { pageIdx = i; break; }
        }
        if (pageIdx > 0) {
            SiteNode prev = pageOrder.get(pageIdx - 1);
            String prevUrl = prev.isDir() ? prev.catLink() : prev.href();
            if (prevUrl != null) {
                prevHref = prefix + prevUrl.replaceFirst("^/", "");
                prevLabel = prev.label();
            }
        }
        if (pageIdx >= 0 && pageIdx < pageOrder.size() - 1) {
            SiteNode next = pageOrder.get(pageIdx + 1);
            String nextUrl = next.isDir() ? next.catLink() : next.href();
            if (nextUrl != null) {
                nextHref = prefix + nextUrl.replaceFirst("^/", "");
                nextLabel = next.label();
            }
        }

        // Git last-modified date (short for display, ISO for feeds)
        String lastUpdated = gitLastModified(mdFile);

        // Page info for feeds/sitemap, handed back to the caller
        PageInfo info = null;
        if (config.docusaurus().siteUrl() != null) {
            boolean isNonDefaultLocale = currentLocale != null && !currentLocale.equals(defaultLocale);
            String absUrl = config.docusaurus().siteUrl() + (isNonDefaultLocale ? "/" + currentLocale : "") + currentPath;
            info = new PageInfo(title, absUrl, FeedGenerator.plainText(body, 100), FeedGenerator.gitLastModifiedIso(mdFile));
        }

        String html = renderPage(title, contentHtml, root, prefix, currentPath, topSection, rawRelPath,
                                  prevHref, prevLabel, nextHref, nextLabel, lastUpdated, fm[2], hasRuleFile(mdFile));
        writeFile(outFile, html);
        System.out.println("  " + outFile);
        return info;
    }

    /**
     * Renders a page with {@code slug: /} directly as {@code outDir/index.html}.
     * Uses depth 0 and currentPath "/" so all relative links resolve from the site root.
     * The page is also generated at its normal location by {@link #convertPage}.
     */
    private void convertPageAsRoot(Path mdFile, Path rel, SiteNode root, List<SiteNode> pageOrder) throws IOException {
        String source = FormulaSource.readAsLatex(mdFile);
        String[] fm = converter.parseFrontmatter(source);
        String title = fm[0].isBlank()
            ? stripNumericPrefix(stripExtension(mdFile.getFileName().toString())) : fm[0];
        String body = fm[1];
        String contentHtml = referenceLabels.apply(converter.convertMarkdown(body));

        // Root page: depth is 0 in production (/index.html), prefix is "./"
        String prefix = "./";
        String currentPath = "/";
        String topSection = rel.getNameCount() > 1
            ? "/" + stripNumericPrefix(rel.getName(0).toString()) : null;
        String rawRelPath = rel.toString().replace('\\', '/');

        // prev/next: find this page's normal URL in pageOrder for navigation
        String normalCleanBase = cleanBaseFor(rel, fm[2]);
        String normalPath = "/" + normalCleanBase + "/";
        String prevHref = null, prevLabel = null, nextHref = null, nextLabel = null;
        int pageIdx = -1;
        for (int i = 0; i < pageOrder.size(); i++) {
            SiteNode n = pageOrder.get(i);
            String nUrl = n.isDir() ? n.catLink() : n.href();
            if (normalPath.equals(nUrl)) { pageIdx = i; break; }
        }
        if (pageIdx > 0) {
            SiteNode prev = pageOrder.get(pageIdx - 1);
            String prevUrl = prev.isDir() ? prev.catLink() : prev.href();
            if (prevUrl != null) { prevHref = prefix + prevUrl.replaceFirst("^/", ""); prevLabel = prev.label(); }
        }
        if (pageIdx >= 0 && pageIdx < pageOrder.size() - 1) {
            SiteNode next = pageOrder.get(pageIdx + 1);
            String nextUrl = next.isDir() ? next.catLink() : next.href();
            if (nextUrl != null) { nextHref = prefix + nextUrl.replaceFirst("^/", ""); nextLabel = next.label(); }
        }

        String lastUpdated = gitLastModified(mdFile);
        String html = renderPage(title, contentHtml, root, prefix, currentPath, topSection, rawRelPath,
                                  prevHref, prevLabel, nextHref, nextLabel, lastUpdated, fm[2], hasRuleFile(mdFile));
        Path outFile = outDir.resolve("index.html");
        writeFile(outFile, html);
        System.out.println("  " + outFile + " (root)");
    }

    static String stripNumericPrefix(String name) { return PageRenderer.stripNumericPrefix(name); }
    static String cleanRelPath(String relPath) { return PageRenderer.cleanRelPath(relPath); }
    static String stripExtension(String filename) { return PageRenderer.stripExtension(filename); }
    static String escapeHtml(String s) { return PageRenderer.escapeHtml(s); }
    static String dirNameForSection(SiteNode section) { return PageRenderer.dirNameForSection(section); }

    String renderPage(String title, String content, SiteNode root,
                      String prefix, String currentPath, String topSection,
                      String rawRelPath,
                      String prevHref, String prevLabel,
                      String nextHref, String nextLabel,
                      String lastUpdated) {
        return renderPage(title, content, root, prefix, currentPath, topSection, rawRelPath,
                          prevHref, prevLabel, nextHref, nextLabel, lastUpdated, "");
    }

    /** @param docId the document's frontmatter id, offered in the copy bar's list */
    String renderPage(String title, String content, SiteNode root,
                      String prefix, String currentPath, String topSection,
                      String rawRelPath,
                      String prevHref, String prevLabel,
                      String nextHref, String nextLabel,
                      String lastUpdated, String docId) {
        return renderPage(title, content, root, prefix, currentPath, topSection, rawRelPath,
                          prevHref, prevLabel, nextHref, nextLabel, lastUpdated, docId, false);
    }

    /** @param hasLisp whether the rule file {@code <name>.lisp} sits beside the Markdown file */
    String renderPage(String title, String content, SiteNode root,
                      String prefix, String currentPath, String topSection,
                      String rawRelPath,
                      String prevHref, String prevLabel,
                      String nextHref, String nextLabel,
                      String lastUpdated, String docId, boolean hasLisp) {
        return pageRenderer.renderPage(title, content, root, prefix, currentPath, topSection,
                                        rawRelPath, prevHref, prevLabel, nextHref, nextLabel,
                                        lastUpdated, docId, hasLisp);
    }

    /** The rst-on-xml rule file a Markdown file was generated from: the same name with {@code .lisp}. */
    /**
     * The name of the directory a project lives in, which is how the portal addresses it.
     *
     * <p>Resolved against the working directory first: building with a relative path, as
     * {@code java -jar html-saurus.jar . --html} does, gives a project root of {@code .}, whose
     * file name is {@code .} and not the name of anything.
     *
     * @param projectRoot the directory holding {@code docs/}
     * @return that directory's own name, or the empty string if it has none (a filesystem root)
     */
    /**
     * @param projectRoot the directory holding {@code docs/}
     * @return the absolute directory that holds it, against which a page's source path names its Markdown file
     */
    static Path sourceRoot(Path projectRoot) {
        Path abs = projectRoot.toAbsolutePath().normalize();
        return abs.getParent() == null ? abs : abs.getParent();
    }

    static String projectDirName(Path projectRoot) {
        Path name = projectRoot.toAbsolutePath().normalize().getFileName();
        return name == null ? "" : name.toString();
    }

    static boolean hasRuleFile(Path mdFile) {
        String name = mdFile.getFileName().toString();
        return name.endsWith(".md")
            && Files.isRegularFile(mdFile.resolveSibling(name.substring(0, name.length() - 3) + ".lisp"));
    }

    /**
     * Returns the generated relative href for a given docs-relative file path,
     * using the same same-name-detection and cleanRelPath logic as {@link #convertPage}.
     * The result has no leading slash (e.g. {@code guides/top_page/} in production mode).
     *
     * @param rel   relative path from docs root
     * @param fmId  frontmatter id (may be empty)
     */
    private String hrefForRel(Path rel, String fmId) {
        return cleanBaseFor(rel, fmId) + "/";
    }

    /**
     * Whether this Markdown file is the page of the directory holding it, rather than a page beside
     * its siblings. Two spellings mean that: {@code dir/dir.md}, and Docusaurus's {@code dir/index.md}.
     *
     * <p>A file directly under {@code docs/} is excluded even when it is called {@code index.md}:
     * the directory it would stand for is the site root, which the root page is written to.
     */
    static boolean isDirectoryIndex(Path rel) {
        if (rel.getNameCount() < 2) return false;
        String name = rel.getFileName().toString();
        if (name.equals("index.md")) return true;
        String fileBase = stripNumericPrefix(name.replaceAll("\\.md$", ""));
        String parentBase = stripNumericPrefix(rel.getName(rel.getNameCount() - 2).toString());
        return fileBase.equals(parentBase);
    }

    /**
     * The output path of a page, without the trailing {@code /index.html}: every segment stripped of
     * its numeric prefix, and the frontmatter id replacing the last segment where one is given.
     *
     * <p>One method rather than one per caller. The page writer, the previous/next links, the URL the
     * navigation tree states and the copy of a page's own files all have to name the same directory;
     * when the copy computed it separately it used the raw id where the others stripped its numeric
     * prefix, and a page whose id renames its directory got no files at all.
     *
     * @param rel   the Markdown source path, relative to {@code docs/}
     * @param fmId  the frontmatter id, empty when the page states none
     * @return the page's directory path under {@code static-html/}
     */
    static String cleanBaseFor(Path rel, String fmId) {
        boolean isSameName = isDirectoryIndex(rel);
        String cleanId = fmId == null ? "" : stripNumericPrefix(fmId);
        String parentPath = rel.getParent() == null ? "" : rel.getParent().toString().replace('\\', '/');
        if (!cleanId.isEmpty()) {
            if (isSameName) {
                int lastSlash = parentPath.lastIndexOf('/');
                String parentDir = lastSlash >= 0 ? cleanRelPath(parentPath.substring(0, lastSlash)) + "/" : "";
                return parentDir + cleanId;
            }
            return parentPath.isEmpty() ? cleanId : cleanRelPath(parentPath) + "/" + cleanId;
        }
        return isSameName
                ? cleanRelPath(parentPath)
                : cleanRelPath(rel.toString().replace('\\', '/').replaceAll("\\.md$", ""));
    }

    /** A relative reference in a page body: the value of src= or href= in HTML, or the target of a
     *  Markdown link or image. */
    private static final java.util.regex.Pattern REFERENCE = java.util.regex.Pattern.compile(
            "(?:src|href)=[\"']([^\"'>]+)[\"']|\\]\\(([^)\\s]+)\\)");

    /**
     * The names of the files this page refers to that sit beside its Markdown source.
     *
     * <p>Asked of the filesystem, because the value alone does not say what it is: {@code paper.pdf}
     * and {@code interactive_jobs} are both relative, and only one of them is a file lying next to
     * the source. Values that address something else are skipped by their own form — an absolute URL,
     * a {@code data:} URL, a site-root path, a fragment — and whatever survives that is kept only if
     * a file of that name is really there.
     *
     * @param mdFile the page's Markdown source
     * @return the file names, each existing in {@code mdFile}'s own directory
     */
    static Set<String> referencedSiblings(Path mdFile) throws IOException {
        Path dir = mdFile.getParent();
        Set<String> names = new LinkedHashSet<>();
        java.util.regex.Matcher m = REFERENCE.matcher(Files.readString(mdFile, StandardCharsets.UTF_8));
        while (m.find()) {
            String value = m.group(1) != null ? m.group(1) : m.group(2);
            int hash = value.indexOf('#');
            if (hash >= 0) value = value.substring(0, hash);
            int query = value.indexOf('?');
            if (query >= 0) value = value.substring(0, query);
            if (value.isEmpty() || value.contains("://") || value.startsWith("data:")
                    || value.startsWith("/") || value.startsWith("#") || value.startsWith("mailto:")) {
                continue;
            }
            if (value.startsWith("./")) value = value.substring(2);
            if (value.contains("/")) continue;   // not a sibling: it names another directory
            Path candidate = dir.resolve(value);
            if (Files.isRegularFile(candidate)) names.add(value);
        }
        return names;
    }

    /**
     * Returns {@code true} if the given Markdown source has {@code slug: /} in its YAML frontmatter,
     * indicating it is the Docusaurus root homepage.
     */
    private static boolean hasRootSlug(String source) {
        if (!source.startsWith("---")) return false;
        int end = source.indexOf("\n---", 3);
        if (end == -1) return false;
        for (String line : source.substring(3, end).split("\n")) {
            String t = line.strip();
            if (t.equals("slug: /") || t.equals("slug: '/'") || t.equals("slug: \"/\"")) return true;
        }
        return false;
    }

    /**
     * Returns a DFS-ordered flat list of navigable page nodes from the nav tree.
     * For directory nodes with a category link page, the dir node itself is added first (representing
     * its intro/category page), then its children are recursed. Leaf nodes are added directly.
     */
    private static List<SiteNode> flattenOrder(List<SiteNode> nodes) {
        List<SiteNode> result = new ArrayList<>();
        for (SiteNode node : nodes) {
            if (node.isDir()) {
                if (node.catLink() != null) result.add(node);
                result.addAll(flattenOrder(node.children()));
            } else {
                result.add(node);
            }
        }
        return result;
    }

    /**
     * Returns the date of the last git commit that touched {@code filePath},
     * formatted as {@code YYYY-MM-DD}, or {@code null} if not tracked or git is unavailable.
     */
    private static String gitLastModified(Path filePath) {
        return GitHistory.lastCommit(filePath, "--format=%ad", "--date=short");
    }

}
