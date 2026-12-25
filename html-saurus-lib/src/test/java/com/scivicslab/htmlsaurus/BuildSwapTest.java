package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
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

    private ActorSystem system;

    @BeforeEach
    void open() {
        system = new ActorSystem("build-swap-test", 4);
    }

    @AfterEach
    void close() {
        system.terminate();
    }

    /** A build asked for as one actor's work on the managed pool. */
    private CompletableFuture<Boolean> build(Path out, BuildStages.SiteWriter writer) {
        return system.actorOf("build-" + System.nanoTime(), new Object())
                .ask(o -> BuildStages.buildSerially(out, writer), system.getManagedThreadPool());
    }

    @Test
    @DisplayName("the old pages are readable while the new site is being written, and replaced when it is complete")
    void oldPagesReadableWhileBuilding() throws Exception {
        Path out = tmp.resolve("static-html");
        write(out, "old.html", "old");
        Hold writing = new Hold();
        Hold release = new Hold();
        try {
            CompletableFuture<Boolean> build = build(out, dir -> {
                write(dir, "new.html", "new");
                writing.open();
                assertTrue(release.await());
                return true;
            });
            assertTrue(writing.await(), "the writer never started");

            assertEquals("old", Files.readString(out.resolve("old.html")), "the served site must not change during the build");
            assertFalse(Files.exists(out.resolve("new.html")), "half a new site must not be served");

            release.open();
            assertTrue(build.get(30, TimeUnit.SECONDS));
        } finally {
            release.open();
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
        // How many writers are inside at once is kept by an actor, so that no counter is shared between threads.
        var meter = system.actorOf("meter", new Meter());
        Hold firstIn = new Hold();
        Hold releaseFirst = new Hold();
        BuildStages.SiteWriter writer = dir -> {
            meter.tell(Meter::enter).join();
            firstIn.open();
            releaseFirst.await();
            write(dir, "page.html", "built");
            meter.tell(Meter::leave).join();
            return true;
        };
        try {
            CompletableFuture<Boolean> first = build(out, writer);
            assertTrue(firstIn.await());
            CompletableFuture<Boolean> second = build(out, writer);
            Waits.pause(300);   // long enough for the second to have started, were it not made to wait
            assertEquals(1, (int) meter.ask(Meter::most).join(), "the second build started while the first was still writing");
            releaseFirst.open();
            assertTrue(first.get(30, TimeUnit.SECONDS));
            assertTrue(second.get(30, TimeUnit.SECONDS));
        } finally {
            releaseFirst.open();
        }
        assertEquals(1, (int) meter.ask(Meter::most).join());
        assertEquals("built", Files.readString(out.resolve("page.html")));
    }

    @Test
    @DisplayName("builds of different sites do not wait for each other")
    void differentSitesBuildTogether() throws Exception {
        Path a = tmp.resolve("a/static-html");
        Path b = tmp.resolve("b/static-html");
        Files.createDirectories(a.getParent());
        Files.createDirectories(b.getParent());
        Hold aIn = new Hold();
        Hold bIn = new Hold();
        BuildStages.SiteWriter writerA = dir -> {
            aIn.open();
            assertTrue(bIn.await(), "the other site's build never started: the sites are waiting for each other");
            write(dir, "p.html", "p");
            return true;
        };
        BuildStages.SiteWriter writerB = dir -> {
            bIn.open();
            assertTrue(aIn.await(), "the other site's build never started: the sites are waiting for each other");
            write(dir, "p.html", "p");
            return true;
        };
        CompletableFuture<Boolean> fa = build(a, writerA);
        CompletableFuture<Boolean> fb = build(b, writerB);
        assertTrue(fa.get(30, TimeUnit.SECONDS));
        assertTrue(fb.get(30, TimeUnit.SECONDS));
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
        return text.replaceAll("\\d{4}-\\d\\d-\\d\\dT[\\d:.]+Z", "<instant>")
                .replaceAll("<(lastBuildDate|pubDate)>[^<]*", "<$1>");
    }

    private static List<String> relativeFiles(Path root) throws IOException {
        try (Stream<Path> s = Files.walk(root)) {
            List<String> out = new ArrayList<>();
            // The record of the build is not part of the site, and states where it was built.
            s.filter(p -> Files.isRegularFile(p) && !p.endsWith(BuildRecord.FILE)).forEach(p -> out.add(root.relativize(p).toString()));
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
        org.junit.jupiter.api.Assumptions.assumeTrue(init.onExit().get(60, TimeUnit.SECONDS).exitValue() == 0, "git is not available");
        Path out = repo.resolve("static-html");
        write(repo, ".gitignore", "static-html/\n");
        Hold writing = new Hold();
        Hold release = new Hold();
        try {
            CompletableFuture<Boolean> build = build(out, dir -> {
                write(dir, "page.html", "p");
                writing.open();
                assertTrue(release.await());
                return true;
            });
            assertTrue(writing.await());
            Process st = new ProcessBuilder("git", "-C", repo.toString(), "status", "--porcelain", "-uall")
                    .redirectErrorStream(true).start();
            String listed = new String(st.getInputStream().readAllBytes());
            st.onExit().get(60, TimeUnit.SECONDS);
            assertFalse(listed.contains("static-html.building"), "git lists the staging directory:\n" + listed);
            release.open();
            assertTrue(build.get(30, TimeUnit.SECONDS));
        } finally {
            release.open();
        }
    }
}
