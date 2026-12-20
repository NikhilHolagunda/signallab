package dev.signallab.script;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** A video script in the free video maker's .txt format, written from some of the user's saved ideas. */
@Entity
@Table(name = "scripts")
public class Script {

    /** Which saved idea a script was made from (kept as a copy, so deleting the idea keeps the script). */
    public record SourceRef(UUID id, String title) {}

    @Id
    private UUID id;

    private UUID userId;
    private String title;
    private String body;

    @JdbcTypeCode(SqlTypes.JSON)
    private List<SourceRef> sources = new ArrayList<>();

    private String provider;
    private String model;
    private boolean degraded;
    private Instant createdAt;
    private Instant updatedAt;

    protected Script() {}

    public Script(
            UUID userId,
            String title,
            String body,
            List<SourceRef> sources,
            String provider,
            String model,
            boolean degraded) {
        this.id = UUID.randomUUID();
        this.userId = userId;
        this.title = title;
        this.body = body;
        this.sources = new ArrayList<>(sources);
        this.provider = provider;
        this.model = model;
        this.degraded = degraded;
    }

    @PrePersist
    void onCreate() {
        createdAt = updatedAt = Instant.now();
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getBody() {
        return body;
    }

    public void setBody(String body) {
        this.body = body;
    }

    public List<SourceRef> getSources() {
        return sources;
    }

    public String getProvider() {
        return provider;
    }

    public String getModel() {
        return model;
    }

    public boolean isDegraded() {
        return degraded;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
