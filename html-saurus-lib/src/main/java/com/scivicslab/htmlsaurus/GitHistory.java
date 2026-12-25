package com.scivicslab.htmlsaurus;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Reads facts about files from git's history, and answers {@code null} when git cannot tell. */
final class GitHistory {

    /** How long git gets to answer for one file. */
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    private GitHistory() {
    }

    /**
     * Runs {@code git log -1} for {@code file} with the given format options.
     *
     * @param file          the file; git runs in its directory
     * @param formatOptions the options that choose what to print, for example {@code --format=%aI}
     * @return git's one line, or {@code null} when the file is not tracked, is outside a repository, has no directory,
     *         git is not installed, git fails, or git does not answer in time. Git's error text is never returned.
     */
    static String lastCommit(Path file, String... formatOptions) {
        try {
            List<String> command = new ArrayList<>(List.of("git", "log", "-1"));
            command.addAll(List.of(formatOptions));
            command.add("--");
            command.add(file.toAbsolutePath().toString());
            ExternalProcess.Result r = ExternalProcess.run(command, file.toAbsolutePath().getParent(), TIMEOUT);
            String out = r.output().trim();
            return r.succeeded() && !out.isEmpty() ? out : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    /** The commit {@code directory}'s repository is at, or an empty text when there is none. */
    static String head(Path directory) {
        String out = git(directory, "rev-parse", "HEAD");
        return out == null ? "" : out.trim();
    }

    /**
     * The files under {@code directory} that differ between two commits, relative to it, or {@code null}
     * when git cannot say. Two equal commits, and no repository in both cases, differ in nothing.
     */
    static Set<String> changedBetween(Path directory, String from, String to) {
        if (from.equals(to)) return Set.of();
        if (from.isEmpty() || to.isEmpty()) return null;
        String out = git(directory, "diff", "--name-only", "--no-renames", "-z", "--relative", from, to);
        if (out == null) return null;
        Set<String> files = new HashSet<>(List.of(out.split("\0")));
        files.remove("");
        return files;
    }

    /** What git printed when run in {@code directory}, or {@code null} when it failed. */
    private static String git(Path directory, String... arguments) {
        try {
            List<String> command = new ArrayList<>(List.of("git"));
            command.addAll(List.of(arguments));
            ExternalProcess.Result r = ExternalProcess.run(command, directory.toAbsolutePath(), TIMEOUT);
            return r.succeeded() ? r.output() : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (IOException e) {
            return null;
        }
    }
}
