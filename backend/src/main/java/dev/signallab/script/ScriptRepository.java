package dev.signallab.script;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ScriptRepository extends JpaRepository<Script, UUID> {

    List<Script> findByUserIdOrderByCreatedAtDesc(UUID userId);

    Optional<Script> findByIdAndUserId(UUID id, UUID userId);
}
