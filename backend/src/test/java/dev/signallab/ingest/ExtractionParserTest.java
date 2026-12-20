package dev.signallab.ingest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.signallab.reel.IngestResult.Extraction;
import org.junit.jupiter.api.Test;

class ExtractionParserTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void readsJsonWrappedInChatterFencesAndTrailingCommas() {
        // Arrange
        String raw = """
                Sure! Here are the notes:
                ```json
                {"title": "Docker volumes", "summary": "Keep data.",
                 "concepts": ["named volume", {"name": "bind mount", "explanation": "host folder"}],
                 "codeSnippets": [{"code": "docker volume create pgdata"}],
                 "steps": ["create", "mount"],
                 "links": [{"url": "https://docs.docker.com", "label": "docs"}, "not-a-link"],
                 "topics": "Docker, #Postgres,",}
                ```""";

        // Act
        Extraction e = ExtractionParser.parse(mapper, raw);

        // Assert
        assertThat(e.title()).isEqualTo("Docker volumes");
        assertThat(e.concepts()).extracting(c -> c.name()).containsExactly("named volume", "bind mount");
        assertThat(e.codeSnippets().getFirst().language()).isEqualTo("text");
        assertThat(e.links()).hasSize(1);
        assertThat(e.topics()).containsExactly("docker", "postgres");
    }

    @Test
    void answerWithoutJsonIsRejected() {
        assertThatThrownBy(() -> ExtractionParser.parse(mapper, "I can't help with that."))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void heuristicNotesUseKeywordsHashtagsAndLinks() {
        // Act
        Extraction e = ExtractionParser.heuristic(
                null,
                "Postgres tip #docker #postgres",
                "Docker volumes keep Postgres data. Volumes survive restarts. See https://docs.docker.com now.");

        // Assert
        assertThat(e.title()).isEqualTo("Postgres tip #docker #postgres Docker volumes keep Postgres data.");
        assertThat(e.topics()).containsExactly("docker", "postgres");
        assertThat(e.concepts()).extracting(c -> c.name()).contains("postgres", "volumes");
        assertThat(e.links()).extracting(l -> l.url()).containsExactly("https://docs.docker.com");
        assertThat(ExtractionParser.embedText(e)).contains("postgres");
    }
}
