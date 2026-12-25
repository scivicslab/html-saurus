package com.scivicslab.htmlsaurus;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Renders complete HTML pages from converted Markdown content, sidebar, and TOC.
 * Produces self-contained 3-column layout: navbar, sidebar, main content, right-side TOC.
 */
class PageRenderer {

    /** The id of the {@code <style>} that holds the page's {@code @page} rule (PrintOrientationChoice_261217_oo01). */
    static final String PAGE_SIZE_STYLE_ID = "hs-page-size";

    /** The id of the pull-down list, beside the code-raptor button, that chooses the paper orientation. */
    static final String PRINT_ORIENTATION_SELECT_ID = "print-orientation";

    private static final String PAGE_CSS = loadResource("page.css");

    private static final Pattern NUM_PREFIX = Pattern.compile("^(\\d+)_(.*)$");

    private static final Pattern HEADING_PATTERN = Pattern.compile(
        "<h([23])\\s[^>]*id=\"([^\"]+)\"[^>]*>(.*?)</h[23]>", Pattern.DOTALL);

    private static final String RSS_ICON =
        "<svg width=\"13\" height=\"13\" viewBox=\"0 0 10 10\" fill=\"white\" xmlns=\"http://www.w3.org/2000/svg\">"
        + "<circle cx=\"1.5\" cy=\"8.5\" r=\"1.5\"/>"
        + "<path d=\"M0 5.5a4.5 4.5 0 0 1 4.5 4.5H3A3 3 0 0 0 0 7z\"/>"
        + "<path d=\"M0 2a8 8 0 0 1 8 8H6.5A6.5 6.5 0 0 0 0 3.5z\"/>"
        + "</svg>";

    private static final String JSON_ICON =
        "<span style=\"font-family:monospace;font-size:0.85em;letter-spacing:-0.05em;font-weight:900\">{}</span>";

    private final boolean production;
    /** What the project's own files say about rendering it. */
    private final ProjectConfig config;
    private final String currentLocale;
    private final String defaultLocale;
    private final List<String> allLocales;
    /**
     * The name of the directory the project lives in, which is how the portal addresses it.
     * Distinct from {@code config.docusaurus().siteName()}, the title shown on the navbar: a
     * published site names itself for its readers ("NIG Supercomputer") while its repository is
     * called something else ({@code nigsc_homepage2}). The page's own controls call the portal,
     * so they carry this one.
     */
    private final String projectDirName;

    /**
     * The absolute directory {@link #projectDirName} sits in: the page's source path joined to it is the Markdown file
     * on disk, which the code-raptor button hands over for editing.
     */
    private final java.nio.file.Path sourceRoot;

    PageRenderer(boolean production, ProjectConfig config, String projectDirName, java.nio.file.Path sourceRoot,
                 String currentLocale, String defaultLocale, List<String> allLocales) {
        this.production = production;
        this.config = config;
        this.projectDirName = projectDirName;
        this.sourceRoot = sourceRoot;
        this.currentLocale = currentLocale;
        this.defaultLocale = defaultLocale;
        this.allLocales = allLocales != null ? allLocales : List.of();
    }

    /**
     * Writes the search box.
     *
     * <p>In production mode it is a form: typing does nothing and pressing Enter goes to the
     * results page, which is what Docusaurus does. A dropdown hung under the box can only show a
     * line or two per hit, and the box sits on the top bar where there is no room for more.
     *
     * <p>In portal mode it keeps the dropdown, which reads the search endpoint as the reader types.
     * There the box is in the sidebar, and the reader is moving between projects rather than
     * reading one page, so a list that appears without leaving the page is worth its narrowness.
     */
    private void appendSearchBox(StringBuilder sb, String searchHref) {
        if (production) {
            sb.append("  <form id=\"search-wrap\" action=\"").append(searchHref)
              .append("\" method=\"get\" role=\"search\">\n");
            sb.append("    <input id=\"search-input\" name=\"q\" type=\"search\" placeholder=\"Search...\"")
              .append(" autocomplete=\"off\" value=\"\">\n");
            sb.append("  </form>\n");
            return;
        }
        sb.append("  <div id=\"search-wrap\">\n");
        sb.append("    <input id=\"search-input\" type=\"search\" placeholder=\"Search...\" autocomplete=\"off\">\n");
        sb.append("    <div id=\"search-results\"></div>\n");
        sb.append("  </div>\n");
    }

    /**
     * Renders a complete HTML page including header, sidebar, main content, right-side TOC,
     * copy buttons, theme switcher, search bar, and all supporting CSS/JS.
     */
    String renderPage(String title, String content, SiteNode root,
                      String prefix, String currentPath, String topSection,
                      String rawRelPath,
                      String prevHref, String prevLabel,
                      String nextHref, String nextLabel,
                      String lastUpdated) {
        return renderPage(title, content, root, prefix, currentPath, topSection, rawRelPath,
                          prevHref, prevLabel, nextHref, nextLabel, lastUpdated, "");
    }

