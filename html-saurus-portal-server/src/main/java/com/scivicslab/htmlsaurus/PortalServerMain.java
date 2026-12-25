package com.scivicslab.htmlsaurus;

import com.scivicslab.pluggablecli.CommandRepository;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalTime;
import java.util.List;

/**
 * Entry point for portal mode: serve every Docusaurus project under one root, on the machine the
 * documents are written on.
 *
 * <p>Usage: {@code java -jar html-saurus-portal-server.jar serve -d <works-dir> [-p N] [-t N]}
 *
 * <p>This is the mode with the endpoints that reach into the machine: importing a PDF, reading and
 * writing the Markdown over MCP, rebuilding a project. None of that is reachable from the published
 * site, because none of it is in that jar.
 *
 * <p>No option selects a mode. Which mode html-saurus ran in used to come from {@code --production}
 * / {@code --portal-mode} / {@code --serve} and the way they combined. A mode is a jar now.
 */
public final class PortalServerMain {

    private static final String SYNOPSIS =
            "java -jar html-saurus-portal-server-<VERSION>.jar <command> <options>";

    private final CommandRepository cmds = new CommandRepository();

    /**
     * Builds a project's pages at start-up when it has none. A failed build is logged and the portal
     * still starts: the other projects are served, and this one answers 404 until a rebuild succeeds,
     * which is better than a portal that does not come up for want of one project's broken link.
     *
     * @return {@code false} when the site was missing and the build failed
     */
    static boolean buildMissingSite(Path project, Path staticDir, int threads) {
        if (Files.isDirectory(staticDir)) return true;
        if (BuildStages.build(project.resolve("docs"), staticDir, false, threads)) return true;
        System.err.println("  START-UP BUILD FAILED: " + project.getFileName()
                + " has no pages and will answer 404 until a rebuild succeeds");
        return false;
    }

    public static void main(String[] args) {
        PortalServerMain app = new PortalServerMain();
        app.setupCommands();
        // Only on failure: a server returns from run() with its HttpServer threads still going,
        // and System.exit(0) would take them with it.
        int status = CliRunner.run(app.cmds, SYNOPSIS, args);
        if (status != 0) System.exit(status);
    }

    private void setupCommands() {
        serveCommand();
        refreshCommand();
    }

    private void refreshCommand() {
        Options opts = new Options();

        opts.addOption(Option.builder("d")
                .longOpt("dir")
                .hasArg(true)
                .argName("dir")
                .desc("The directory whose projects to refresh.")
                .required(true)
                .build());

        opts.addOption(Option.builder()
                .longOpt("vectors")
                .hasArg(false)
                .desc("Refresh the embedding vectors instead of the search indexes and the pages.")
                .required(false)
                .build());

        String description = """
                Brings the projects under one directory up to date, once, and ends.

                Only what changed is rebuilt, one project after another. The portal runs this
                periodically at the lowest priority. A rebuild that somebody asks a portal for
                ends it when both are at the same project; the portal starts it again later.
                """;

        cmds.addCommand(ProjectRefresh.COMMAND, opts, description, (CommandLine cl) -> {
            try {
                Path worksDir = Path.of(cl.getOptionValue("dir")).toAbsolutePath();
                boolean ran = ProjectRefresh.run(worksDir, cl.hasOption("vectors"));
                System.out.println(ran ? "Refresh complete." : "Another refresh is running.");
                // The threads of the actors would keep the process.
                System.exit(0);
            } catch (Exception e) {
                System.err.println("Refresh failed: " + e);
                System.exit(1);
            }
        });
    }

