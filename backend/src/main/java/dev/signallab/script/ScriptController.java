package dev.signallab.script;

import dev.signallab.auth.CurrentUser;
import dev.signallab.script.ScriptDtos.ScriptCreateRequest;
import dev.signallab.script.ScriptDtos.ScriptDetail;
import dev.signallab.script.ScriptDtos.ScriptSummary;
import dev.signallab.script.ScriptDtos.ScriptUpdateRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/scripts")
@Tag(name = "Scripts")
public class ScriptController {

    private static final MediaType TEXT_UTF8 = new MediaType("text", "plain", StandardCharsets.UTF_8);

    private final ScriptService scripts;

    public ScriptController(ScriptService scripts) {
        this.scripts = scripts;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Write a video script from 1-5 saved ideas (can take a minute with a local LLM)")
    public ScriptDetail create(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ScriptCreateRequest req) {
        return ScriptDetail.of(scripts.create(CurrentUser.id(jwt), req.nodeIds(), req.title(), req.angle()));
    }

    @GetMapping
    public List<ScriptSummary> list(@AuthenticationPrincipal Jwt jwt) {
        return scripts.list(CurrentUser.id(jwt)).stream().map(ScriptSummary::of).toList();
    }

    @GetMapping("/{id}")
    public ScriptDetail get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return ScriptDetail.of(scripts.require(CurrentUser.id(jwt), id));
    }

    @PutMapping("/{id}")
    public ScriptDetail update(
            @AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @Valid @RequestBody ScriptUpdateRequest req) {
        return ScriptDetail.of(scripts.update(CurrentUser.id(jwt), id, req.title(), req.body()));
    }

    @GetMapping("/{id}/download")
    @Operation(summary = "The script as a .txt file for make-video.ps1")
    public ResponseEntity<String> download(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        Script s = scripts.require(CurrentUser.id(jwt), id);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(fileName(s.getTitle()), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .contentType(TEXT_UTF8)
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .body(s.getBody());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        scripts.delete(CurrentUser.id(jwt), id);
        return ResponseEntity.noContent().build();
    }

    static String fileName(String title) {
        String slug =
                title.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-+|-+$)", "");
        if (slug.length() > 50) {
            slug = slug.substring(0, 50).replaceAll("-+$", "");
        }
        return (slug.isEmpty() ? "video-script" : slug) + ".txt";
    }
}
