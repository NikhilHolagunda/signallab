package dev.signallab.script;

import static org.assertj.core.api.Assertions.assertThat;

import dev.signallab.script.ScriptWriter.ScriptSource;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScriptFormatTest {

    private static final String VALID = """
            voice: bm_george
            speed: 1.0

            ---
            scene: title
            heading: Docker volumes
            say: Your database vanished? Here is why.

            ---
            scene: end
            heading: Thanks for watching
            - Use a named volume
            say: That's it. Thanks for watching.
            """;

    @Test
    void validDraftIsKept() {
        // Act
        String cleaned = ScriptFormat.clean(VALID);

        // Assert
        assertThat(cleaned).isEqualTo(VALID);
    }

    @Test
    void codeFencesAreStrippedAndMissingSettingsAreAdded() {
        // Arrange
        String raw = "```text\n" + VALID.substring(VALID.indexOf("---")) + "```\n";

        // Act
        String cleaned = ScriptFormat.clean(raw);

        // Assert
        assertThat(cleaned).startsWith(ScriptFormat.HEADER + "---\nscene: title");
        assertThat(cleaned).doesNotContain("```");
    }

    @Test
    void draftsThatBreakTheFormatAreRejected() {
        assertThat(ScriptFormat.clean(null)).isNull();
        assertThat(ScriptFormat.clean("Sure! Here is your script about Docker."))
                .isNull();
        assertThat(ScriptFormat.clean(VALID.replace("scene: end", "scene: explosion")))
                .isNull();
        assertThat(ScriptFormat.clean(VALID.replace("say: That's it. Thanks for watching.", "")))
                .isNull();
        assertThat(ScriptFormat.clean("voice: bm_george\n---\nscene: title\nsay: Only one beat."))
                .isNull();
    }

    @Test
    void fallbackIsAlwaysAValidScript() {
        // Arrange
        ScriptSource docker = new ScriptSource(
                "Docker volumes\nexplained",
                "Containers lose data on restart. Named volumes keep it. Use them for Postgres.",
                List.of("named volume", "bind mount"),
                List.of(),
                "docker volume create pgdata\ndocker run -v pgdata:/var/lib/postgresql/data postgres",
                "");
        ScriptSource empty = ScriptFormat.safe(new ScriptSource("Empty idea", null, null, null, null, null));

        // Act
        String script = ScriptFormat.fallback("Two quick tips", List.of(docker, empty));

        // Assert
        assertThat(ScriptFormat.clean(script)).isEqualTo(script);
        assertThat(script)
                .contains("heading: Two quick tips")
                .contains("heading: Docker volumes explained")
                .contains("- named volume")
                .contains("say: Containers lose data on restart. Named volumes keep it.")
                .contains("code: docker volume create pgdata\n  docker run")
                .contains("say: Next up: Empty idea.")
                .contains("scene: end");
    }

    @Test
    void downloadFileNameIsASafeSlug() {
        assertThat(ScriptController.fileName("Docker: volumes & you!")).isEqualTo("docker-volumes-you.txt");
        assertThat(ScriptController.fileName("???")).isEqualTo("video-script.txt");
    }
}
