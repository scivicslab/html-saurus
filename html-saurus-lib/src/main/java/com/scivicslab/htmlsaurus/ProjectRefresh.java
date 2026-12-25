package com.scivicslab.htmlsaurus;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/**
 * Brings the projects of a works directory up to date in the background: what the {@value #COMMAND}
 * command does. It is a process of its own because an operating system gives priority to processes; the
 * portal starts it with the lowest there is. It rebuilds only what changed, one project after another,
 * with one thread, and gives way to a build a person asked for ({@link SiteLock}).
 */
public final class ProjectRefresh {

    /** The command that runs a refresh, by which a running one is also known. */
    public static final String COMMAND = "refresh";

    private ProjectRefresh() {
    }

    /** Whether {@code process} is a refresh. */
    static boolean isRefresh(ProcessHandle process) {
        return process.info().arguments().map(args -> List.of(args).contains(COMMAND)).orElse(false);
    }

    /**
     * Runs one refresh.
     *
     * @param vectors whether to refresh the embedding vectors, or else the indexes and the pages
     * @return {@code false} when another refresh of {@code worksDir} is running
     */
    public static boolean run(Path worksDir, boolean vectors) throws IOException {
        SiteLock.thisProcessIsARefresh();
        BuildStages.skipDiagrams(true);
        RefreshState state = new RefreshState(worksDir);
        List<Path> projects = Projects.findProjects(worksDir);
        return vectors
                ? state.running(RefreshState.Kind.VECTORS, () -> BuildStages.ensureSemanticVectors(projects))
                : state.running(RefreshState.Kind.PAGES, () -> refreshPages(projects));
    }

    /** The indexes first: they do not need the pages, and are what a search waits for. */
    private static void refreshPages(List<Path> projects) {
        for (Path project : projects) {
            attempt(project, () -> BuildStages.reindexChanged(project));
        }
        for (Path project : projects) {
            attempt(project, () -> BuildStages.buildChanged(project.resolve("docs"), project.resolve("static-html"), 1));
        }
    }

    /** One project that cannot be built does not keep the others from being. */
    private static void attempt(Path project, Runnable work) {
        try {
            work.run();
        } catch (SiteLock.Busy e) {
            System.out.println("  left out: " + e.getMessage());
        } catch (RuntimeException e) {
            System.err.println("Refresh of " + project.getFileName() + " failed: " + e);
        }
    }
}