    /**
     * Renders a complete HTML page including header, sidebar, main content, right-side TOC,
     * copy buttons, theme switcher, search bar, and all supporting CSS/JS.
     *
     * @param docId the document's frontmatter {@code id}, which the copy bar offers as its own
     *              button; empty when the document has none, and the button is then left out
     */
    String renderPage(String title, String content, SiteNode root,
                      String prefix, String currentPath, String topSection,
                      String rawRelPath,
                      String prevHref, String prevLabel,
                      String nextHref, String nextLabel,
                      String lastUpdated, String docId) {
        return renderPage(title, content, root, prefix, currentPath, topSection, rawRelPath,
                          prevHref, prevLabel, nextHref, nextLabel, lastUpdated, docId, false);
    }

    /**
     * @param hasLisp whether a rule file ({@code <name>.lisp}, the rst-on-xml source the Markdown
     *                was generated from) sits beside the Markdown file; when it does, the copy
     *                bar's format list offers it
     */
    String renderPage(String title, String content, SiteNode root,
                      String prefix, String currentPath, String topSection,
                      String rawRelPath,
                      String prevHref, String prevLabel,
                      String nextHref, String nextLabel,
                      String lastUpdated, String docId, boolean hasLisp) {
        return renderPage(title, content, root, prefix, currentPath, topSection, rawRelPath,
                          prevHref, prevLabel, nextHref, nextLabel, lastUpdated, docId, hasLisp, null);
    }

    /**
     * Renders the search page, whose sidebar carries how to write a query instead of the
     * document tree. The tree would be of no use here: the reader arrived to search, and every
     * entry in it repeats what the navbar already offers.
     */
    String renderSearchPage(String title, String content, SiteNode root,
                            String prefix, String currentPath) {
        return renderPage(title, content, root, prefix, currentPath, null, "",
                          null, null, null, null, "", "", false, searchHelpHtml());
    }

