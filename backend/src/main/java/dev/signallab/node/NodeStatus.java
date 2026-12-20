package dev.signallab.node;

import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;

public enum NodeStatus {
    /** Created, processing not started yet. */
    QUEUED,
    /** Being transcribed and turned into notes in the background. */
    PROCESSING,
    DONE,
    FAILED;

    @JsonValue
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    public boolean terminal() {
        return this == DONE || this == FAILED;
    }
}
