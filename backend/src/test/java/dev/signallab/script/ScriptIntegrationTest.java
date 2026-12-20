package dev.signallab.script;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.signallab.IntegrationTest;
import dev.signallab.ingest.N8nClient.ScriptDraft;
import dev.signallab.ingest.N8nClient.ScriptRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;

/** Saved ideas -> "Make video script" -> edit -> download, with n8n mocked at its client. */
class ScriptIntegrationTest extends IntegrationTest {

    private static final String DRAFT = """
            voice: bm_george
            speed: 1.0

            ---
            scene: title
            heading: Stop losing your database
            say: Your Postgres data vanished after a restart? Here is the fix.

            ---
            scene: end
            heading: Thanks for watching
            say: Use a named volume. Thanks for watching.
            """;

    /** Submits a reel and completes it through the n8n callback, as the workflow would. */
    private String doneIdea(Session s, String code, String title) throws Exception {
        String body = mvc.perform(post("/api/reels")
                        .header("Authorization", s.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                                json.writeValueAsString(Map.of("url", "https://www.instagram.com/reel/" + code + "/"))))
                .andExpect(status().isAccepted())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String id = json.readTree(body).get("id").asText();
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(n8n).startIngest(eq(UUID.fromString(id)), anyString(), token.capture());

        Map<String, Object> ext = new LinkedHashMap<>();
        ext.put("title", title);
        ext.put("summary", "Named volumes keep data when containers restart. Use them for Postgres.");
        ext.put("concepts", List.of(Map.of("name", "named volume", "explanation", "storage Docker manages")));
        ext.put("codeSnippets", List.of(Map.of("language", "bash", "code", "docker volume create pgdata")));
        ext.put("steps", List.of("create a volume"));
        ext.put("links", List.of());
        ext.put("topics", List.of("docker"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "done");
        result.put("provider", "ollama");
        result.put("transcript", "Stop losing your database when Docker restarts.");
        result.put("extraction", ext);
        result.put("embedding", unit(5));
        mvc.perform(post("/api/reels/{id}/ingested", id)
                        .header("X-Ingest-Token", token.getValue())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(result)))
                .andExpect(status().isNoContent());
        return id;
    }

    private String createScript(Session s, Object request) throws Exception {
        String body = mvc.perform(post("/api/scripts")
                        .header("Authorization", s.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        return json.readTree(body).get("id").asText();
    }

    @Test
    void writesAScriptFromTheLlmDraftThenEditsDownloadsAndDeletesIt() throws Exception {
        when(n8n.writeScript(any())).thenReturn(new ScriptDraft("```\n" + DRAFT + "```", "ollama", "llama3.1:8b"));
        Session s = register();
        String idea = doneIdea(s, "SCRIPT00001", "Docker volumes in 30 seconds");

        String id = createScript(s, Map.of("nodeIds", List.of(idea), "angle", "for beginners"));

        ArgumentCaptor<ScriptRequest> sent = ArgumentCaptor.forClass(ScriptRequest.class);
        verify(n8n).writeScript(sent.capture());
        org.assertj.core.api.Assertions.assertThat(sent.getValue().angle()).isEqualTo("for beginners");
        org.assertj.core.api.Assertions.assertThat(
                        sent.getValue().sources().getFirst().concepts())
                .containsExactly("named volume");
        org.assertj.core.api.Assertions.assertThat(
                        sent.getValue().sources().getFirst().code())
                .isEqualTo("docker volume create pgdata");

        mvc.perform(get("/api/scripts/{id}", id).header("Authorization", s.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Docker volumes in 30 seconds"))
                .andExpect(jsonPath("$.body").value(DRAFT))
                .andExpect(jsonPath("$.provider").value("ollama"))
                .andExpect(jsonPath("$.degraded").value(false))
                .andExpect(jsonPath("$.sources[0].id").value(idea));

        mvc.perform(get("/api/scripts").header("Authorization", s.bearer()))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].sourceCount").value(1));

        String edited = DRAFT.replace("Here is the fix.", "Here is the two-line fix.");
        mvc.perform(put("/api/scripts/{id}", id)
                        .header("Authorization", s.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "My Docker tip", "body", edited))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("My Docker tip"));

        mvc.perform(get("/api/scripts/{id}/download", id).header("Authorization", s.bearer()))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(header().string("Content-Disposition", containsString("my-docker-tip.txt")))
                .andExpect(content().string(containsString("two-line fix")));

        Session other = register();
        mvc.perform(get("/api/scripts/{id}", id).header("Authorization", other.bearer()))
                .andExpect(status().isNotFound());

        mvc.perform(delete("/api/scripts/{id}", id).header("Authorization", s.bearer()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/scripts/{id}", id).header("Authorization", s.bearer()))
                .andExpect(status().isNotFound());
    }

    @Test
    void fallsBackToTheTemplateWhenTheWriterIsDownOrTheDraftIsBroken() throws Exception {
        Session s = register();
        String a = doneIdea(s, "SCRIPT00002", "Docker volumes");
        String b = doneIdea(s, "SCRIPT00003", "Postgres backups");

        when(n8n.writeScript(any())).thenThrow(new ResourceAccessException("Connection refused"));
        String down = createScript(s, Map.of("nodeIds", List.of(a, b), "title", "Two database tips"));
        mvc.perform(get("/api/scripts/{id}", down).header("Authorization", s.bearer()))
                .andExpect(jsonPath("$.provider").value("template"))
                .andExpect(jsonPath("$.degraded").value(true))
                .andExpect(jsonPath("$.body", containsString("heading: Two database tips")))
                .andExpect(jsonPath("$.body", containsString("heading: Postgres backups")))
                .andExpect(jsonPath("$.sources", hasSize(2)));

        org.mockito.Mockito.reset(n8n);
        when(n8n.writeScript(any())).thenReturn(new ScriptDraft("Sure! Here is a great video idea.", "ollama", null));
        String broken = createScript(s, Map.of("nodeIds", List.of(a)));
        mvc.perform(get("/api/scripts/{id}", broken).header("Authorization", s.bearer()))
                .andExpect(jsonPath("$.provider").value("template"))
                .andExpect(jsonPath("$.body", containsString("scene: title")));
    }

    @Test
    void rejectsIdeasThatAreNotReadyMissingOrTooMany() throws Exception {
        Session s = register();
        String body = mvc.perform(post("/api/reels")
                        .header("Authorization", s.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"https://www.instagram.com/reel/NOTREADY001/\"}"))
                .andReturn()
                .getResponse()
                .getContentAsString();
        String pending = json.readTree(body).get("id").asText();

        mvc.perform(post("/api/scripts")
                        .header("Authorization", s.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("nodeIds", List.of(pending)))))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("idea_not_ready"));

        mvc.perform(post("/api/scripts")
                        .header("Authorization", s.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("nodeIds", List.of(UUID.randomUUID())))))
                .andExpect(status().isNotFound());

        mvc.perform(post("/api/scripts")
                        .header("Authorization", s.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nodeIds\":[]}"))
                .andExpect(status().isBadRequest());

        List<UUID> six = List.of(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID());
        mvc.perform(post("/api/scripts")
                        .header("Authorization", s.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("nodeIds", six))))
                .andExpect(status().isBadRequest());

        mvc.perform(get("/api/scripts")).andExpect(status().isUnauthorized());
    }
}
