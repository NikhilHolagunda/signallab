package dev.signallab.ingest;

import dev.signallab.config.AppProperties;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * Kicks off the n8n "SignalLab · Ingest reel" workflow via its webhook. The workflow responds
 * immediately and later POSTs the result to {@code callbackUrl} with {@code X-Ingest-Token}.
 */
@Component
public class N8nClient {

    private final RestClient http;
    private final RestClient scriptHttp;
    private final AppProperties props;

    public N8nClient(RestClient.Builder builder, AppProperties props) {
        this.http = builder.clone().build();
        this.props = props;
        // A local LLM can take minutes to write a script, so this call gets its own read timeout.
        HttpClient jdk = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdk);
        Duration timeout = props.ingest().scriptTimeout();
        factory.setReadTimeout(timeout == null ? Duration.ofMinutes(5) : timeout);
        this.scriptHttp = builder.clone().requestFactory(factory).build();
    }

    /** One saved idea, as the script writer sees it. */
    public record ScriptSource(
            String title, String summary, List<String> concepts, List<String> steps, String code, String transcript) {}

    public record ScriptRequest(String title, String angle, List<ScriptSource> sources) {}

    /** What the "Write video script" workflow answers. {@code script} is null when no LLM was available. */
    public record ScriptDraft(String script, String provider, String model) {}

    /**
     * Asks the n8n "SignalLab · Write video script" workflow for a draft and waits for it.
     * Throws {@link org.springframework.web.client.RestClientException} if n8n is unreachable or times out.
     */
    public ScriptDraft writeScript(ScriptRequest request) {
        return scriptHttp
                .post()
                .uri(props.ingest().scriptWebhookUrl())
                .body(request)
                .retrieve()
                .body(ScriptDraft.class);
    }

    public record IngestRequest(
            UUID reelId, String url, String text, String title, String callbackUrl, String callbackToken) {}

    /** Throws {@link org.springframework.web.client.RestClientException} if n8n is unreachable. */
    public void startIngest(UUID reelId, String url, String callbackToken) {
        send(new IngestRequest(reelId, url, null, null, callbackUrl(reelId), callbackToken));
    }

    /** Same workflow for pasted text: the worker skips the download + Whisper step. */
    public void startTextIngest(UUID reelId, String text, String title, String callbackToken) {
        send(new IngestRequest(reelId, null, text, title, callbackUrl(reelId), callbackToken));
    }

    private String callbackUrl(UUID reelId) {
        return props.ingest().callbackBaseUrl().replaceAll("/+$", "") + "/api/reels/" + reelId + "/ingested";
    }

    private void send(IngestRequest request) {
        http.post().uri(props.ingest().n8nWebhookUrl()).body(request).retrieve().toBodilessEntity();
    }
}
