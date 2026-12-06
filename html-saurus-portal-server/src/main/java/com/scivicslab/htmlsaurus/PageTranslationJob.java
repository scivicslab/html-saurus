package com.scivicslab.htmlsaurus;

import com.scivicslab.jobregistry.Job;

import com.scivicslab.pojoactor.core.ActorRef;
import com.scivicslab.pojoactor.core.ActorSystem;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The work of translating one page: every block the browser sent, translated and kept in
 * {@link TranslationCache}.
 *
 * <p>Runs as a {@code JobRegistry.Work} on an actor of its own, like {@link PdfImportJob}, so
 * closing the tab does not stop it and the Batch Job list shows how far it has got. The browser
 * reads the result from the cache, not from this job: a block that was already cached costs
 * nothing, and a block translated here is there for the next page that contains the same text.
 *
 * <p>Blocks are started one after another through {@link BlockTranslator}. With
 * quarkus-gpu-broker that call holds while the queue has its limit of jobs outstanding, so the
 * page is paced by the queue ({@code GpuBrokerClient}) rather than sent all at once. A block that
 * fails is counted and the rest go on; the cache simply has no entry for it.
 */
class PageTranslationJob {

    /** One block of the page: its text and the language to translate it into. */
    record Block(String text, String lang) {}

    /** Starts translating one block. May block the caller to pace it; the {@link Pending} gives the translation,
     *  or fails when this block cannot be translated. */
    @FunctionalInterface
    interface BlockTranslator {
        Pending<String> translate(String text, String lang) throws Exception;
    }

    /**
     * Waits for one started block, then settles it. Its turns are {@code askNow}: each waiting block is on a virtual
     * thread of its own, outside the turn order, so the page keeps starting blocks while earlier ones are still out. It
     * holds only what it was given and changes none of it.
     */
    private static final class Settler {
        private static final Logger log = Logger.getLogger(Settler.class.getName());

        private final ActorRef<PageProgress> progress;
        private final Job<ImportOutcome> job;
        private final int total;

        Settler(ActorRef<PageProgress> progress, Job<ImportOutcome> job, int total) {
            this.progress = progress;
            this.job = job;
            this.total = total;
        }

        /** Blocks until the translation is in (or failed), settles the block in the progress, reports how far the page is. */
        PageProgress.Counts settle(String key, Pending<String> pending) {
            String translated = null;
            try {
                translated = pending.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.log(Level.WARNING, "Page translation: a block was interrupted", e);
            } catch (Exception e) {
                log.log(Level.WARNING, "Page translation: a block failed", e);
            }
            String settledText = translated;
            PageProgress.Counts counts = progress.ask(p -> p.settle(key, settledText)).join();
            job.progress(counts.finished(), total);
            return counts;
        }
    }

    private final List<Block> blocks;
    private final TranslationCache cache;
    private final BlockTranslator translator;
    private final ActorSystem system;

    PageTranslationJob(List<Block> blocks, TranslationCache cache, BlockTranslator translator, ActorSystem system) {
        this.blocks = blocks;
        this.cache = cache;
        this.translator = translator;
        this.system = system;
    }

    /**
     * Translates every block that is not cached yet.
     *
     * @param job the registry's handle on this run, used to report progress and to notice a stop
     * @throws Exception to fail the job; the registry records the message
     */
    void run(Job<ImportOutcome> job) throws Exception {
        int total = blocks.size();
        job.progress(0, total);
        job.result(ImportOutcome.NOTHING_YET);
        job.phase("Translating");

        String[] name = new String[1];
        ActorRef<PageProgress> progress = PageProgress.host(system, cache, total, name);
        String settlerName = "page-translation-settler-" + name[0];
        try {
            ActorRef<Settler> settler = system.actorOf(settlerName, new Settler(progress, job, total));
            // One settle message per started translation; the job ends when every one of them has been answered.
            List<CompletableFuture<PageProgress.Counts>> settled = new ArrayList<>();
            for (Block block : blocks) {
                if (job.isTerminal()) {
                    return;   // stop() got here first; what is already translated stays cached
                }
                String key = TranslationCache.key(block.text(), block.lang());
                PageProgress.Admission admission = progress.ask(p -> p.admit(key)).join();
                if (admission == PageProgress.Admission.TRANSLATE) {
                    // May hold the caller: the broker's queue paces the page here, outside the actor.
                    Pending<String> pending = translator.translate(block.text(), block.lang());
                    settled.add(settler.askNow(s -> s.settle(key, pending)));
                }
                job.progress(progress.ask(PageProgress::counts).join().finished(), total);
            }
            CompletableFuture.allOf(settled.toArray(new CompletableFuture[0])).join();
            PageProgress.Counts counts = progress.ask(PageProgress::counts).join();
            job.progress(counts.finished(), total);
            if (!job.isTerminal() && counts.complete()) {
                job.phase(counts.failed() == 0 ? "" : counts.failed() + " block(s) failed");
            }
        } finally {
            system.removeActor(settlerName);
            system.removeActor(name[0]);
        }
    }
}
