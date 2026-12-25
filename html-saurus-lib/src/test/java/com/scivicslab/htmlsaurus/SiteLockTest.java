package com.scivicslab.htmlsaurus;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Two processes that build one site: a build waits for another build, and ends a refresh. */
@Timeout(60)
class SiteLockTest {

    @TempDir
    Path dir;

    /** Another process: holds the lock of {@code args[0]} for {@code args[1]} milliseconds. */
    static final class Holder {
        public static void main(String[] args) throws Exception {
            if (List.of(args).contains(ProjectRefresh.COMMAND)) SiteLock.thisProcessIsARefresh();
            SiteLock.holding("html", Path.of(args[0]), () -> {
                Files.createFile(Path.of(args[0] + ".held"));
                Thread.sleep(Long.parseLong(args[1]));
                Files.createFile(Path.of(args[0] + ".finished"));
                return null;
            });
        }
    }

    private static List<String> command(Path site, String... more) {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                "-cp", System.getProperty("java.class.path"), Holder.class.getName(), site.toString()));
        command.addAll(List.of(more));
        return command;
    }

    private Process holder(Path site, String... more) throws Exception {
        Process process = new ProcessBuilder(command(site, more)).inheritIO().start();
        while (!Files.exists(Path.of(site + ".held"))) {
            assertTrue(process.isAlive(), "the other process holds the lock");
            Thread.sleep(20);
        }
        return process;
    }

    @Test
    void aBuildEndsTheRefreshOfTheSameSite() throws Exception {
        Path site = dir.resolve("site");
        Process refresh = holder(site, "50000", ProjectRefresh.COMMAND);
        assertEquals("built", SiteLock.holding("html", site, () -> "built"));
        assertNotEquals(0, refresh.waitFor());
        assertFalse(Files.exists(Path.of(site + ".finished")));
    }

    @Test
    void aBuildLeavesTheRefreshOfAnotherSiteAlone() throws Exception {
        Process refresh = holder(dir.resolve("site"), "3000", ProjectRefresh.COMMAND);
        SiteLock.holding("html", dir.resolve("other"), () -> null);
        assertEquals(0, refresh.waitFor());
    }

    @Test
    void aRefreshLeavesOutWhatIsBeingBuilt() throws Exception {
        Path site = dir.resolve("site");
        SiteLock.holding("html", site, () -> {
            Process refresh = new ProcessBuilder(command(site, "0", ProjectRefresh.COMMAND)).start();
            assertNotEquals(0, refresh.waitFor());
            assertTrue(new String(refresh.getErrorStream().readAllBytes()).contains("being built by another process"));
            return null;
        });
        assertFalse(Files.exists(Path.of(site + ".held")));
    }

    @Test
    void aBuildWaitsForABuild() throws Exception {
        Path site = dir.resolve("site");
        Process build = holder(site, "2000");
        assertTrue(SiteLock.holding("html", site, () -> Files.exists(Path.of(site + ".finished"))));
        assertEquals(0, build.waitFor());
    }
}
