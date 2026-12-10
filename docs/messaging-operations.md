# Messaging operations

Run the commands from the CRM root with Java 21, Maven and Docker Compose. The three project directories are siblings. Set the existing MySQL, MongoDB and JWT variables from the CRM setup. Provide distinct values in the local, untracked .env file for WORKLOAD_DB_PASSWORD, ACTIVEMQ_CRM_PASSWORD, ACTIVEMQ_WORKLOAD_PASSWORD, ACTIVEMQ_REPORTS_PASSWORD and ACTIVEMQ_OPERATOR_PASSWORD. For task2, set WORKLOAD_REBUILD_KEY to a random secret with at least 32 characters.

The MySQL initialization script creates the gym_workload database and its account when it first initializes an empty volume. Set GYM_MYSQL_VOLUME to a new volume name to validate from an empty installation. This also starts CRM with an empty agenda. For an isolated validation project, set GYM_NETWORK_NAME, GYM_MONGO_VOLUME and GYM_IMAGE_TAG to unique names and select unused host ports with GYM_REPORTS_CRM_PORT, GYM_TASK2_PORT, GYM_EUREKA_PORT, GYM_BROKER_PORT and GYM_MONGO_PORT.

The Compose broker uses KahaDB for persistent messages and a dedicated role for each service. Each consumer replica starts with one listener per destination. Set WORKLOAD_LISTENER_CONCURRENCY and WORKLOAD_LISTENER_MAX_CONCURRENCY or REPORTS_LISTENER_CONCURRENCY and REPORTS_LISTENER_MAX_CONCURRENCY to tune a single replica. The default CRM request timeout is 3 seconds and is configurable with GYM_MESSAGING_REQUEST_TIMEOUT. The consumers permit three broker redeliveries after the initial attempt for processing failures. Invalid event payloads go directly to the source DLQ.

## Reports with two consumers

    docker compose up --build -d --wait --scale reports=2 main
    docker compose ps main reports activemq mongodb mysql

Sign in through CRM and add a class. The authenticated GET /api/v1/reports/trainers/{trainerUsername}/workload?year=2026&month=10 reports minutes. Both Reports instances share MongoDB. The Reports business HTTP endpoint is disabled in Compose. Stop the topology with docker compose down before switching modes.

## Workload with two consumers

    docker compose --profile task2 up --build -d --wait --scale gym-workload=2 main-task2
    docker compose --profile task2 ps main-task2 gym-workload activemq mysql

Both Workload instances share the gym_workload schema. The Workload business HTTP endpoints are disabled in Compose. The authenticated CRM report GET returns 503 until a snapshot is accepted.

Run the rebuild against a new agenda and expect trainers=0 and trainings=0. Read the key from the shell environment without printing it.

    Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8080/internal/workload/rebuild -Headers @{
        'X-Workload-Rebuild-Key' = $env:WORKLOAD_REBUILD_KEY
    }

For a later rebuild, use the same endpoint. Compose runs a single CRM instance. Its maintenance lock waits for in-flight agenda operations at the cut and pauses outbox dispatch while it captures and sends the snapshot. Workload commits the replacement before replying. CRM verifies the rebuild ID and cutoff before marking the corresponding rows as sent. If the reply times out, repeat the request. An unchanged agenda reuses the cutoff and rebuild ID. A request containing a later cutoff includes the newer committed agenda. A late operation covered by the applied cut leaves the projection unchanged.

## Inspect and recover a dead letter

Use the broker operator account from a restricted terminal. The Compose stack exposes OpenWire. ActiveMQ Classic's management retry can return an unchanged message that the broker itself moved to the DLQ once the temporary failure has been resolved. The repository's [DeadLetterOperator](../scripts/DeadLetterOperator.java) also handles a corrected JSON body and replaces the selected DLQ item in one JMS transaction.

From the CRM root in PowerShell, set `ACTIVEMQ_OPERATOR_PASSWORD` in the process environment from your local configuration. Use the host port published by `docker compose port activemq 61616` in the broker URL. The commands below use the default port and the Workload queue. For Reports, use `trainer.workload`.

