package com.scivicslab.htmlsaurus;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the pages of one locale were made from: the state of every source file at the last build, kept
 * in the site's own directory as {@link #FILE}. The next build compares it with the files as they are
 * and writes only what differs ({@link SiteBuilder#update}).
 *
 * <p>Paths are relative to {@code docs/} (sources) or to the site's directory (outputs) and use
 * {@code /}. The maps keep the order of the paths, so two builds of one state give one record.</p>
 *
 * @param fingerprint what every page depends on; another value means that every page is out of date
 * @param head        the commit the repository was at, or empty when there is none
 * @param assets      every file that is not a document, by path
 * @param docs        every document, by path
 * @param unfinished  outputs an interrupted update may have left in any state; empty after a complete one
 */
record BuildRecord(String fingerprint, String head, Map<String, Stamp> assets, Map<String, Doc> docs,
                   Set<String> unfinished) {

    static final String FILE = ".build-record";

    /** Raised when the layout below changes; a record of another version is no record. */
    private static final int VERSION = 1;

    /** Size and modification time (nanoseconds) of a file. */
    record Stamp(long size, long modified) {}

    /**
     * One document.
     *
     * @param base     the page's directory in the site
     * @param homepage whether it declares {@code slug: /}
     * @param siblings the files beside it that are copied into the page's directory
     * @param info     its entry in the feeds, or null when the site has none
     */
    record Doc(Stamp stamp, String base, boolean homepage, List<String> siblings, SiteBuilder.PageInfo info) {}

    /** What an output is made of. {@link #PAGE} and {@link #HOMEPAGE} are rendered, {@link #COPY} is copied. */
    enum Kind { COPY, PAGE, HOMEPAGE }

    /** The source an output is made from, and that source's state. */
    record Output(Kind kind, String source, Stamp stamp) {}

    /** Every file of the site that is made from one source file, and that source. */
    Map<String, Output> outputs() {
        Map<String, Output> out = new LinkedHashMap<>();
        assets.forEach((path, stamp) -> out.put(SiteBuilder.cleanRelPath(path), new Output(Kind.COPY, path, stamp)));
        docs.forEach((path, doc) -> out.put(doc.base() + "/index.html", new Output(Kind.PAGE, path, doc.stamp())));
        docs.forEach((path, doc) -> {
            for (String name : doc.siblings()) {
                String source = directoryOf(path) + name;
                out.putIfAbsent(doc.base() + "/" + name, new Output(Kind.COPY, source, stampOf(source)));
            }
        });
        String homepage = homepage();
        if (homepage != null) {
            out.put("index.html", new Output(Kind.HOMEPAGE, homepage, docs.get(homepage).stamp()));
            // The page is written at the root as well, so the files beside it are needed there too.
            String dir = directoryOf(homepage);
            assets.forEach((path, stamp) -> {
                if (directoryOf(path).equals(dir)) {
                    out.put(path.substring(dir.length()), new Output(Kind.COPY, path, stamp));
                }
            });
        }
        return out;
    }

    /** The document shown at the site's root, or null when the root redirects to the first page. */
    String homepage() {
        for (Map.Entry<String, Doc> e : docs.entrySet()) {
            if (e.getValue().homepage()) return e.getKey();
        }
        return null;
    }

    private Stamp stampOf(String path) {
        Doc doc = docs.get(path);
        return doc != null ? doc.stamp() : assets.get(path);
    }

    /** The directory part of a path, with its trailing slash; empty for a file at the top. */
    static String directoryOf(String path) {
        return path.substring(0, path.lastIndexOf('/') + 1);
    }

    /** The same record, saying that {@code outputs} are being written. */
    BuildRecord withUnfinished(Set<String> outputs) {
        return new BuildRecord(fingerprint, head, assets, docs, outputs);
    }

    /** The record in {@code siteDir}, or null when there is none that this version can read. */
    static BuildRecord load(Path siteDir) {
        Path file = siteDir.resolve(FILE);
        if (!Files.isRegularFile(file)) return null;
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != VERSION) return null;
            String fingerprint = in.readUTF();
            String head = in.readUTF();
            Map<String, Stamp> assets = new LinkedHashMap<>();
            for (int n = in.readInt(); n > 0; n--) assets.put(in.readUTF(), readStamp(in));
            Map<String, Doc> docs = new LinkedHashMap<>();
            for (int n = in.readInt(); n > 0; n--) {
                String path = in.readUTF();
                Stamp stamp = readStamp(in);
                String base = in.readUTF();
                boolean homepage = in.readBoolean();
                List<String> siblings = new ArrayList<>();
                for (int s = in.readInt(); s > 0; s--) siblings.add(in.readUTF());
                SiteBuilder.PageInfo info = !in.readBoolean() ? null
                        : new SiteBuilder.PageInfo(readText(in), readText(in), readText(in), readText(in));
                docs.put(path, new Doc(stamp, base, homepage, List.copyOf(siblings), info));
            }
            Set<String> unfinished = new HashSet<>();
            for (int n = in.readInt(); n > 0; n--) unfinished.add(in.readUTF());
            return new BuildRecord(fingerprint, head, assets, docs, unfinished);
        } catch (IOException | RuntimeException e) {
            return null;   // a damaged record is no record: every page is built again
        }
    }

    void save(Path siteDir) throws IOException {
        Path temp = siteDir.resolve(FILE + ".tmp");
        try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
            out.writeInt(VERSION);
            out.writeUTF(fingerprint);
            out.writeUTF(head);
            out.writeInt(assets.size());
            for (Map.Entry<String, Stamp> e : assets.entrySet()) {
                out.writeUTF(e.getKey());
                writeStamp(out, e.getValue());
            }
            out.writeInt(docs.size());
            for (Map.Entry<String, Doc> e : docs.entrySet()) {
                Doc doc = e.getValue();
                out.writeUTF(e.getKey());
                writeStamp(out, doc.stamp());
                out.writeUTF(doc.base());
                out.writeBoolean(doc.homepage());
                out.writeInt(doc.siblings().size());
                for (String name : doc.siblings()) out.writeUTF(name);
                out.writeBoolean(doc.info() != null);
                if (doc.info() != null) {
                    writeText(out, doc.info().title());
                    writeText(out, doc.info().absoluteUrl());
                    writeText(out, doc.info().summary());
                    writeText(out, doc.info().isoDate());
                }
            }
            out.writeInt(unfinished.size());
            for (String path : unfinished) out.writeUTF(path);
        }
        Files.move(temp, siteDir.resolve(FILE), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static Stamp readStamp(DataInputStream in) throws IOException {
        return new Stamp(in.readLong(), in.readLong());
    }

    private static void writeStamp(DataOutputStream out, Stamp stamp) throws IOException {
        out.writeLong(stamp.size());
        out.writeLong(stamp.modified());
    }

    /** A text that may be null. A title is author's text, so its length is not held to writeUTF's limit. */
    private static String readText(DataInputStream in) throws IOException {
        int length = in.readInt();
        return length < 0 ? null : new String(in.readNBytes(length), java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void writeText(DataOutputStream out, String text) throws IOException {
        if (text == null) {
            out.writeInt(-1);
            return;
        }
        byte[] bytes = text.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.write(bytes);
    }
}
