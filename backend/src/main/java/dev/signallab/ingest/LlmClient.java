package dev.signallab.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import dev.signallab.config.AppProperties;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Talks to whichever LLM is available, in this order: a local Ollama with the configured model
 * pulled, then Anthropic, then OpenAI (only when their API keys are set). Returns empty when none
 * is available or the call fails, so callers can fall back to a non-AI result.
 */
@Component
public class LlmClient {

    private static final Logger log = LoggerFactory.getLogger(LlmClient.class);

    /** The model's text answer and who wrote it. */
    public record LlmReply(String text, String provider, String model) {}

    private final AppProperties.Llm cfg;
    private final RestClient probe;
    private final RestClient http;

    public LlmClient(RestClient.Builder builder, AppProperties props) {
        this.cfg = props.llm();
        this.probe =
                builder.clone().requestFactory(factory(Duration.ofSeconds(4))).build();
        Duration timeout = cfg.timeout() == null ? Duration.ofMinutes(5) : cfg.timeout();
        this.http = builder.clone().requestFactory(factory(timeout)).build();
    }

    private static JdkClientHttpRequestFactory factory(Duration readTimeout) {
        HttpClient jdk = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(4))
                .build();
        JdkClientHttpRequestFactory f = new JdkClientHttpRequestFactory(jdk);
        f.setReadTimeout(readTimeout);
        return f;
    }

    /**
     * @param json ask for a JSON object (Ollama's format=json, OpenAI's json_object)
     */
    public Optional<LlmReply> complete(String system, String user, boolean json, double temperature) {
        String provider = pickProvider();
        if (provider == null) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(
                    switch (provider) {
                        case "ollama" -> ollama(system, user, json, temperature);
                        case "anthropic" -> anthropic(system, user);
                        default -> openai(system, user, json, temperature);
                    });
        } catch (RestClientException | IllegalStateException e) {
            log.warn("LLM call to {} failed: {}", provider, e.getMessage());
            return Optional.empty();
        }
    }

    String pickProvider() {
        String want = cfg.provider() == null ? "auto" : cfg.provider().toLowerCase(Locale.ROOT);
        boolean auto = want.equals("auto");
        if ((auto || want.equals("ollama")) && ollamaReady()) {
            return "ollama";
        }
        if ((auto || want.equals("anthropic")) && hasText(cfg.anthropicApiKey())) {
            return "anthropic";
        }
        if ((auto || want.equals("openai")) && hasText(cfg.openaiApiKey())) {
            return "openai";
        }
        return null;
    }

    private boolean ollamaReady() {
        if (!hasText(cfg.ollamaUrl())) {
            return false;
        }
        try {
            JsonNode tags =
                    probe.get().uri(cfg.ollamaUrl() + "/api/tags").retrieve().body(JsonNode.class);
            String base = cfg.ollamaModel().split(":")[0];
            for (JsonNode m : tags == null ? List.<JsonNode>of() : iterable(tags.path("models"))) {
                String name = m.path("model").asText(m.path("name").asText(""));
                if (name.equals(cfg.ollamaModel()) || name.split(":")[0].equals(base)) {
                    return true;
                }
            }
            log.info("Ollama is up but {} is not pulled (run: ollama pull {})", cfg.ollamaModel(), cfg.ollamaModel());
            return false;
        } catch (RestClientException e) {
            return false;
        }
    }

    private LlmReply ollama(String system, String user, boolean json, double temperature) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.ollamaModel());
        body.put("stream", false);
        if (json) {
            body.put("format", "json");
        }
        body.put("options", Map.of("temperature", temperature, "num_ctx", 8192));
        body.put("messages", messages(system, user));
        JsonNode res = http.post()
                .uri(cfg.ollamaUrl() + "/api/chat")
                .body(body)
                .retrieve()
                .body(JsonNode.class);
        return reply(
                res == null ? null : res.path("message").path("content").asText(null), "ollama", cfg.ollamaModel());
    }

    private LlmReply anthropic(String system, String user) {
        Map<String, Object> body = Map.of(
                "model",
                cfg.anthropicModel(),
                "max_tokens",
                4096,
                "system",
                system,
                "messages",
                List.of(Map.of("role", "user", "content", user)));
        JsonNode res = http.post()
                .uri("https://api.anthropic.com/v1/messages")
                .header("x-api-key", cfg.anthropicApiKey())
                .header("anthropic-version", "2023-06-01")
                .body(body)
                .retrieve()
                .body(JsonNode.class);
        StringBuilder text = new StringBuilder();
        for (JsonNode c : res == null ? List.<JsonNode>of() : iterable(res.path("content"))) {
            if ("text".equals(c.path("type").asText())) {
                text.append(c.path("text").asText());
            }
        }
        return reply(text.toString(), "anthropic", cfg.anthropicModel());
    }

    private LlmReply openai(String system, String user, boolean json, double temperature) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", cfg.openaiModel());
        body.put("temperature", temperature);
        if (json) {
            body.put("response_format", Map.of("type", "json_object"));
        }
        body.put("messages", messages(system, user));
        JsonNode res = http.post()
                .uri("https://api.openai.com/v1/chat/completions")
                .header("Authorization", "Bearer " + cfg.openaiApiKey())
                .body(body)
                .retrieve()
                .body(JsonNode.class);
        return reply(
                res == null
                        ? null
                        : res.path("choices")
                                .path(0)
                                .path("message")
                                .path("content")
                                .asText(null),
                "openai",
                cfg.openaiModel());
    }

    private static LlmReply reply(String text, String provider, String model) {
        if (text == null || text.isBlank()) {
            throw new IllegalStateException(provider + " returned an empty answer");
        }
        return new LlmReply(text, provider, model);
    }

    private static List<Map<String, String>> messages(String system, String user) {
        return List.of(Map.of("role", "system", "content", system), Map.of("role", "user", "content", user));
    }

    private static List<JsonNode> iterable(JsonNode array) {
        List<JsonNode> out = new ArrayList<>();
        array.forEach(out::add);
        return out;
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
