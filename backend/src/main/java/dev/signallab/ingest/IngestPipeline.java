package dev.signallab.ingest;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.signallab.common.ApiException;
import dev.signallab.embedding.EmbeddingClient;
import dev.signallab.ingest.LlmClient.LlmReply;
import dev.signallab.ingest.WorkerClient.Transcription;
import dev.signallab.reel.IngestCallbackService;
import dev.signallab.reel.IngestResult;
import dev.signallab.reel.IngestResult.ErrorInfo;
import dev.signallab.reel.IngestResult.Extraction;
import dev.signallab.reel.VideoBreakdown;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

/**
 * Turns a video link or pasted text into notes, in the background:
 * transcribe + pictures (media worker) -> what the pictures show (vision model) -> notes (LLM, or
 * keyword fallback) -> video breakdown -> embedding (worker) -> store.
 *
 * <p>The result goes through {@link IngestCallbackService#complete} with the job's one-time
 * token, so a job the timeout sweeper already failed can't be overwritten by a late finish.
 */
@Component
public class IngestPipeline implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(IngestPipeline.class);

    private final WorkerClient worker;
    private final LlmClient llm;
    private final VideoAnalyst analyst;
    private final EmbeddingClient embeddings;
    private final IngestCallbackService results;
    private final ObjectMapper mapper;
    private final ExecutorService jobs = Executors.newVirtualThreadPerTaskExecutor();

    public IngestPipeline(
            WorkerClient worker,
            LlmClient llm,
            VideoAnalyst analyst,
            EmbeddingClient embeddings,
            IngestCallbackService results,
            ObjectMapper mapper) {
        this.worker = worker;
        this.llm = llm;
        this.analyst = analyst;
        this.embeddings = embeddings;
        this.results = results;
        this.mapper = mapper;
    }

    /** Starts processing a video link in the background. */
    public void startIngest(UUID reelId, String url, String token) {
        jobs.submit(() -> finish(reelId, token, run(url, null, null)));
    }

    /** Starts processing pasted text in the background (no download, no Whisper). */
    public void startTextIngest(UUID reelId, String text, String title, String token) {
        jobs.submit(() -> finish(reelId, token, run(null, text, title)));
    }

    IngestResult run(String url, String text, String title) {
        Transcription tr;
        try {
            tr = worker.transcribe(url, text, title);
        } catch (RestClientException e) {
            log.warn("Media worker unreachable: {}", e.getMessage());
            return failed(
                    "worker_unavailable", "The media worker could not be reached. Is it running?", e.getMessage());
        }
        if (tr == null || !tr.ok()) {
            WorkerClient.ErrorInfo err = tr == null ? null : tr.error();
            return err == null
                    ? failed("worker_failed", "The media worker failed.", null)
                    : failed(err.code(), err.message(), err.detail());
        }

        List<VideoAnalyst.Look> looks = analyst.look(tr);
        String prompt =
                ExtractionParser.prompt(tr.title(), tr.caption(), tr.transcript(), VideoAnalyst.screenText(looks));
        Optional<LlmReply> reply = llm.complete(ExtractionParser.SYSTEM, prompt, true, 0.2);
        Extraction notes = null;
        if (reply.isPresent()) {
            try {
                notes = ExtractionParser.parse(mapper, reply.get().text());
            } catch (IllegalArgumentException e) {
                log.warn("Couldn't read the {} answer as notes: {}", reply.get().provider(), e.getMessage());
            }
        }
        boolean degraded = notes == null;
        if (degraded) {
            notes = ExtractionParser.heuristic(tr.title(), tr.caption(), tr.transcript());
        }

        VideoBreakdown breakdown = null;
        if (url != null) {
            try {
                breakdown = analyst.describe(tr, looks);
            } catch (RuntimeException e) {
                log.warn("Couldn't build the video breakdown: {}", e.getMessage());
            }
        }

        float[] vector;
        try {
            vector = embeddings.embed(ExtractionParser.embedText(notes));
        } catch (ApiException e) {
            return failed("embedding_failed", "The embedding worker failed.", e.getMessage());
        }

        return new IngestResult(
                "done",
                null,
                degraded ? "heuristic" : reply.get().provider(),
                degraded ? null : reply.get().model(),
                degraded,
                tr.title(),
                tr.caption(),
                tr.uploader(),
                tr.duration(),
                tr.language(),
                tr.transcript(),
                tr.noSpeech(),
                tr.thumbnail(),
                notes,
                vector,
                "all-MiniLM-L6-v2",
                breakdown);
    }

    private void finish(UUID reelId, String token, IngestResult result) {
        try {
            results.complete(reelId, token, result);
        } catch (RuntimeException e) {
            // Deleted meanwhile, or the sweeper already failed it (token cleared): nothing to do.
            log.info("Dropped the result for {}: {}", reelId, e.getMessage());
        }
    }

    private static IngestResult failed(String code, String message, String detail) {
        return new IngestResult(
                "failed",
                new ErrorInfo(
                        code, message, detail == null ? null : detail.substring(0, Math.min(500, detail.length()))),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    @Override
    public void destroy() {
        jobs.shutdownNow();
    }
}
