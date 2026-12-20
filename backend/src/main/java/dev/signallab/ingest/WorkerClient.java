package dev.signallab.ingest;

import dev.signallab.config.AppProperties;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Calls the media worker's {@code POST /transcribe} (yt-dlp + faster-whisper, or pasted text). */
@Component
public class WorkerClient {

    /** The worker's answer. {@code ok=false} comes with a stable {@code error.code} for the UI. */
    public record Transcription(
            boolean ok,
            ErrorInfo error,
            String title,
            String caption,
            String uploader,
            Double duration,
            String thumbnail,
            String language,
            String transcript,
            Boolean noSpeech,
            List<Segment> segments,
            List<Frame> frames,
            VideoInfo video) {

        public List<Segment> segmentsOrEmpty() {
            return segments == null ? List.of() : segments;
        }

        public List<Frame> framesOrEmpty() {
            return frames == null ? List.of() : frames;
        }
    }

    public record ErrorInfo(String code, String message, String detail) {}

    /** A piece of speech with its start and end in seconds. */
    public record Segment(double start, double end, String text) {}

    /**
     * A picture from the video.
     *
     * @param image base64 JPEG for the vision model (~512 px wide)
     * @param thumb base64 JPEG for the UI (~240 px wide)
     */
    public record Frame(double t, String image, String thumb) {}

    /** @param shape vertical, horizontal or square; {@code cuts} counts the scene changes */
    public record VideoInfo(Integer width, Integer height, String shape, Integer cuts) {}

    record TranscribeRequest(String url, String text, String title) {}

    private final RestClient http;

    public WorkerClient(RestClient.Builder builder, AppProperties props) {
        HttpClient jdk = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdk);
        // Whisper on a CPU can take many minutes for a long video; the sweeper is the backstop.
        Duration timeout = props.ingest().timeout() == null
                ? Duration.ofMinutes(20)
                : props.ingest().timeout();
        factory.setReadTimeout(timeout);
        RestClient.Builder b =
                builder.clone().requestFactory(factory).baseUrl(props.worker().url());
        if (props.worker().token() != null && !props.worker().token().isBlank()) {
            b.defaultHeader("X-Worker-Token", props.worker().token());
        }
        this.http = b.build();
    }

    /** Throws {@link org.springframework.web.client.RestClientException} if the worker is unreachable. */
    public Transcription transcribe(String url, String text, String title) {
        return http.post()
                .uri("/transcribe")
                .body(new TranscribeRequest(url, text, title))
                .retrieve()
                .body(Transcription.class);
    }
}