    /**
     * @param sidebarOverride sidebar markup to show in place of the document tree, or null to
     *                        show the tree
     */
    private String renderPage(String title, String content, SiteNode root,
                      String prefix, String currentPath, String topSection,
                      String rawRelPath,
                      String prevHref, String prevLabel,
                      String nextHref, String nextLabel,
                      String lastUpdated, String docId, boolean hasLisp, String sidebarOverride) {
        StringBuilder sb = new StringBuilder();
        sb.append("""
            <!DOCTYPE html>
            <html lang="YADOC_LANG">
            <head>
              <meta charset="UTF-8">
              <meta name="viewport" content="width=device-width, initial-scale=1.0">
              <title>%s</title>
              <link rel="icon" href="YADOC_FAVICON">
              <link rel="preconnect" href="https://fonts.googleapis.com">
              <link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
              <link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Noto+Sans+JP:wght@400;500;700&display=swap">
            """.formatted(title));
        sb.append(KATEX_STYLESHEET);
        sb.append("  <style>\n");
        sb.append(PAGE_CSS);
        sb.append("              </style>\n");
        // Print orientation follows the document's tables: landscape only when a table cannot fit portrait.
        // A table that fits neither orientation gets a reflowed copy, shown only on paper.
        PrintWidthEstimator.Result printPlan = PrintWidthEstimator.decide(content);
        content = printPlan.html();
        boolean landscape = printPlan.layout() == PrintWidthEstimator.Layout.LANDSCAPE;
        // The id lets the page script rewrite the orientation when the reader chooses one by hand.
        sb.append("<style id=\"" + PAGE_SIZE_STYLE_ID + "\">@page { size: A4 ")
          .append(landscape ? "landscape" : "portrait").append("; margin: 16mm; }</style>\n");
        // Dev only: bake in the shared palette and the --c-* remap so the portal's theme drives
        // this page. The data-hs-theme marker makes the portal's serve-time injection skip pages
        // that already carry it. Omitted in production, where page.css keeps its original colours.
        if (!production) {
            sb.append("<style data-hs-theme>\n").append(HttpUtils.themeVariables())
              .append(HttpUtils.docThemeMapping()).append("</style>\n");
        }
        if (config.files().customCss() != null) {
            sb.append("<style id=\"html-saurus-custom\">\n")
              .append(config.files().customCss())
              .append("\n</style>\n");
        }
        sb.append("""
              <script>(function(){
                var t=localStorage.getItem('portal-theme');
                if(t) document.documentElement.setAttribute('data-theme',t);
              })();</script>
            </head>
            <body>
            """);

        if (config.files().customHeader() != null) sb.append(config.files().customHeader()).append("\n");

        // Top navbar
        sb.append("<header>\n");
        sb.append("  <a class=\"site-title\" href=\"").append(prefix).append("\">");
        if (config.docusaurus().logoDataUrl() != null) {
            sb.append("<img src=\"").append(config.docusaurus().logoDataUrl()).append("\" alt=\"")
              .append(escapeHtml(config.docusaurus().logoAlt())).append("\" class=\"site-logo\">");
        }
        sb.append(escapeHtml(config.docusaurus().siteName())).append("</a>\n");
        sb.append("  <button class=\"menu-toggle\" id=\"menu-toggle\" aria-label=\"Toggle navigation\" aria-expanded=\"false\">\n");
        sb.append("    <svg viewBox=\"0 0 24 24\" fill=\"none\" stroke=\"currentColor\" stroke-width=\"2\" stroke-linecap=\"round\">\n");
        sb.append("      <line x1=\"3\" y1=\"6\" x2=\"21\" y2=\"6\"/><line x1=\"3\" y1=\"12\" x2=\"21\" y2=\"12\"/><line x1=\"3\" y1=\"18\" x2=\"21\" y2=\"18\"/>\n");
        sb.append("    </svg>\n");
        sb.append("  </button>\n");
        sb.append("  <nav class=\"top\">\n");
        List<SiteNode> dirSections = new ArrayList<>();
        for (SiteNode section : root.children()) {
            if (section.isDir()) dirSections.add(section);
        }
        int inlineCount = config.properties().navPrimaryItems() > 0
                ? Math.min(config.properties().navPrimaryItems(), dirSections.size())
                : dirSections.size();
        for (int i = 0; i < inlineCount; i++) {
            SiteNode section = dirSections.get(i);
            boolean active = topSection != null &&
                topSection.equals("/" + dirNameForSection(section));
            String href = section.href() != null ? prefix + section.href().replaceFirst("^/", "") : "#";
            sb.append("    <a href=\"").append(href).append("\"")
              .append(active ? " class=\"active\"" : "").append(sectionMark(section)).append(">")
              .append(escapeHtml(section.label())).append("</a>\n");
        }
        if (dirSections.size() > inlineCount) {
            // Overflow sections collapse into a "More" dropdown.
            StringBuilder menu = new StringBuilder();
            boolean moreActive = false;
            for (int i = inlineCount; i < dirSections.size(); i++) {
                SiteNode section = dirSections.get(i);
                boolean active = topSection != null &&
                    topSection.equals("/" + dirNameForSection(section));
                if (active) moreActive = true;
                String href = section.href() != null ? prefix + section.href().replaceFirst("^/", "") : "#";
                menu.append("      <a href=\"").append(href).append("\" class=\"nav-more-item")
                    .append(active ? " active" : "").append("\"").append(sectionMark(section)).append(">")
                    .append(escapeHtml(section.label())).append("</a>\n");
            }
            sb.append("    <div class=\"nav-more-dropdown\">\n");
            sb.append("      <button class=\"nav-more-btn")
              .append(moreActive ? " active" : "")
              .append("\">More &#9662;</button>\n");
            sb.append("      <div class=\"nav-more-menu\">\n");
            sb.append(menu);
            sb.append("      </div>\n");
            sb.append("    </div>\n");
        }
        sb.append("  </nav>\n");
        // Docusaurus carries its search box on the top bar, and a published site should look like
        // the site it replaces. In portal mode the bar also carries the rebuild controls and one
        // link per project section, so the box lives in the sidebar there instead.
        // The trailing slash matters: the results page is built as search/index.html and its links
        // are relative to that directory. Asked for as "search", a browser resolves them one level
        // too high, and on an English page every sidebar link then pointed at a Japanese page.
        if (production) appendSearchBox(sb, prefix + "search/");
        if (!production) {
            // Two stages, not one: HTML alone is what an author presses repeatedly while editing
            // (about 2ms per document), while All also runs the Lucene index and re-sends every
            // document to the embedding server. Same shape as the portal's per-project row, so the
            // two screens are operated the same way (FastBuild_260901_oo01).
            sb.append("  <select id=\"theme-sel\">\n");
            sb.append("    <option value=\"dark-catppuccin\">Dark Catppuccin</option>\n");
            sb.append("    <option value=\"dark-nord\">Dark Nord</option>\n");
            sb.append("    <option value=\"dark-blue\">Dark Blue</option>\n");
            sb.append("    <option value=\"dark-green\">Dark Green</option>\n");
            sb.append("    <option value=\"dark-red\">Dark Red</option>\n");
            sb.append("    <option value=\"light-clean\">Light Clean</option>\n");
            sb.append("    <option value=\"light-warm\">Light Warm</option>\n");
            sb.append("    <option value=\"light-blue\">Light Blue</option>\n");
            sb.append("    <option value=\"light-green\">Light Green</option>\n");
            sb.append("    <option value=\"light-red\">Light Red</option>\n");
            sb.append("  </select>\n");
        }
        boolean isNonDefaultLocale = currentLocale != null && !currentLocale.equals(defaultLocale);
        String siteRootPrefix = isNonDefaultLocale ? "../" + prefix : prefix;

        if (allLocales.size() > 1) {
            String basePath;
            if (currentLocale == null || currentLocale.equals(defaultLocale)) {
                basePath = currentPath;
            } else {
                String stripped = currentPath.replaceFirst("^/" + currentLocale + "(/|$)", "/");
                basePath = stripped.isEmpty() ? "/" : stripped;
            }

            String activeLabel = localeLabel(currentLocale != null ? currentLocale : defaultLocale);
            sb.append("  <div class=\"lang-dropdown\">\n");
            sb.append("    <button class=\"lang-btn\">").append(escapeHtml(activeLabel))
              .append(" &#9662;</button>\n");
            sb.append("    <div class=\"lang-menu\">\n");
            for (String locale : allLocales) {
                String targetPath = locale.equals(defaultLocale)
                    ? basePath
                    : "/" + locale + (basePath.startsWith("/") ? basePath : "/" + basePath);
                String lhref = siteRootPrefix + targetPath.replaceFirst("^/", "");
                boolean isCurrent = locale.equals(currentLocale)
                    || (currentLocale == null && locale.equals(defaultLocale));
                sb.append("      <a href=\"").append(lhref).append("\" class=\"lang-item")
                  .append(isCurrent ? " active" : "").append("\">")
                  .append(escapeHtml(localeLabel(locale))).append("</a>\n");
            }
            sb.append("    </div>\n  </div>\n");
        }
        sb.append("</header>\n");
        sb.append("<div class=\"sidebar-overlay\" id=\"sidebar-overlay\"></div>\n");

        sb.append("<div class=\"content-wrap\">\n");

        sb.append("<nav class=\"side\" id=\"sidebar\">\n");
        // The rebuild controls and the search box live here rather than in the top bar: the bar
        // also carries one link per top-level section, so on a project with several of them these
        // were pushed off the right edge and became unreachable.
        if (!production) {
            sb.append("  <div class=\"side-tools\">\n");
            sb.append("    <select id=\"rebuild-stage\" title=\"What to rebuild\">\n");
            sb.append("      <option value=\"html\">HTML</option>\n");
            sb.append("      <option value=\"html-full\">HTML (full)</option>\n");
            sb.append("      <option value=\"all\">All</option>\n");
            sb.append("    </select>\n");
            sb.append("    <button id=\"rebuild-btn\" title=\"Rebuild this project\">&#x21BB; Rebuild</button>\n");
            sb.append("  </div>\n");
        }
        // Production mode puts the search box on the top bar instead, where Docusaurus has it.
        if (!production) appendSearchBox(sb, prefix + "search");
        sb.append("  <div class=\"mobile-top-nav\">\n");
        for (SiteNode section : root.children()) {
            if (!section.isDir()) continue;
            boolean active = topSection != null && topSection.equals("/" + dirNameForSection(section));
            String href = section.href() != null ? prefix + section.href().replaceFirst("^/", "") : "#";
            sb.append("    <a href=\"").append(href).append("\"")
              .append(active ? " class=\"mob-active\"" : "")
              .append(sectionMark(section))
              .append(" title=\"").append(escapeHtml(section.label())).append("\">")
              .append(escapeHtml(section.label())).append("</a>\n");
        }
        if (allLocales.size() > 1) {
            sb.append("    <div class=\"mobile-lang\">\n");
            for (String locale : allLocales) {
                String basePath2 = (currentLocale == null || currentLocale.equals(defaultLocale))
                    ? currentPath
                    : currentPath.replaceFirst("^/" + currentLocale + "(/|$)", "/");
                if (basePath2.isEmpty()) basePath2 = "/";
                String targetPath = locale.equals(defaultLocale)
                    ? basePath2
                    : "/" + locale + (basePath2.startsWith("/") ? basePath2 : "/" + basePath2);
                String lhref = siteRootPrefix + targetPath.replaceFirst("^/", "");
                boolean isCurrent = locale.equals(currentLocale)
                    || (currentLocale == null && locale.equals(defaultLocale));
                sb.append("      <a href=\"").append(lhref).append("\" class=\"mob-lang-item")
                  .append(isCurrent ? " mob-active" : "").append("\">")
                  .append(escapeHtml(localeLabel(locale))).append("</a>\n");
            }
            sb.append("    </div>\n");
        }
        sb.append("  </div>\n");
        List<SiteNode> sidebarNodes = root.children();
        if (production && topSection != null) {
            for (SiteNode section : root.children()) {
                if (section.isDir() && topSection.equals("/" + dirNameForSection(section))) {
                    sidebarNodes = section.children();
                    break;
                }
            }
        }
        if (sidebarOverride != null) {
            sb.append(sidebarOverride);
        } else if (!production) {
            // The list is the same on every page and is most of a page's size, so the pages share one
            // file of it, and a document added to it needs none of them written again.
            sb.append("<script src=\"").append(prefix).append(SIDEBAR_FILE)
              .append("\" data-prefix=\"").append(prefix)
              .append("\" data-path=\"").append(escapeHtml(currentPath.replaceFirst("^/", "")))
              .append("\" data-section=\"").append(escapeHtml(topSection == null ? "" : topSection.substring(1)))
              .append("\"></script>\n");
        } else {
            renderSidebar(sb, sidebarNodes, prefix, currentPath);
        }
        sb.append("</nav>\n");

        sb.append(landscape ? "<main class=\"print-landscape\">\n<h1>" : "<main>\n<h1>").append(escapeHtml(title)).append("</h1>\n");
        if (!production) {
            String mdSourcePath = projectDirName + "/docs/" + rawRelPath;
            sb.append("<div class=\"copy-bar\">");
            // One list for everything that shows or copies a representation of this document: the
            // full-text formats open a tab on /api/source, the two copy entries write the clipboard.
            // Translate stays a button because it changes this page rather than hands it over.
            sb.append("<select class=\"copy-select\" id=\"view-format\" data-path=\"").append(escapeHtml(mdSourcePath))
              .append("\" data-doc-id=\"").append(escapeHtml(docId == null ? "" : docId))
              .append("\" title=\"").append(escapeHtml(mdSourcePath)).append("\">");
            sb.append("<option value=\"\">&#x1F4C4; Source / Copy\u2026</option>");
            sb.append("<option value=\"text\">&#x1F4CB; Text</option>");
            sb.append("<option value=\"md-om\">&#x1F4DD; Markdown (OpenMath)</option>");
            sb.append("<option value=\"md-latex\">&#x1F4DD; Markdown (LaTeX)</option>");
            sb.append("<option value=\"html\">&#x1F4C4; HTML</option>");
            // The rule file is the source this Markdown was generated from; offered only when it exists.
            if (hasLisp) sb.append("<option value=\"lisp\">&#x3BB; Lisp</option>");
            sb.append("<option value=\"copy-path\">&#x1F4C2; Copy path</option>");
            // The id is the name every other document refers to this one by. Left out when the
            // document has no frontmatter id, rather than offering an entry that copies nothing.
            if (docId != null && !docId.isEmpty()) sb.append("<option value=\"copy-id\">&#x1F194; Copy doc ID</option>");
            sb.append("</select>");
            sb.append("<button class=\"copy-btn\" id=\"translate-btn\" ")
              .append("title=\"Translate paragraphs, headings, lists, and tables on demand\">")
              .append("&#x1F310; Translate</button>");
            // Opens this Markdown file in the editor through code-raptor, which hands it to code-server.
            String mdFile = sourceRoot.resolve(mdSourcePath).toAbsolutePath().normalize().toString();
            sb.append("<button class=\"copy-btn\" id=\"code-raptor-btn\" data-file=\"").append(escapeHtml(mdFile))
              .append("\" title=\"Edit ").append(escapeHtml(mdFile)).append(" in code-server, through code-raptor\">")
              .append("&#x1F985; code-raptor</button>");
            // The paper orientation this page prints with, chosen by hand (PrintOrientationChoice_261217_oo01).
            // The first entry is what the page was built with; PageScripts rewrites the @page rule on a change.
            sb.append("<select class=\"copy-select\" id=\"" + PRINT_ORIENTATION_SELECT_ID + "\" ")
              .append("title=\"Paper orientation when this page is printed\">")
              .append("<option value=\"auto\">&#x1F5A8; Print: auto (").append(landscape ? "landscape" : "portrait").append(")</option>")
              .append("<option value=\"portrait\">&#x1F5A8; Print: portrait</option>")
              .append("<option value=\"landscape\">&#x1F5A8; Print: landscape</option>")
              .append("</select>");
            sb.append("</div>\n");
            sb.append(content);
            sb.append("<footer class=\"source-footer\">").append(escapeHtml(mdSourcePath)).append("</footer>\n");
        } else {
            sb.append(content);
        }

        if (lastUpdated != null) {
            sb.append("<div class=\"page-last-updated\">Last updated: ")
              .append(escapeHtml(lastUpdated)).append("</div>\n");
        }

        if (prevHref != null || nextHref != null) {
            sb.append("<nav class=\"page-nav\">\n");
            if (prevHref != null) {
                sb.append("  <a href=\"").append(prevHref).append("\" class=\"page-nav-prev\">\n");
                sb.append("    <span class=\"page-nav-label\">\u2190 Previous</span>\n");
                sb.append("    <span class=\"page-nav-title\">").append(escapeHtml(prevLabel)).append("</span>\n");
                sb.append("  </a>\n");
            }
            if (nextHref != null) {
                sb.append("  <a href=\"").append(nextHref).append("\" class=\"page-nav-next\">\n");
                sb.append("    <span class=\"page-nav-label\">Next \u2192</span>\n");
                sb.append("    <span class=\"page-nav-title\">").append(escapeHtml(nextLabel)).append("</span>\n");
                sb.append("  </a>\n");
            }
            sb.append("</nav>\n");
        }

        sb.append("</main>\n");

        sb.append(buildToc(content, buildTocFooter(prefix)));
        sb.append("</div>\n");

        sb.append(PageScripts.render());

        if (config.files().customFooter() != null) sb.append(config.files().customFooter()).append("\n");

        sb.append("</body></html>\n");

        String langAttr = (currentLocale != null) ? currentLocale
                        : (defaultLocale != null)  ? defaultLocale
                        : "ja";
        String faviconHref = config.docusaurus().faviconDataUrl() != null ? config.docusaurus().faviconDataUrl() : "data:,";
        return sb.toString()
            .replace("YADOC_SEARCH_URL", escapeJs(siteRootPrefix + "search"
                + (isNonDefaultLocale ? "?locale=" + currentLocale : "")))
            .replace("YADOC_BUILD_SITE", escapeJs(projectDirName))
            .replace("YADOC_PROJECT", escapeJs(projectDirName))
            .replace("YADOC_LANG", escapeHtml(langAttr))
            .replace("YADOC_FAVICON", faviconHref);
    }

