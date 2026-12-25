package com.scivicslab.htmlsaurus;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/**
 * Stage A of the embedding-based related-docs feature: builds, per project, the
 * document-vector cache used at serve time by {@link SemanticIndex}.
 *
 * <p>Mirrors the per-project layout of the Lucene {@code search-index/}: each
 * project gets its own {@code search-embedding/vectors.bin} holding one pooled,
 * L2-normalized vector per document. The neural network (multilingual-e5-large)
 * is NOT run in-process — each document's text is sent over HTTP to the shared
 * embedding server (see {@link EmbeddingClient}). Each document is split into
 * ~512-token chunks, every chunk is embedded, and the chunk vectors are
 * mean-pooled into one document vector.
 *
 * <p>The expensive embedding work is cached per project and only redone when a
 * project's Markdown has changed. The text comes from the Markdown, read as the
 * full-text index reads it ({@link SearchIndexer#texts}), so neither has to wait
 * for the other. Cross-project
 * nearest-neighbour computation is cheap (cosine only) and is done in memory at
 * serve time by {@link SemanticIndex}, so there is no global, easily-stale
 * neighbours file.
 */
final class SemanticIndexer {

    private static final Logger logger = Logger.getLogger(SemanticIndexer.class.getName());

    /** Approximate characters per chunk; ~512 e5 tokens for mixed JA/EN text. */
    static final int CHUNK_CHARS = 1000;
    /** Length of the stored summary snippet shown under each related result. */
    static final int SUMMARY_CHARS = 250;

    /** Sub-directory (under a project dir) holding the vector cache. */
    static final String EMBED_DIR = "search-embedding";
    /** Vector cache file name within {@link #EMBED_DIR}. */
    static final String VECTORS_FILE = "vectors.bin";
    /** File beside {@link #VECTORS_FILE} that states what the vectors were made from; see {@link #isStale}. */
    static final String STATE_FILE = "source-state";
    /** The state of vectors that lack a document whose embedding failed: no state of the Markdown equals it. */
    private static final String INCOMPLETE = "incomplete";
    /** Documents sent at the same time; the broker spreads them over the embedding servers it has. */
    static final int PARALLEL_DOCUMENTS = 6;
    private static final int MAGIC = 0x53454d56;   // "SEMV"
    private static final int VERSION = 3;   // v2: docId+srcPath; v3: embed description (not body) when present

    private SemanticIndexer() {}

    /** One document with its (project-relative) path, title, locale, summary, and pooled vector. */
    record DocVec(String path, String title, String locale, String summary, String docId, String srcPath, float[] vec) {}

    /**
     * Ensures every project's {@code search-embedding/vectors.bin} is present and
     * made from the Markdown as it is now; (re)builds the stale ones.
     *
     * @param projectDirs Docusaurus project root directories
     * @param embed       client for the shared embedding server
     * @param progress    told which project and which document is being worked on
     */
    static void ensureVectors(List<Path> projectDirs, EmbeddingClient embed, BuildStages.VectorProgress progress) {
        for (int i = 0; i < projectDirs.size(); i++) {
            Path projectDir = projectDirs.get(i);
            int number = i + 1;
            progress.at(number, projectDir, 0, 0);
            try {
                BuildStages.inTurn("vectors", projectDir.resolve(EMBED_DIR), () -> {
                    List<SearchIndexer> sources = BuildStages.indexers(projectDir, false);
                    // Taken before the files are read: one that changes meanwhile leaves the vectors out of date.
                    String state = sourceState(sources);
                    if (isStale(projectDir, sources, state)) buildProjectVectors(projectDir, sources, state, embed,
                            (done, total) -> progress.at(number, projectDir, done, total));
                    return null;
                });
            } catch (Exception e) {
                logger.warning("SemanticIndexer: vector build failed for "
                        + projectDir.getFileName() + ": " + e.getMessage());
            }
        }
    }

    /** What a project's vectors are made from: every document of every locale. */
    private static String sourceState(List<SearchIndexer> sources) throws IOException {
        StringBuilder all = new StringBuilder();
        for (SearchIndexer source : sources) {
            all.append(source.localeName()).append(' ').append(source.documentState()).append('\n');
        }
        return SearchIndexer.digest(all.toString());
    }

    /**
     * True if the vector cache is missing, of an outdated VERSION, incomplete, or made from other
     * Markdown than {@code state}. Vectors written before the state was recorded are taken as made
     * from the Markdown when no document is newer than they are.
     */
    private static boolean isStale(Path projectDir, List<SearchIndexer> sources, String state) throws IOException {
        Path vectors = projectDir.resolve(EMBED_DIR).resolve(VECTORS_FILE);
        if (!Files.exists(vectors) || !isCurrentVersion(vectors)) {
            return true;
        }
        Path recorded = vectors.resolveSibling(STATE_FILE);
        if (Files.exists(recorded)) {
            return !Files.readString(recorded).equals(state);
        }
        long vecTime = Files.getLastModifiedTime(vectors).toMillis();
        for (SearchIndexer source : sources) {
            if (source.newestDocument() > vecTime) return true;
        }
        return false;
    }

