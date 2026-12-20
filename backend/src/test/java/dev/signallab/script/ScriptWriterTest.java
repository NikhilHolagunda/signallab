package dev.signallab.script;

import static org.assertj.core.api.Assertions.assertThat;

import dev.signallab.script.ScriptWriter.ScriptRequest;
import dev.signallab.script.ScriptWriter.ScriptSource;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScriptWriterTest {

    @Test
    void thinkingAndChatterBeforeTheScriptAreDropped() {
        String raw = "<think>plan the beats</think>\nHere you go:\nvoice: bm_george\n---\nscene: title\nsay: hi";

        assertThat(ScriptWriter.stripThinking(raw)).isEqualTo("voice: bm_george\n---\nscene: title\nsay: hi");
    }

    @Test
    void promptCarriesEveryIdeaAndTheAngle() {
        // Arrange
        ScriptRequest req = new ScriptRequest(
                "Docker tips",
                "total beginners",
                List.of(new ScriptSource(
                        "Volumes", "Keep data.", List.of("named volume"), List.of(), "docker volume create x", "")));

        // Act
        String prompt = ScriptWriter.prompt(req);

        // Assert
        assertThat(prompt)
                .contains("VIDEO TITLE: Docker tips")
                .contains("ANGLE OR AUDIENCE: total beginners")
                .contains("IDEA 1: Volumes")
                .contains("Key ideas: named volume")
                .contains("Code:\ndocker volume create x");
    }
}