    /**
     * The search page's sidebar: how to write a query. The search runs on Lucene's QueryParser,
     * so the operators are its own, and the field names are the ones SearchIndexer writes.
     */
    private String searchHelpHtml() {
        boolean japanese = currentLocale == null || currentLocale.equals("ja");
        return japanese ? SEARCH_HELP_JA : SEARCH_HELP_EN;
    }

    private static final String SEARCH_HELP_JA = """
          <div class="search-help">
            <h2>検索方法</h2>
            <p>語を空白で区切ると、その全てを含むページだけが出ます。</p>
            <ul>
              <li><code>slurm gcc</code><span>両方を含むページ</span></li>
              <li><code>Slurm_260401_oo01</code><span>_ でつないだ文書idは切り分けずに探す。その文書、idがその語で始まる文書、そのidを引用している文書の順に出る</span></li>
              <li><code>slurm OR gcc</code><span>どちらかを含むページ</span></li>
              <li><code>slurm NOT queue</code><span>slurm を含み queue を含まないページ</span></li>
              <li><code>(slurm OR gcc) AND module</code><span>括弧でまとめる</span></li>
              <li><code>"batch job"</code><span>この語順のまま含むページ</span></li>
              <li><code>gcc*</code><span>gcc で始まる語</span></li>
              <li><code>slurm^5 gcc</code><span>^ の後の数だけその語を重く見る</span></li>
            </ul>
            <h2>フィールドの指定方法</h2>
            <p><code>フィールド名:語</code> と書くと、そのフィールドだけを見ます。フィールドは5つあります。</p>
            <ul>
              <li><code>title_idx</code><span>ページの題名</span></li>
              <li><code>body</code><span>ページの本文</span></li>
              <li><code>path_tokens</code><span>アドレスを / で区切った各部分の名前。名前の全体か、_ までの先頭を書く。ブログの記事は <code>blog</code> で始まる</span></li>
              <li><code>doc_id_idx</code><span>文書id</span></li>
              <li><code>tags</code><span>ブログの記事に付いたタグ</span></li>
            </ul>
            <h3>フィールドを使った例</h3>
            <ul>
              <li><code>title_idx:slurm</code><span>題名に slurm を含むページ</span></li>
              <li><code>path_tokens:software slurm</code><span>アドレスに software を含むページの中から slurm を探す</span></li>
              <li><code>NOT path_tokens:old_docs AND slurm</code><span>古い文書を除いて slurm を探す</span></li>
              <li><code>path_tokens:blog メンテナンス</code><span>ブログの記事だけから探す</span></li>
              <li><code>tags:maintenance</code><span>そのタグが付いた記事だけ</span></li>
              <li><code>NOT path_tokens:blog AND slurm</code><span>ブログを除いて探す</span></li>
            </ul>
          </div>
        """;