    /** Reads only the cache header and returns whether it matches the current MAGIC and VERSION. */
    private static boolean isCurrentVersion(Path vectors) {
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(Files.newInputStream(vectors)))) {
            return in.readInt() == MAGIC && in.readInt() == VERSION;
        } catch (IOException e) {
            return false;
        }
    }

    /** Told how many of a project's documents have been handled, out of how many. */
    private interface DocumentCount {
        void at(int done, int total);
    }

    /** Embeds all documents of one project and writes its {@code vectors.bin}. */
    private static void buildProjectVectors(Path projectDir, List<SearchIndexer> sources, String state,
                                            EmbeddingClient embed, DocumentCount count) throws IOException {
        List<RawDoc> raw = collect(sources);
        if (raw.isEmpty()) {
            return;   // no documents in this project
        }
        List<float[]> vecs = embedAll(raw, embed, count);
        List<DocVec> docs = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            RawDoc d = raw.get(i);
            if (vecs.get(i) == null) continue;
            // The displayed summary uses the same description (or a body snippet when absent).
            String summary = d.hasDescription() ? d.description() : summarize(d.body());
            docs.add(new DocVec(d.path(), d.title(), d.locale(), summary, d.docId(), d.srcPath(), vecs.get(i)));
        }
        int failed = raw.size() - docs.size();
        if (docs.isEmpty()) {
            // Every embedding failed (likely the server is down): do NOT write an empty
            // file, so the cache stays "stale" and is retried on the next run.
            logger.warning("SemanticIndexer: " + projectDir.getFileName()
                    + " produced no vectors (all " + raw.size() + " embeddings failed); not written");
            return;
        }
        Path file = projectDir.resolve(EMBED_DIR).resolve(VECTORS_FILE);
        writeVectors(file, docs);
        Files.writeString(file.resolveSibling(STATE_FILE), failed == 0 ? state : INCOMPLETE);
        String wrote = "SemanticIndexer: " + projectDir.getFileName() + " wrote " + docs.size() + " vectors";
        if (failed == 0) logger.info(wrote);
        else logger.warning(wrote + "; " + failed + " failed and will be tried again by the next run");
    }

    /** What is embedded and shown of one document. */
    private record RawDoc(String path, String title, String body, String locale, String description,
                          String docId, String srcPath) {
        boolean hasDescription() {
            return !description.isBlank();
        }

        /**
         * (v') The authored frontmatter description when present — a short, single-shot, sharp vector that
         * fits the embedding model's input limit and does not blur the topic by mean-pooling many body
         * chunks. The body, chunked and mean-pooled, only when there is no description.
         */
        String embedded() {
            return hasDescription() ? description : body;
        }
    }

    /** The documents of every locale that have any text. */
    private static List<RawDoc> collect(List<SearchIndexer> sources) throws IOException {
        List<RawDoc> docs = new ArrayList<>();
        for (SearchIndexer source : sources) {
            for (SearchIndexer.Text t : source.texts()) {
                if (t.plainText().isBlank()) continue;
                docs.add(new RawDoc(t.href(), t.title(), t.plainText(), source.localeName(), t.description(),
                        t.docId(), t.file().toAbsolutePath().toString()));
            }
        }
        return docs;
    }

    /** Embeds the documents, {@link #PARALLEL_DOCUMENTS} at a time; {@code null} in the place of one that failed. */
    private static List<float[]> embedAll(List<RawDoc> docs, EmbeddingClient embed, DocumentCount count) {
        ActorSystem system = new ActorSystem("embedding", 1);
        try {
            Dispatch dispatch = new Dispatch(docs, count);
            ActorRef<Dispatch> self = system.actorOf("dispatch", dispatch);
            count.at(0, docs.size());
            for (int i = 0; i < Math.min(PARALLEL_DOCUMENTS, docs.size()); i++) {
                ActorRef<EmbeddingClient> sender = system.actorOf("sender-" + i, embed);
                self.tell(d -> d.giveNext(self, sender));
            }
            return dispatch.finished.join();
        } finally {
            system.terminate();
        }
    }

    /** The actor that hands the documents out, a new one to each sender that has finished its last, and keeps the vectors. */
    private static final class Dispatch {
        private final List<RawDoc> docs;
        private final DocumentCount count;
        private final float[][] vectors;
        private final CompletableFuture<List<float[]>> finished = new CompletableFuture<>();
        private int next = 0;
        private int handled = 0;

        Dispatch(List<RawDoc> docs, DocumentCount count) {
            this.docs = docs;
            this.count = count;
            this.vectors = new float[docs.size()][];
        }

        void giveNext(ActorRef<Dispatch> self, ActorRef<EmbeddingClient> sender) {
            if (next == docs.size()) return;
            int number = next++;
            String text = docs.get(number).embedded();
            sender.tell(client -> {
                float[] vector = null;
                try {
                    vector = embedDocument(text, client);
                } catch (RuntimeException e) {
                    logger.warning("SemanticIndexer: " + docs.get(number).srcPath() + ": " + e);
                } finally {
                    float[] result = vector;
                    self.tell(d -> {
                        d.handled(number, result);
                        d.giveNext(self, sender);
                    });
                }
            });
        }

        private void handled(int number, float[] vector) {
            vectors[number] = vector;
            handled++;
            try {
                count.at(handled, docs.size());
            } catch (RuntimeException e) {
                logger.warning("SemanticIndexer: progress not reported: " + e);
            }
            if (handled == docs.size()) finished.complete(java.util.Arrays.asList(vectors));
        }
    }

    /**
     * Embeds one document: split its text into chunks, embed all chunks in one
     * request, and mean-pool the chunk vectors into a single L2-normalized vector.
     *
     * @return the pooled document vector, or {@code null} if embedding failed
     */
    private static float[] embedDocument(String body, EmbeddingClient embed) {
        List<String> chunks = chunk(body);
        if (chunks.isEmpty()) {
            return null;
        }
        List<float[]> vecs = embed.embedBatch(chunks);
        if (vecs == null || vecs.isEmpty()) {
            return null;
        }
        return meanPool(vecs);
    }

    /** Splits text into ~{@link #CHUNK_CHARS}-character chunks on whitespace boundaries. */
    static List<String> chunk(String text) {
        List<String> chunks = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return chunks;
        }
        String t = text.strip();
        int n = t.length();
        int start = 0;
        while (start < n) {
            int end = Math.min(start + CHUNK_CHARS, n);
            if (end < n) {
                int ws = t.lastIndexOf(' ', end);
                if (ws > start + CHUNK_CHARS / 2) {
                    end = ws;
                }
            }
            String piece = t.substring(start, end).strip();
            if (!piece.isEmpty()) {
                chunks.add(piece);
            }
            start = end;
        }
        return chunks;
    }

    /** Mean-pools L2-normalized chunk vectors and re-normalizes to unit length. */
    static float[] meanPool(List<float[]> vecs) {
        if (vecs == null || vecs.isEmpty()) {
            return null;
        }
        int dim = vecs.get(0).length;
        double[] acc = new double[dim];
        for (float[] v : vecs) {
            if (v.length != dim) {
                return null;
            }
            for (int i = 0; i < dim; i++) {
                acc[i] += v[i];
            }
        }
        double norm = 0;
        for (int i = 0; i < dim; i++) {
            acc[i] /= vecs.size();
            norm += acc[i] * acc[i];
        }
        norm = Math.sqrt(norm);
        if (norm == 0) {
            norm = 1;
        }
        float[] out = new float[dim];
        for (int i = 0; i < dim; i++) {
            out[i] = (float) (acc[i] / norm);
        }
        return out;
    }

    /** First {@link #SUMMARY_CHARS} characters of the body, ellipsized. */
    private static String summarize(String body) {
        String b = body.strip();
        return b.length() > SUMMARY_CHARS ? b.substring(0, SUMMARY_CHARS) + "…" : b;
    }

    // ---- Binary vector cache I/O --------------------------------

    /** Writes the document vectors of one project to {@code file} (creating parents). */
    static void writeVectors(Path file, List<DocVec> docs) throws IOException {
        Files.createDirectories(file.getParent());
        int dim = docs.isEmpty() ? 0 : docs.get(0).vec().length;
        // Put in place whole: a portal may read the file at any moment, and a refresh may be ended at any moment.
        Path whole = file.resolveSibling(file.getFileName() + ".tmp");
        try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(Files.newOutputStream(whole)))) {
            out.writeInt(MAGIC);
            out.writeInt(VERSION);
            out.writeInt(dim);
            out.writeInt(docs.size());
            for (DocVec d : docs) {
                out.writeUTF(d.path());
                out.writeUTF(d.title());
                out.writeUTF(d.locale());
                out.writeUTF(d.summary());
                out.writeUTF(d.docId());
                out.writeUTF(d.srcPath());
                for (float f : d.vec()) {
                    out.writeFloat(f);
                }
            }
        }
        Files.move(whole, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Reads a project's vector cache, or returns {@code null} if the file is
     * missing or not a valid cache (wrong magic/version).
     */
    static List<DocVec> readVectors(Path file) {
        if (!Files.exists(file)) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != MAGIC || in.readInt() != VERSION) {
                logger.warning("SemanticIndexer: bad vector cache header in " + file);
                return null;
            }
            int dim = in.readInt();
            int count = in.readInt();
            List<DocVec> docs = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                String path = in.readUTF();
                String title = in.readUTF();
                String locale = in.readUTF();
                String summary = in.readUTF();
                String docId = in.readUTF();
                String srcPath = in.readUTF();
                float[] v = new float[dim];
                for (int j = 0; j < dim; j++) {
                    v[j] = in.readFloat();
                }
                docs.add(new DocVec(path, title, locale, summary, docId, srcPath, v));
            }
            return docs;
        } catch (IOException e) {
            logger.warning("SemanticIndexer: cannot read vector cache " + file + ": " + e.getMessage());
            return null;
        }
    }
}
