package dev.signallab.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import dev.signallab.config.AppProperties;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class LlmClientTest {

    private static LlmClient client(String provider, String anthropicKey, String openaiKey) {
        // A blank Ollama URL means "no local model", so no network call is made.
        AppProperties.Llm llm = new AppProperties.Llm(
                provider,
                "",
                "llama3.1:8b",
                anthropicKey,
                "claude-haiku-5-5",
                openaiKey,
                "gpt-4o-mini",
                Duration.ofSeconds(5),
                "qwen3-vl:4b",
                Duration.ofMinutes(1));
        AppProperties props = new AppProperties(null, null, null, null, llm, null, null, null);
        return new LlmClient(RestClient.builder(), props);
    }

    @Test
    void autoPicksTheFirstProviderThatIsConfigured() {
        assertThat(client("auto", "", "").pickProvider()).isNull();
        assertThat(client("auto", "", "sk-test").pickProvider()).isEqualTo("openai");
        assertThat(client("auto", "key", "sk-test").pickProvider()).isEqualTo("anthropic");
    }

    @Test
    void aForcedProviderWithoutItsKeyMeansNoLlm() {
        assertThat(client("openai", "key", "").pickProvider()).isNull();
        assertThat(client("ANTHROPIC", "key", "").pickProvider()).isEqualTo("anthropic");
    }

    @Test
    void noLlmMeansAnEmptyAnswerNotAnError() {
        assertThat(client("auto", "", "").complete("system", "user", true, 0.2)).isEmpty();
    }
}