    private static final String SEARCH_HELP_EN = """
          <div class="search-help">
            <h2>How to search</h2>
            <p>Words separated by spaces all have to appear on a page for it to be listed.</p>
            <ul>
              <li><code>slurm gcc</code><span>pages holding both</span></li>
              <li><code>Slurm_260401_oo01</code><span>a document id, joined by _, is looked up whole: first that document, then those whose id begins with it, then those that cite it</span></li>
              <li><code>slurm OR gcc</code><span>pages holding either</span></li>
              <li><code>slurm NOT queue</code><span>pages holding slurm but not queue</span></li>
              <li><code>(slurm OR gcc) AND module</code><span>parentheses group</span></li>
              <li><code>"batch job"</code><span>pages holding the words in that order</span></li>
              <li><code>gcc*</code><span>words starting with gcc</span></li>
              <li><code>slurm^5 gcc</code><span>the number after ^ weighs that word</span></li>
            </ul>
            <h2>How to name a field</h2>
            <p><code>field:word</code> looks in that field alone. There are five fields.</p>
            <ul>
              <li><code>title_idx</code><span>the page's title</span></li>
              <li><code>body</code><span>the page's text</span></li>
              <li><code>path_tokens</code><span>each name in the address, split on /, written whole or up to an _; a post's begins with <code>blog</code></span></li>
              <li><code>doc_id_idx</code><span>the document id</span></li>
              <li><code>tags</code><span>the tags on a blog post</span></li>
            </ul>
            <h3>Examples with a field</h3>
            <ul>
              <li><code>title_idx:slurm</code><span>pages whose title holds slurm</span></li>
              <li><code>path_tokens:software slurm</code><span>slurm within pages under software</span></li>
              <li><code>NOT path_tokens:old_docs AND slurm</code><span>slurm outside the old documents</span></li>
              <li><code>path_tokens:blog maintenance</code><span>within the blog posts alone</span></li>
              <li><code>tags:maintenance</code><span>the posts carrying that tag</span></li>
              <li><code>NOT path_tokens:blog AND slurm</code><span>leaving the blog posts out</span></li>
            </ul>
          </div>
        """;