    private void serveCommand() {
        Options opts = new Options();

        opts.addOption(Option.builder("d")
                .longOpt("dir")
                .hasArg(true)
                .argName("dir")
                .desc("The directory to scan for projects: directories with docs/ and a docusaurus.config.ts/js or html-saurus.yaml.")
                .required(true)
                .build());

        opts.addOption(Option.builder("p")
                .longOpt("port")
                .hasArg(true)
                .argName("port")
                .desc("Port to listen on (default: 8080).")
                .required(false)
                .build());

        opts.addOption(Option.builder("t")
                .longOpt("threads")
                .hasArg(true)
                .argName("threads")
                .desc("""
                        Pages converted in parallel by every build this server runs (default: 4), \
                        both the ones at start-up and the ones started from the Projects tab.""")
                .required(false)
                .build());

        opts.addOption(Option.builder()
                .longOpt("no-mcp")
                .hasArg(false)
                .desc("""
                        Do not offer the /mcp endpoint: every request for it is answered 404. The rest of \
                        the portal is unchanged.""")
                .required(false)
                .build());

        opts.addOption(Option.builder()
                .longOpt("refresh-hours")
                .hasArg(true)
                .argName("hours")
                .desc("""
                        Rebuild the indexes and the pages that are out of date this many hours after the \
                        last time, in a process of the lowest priority (default: 6). 0 turns this and \
                        --refresh-vectors-at off.""")
                .required(false)
                .build());

        opts.addOption(Option.builder()
                .longOpt("refresh-vectors-at")
                .hasArg(true)
                .argName("HH:mm")
                .desc("Rebuild the embedding vectors that are out of date at this time every day (default: 03:00).")
                .required(false)
                .build());

        String description = """
                Serves every Docusaurus project under one directory, to its author.

                A project with no static-html/ is built at start-up, and one whose search-index/
                this build of Lucene cannot read is rebuilt. Serving begins before the embedding
                vectors are refreshed, because that can take minutes and the port has to open.

                This is the server with the endpoints that reach into the machine it runs on:
                /mcp reads and writes files and rebuilds projects without asking for a credential,
                and the Import tab fetches PDFs, Word and text files, web pages and video transcripts.
                It binds 0.0.0.0.

                For example:
                $ java -jar html-saurus-portal-server.jar serve -d ~/works -p 28001
                """;

        cmds.addCommand("serve", opts, description, (CommandLine cl) -> {
            Path worksDir = Path.of(cl.getOptionValue("dir")).toAbsolutePath();
            int port = Integer.parseInt(cl.getOptionValue("port", "8080"));
            int threads = Integer.parseInt(cl.getOptionValue("threads", "0"));
            boolean mcp = !cl.hasOption("no-mcp");
            try {
                serve(worksDir, port, threads, mcp,
                        Duration.ofSeconds(Math.round(Double.parseDouble(cl.getOptionValue("refresh-hours", "6")) * 3600)),
                        LocalTime.parse(cl.getOptionValue("refresh-vectors-at", "03:00")));
            } catch (Exception e) {
                System.err.println("Portal failed to start: " + e.getMessage());
                System.exit(1);
            }
        });
    }

    private void serve(Path worksDir, int port, int threads, boolean mcp,
                       Duration refreshInterval, LocalTime vectorsAt) throws Exception {
        SiteBuilder.noteProgram();
        List<Path> projects = Projects.findProjects(worksDir);
        System.out.println("=== html-saurus portal ===");
        System.out.println("  root     : " + worksDir);
        System.out.println("  projects : " + projects.size());
        System.out.println("  port     : " + port);
        System.out.println("==========================");
        if (projects.isEmpty()) {
            // Still start the (empty) portal so the port binds and the process stays up for the
            // supervisor (AI workspace marks the tool Failed if the port never opens). Projects
            // added under worksDir later appear on restart.
            System.err.println("No projects found under " + worksDir);
        }

        for (Path p : projects) {
            System.out.println("  [" + p.getFileName() + "]");
            Path staticDir = p.resolve("static-html");
            Path indexDir = p.resolve("search-index");
            buildMissingSite(p, staticDir, threads);
            // Not "is it there" but "can this build read it": a Lucene major-version upgrade and
            // an interrupted write both leave a directory that every query then throws on.
            if (!SearchIndexer.isUsableIndex(indexDir)) {
                BuildStages.reindexAll(p, false);
            }
        }

        // Bind the port and start serving FIRST, using whatever semantic vectors are already
        // cached. Building the whole corpus' embeddings (ensureSemanticVectors) can take many
        // minutes; running it before the bind kept the port closed long enough for the process
        // supervisor (quarkus AI workspace) to mark html-saurus Failed. start() is non-blocking
        // and the HttpServer serves on its own thread pool, so full-text search is available
        // immediately while this (main) thread refreshes the semantic vectors. The refreshed
        // vectors are read in when the refresh is done; after the first build they are cached, so
        // subsequent restarts bind and have semantic search ready quickly.
        SemanticIndex semanticIndex = SemanticIndex.load(projects, BuildStages.SEMANTIC_TOP_K);
        PortalServer server = new PortalServer(worksDir, projects, port, semanticIndex, threads, BasePath.current(), PortalNotice.fromEnvironment(), mcp);
        server.start();
        if (refreshInterval.isPositive()) server.refreshPeriodically(refreshInterval, vectorsAt);
        System.out.println("Portal serving on http://0.0.0.0:" + port
                + "  (full-text ready; refreshing semantic vectors...)");
        refreshSemanticVectors(server, projects, BuildStages::ensureSemanticVectors);
        System.out.println("Semantic vectors refresh complete.");
    }

    /**
     * The refresh of the semantic vectors that follows the start of the portal: the vectors it builds are
     * read in at once, so a portal whose projects are copied afresh at every start (and so never has
     * vectors from before) answers semantic questions without a restart.
     *
     * @param server        the running portal
     * @param projects      the projects it serves
     * @param ensureVectors builds the vectors that are missing or older than the search index
     */
    static void refreshSemanticVectors(PortalServer server, List<Path> projects,
                                       java.util.function.Consumer<List<Path>> ensureVectors) {
        ensureVectors.accept(projects);
        server.reloadSemanticIndex();
    }

}
