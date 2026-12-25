package com.scivicslab.htmlsaurus;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Lets one process at a time write one directory. Several portals serve the same projects, and the
 * periodic refresh ({@link ProjectRefresh}) is a process of its own; {@link ProjectBuildGate} orders the
 * builds inside one process only.
 *
 * <p>The lock is the operating system's, on a file under the temporary directory, so a process that dies
 * releases it. A build that a person asked for waits for another such build, but not for a refresh: it
 * ends the refresh, which goes on another time. A refresh waits for nobody: what somebody else is
 * building is being brought up to date already.</p>
 */
final class SiteLock {

    /** Why a refresh did not do its work: another process is doing it. */
    static final class Busy extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Busy(Path target) {
            super(target + " is being built by another process");
        }
    }

    /** Whether this process is a refresh. Set before the first build. */
    private static boolean refreshing = false;

    private SiteLock() {
    }

    /** Declares this process a refresh. */
    static void thisProcessIsARefresh() {
        refreshing = true;
    }

    /**
     * Runs {@code work} while this process alone may write {@code target}.
     *
     * @throws Busy when this process is a refresh and another one is writing {@code target}
     */
    static <R> R holding(String what, Path target, ProjectBuildGate.Work<R> work) throws Exception {
        Path file;
        FileChannel channel;
        try {
            file = fileFor(what + ":" + target.toAbsolutePath().normalize());
            channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        } catch (IOException e) {
            System.err.println("WARNING: no lock for " + target + ", so another process may write it too: " + e.getMessage());
            return work.run();
        }
        // Names the refresh that has the lock; there from before it has it until after, so that whoever finds the lock taken finds the name.
        Path refresh = file.resolveSibling(file.getFileName() + ".refresh");
        if (refreshing) Files.writeString(refresh, String.valueOf(ProcessHandle.current().pid()));
        try (channel; FileLock lock = acquire(channel, refresh)) {
            if (lock == null) throw new Busy(target);
            return work.run();
        } finally {
            if (refreshing) Files.deleteIfExists(refresh);
        }
    }

    /** The lock, or {@code null} when this process is a refresh and another process has it. */
    private static FileLock acquire(FileChannel channel, Path refresh) throws IOException {
        FileLock lock = channel.tryLock();
        if (lock != null || refreshing) return lock;
        if (Files.exists(refresh)) {
            try {
                endRefresh(Files.readString(refresh));
            } catch (NoSuchFileException e) {
                // It has just finished.
            }
        }
        return channel.lock();
    }

    /**
     * Ends the process {@code pid} names, when it is a refresh indeed: the number may have been used again
     * since. At once, without a word to it: with its priority it may not get to act on one for long. What
     * it leaves half done, the next build puts right.
     */
    private static void endRefresh(String pid) {
        if (!pid.matches("\\d+")) return;
        ProcessHandle.of(Long.parseLong(pid)).filter(ProjectRefresh::isRefresh).ifPresent(p -> {
            if (p.destroyForcibly()) System.out.println("Ended the periodic refresh (process " + pid + ") to build at once");
        });
    }

    /** The file whose lock stands for {@code key}; outside the projects, which are other people's repositories. */
    private static Path fileFor(String key) throws IOException {
        Path dir = Path.of(System.getProperty("java.io.tmpdir"), "html-saurus-" + System.getProperty("user.name"), "locks");
        Files.createDirectories(dir);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            return dir.resolve(HexFormat.of().formatHex(hash, 0, 16) + ".lock");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