    /** The file in the site's directory that holds the sidebar of every page of a development build. */
    static final String SIDEBAR_FILE = "sidebar.js";

    /** Stands in {@link #SIDEBAR_FILE} for the page's way to the site's root, which each page has its own of. */
    private static final String ANY_PREFIX = "@/";

    /** In a development build, names the section a navbar link leads to, so that the shared file can correct the link. */
    private String sectionMark(SiteNode section) {
        return production ? "" : " data-section=\"" + escapeHtml(dirNameForSection(section)) + "\"";
    }

    /**
     * The content of {@link #SIDEBAR_FILE}: the entries under the navbar's sections, and the script that
     * puts them where the page asked for them. A page of a section shows that section's entries, and any
     * other page shows every entry, as {@link #renderPage} does in a production build.
     */
    String renderSidebarFile(SiteNode root) {
        StringBuilder js = new StringBuilder("(function() {\n  // [section, address, label, before its entries, its entries, after them]\n  var nodes = [\n");
        for (SiteNode node : root.children()) {
            StringBuilder whole = new StringBuilder();
            renderSidebar(whole, List.of(node), ANY_PREFIX, "");
            String item = whole.substring("<ul>\n".length(), whole.length() - "</ul>\n".length());
            StringBuilder entries = new StringBuilder();
            if (node.isDir()) renderSidebar(entries, node.children(), ANY_PREFIX, "");
            int at = entries.isEmpty() ? item.length() : item.indexOf(entries.toString());
            js.append("    [").append(node.isDir() ? FeedGenerator.jsonString(dirNameForSection(node)) : "null")
              .append(", ").append(FeedGenerator.jsonString(node.href() == null ? null : node.href().replaceFirst("^/", "")))
              .append(", ").append(FeedGenerator.jsonString(node.label()))
              .append(", ").append(FeedGenerator.jsonString(item.substring(0, at)))
              .append(", ").append(FeedGenerator.jsonString(entries.toString()))
              .append(", ").append(FeedGenerator.jsonString(item.substring(at + entries.length()))).append("],\n");
        }
        return js.append(SIDEBAR_SCRIPT).toString();
    }