```powershell
mvn dependency:build-classpath "-Dmdep.outputFile=target/operator-classpath.txt"
$classpath = (Get-Content target/operator-classpath.txt -Raw).Trim()
$env:GYM_DLQ_BROKER_URL = 'tcp://127.0.0.1:61616'
java --class-path $classpath scripts/DeadLetterOperator.java browse workload.changes
```

`browse` lists message IDs, operation IDs and reason codes. Copy the broker ID for the selected DLQ message. Read its body from the restricted terminal:

```powershell
java --class-path $classpath scripts/DeadLetterOperator.java inspect workload.changes '<JMSMessageID>'
```

For an infrastructure failure, restore connectivity first and use the original valid JSON. For a content error, verify the class, duration and identity against the CRM agenda and outbox. Save the corrected JSON in a protected local UTF-8 file. Preserve the Workload `operationId` and `sequence` or the Reports `eventId` and `eventType`. If the original JSON is unreadable, verify the stable ID against CRM and the broker metadata. Leave the item in the DLQ when you cannot establish its identity or reconstruct the original operation.

```powershell
java --class-path $classpath scripts/DeadLetterOperator.java replay workload.changes '<JMSMessageID>' '<corrected-json-file>'
```

Replay consumes the selected DLQ item and sends the corrected text to the source queue in the same JMS transaction. A rejected publish rolls back consumption. A successful replay confirms broker acceptance. Verify that the item disappears from the DLQ and check the consumer result and the report through CRM. If the commit outcome is uncertain, check the DLQ and the report before retrying.

For the Ana scenario, begin from a workload of 120 minutes. In an isolated test environment, stop the active consumer and register a 45-minute class through CRM. Copy its pending broker message while confirming CRM saved the class. In the test, replace that queued delivery with the same JSON without trainingDuration, preserving its identifiers. Resume the consumer and verify 120 minutes and an INVALID_FIELDS DLQ item. Replay the corrected JSON and verify 165 minutes. Send the same corrected operation again and verify 165 minutes. The Workload and Reports Java integration suites reproduce the 120 → 165 → 165 consumer flow with their real databases. Run `.\mvnw.cmd '-Dit.test=WorkloadJmsIT' verify` from Workload or `.\mvnw.cmd '-Dit.test=ReportsJmsIT' verify` from Reports to run the respective fixture.

## Phase checks

| Phase | CRM | Workload | Reports | Validation |
| --- | --- | --- | --- | --- |
| 0 | C0 captures HTTP status, filters and sync semantics | W0 documents add, cancel, profile, rebuild and query messages | R0 preserves v1 events and minutes-only queries | Clean baseline compilation and valid and invalid JSON in the three contracts |
| 1 | C1 starts ActiveMQ Classic and configures queue permissions and persistent storage | W1 uses H2 independently and shared MySQL in Docker | R1 uses shared MongoDB and configurable listener concurrency | Standalone contexts, live Classic and two healthy replicas per deployment |
| 2 | C2 builds payloads from committed outbox entries | W2 reuses change, duplicate and profile rules | R2 retries document version conflicts and keeps the highest profile revision | Real database tests for concurrent updates, duplicate delivery and late profiles |
| 3 | C3 dispatches one mode through the transactional outbox | W3 isolates invalid changes and rolls back transient failures | R3 isolates bad v1 deliveries without updating MongoDB | Broker recovery, bounded consumer retry and DLQ inspection with reason codes |
| 4 | C4 uses correlated JMS queries and checks rebuild acknowledgements | W4 commits rebuild cuts and ignores covered changes | R4 uses the report service for JMS and standalone HTTP | Reverse-order replies, timeout, empty and populated snapshots, and lost acknowledgement |
| 5 | C5 validates the two public API modes separately | W5 verifies the shared projection, restart, cancellation and recovery | R5 verifies simultaneous updates, deduplication and report queries | Surefire coverage gate and separate Failsafe integration suites on real infrastructure |

## Test commands

Run mvn clean verify in CRM and .\\mvnw.cmd clean verify in Workload and Reports. These commands require Docker for Failsafe and use the broker policy from the CRM checkout. Run clean test jacoco:report for each project to check coverage without Docker. JaCoCo measures Surefire only and enforces the 80 percent line threshold during verify.
