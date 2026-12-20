package dev.signallab.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.signallab.config.AppProperties;
import dev.signallab.ingest.LlmClient.LlmReply;
import dev.signallab.ingest.VideoAnalyst.Look;
import dev.signallab.ingest.WorkerClient.Frame;
import dev.signallab.ingest.WorkerClient.Segment;
import dev.signallab.ingest.WorkerClient.Transcription;
import dev.signallab.ingest.WorkerClient.VideoInfo;
import dev.signallab.reel.VideoBreakdown;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class VideoAnalystTest {

    private final LlmClient llm = mock(LlmClient.class);
    private final VideoAnalyst analyst = new VideoAnalyst(
            llm, new ObjectMapper(), new AppProperties(null, null, null, null, null, null, null, null));

    private static Transcription video() {
        return new Transcription(
                true,
                null,
                "Docker in 30s",
                "",
                "dev",
                30.0,
                null,
                "en",
                "Stop losing your data. Use a named volume. Done.",
                false,
                List.of(
                        new Segment(0, 2, "Stop losing your data."),
                        new Segment(11, 14, "Use a named volume."),
                        new Segment(25, 27, "Done.")),
                List.of(new Frame(0, "img0", "th0"), new Frame(10, "img1", "th1"), new Frame(20, "img2", "th2")),
                new VideoInfo(720, 1280, "vertical", 6));
    }

    @Test
    void eachPictureIsDescribedAndGetsTheSpeechUntilTheNextOne() {
        // Arrange
        when(llm.canLook()).thenReturn(true);
        when(llm.look(anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(new LlmReply(
                        "<think>hmm</think>{\"shows\":\"A terminal\",\"onScreenText\":\"docker volume create\","
                                + "\"style\":\"screen recording, zoom cuts\"}",
                        "ollama",
                        "qwen3-vl:4b")));

        // Act
        List<Look> looks = analyst.look(video());
        var scenes = VideoAnalyst.scenes(looks, video().segmentsOrEmpty());

        // Assert
        assertThat(looks).hasSize(3);
        assertThat(looks.getFirst().onScreenText()).isEqualTo("docker volume create");
        assertThat(scenes.get(0).said()).isEqualTo("Stop losing your data.");
        assertThat(scenes.get(1).said()).isEqualTo("Use a named volume.");
        assertThat(scenes.get(1).shows()).isEqualTo("A terminal Style: screen recording, zoom cuts");
        assertThat(scenes.get(2).thumb()).isEqualTo("th2");
        assertThat(VideoAnalyst.screenText(looks))
                .contains("0:10: A terminal Text on screen: \"docker volume create\"");
    }

    @Test
    void theBreakdownCombinesTheModelsAnswerWithMeasuredFormatAndPace() {
        // Arrange
        when(llm.canLook()).thenReturn(true);
        when(llm.look(anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(new LlmReply("{\"shows\":\"A terminal\"}", "ollama", "qwen3-vl:4b")));
        when(llm.complete(anyString(), anyString(), eq(true), anyDouble()))
                .thenReturn(Optional.of(new LlmReply(
                        "{\"videoType\":\"screen-recording tutorial\",\"animationStyle\":\"zoom cuts\","
                                + "\"makeYourOwn\":[\"Record your terminal\"]}",
                        "ollama",
                        "llama3.1:8b")));
        Transcription tr = video();

        // Act
        VideoBreakdown b = analyst.describe(tr, analyst.look(tr));

        // Assert
        assertThat(b.videoType()).isEqualTo("screen-recording tutorial");
        assertThat(b.animationStyle()).isEqualTo("zoom cuts");
        assertThat(b.format()).isEqualTo("Vertical short, 30 s");
        assertThat(b.pace()).isEqualTo("Fast (about 12 scene changes a minute)");
        assertThat(b.makeYourOwn()).containsExactly("Record your terminal");
        assertThat(b.visualsChecked()).isTrue();
        assertThat(b.visionModel()).isEqualTo("qwen3-vl:4b");
        assertThat(b.writtenBy()).isEqualTo("ollama (llama3.1:8b)");
        assertThat(b.scenes()).hasSize(3);
    }

    @Test
    void withoutAnyModelTheBreakdownStillHasTheMeasuredFacts() {
        // Arrange
        when(llm.canLook()).thenReturn(false);
        when(llm.complete(anyString(), anyString(), anyBoolean(), anyDouble())).thenReturn(Optional.empty());
        Transcription tr = video();

        // Act
        VideoBreakdown b = analyst.describe(tr, analyst.look(tr));

        // Assert
        verify(llm, never()).look(anyString(), anyString(), anyString());
        assertThat(b.visualsChecked()).isFalse();
        assertThat(b.animationStyle()).isEqualTo("not checked");
        assertThat(b.writtenBy()).isEqualTo("heuristic");
        assertThat(b.hook()).isEqualTo("Stop losing your data.");
        assertThat(b.scenes()).extracting(VideoBreakdown.Scene::thumb).containsExactly("th0", "th1", "th2");
        assertThat(b.makeYourOwn()).isNotEmpty();
    }

    @Test
    void paceAndFormatWords() {
        assertThat(VideoAnalyst.pace(0, 60)).startsWith("Slow");
        assertThat(VideoAnalyst.pace(25, 60)).startsWith("Very fast");
        assertThat(VideoAnalyst.format("horizontal", 600)).isEqualTo("Horizontal video, 10 min 0 s");
        assertThat(VideoAnalyst.seconds(75)).isEqualTo("1:15");
    }
}