    private static final String SIDEBAR_SCRIPT = """
              ];
              var here = document.currentScript, page = here.dataset;
              var own = nodes.filter(function(n) { return page.section && n[0] === page.section; })[0];
              var html = own ? own[4] : '<ul>' + nodes.map(function(n) { return n[3] + n[4] + n[5]; }).join('') + '</ul>';
              // A quote inside a title is written &quot;, so this text is only ever the start of an address.
              here.insertAdjacentHTML('beforebegin', html.split('href="@/').join('href="' + page.prefix));
              if (page.path) {
                document.querySelectorAll('nav.side li > a').forEach(function(a) {
                  if (a.getAttribute('href') === page.prefix + page.path) a.classList.add('active');
                });
              }
              // The page may be older than this file: a section's first page or its title may have changed since.
              nodes.forEach(function(n) {
                if (n[0] === null) return;
                document.querySelectorAll('a[data-section]').forEach(function(a) {
                  if (a.dataset.section !== n[0]) return;
                  a.setAttribute('href', n[1] === null ? '#' : page.prefix + n[1]);
                  a.textContent = n[2];
                  if (a.title) a.title = n[2];
                });
              });
            })();
            """;

    /** Recursively renders the left navigation sidebar as nested HTML lists with collapsible categories. */
    private void renderSidebar(StringBuilder sb, List<SiteNode> nodes, String prefix, String currentPath) {
        sb.append("<ul>\n");
        for (SiteNode node : nodes) {
            // The sidebar cuts long titles off with an ellipsis (page.css), so every entry carries its
            // full title as a tooltip, escaped like the text.
            String fullTitle = escapeHtml(node.label());
            if (node.isDir()) {
                sb.append("<li>\n");
                sb.append("  <div class=\"cat-header\" data-cat=\"").append(escapeHtml(stableCatKey(node.href()))).append("\">");
                if (node.catLink() != null) {
                    String catAbsHref = prefix + node.catLink().replaceFirst("^/", "");
                    sb.append("<a href=\"").append(catAbsHref).append("\" class=\"cat-label\" title=\"")
                      .append(fullTitle).append("\">").append(fullTitle).append("</a>");
                } else {
                    sb.append("<span class=\"cat-label\" title=\"").append(fullTitle).append("\">")
                      .append(fullTitle).append("</span>");
                }
                sb.append("<span class=\"cat-arrow\">▶</span>")
                  .append("</div>\n");
                sb.append("  <div class=\"cat-children\">\n");
                renderSidebar(sb, node.children(), prefix, currentPath);
                sb.append("  </div>\n</li>\n");
            } else {
                boolean active = currentPath.equals(node.href());
                String href = prefix + node.href().replaceFirst("^/", "");
                sb.append("<li><a href=\"").append(href).append("\"")
                  .append(active ? " class=\"active\"" : "").append(" title=\"").append(fullTitle).append("\">")
                  .append(fullTitle).append("</a></li>\n");
            }
        }
        sb.append("</ul>\n");
    }

