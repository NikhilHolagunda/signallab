package dev.signallab.script;

import dev.signallab.common.ApiException;
import dev.signallab.ingest.N8nClient;
import dev.signallab.ingest.N8nClient.ScriptDraft;
import dev.signallab.ingest.N8nClient.ScriptRequest;
import dev.signallab.ingest.N8nClient.ScriptSource;
import dev.signallab.node.Node;
import dev.signallab.node.NodeKind;
import dev.signallab.node.NodeService;
import dev.signallab.node.NodeStatus;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClientException;

/**
 * Turns 1-5 saved ideas into a video script. The n8n "Write video script" workflow asks the LLM;
 * if n8n or the LLM is unavailable, or the draft breaks the format, a plain template script is
 * saved instead (flagged {@code degraded}) so the user always gets something to edit.
 */
@Service
public class ScriptService {

    static final int MAX_SOURCES = 5;
    private static final int TRANSCRIPT_CHARS = 3000;
    private static final Logger log = LoggerFactory.getLogger(ScriptService.class);

    private final ScriptRepository scripts;
    private final NodeService nodes;
    private final N8nClient n8n;

    public ScriptService(ScriptRepository scripts, NodeService nodes, N8nClient n8n) {
        this.scripts = scripts;
        this.nodes = nodes;
        this.n8n = n8n;
    }

    // Not @Transactional: the LLM call can take minutes and must not hold a DB connection.
    public Script create(UUID userId, List<UUID> nodeIds, String rawTitle, String angle) {
        List<Node> ideas = new LinkedHashSet<>(nodeIds)
                .stream().map(id -> requireReadyIdea(userId, id)).toList();
        List<ScriptSource> sources = ideas.stream()
                .map(ScriptService::toSource)
                .map(ScriptFormat::safe)
                .toList();
        String title = rawTitle == null || rawTitle.isBlank() ? ideas.getFirst().getTitle() : rawTitle.strip();
        List<Script.SourceRef> refs = ideas.stream()
                .map(n -> new Script.SourceRef(n.getId(), n.getTitle()))
                .toList();

        ScriptDraft draft = askWriter(new ScriptRequest(title, angle == null ? "" : angle.strip(), sources));
        String body = draft == null ? null : ScriptFormat.clean(draft.script());
        if (body != null) {
            return scripts.save(new Script(userId, title, body, refs, draft.provider(), draft.model(), false));
        }
        log.info("Script for user {} built from the template (no usable LLM draft)", userId);
        return scripts.save(
                new Script(userId, title, ScriptFormat.fallback(title, sources), refs, "template", null, true));
    }

    @Transactional(readOnly = true)
    public List<Script> list(UUID userId) {
        return scripts.findByUserIdOrderByCreatedAtDesc(userId);
    }

    @Transactional(readOnly = true)
    public Script require(UUID userId, UUID scriptId) {
        return scripts.findByIdAndUserId(scriptId, userId).orElseThrow(() -> ApiException.notFound("Script"));
    }

    @Transactional
    public Script update(UUID userId, UUID scriptId, String title, String body) {
        Script s = require(userId, scriptId);
        s.setTitle(title.strip());
        s.setBody(body.replace("\r\n", "\n"));
        return scripts.save(s);
    }

    @Transactional
    public void delete(UUID userId, UUID scriptId) {
        scripts.delete(require(userId, scriptId));
    }

    private ScriptDraft askWriter(ScriptRequest request) {
        try {
            return n8n.writeScript(request);
        } catch (RestClientException e) {
            log.warn("Script writer unavailable: {}", e.getMessage());
            return null;
        }
    }

    private Node requireReadyIdea(UUID userId, UUID nodeId) {
        Node n = nodes.require(userId, nodeId);
        if (n.getKind() != NodeKind.REEL) {
            throw ApiException.notFound("Idea");
        }
        if (n.getStatus() != NodeStatus.DONE) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    "idea_not_ready",
                    "\"" + n.getTitle() + "\" doesn't have notes yet. Wait for it to finish, or retry it.");
        }
        return n;
    }

    @SuppressWarnings("unchecked")
    private static ScriptSource toSource(Node n) {
        Map<String, Object> ext =
                n.getData().get("extraction") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
        List<String> concepts = list(ext.get("concepts")).stream()
                .map(c -> c instanceof Map<?, ?> cm ? String.valueOf(cm.get("name")) : String.valueOf(c))
                .toList();
        List<String> steps =
                list(ext.get("steps")).stream().map(String::valueOf).toList();
        String code = list(ext.get("codeSnippets")).stream()
                .filter(c -> c instanceof Map<?, ?>)
                .map(c -> ((Map<?, ?>) c).get("code"))
                .filter(c -> c instanceof String)
                .map(String.class::cast)
                .findFirst()
                .orElse(null);
        String transcript = n.getData().get("transcript") instanceof String t ? t : "";
        if (transcript.length() > TRANSCRIPT_CHARS) {
            transcript = transcript.substring(0, TRANSCRIPT_CHARS);
        }
        return new ScriptSource(n.getTitle(), n.getSummary(), concepts, steps, code, transcript);
    }

    private static List<?> list(Object o) {
        return o instanceof List<?> l ? l : List.of();
    }
}
