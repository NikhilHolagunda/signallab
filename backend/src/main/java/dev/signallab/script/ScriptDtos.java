package dev.signallab.script;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class ScriptDtos {

    private ScriptDtos() {}

    public record ScriptCreateRequest(
            @NotEmpty @Size(max = ScriptService.MAX_SOURCES) List<UUID> nodeIds,
            @Size(max = 120) String title,
            @Size(max = 500) String angle) {}

    public record ScriptUpdateRequest(
            @NotBlank @Size(max = 300) String title,
            @NotBlank @Size(max = 100_000) String body) {}

    public record ScriptSummary(
            UUID id, String title, String provider, boolean degraded, int sourceCount, Instant createdAt) {

        public static ScriptSummary of(Script s) {
            return new ScriptSummary(
                    s.getId(),
                    s.getTitle(),
                    s.getProvider(),
                    s.isDegraded(),
                    s.getSources().size(),
                    s.getCreatedAt());
        }
    }

    public record ScriptDetail(
            UUID id,
            String title,
            String body,
            List<Script.SourceRef> sources,
            String provider,
            String model,
            boolean degraded,
            Instant createdAt,
            Instant updatedAt) {

        public static ScriptDetail of(Script s) {
            return new ScriptDetail(
                    s.getId(),
                    s.getTitle(),
                    s.getBody(),
                    s.getSources(),
                    s.getProvider(),
                    s.getModel(),
                    s.isDegraded(),
                    s.getCreatedAt(),
                    s.getUpdatedAt());
        }
    }
}
