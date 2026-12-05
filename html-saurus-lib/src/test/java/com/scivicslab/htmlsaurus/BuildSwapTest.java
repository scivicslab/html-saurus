package com.scivicslab.htmlsaurus;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A site is built beside the one being served and put in place when it is complete, and one site
 * is built by one request at a time. The writing of the pages is replaced by a writer the test
 * holds, so that "while the build is running" is a state the test is in, not a race it hopes for.
 */
@DisplayName("Building a site beside the served one, one build at a time")
class BuildSwapTest {

    private static final Path FIXTURE = Path.of("src/test/fixtures/sample-site").toAbsolutePath();

    @TempDir
    Path tmp;

    private static void write(Path dir, String name, String text) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(name), text);
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Test
    @DisplayName("the old pages are readable while the new site is being written, and replaced when it is complete")
    void oldPagesReadableWhileBuilding() throws Exception {
        Path out = tmp.resolve("static-html");
        write(out, "old.html", "old");
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            CompletableFuture<Boolean> build = CompletableFuture.supplyAsync(() -> BuildStages.buildSerially(out, dir -> {
                write(dir, "new.html", "new");
                writing.countDown();
                assertTrue(await(release));
                return true;
            }), pool);
            assertTrue(await(writing), "the writer never started");

            assertEquals("old", Files.readString(out.resolve("old.html")), "the served site must not change during the build");
            assertFalse(Files.exists(out.resolve("new.html")), "half a new site must not be served");

            release.countDown();
            assertTrue(build.get(30, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pool.shutdown();
        }
        assertEquals("new", Files.readString(out.resolve("new.html")));
        assertFalse(Files.exists(out.resolve("old.html")), "the old site is gone once the new one is in place");
        assertFalse(Files.exists(BuildStages.stagingDir(out)), "no staging directory is left");
        assertFalse(Files.exists(out.resolveSibling("static-html.old")), "no retired directory is left");
    }

    @Test
    @DisplayName("a build that fails leaves the old site standing and no staging directory behind")
    void failedBuildKeepsOldSite() throws Exception {
        Path out = tmp.resolve("static-html");
        write(out, "old.html", "old");

        assertFalse(BuildStages.buildSerially(out, dir -> { write(dir, "half.html", "half"); return false; }));
        assertEquals("old", Files.readString(out.resolve("old.html")));
        assertFalse(Files.exists(out.resolve("half.html")));
        assertFalse(Files.exists(BuildStages.stagingDir(out)));

        assertFalse(BuildStages.buildSerially(out, dir -> { write(dir, "half.html", "half"); throw new IOException("disk full"); }));
        assertEquals("old", Files.readString(out.resolve("old.html")));
        assertFalse(Files.exists(BuildStages.stagingDir(out)));
    }

    @Test
    @DisplayName("a site that was never built is created by the first build")
    void firstBuildCreatesTheSite() throws Exception {
        Path out = tmp.resolve("fresh/static-html");
        Files.createDirectories(out.getParent());
        assertTrue(BuildStages.buildSerially(out, dir -> { write(dir, "a.html", "a"); return true; }));
        assertEquals("a", Files.readString(out.resolve("a.html")));
    }

    @Test
    @DisplayName("two builds of one site asked for at once run one after the other, and both succeed")
    void twoBuildsOfOneSiteNeverOverlap() throws Exception {
        Path out = tmp.resolve("static-html");
        AtomicInteger running = new AtomicInteger();
        AtomicInteger mostAtOnce = new AtomicInteger();
        CountDownLatch firstIn = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        BuildStages.SiteWriter writer = dir -> {
            int now = running.incrementAndGet();
            mostAtOnce.accumulateAndGet(now, Math::max);
            firstIn.countDown();
            await(releaseFirst);
            write(dir, "page.html", "built");
            running.decrementAndGet();
            return true;
        };
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            CompletableFuture<Boolean> first = CompletableFuture.supplyAsync(() -> BuildStages.buildSerially(out, writer), pool);
            assertTrue(await(firstIn));
            CompletableFuture<Boolean> second = CompletableFuture.supplyAsync(() -> BuildStages.buildSerially(out, writer), pool);
            Thread.sleep(300);   // long enough for the second to have started, were it not made to wait
            assertEquals(1, mostAtOnce.get(), "the second build started while the first was still writing");
            releaseFirst.countDown();
            assertTrue(first.get(30, TimeUnit.SECONDS));
            assertTrue(second.get(30, TimeUnit.SECONDS));
        } finally {
            releaseFirst.countDown();
            pool.shutdown();
        }
        assertEquals(1, mostAtOnce.get());
        assertEquals("built", Files.readString(out.resolve("page.html")));
    }

    @Test
    @DisplayName("builds of different sites do not wait for each other")
    void differentSitesBuildTogether() throws Exception {
        Path a = tmp.resolve("a/static-html");
        Path b = tmp.resolve("b/static-html");
        Files.createDirectories(a.getParent());
        Files.createDirectories(b.getParent());
        CountDownLatch bothIn = new CountDownLatch(2);
        BuildStages.SiteWriter writer = dir -> {
            bothIn.countDown();
            assertTrue(await(bothIn), "the other site's build never started: the sites are waiting for each other");
            write(dir, "p.html", "p");
            return true;
        };
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            CompletableFuture<Boolean> fa = CompletableFuture.supplyAsync(() -> BuildStages.buildSerially(a, writer), pool);
            CompletableFuture<Boolean> fb = CompletableFuture.supplyAsync(() -> BuildStages.buildSerially(b, writer), pool);
            assertTrue(fa.get(30, TimeUnit.SECONDS));
            assertTrue(fb.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdown();
        }
    }

    @Test
    @DisplayName("a real build through the swap is byte-for-byte what a direct build writes")
    void swapChangesNoByteOfTheSite() throws Exception {
        Path direct = tmp.resolve("direct/static-html");
        Path swapped = tmp.resolve("swapped/static-html");
        Files.createDirectories(direct.getParent());
        Files.createDirectories(swapped.getParent());
        String[] i18n = Projects.readI18nConfig(FIXTURE);
        String locale = i18n.length > 0 ? i18n[0] : null;
        new SiteBuilder(FIXTURE.resolve("docs"), direct, false, locale, locale,
                locale == null ? List.of() : List.of(locale)).build();
        assertTrue(BuildStages.build(FIXTURE.resolve("docs"), swapped, false));

        List<String> directFiles = relativeFiles(direct);
        assertFalse(directFiles.isEmpty());
        assertEquals(directFiles, relativeFiles(swapped));
        for (String rel : directFiles) {
            String a = withoutClock(Files.readString(direct.resolve(rel)));
            String b = withoutClock(Files.readString(swapped.resolve(rel)));
            int at = 0;
            while (at < Math.min(a.length(), b.length()) && a.charAt(at) == b.charAt(at)) at++;
            assertEquals(a, b, rel + " differs from index " + at + ": direct [" + a.substring(Math.max(0, at - 30), Math.min(a.length(), at + 40))
                    + "] swapped [" + b.substring(Math.max(0, at - 30), Math.min(b.length(), at + 40)) + "]");
        }
        assertFalse(Files.exists(BuildStages.stagingDir(swapped)));
    }

    /** The feeds carry the instant they were written; that is the one thing two builds of one source do not share. */
    private static String withoutClock(String text) {
        return text.replaceAll("\\d{4}-\\d\\d-\\d\\dT[\\d:.]+Z", "<instant>");
    }

    private static List<String> relativeFiles(Path root) throws IOException {
        try (Stream<Path> s = Files.walk(root)) {
            List<String> out = new ArrayList<>();
            s.filter(Files::isRegularFile).forEach(p -> out.add(root.relativize(p).toString()));
            out.sort(null);
            return out;
        }
    }

    @Test
    @DisplayName("the directory being built ignores itself in git, and the finished site carries no such file")
    void stagingIgnoresItselfUntilSwapped() throws Exception {
        Path out = tmp.resolve("static-html");
        write(out, "old.html", "old");
        boolean[] seen = new boolean[2];
        assertTrue(BuildStages.buildSerially(out, dir -> {
            Path ignore = dir.resolve(".gitignore");
            seen[0] = Files.exists(ignore) && Files.readString(ignore).strip().equals("*");
            write(dir, "new.html", "new");
            // a writer that empties its directory first, as SiteBuilder does, must not lose the file
            seen[1] = Files.exists(ignore);
            return true;
        }));
        assertTrue(seen[0], "the staging directory must hold a .gitignore of '*' while it is built");
        assertTrue(seen[1]);
        assertFalse(Files.exists(out.resolve(".gitignore")), "the served site must not carry the staging .gitignore");
        assertEquals("new", Files.readString(out.resolve("new.html")));
    }

    @Test
    @DisplayName("SiteBuilder empties its output directory first, but leaves the .gitignore the staging directory wears")
    void siteBuilderKeepsTheIgnoreFile() throws Exception {
        Path out = tmp.resolve("static-html.building");
        write(out, ".gitignore", "*\n");
        write(out, "stale.html", "stale");
        Files.createDirectories(out.resolve("stale-dir"));
        String[] i18n = Projects.readI18nConfig(FIXTURE);
        String locale = i18n.length > 0 ? i18n[0] : null;
        new SiteBuilder(FIXTURE.resolve("docs"), out, false, locale, locale,
                locale == null ? List.<String>of() : List.of(locale)).build();
        assertEquals("*\n", Files.readString(out.resolve(".gitignore")));
        assertFalse(Files.exists(out.resolve("stale.html")), "the old files are still removed");
        assertFalse(Files.exists(out.resolve("stale-dir")));
        try (Stream<Path> pages = Files.walk(out)) {
            assertTrue(pages.anyMatch(f -> f.getFileName().toString().equals("index.html")), "the site was written");
        }
    }

    @Test
    @DisplayName("git offers nothing from the staging directory while a site is being built")
    void gitSeesNothingOfTheStagingDirectory() throws Exception {
        Path repo = tmp.resolve("repo");
        Files.createDirectories(repo);
        Process init = new ProcessBuilder("git", "init", "-q", repo.toString()).redirectErrorStream(true).start();
        org.junit.jupiter.api.Assumptions.assumeTrue(init.waitFor() == 0, "git is not available");
        Path out = repo.resolve("static-html");
        write(repo, ".gitignore", "static-html/\n");
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            CompletableFuture<Boolean> build = CompletableFuture.supplyAsync(() -> BuildStages.buildSerially(out, dir -> {
                write(dir, "page.html", "p");
                writing.countDown();
                assertTrue(await(release));
                return true;
            }), pool);
            assertTrue(await(writing));
            Process st = new ProcessBuilder("git", "-C", repo.toString(), "status", "--porcelain", "-uall")
                    .redirectErrorStream(true).start();
            String listed = new String(st.getInputStream().readAllBytes());
            st.waitFor();
            assertFalse(listed.contains("static-html.building"), "git lists the staging directory:\n" + listed);
            release.countDown();
            assertTrue(build.get(30, TimeUnit.SECONDS));
        } finally {
            release.countDown();
            pool.shutdown();
        }
    }
}
