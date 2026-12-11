package com.epam.gymcrm.integration.workload;

import com.epam.gymcrm.exception.ForbiddenException;
import com.epam.gymcrm.model.WorkloadOutboxEntry.Kind;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@RestController
@ConditionalOnExpression("${gym.integrations.reports.enabled:false} || ${gym.integrations.workload.enabled:false}")
@Hidden
class WorkloadRebuildController {

    private final WorkloadSnapshotSource source;
    private final WorkloadJmsClient client;
    private final WorkloadOutboxStore outbox;
    private final WorkloadMaintenance maintenance;
    private final byte[] key;
    private final Set<Kind> kinds;

    WorkloadRebuildController(WorkloadSnapshotSource source, WorkloadJmsClient client, WorkloadOutboxStore outbox,
                              WorkloadMaintenance maintenance, @Value("${gym.workload.rebuild-key:}") String key,
                              @Value("${gym.integrations.workload.enabled:false}") boolean workloadMode) {
        this.source = source;
        this.client = client;
        this.outbox = outbox;
        this.maintenance = maintenance;
        this.key = key.getBytes(StandardCharsets.UTF_8);
        this.kinds = workloadMode ? Set.of(Kind.ADD, Kind.DELETE, Kind.PROFILE)
                : Set.of(Kind.REPORT_ADD, Kind.REPORT_DELETE, Kind.REPORT_PROFILE);
    }

    @PostMapping("/internal/workload/rebuild")
    Map<String, Integer> rebuild(@RequestHeader(name = "X-Workload-Rebuild-Key", defaultValue = "") String supplied) {
        if (key.length < 32 || !MessageDigest.isEqual(key, supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new ForbiddenException("Workload maintenance is not authorized");
        }
        return maintenance.rebuild(() -> {
            var cut = source.capture();
            UUID rebuildId = UUID.nameUUIDFromBytes(("workload-rebuild:" + cut.cutoff())
                    .getBytes(StandardCharsets.UTF_8));
            client.replaceProjection(new WorkloadPayloads.Rebuild(rebuildId, cut.cutoff(), cut.snapshot()));
            outbox.markSnapshotApplied(cut.cutoff(), kinds);
            return Map.of("trainers", cut.snapshot().trainers().size(), "trainings", cut.snapshot().trainings().size());
        });
    }
}
