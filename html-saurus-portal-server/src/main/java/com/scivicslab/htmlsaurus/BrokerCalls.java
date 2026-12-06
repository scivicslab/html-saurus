package com.scivicslab.htmlsaurus;

import com.scivicslab.gpubroker.client.GpuBrokerClient;
import com.scivicslab.gpubroker.client.JobResult;
import com.scivicslab.gpubroker.client.Priority;

import java.util.concurrent.CompletableFuture;

/**
 * The one place where {@code gpu-broker-client}'s completion callback becomes a {@link CompletableFuture}.
 *
 * <p>{@link GpuBrokerClient#submit} reports a job's end only by calling back (on its tracker actor). Every caller in this
 * program wants to continue from that end, so the callback completes one future here and the callers compose on it:
 * {@code thenApply} for a value, {@code join()} where a thread of a Job must hold. No caller creates a future of its own
 * for a broker job.</p>
 */
final class BrokerCalls {

    private BrokerCalls() {
    }

    /**
     * Submits one request, holding the caller while the queue is full (the client's flow control), and returns the result
     * of the job when it ends.
     *
     * @return the job's result, whatever its status; completes exceptionally when the submission itself fails
     */
    static CompletableFuture<JobResult> submit(GpuBrokerClient client, String queueName, byte[] body,
                                               String contentType, Priority priority) {
        CompletableFuture<JobResult> ended = new CompletableFuture<>();
        try {
            client.submit(queueName, body, contentType, priority, ended::complete);
        } catch (RuntimeException e) {
            ended.completeExceptionally(e);
        }
        return ended;
    }
}
