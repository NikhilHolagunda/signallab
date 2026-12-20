package dev.signallab.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.signallab.common.ApiException;
import dev.signallab.config.AppProperties;
import dev.signallab.embedding.EmbeddingClient;
import dev.signallab.ingest.LlmClient.LlmReply;
import dev.signallab.ingest.WorkerClient.ErrorInfo;
import dev.signallab.ingest.WorkerClient.Transcription;
import dev.signallab.reel.IngestCallbackService;
import dev.signallab.reel.IngestResult;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

class IngestPipelineTest {

    private final WorkerClient worker = mock(WorkerClient.class);
    private final LlmClient llm = mock(LlmClient.class);
    private final EmbeddingClient embeddings = mock(EmbeddingClient.class);
    private final VideoAnalyst analyst = new VideoAnalyst(llm, new ObjectMapper(), PROPS);
    private final IngestPipeline pipeline =
            new IngestPipeline(worker, llm, analyst, embeddings, mock(IngestCallbackService.class), new ObjectMapper());

    private static final String URL = "https://youtu.be/dQw4w9WgXcQ";
    private static final AppProperties PROPS = new AppProperties(null, null, null, null, null, null, null, null);

    private static Transcription spoken(String transcript) {
        return new Transcription(
                true, null, "Docker tip", "", "dev", 31.0, null, "en", transcript, false, null, null, null);
    }

    @Test
    void notesFromTheLlmAreStoredWithTheEmbedding() {
        // Arrange
        when(worker.transcribe(URL, null, null)).thenReturn(spoken("Use named volumes for Postgres data."));
        when(llm.complete(anyString(), anyString(), eq(true), anyDouble()))
                .thenReturn(Optional.of(new LlmReply(
                        "{\"title\":\"Docker volumes\",\"summary\":\"Keep data.\",\"topics\":[\"docker\"]}",
                        "ollama",
                        "llama3.1:8b")));
        when(embeddings.embed(anyString())).thenReturn(new float[384]);

        // Act
        IngestResult r = pipeline.run(URL, null, null);

        // Assert
        assertThat(r.status()).isEqualTo("done");
        assertThat(r.provider()).isEqualTo("ollama");
        assertThat(r.degraded()).isFalse();
        assertThat(r.extraction().title()).isEqualTo("Docker volumes");
        assertThat(r.embedding()).hasSize(384);
        assertThat(r.uploader()).isEqualTo("dev");
    }

    @Test
    void withoutAnLlmTheNotesAreKeywordBasedAndFlagged() {
        // Arrange
        when(worker.transcribe(null, "Docker volumes keep Postgres data safe.", "Volumes"))
                .thenReturn(spoken("Docker volumes keep Postgres data safe."));
        when(llm.complete(anyString(), anyString(), anyBoolean(), anyDouble())).thenReturn(Optional.empty());
        when(embeddings.embed(anyString())).thenReturn(new float[384]);

        // Act
        IngestResult r = pipeline.run(null, "Docker volumes keep Postgres data safe.", "Volumes");

        // Assert
        assertThat(r.status()).isEqualTo("done");
        assertThat(r.provider()).isEqualTo("heuristic");
        assertThat(r.degraded()).isTrue();
        assertThat(r.extraction().concepts()).isNotEmpty();
    }

    @Test
    void workerErrorsBecomeFailedResultsWithTheirCode() {
        // Arrange
        when(worker.transcribe(URL, null, null))
                .thenReturn(new Transcription(
                        false,
                        new ErrorInfo("private_or_login_required", "Set cookies", "login"),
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
                        null));

        // Act
        IngestResult r = pipeline.run(URL, null, null);

        // Assert
        assertThat(r.status()).isEqualTo("failed");
        assertThat(r.error().code()).isEqualTo("private_or_login_required");
    }

    @Test
    void unreachableWorkerOrEmbedderFailsCleanly() {
        // Arrange
        when(worker.transcribe(URL, null, null)).thenThrow(new ResourceAccessException("Connection refused"));

        // Act + Assert
        assertThat(pipeline.run(URL, null, null).error().code()).isEqualTo("worker_unavailable");

        // Arrange
        when(worker.transcribe(null, "text", null)).thenReturn(spoken("Docker volumes keep data."));
        when(llm.complete(anyString(), anyString(), anyBoolean(), anyDouble())).thenReturn(Optional.empty());
        when(embeddings.embed(anyString())).thenThrow(ApiException.unavailable("embedding_unavailable", "down"));

        // Act + Assert
        assertThat(pipeline.run(null, "text", null).error().code()).isEqualTo("embedding_failed");
    }

    @Test
    void aVideoLinkAlsoGetsABreakdownButPastedTextDoesNot() {
        // Arrange
        Transcription withPictures = new Transcription(
                true,
                null,
                "Docker tip",
                "",
                "dev",
                31.0,
                null,
                "en",
                "Use named volumes.",
                false,
                List.of(new WorkerClient.Segment(0, 3, "Use named volumes.")),
                List.of(new WorkerClient.Frame(0, "img", "thumb")),
                new WorkerClient.VideoInfo(720, 1280, "vertical", 3));
        when(worker.transcribe(URL, null, null)).thenReturn(withPictures);
        when(worker.transcribe(null, "Use named volumes.", null)).thenReturn(spoken("Use named volumes."));
        when(llm.complete(anyString(), anyString(), anyBoolean(), anyDouble())).thenReturn(Optional.empty());
        when(embeddings.embed(anyString())).thenReturn(new float[384]);

        // Act
        IngestResult link = pipeline.run(URL, null, null);
        IngestResult text = pipeline.run(null, "Use named volumes.", null);

        // Assert
        assertThat(link.breakdown()).isNotNull();
        assertThat(link.breakdown().format()).isEqualTo("Vertical short, 31 s");
        assertThat(link.breakdown().scenes()).hasSize(1);
        assertThat(text.breakdown()).isNull();
    }
}