    /**
     * Builds a right-side table of contents by extracting h2/h3 headings from the rendered HTML.
     */
    String buildToc(String contentHtml, String footer) {
        var matcher = HEADING_PATTERN.matcher(contentHtml);
        List<String[]> entries = new ArrayList<>();
        while (matcher.find()) {
            String level = matcher.group(1);
            String id = matcher.group(2);
            String text = matcher.group(3).replaceAll("<[^>]+>", "").trim();
            entries.add(new String[]{level, id, text});
        }
        if (entries.isEmpty() && footer.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("<aside class=\"toc\">\n");
        if (!entries.isEmpty()) {
            sb.append("  <div class=\"toc-title\">On this page</div>\n");
            sb.append("  <ul>\n");
            for (String[] e : entries) {
                String cls = e[0].equals("3") ? " class=\"toc-h3\"" : "";
                sb.append("    <li").append(cls).append("><a href=\"#")
                  .append(escapeHtml(e[1])).append("\">")
                  .append(escapeHtml(e[2])).append("</a></li>\n");
            }
            sb.append("  </ul>\n");
        }
        if (!footer.isEmpty()) {
            sb.append(footer);
        }
        sb.append("</aside>\n");
        return sb.toString();
    }

    /**
     * Builds the HTML to inject at the bottom of the right-side TOC aside.
     * Uses custom toc footer if configured, otherwise auto-generates feed links if config.docusaurus().siteUrl() is set.
     */
    String buildTocFooter(String prefix) {
        if (config.files().customTocFooter() != null) return config.files().customTocFooter();
        if (config.docusaurus().siteUrl() != null) {
            return "<div class=\"toc-feed-links\">\n"
                + "  <a href=\"" + prefix + "rss.xml\" class=\"feed-link rss-link\" title=\"RSS Feed\">"
                + RSS_ICON + " RSS</a>\n"
                + "  <a href=\"" + prefix + "feed.json\" class=\"feed-link json-link\" title=\"JSON Feed\">"
                + JSON_ICON + " JSON</a>\n"
                + "</div>\n";
        }
        return "";
    }

    // --- Static utility methods ---

    static String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    static String escapeJs(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("'", "\\'").replace("\n", "\\n").replace("\r", "\\r");
    }

    /** Strips a leading numeric prefix (e.g., {@code 01_intro} → {@code intro}). */
    static String stripNumericPrefix(String name) {
        var m = NUM_PREFIX.matcher(name);
        return m.matches() ? m.group(2) : name;
    }

    /** The link tag for the stylesheet of KaTeX's fonts and layout; the PDF export loads the same one. */
    static final String KATEX_STYLESHEET = """
              <link rel="stylesheet" href="https://cdn.jsdelivr.net/npm/katex@0.16.11/dist/katex.min.css"
                integrity="sha384-nB0miv6/jRmo5UMMR1wu3Gz6NLsoTkbqJghGIsx//Rlm+ZU03BU6SQNC66uf4l5+"
                crossorigin="anonymous">
            """;

    /**
     * Strips numeric prefixes from every segment of a relative path.
     * E.g., {@code 010_history/020_intro/file.html} → {@code history/intro/file.html}
     */
    static String cleanRelPath(String relPath) {
        String[] segments = relPath.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(stripNumericPrefix(segments[i]));
        }
        return sb.toString();
    }

    static String stripExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot >= 0 ? filename.substring(0, dot) : filename;
    }

    /**
     * Derives a stable, mode-independent localStorage key for a sidebar category.
     */
    static String stableCatKey(String href) {
        if (href == null) return "";
        String k = href;
        if (k.startsWith("/")) k = k.substring(1);
        if (k.endsWith("/")) k = k.substring(0, k.length() - 1);
        if (k.endsWith(".html")) k = k.substring(0, k.length() - 5);
        return cleanRelPath(k);
    }

    /** Derives the directory-name segment for a top-level nav section from its href. */
    static String dirNameForSection(SiteNode section) {
        if (section.href() == null) return "";
        String h = section.href().replaceFirst("^/", "");
        int slash = h.indexOf('/');
        return slash >= 0 ? h.substring(0, slash) : h.replace(".html", "");
    }

    /** Returns a human-readable display label for a locale code. */
    static String localeLabel(String code) {
        if (code == null) return "";
        return switch (code) {
            case "ja" -> "日本語";
            case "en" -> "English";
            case "zh" -> "中文";
            case "ko" -> "한국어";
            case "fr" -> "Français";
            case "de" -> "Deutsch";
            case "es" -> "Español";
            default   -> code.toUpperCase();
        };
    }

    private static String loadResource(String name) {
        try (var is = PageRenderer.class.getResourceAsStream(name)) {
            if (is == null) throw new IllegalStateException("Missing resource: " + name);
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
