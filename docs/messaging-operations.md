# Messaging operations

Run the commands from the CRM root with Java 21, Maven and Docker Compose. The three project directories are siblings. Set the existing MySQL, MongoDB and JWT variables from the CRM setup. Provide distinct values in the local, untracked environment file for ACTIVEMQ_CRM_PASSWORD, ACTIVEMQ_WORKLOAD_PASSWORD, ACTIVEMQ_REPORTS_PASSWORD and ACTIVEMQ_OPERATOR_PASSWORD. Set WORKLOAD_DB_PASSWORD for the separate Workload environment. Set WORKLOAD_REBUILD_KEY to a random secret with at least 32 characters to authorize reconstruction.

The Workload Compose override adds a MySQL initialization script that creates the gym_workload database and its account on an empty volume. Set GYM_MYSQL_VOLUME to a new volume name to validate from an empty installation. This also starts CRM with an empty agenda. For an isolated validation project, set GYM_NETWORK_NAME, GYM_MONGO_VOLUME and GYM_IMAGE_TAG to unique names and select unused host ports with GYM_REPORTS_CRM_PORT, GYM_WORKLOAD_CRM_PORT, GYM_EUREKA_PORT, GYM_BROKER_PORT and GYM_MONGO_PORT.

The Compose broker uses KahaDB for persistent messages and a dedicated role for each service. Each consumer replica starts with one listener per destination. Set WORKLOAD_LISTENER_CONCURRENCY and WORKLOAD_LISTENER_MAX_CONCURRENCY or REPORTS_LISTENER_CONCURRENCY and REPORTS_LISTENER_MAX_CONCURRENCY to tune a single replica. The default CRM request timeout is 3 seconds and is configurable with GYM_MESSAGING_REQUEST_TIMEOUT. The consumers permit three broker redeliveries after the initial attempt for processing failures. Invalid event payloads go directly to the source DLQ.

## Reports with two consumers

    docker compose up --build -d --wait --scale gym-reports=2 gym-crm
    docker compose ps gym-crm gym-reports activemq mongodb mysql

Sign in through CRM and add a class. The authenticated GET /api/v1/reports/trainers/{trainerUsername}/workload?year=2026&month=10 returns minutes and hours. CRM records adds, cancellations and profile changes in `workload_outbox` within the agenda transaction and dispatches them after commit. Both Reports instances share MongoDB. The Reports business HTTP endpoint is disabled in Compose.

Deploy the Reports v2 producer, consumer and operator together against a clean broker and projection. Historical summaries require a rebuild from the CRM agenda before they can account for cancellation by class. A pending v1 Reports add without a class ID, or a Reports outbox row without a canonical transaction UUID, is retained as `REJECTED` with reason `INVALID_V2_IDENTITY` in the dispatcher log. See the [Reports v2 contract](../../gym-reports/docs/contracts/trainer-workload-v2.md).

### Rebuild Reports from CRM

Run the protected endpoint against the CRM port for the deployment. Use the rebuild key from the shell environment.

```powershell
Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8080/internal/workload/rebuild -Headers @{
    'X-Workload-Rebuild-Key' = $env:WORKLOAD_REBUILD_KEY
}
```

CRM locks the agenda cut in MySQL while it reads the trainers, active classes, and last committed outbox sequence. Reports publishes the new projection through a transaction on the MongoDB replica set and replies on JMS. CRM validates the rebuild ID and cutoff before marking covered outbox rows as sent. A timed-out request can be repeated. With an unchanged agenda, it sends the same rebuild ID and cutoff again. Check the CRM and Reports logs for both fields and the internal transaction ID. See the [Reports rebuild contract](../../gym-reports/docs/contracts/reports-rebuild.md).

## Workload with two consumers

Prepare the compatibility environment with `./postman/Start-GymPostman.ps1 -Mode Workload -PrepareOnly` in PowerShell.

    docker compose --env-file data/gym-postman-workload.env -p gym-postman-workload -f compose.yaml -f compose.workload.yaml --profile workload up --build -d --wait --scale gym-workload=2 gym-crm-workload
    docker compose --env-file data/gym-postman-workload.env -p gym-postman-workload -f compose.yaml -f compose.workload.yaml --profile workload ps gym-crm-workload gym-workload activemq mysql

Both Workload instances share the gym_workload schema. The Workload business HTTP endpoints are disabled in Compose. The authenticated CRM report GET returns 503 until a snapshot is accepted.

Run the rebuild against a new agenda and expect trainers=0 and trainings=0. Read the key from the shell environment without printing it.

    Invoke-RestMethod -Method Post -Uri http://127.0.0.1:8080/internal/workload/rebuild -Headers @{
        'X-Workload-Rebuild-Key' = $env:WORKLOAD_REBUILD_KEY
    }

For a later rebuild, use the same endpoint. Compose runs a single CRM instance. Its maintenance lock waits for in-flight agenda operations at the cut and pauses outbox dispatch while it captures and sends the snapshot. Workload commits the replacement before replying. CRM verifies the rebuild ID and cutoff before marking the corresponding rows as sent. If the reply times out, repeat the request. An unchanged agenda reuses the cutoff and rebuild ID. A request containing a later cutoff includes the newer committed agenda. A late operation covered by the applied cut leaves the projection unchanged.

## Inspect and recover a dead letter

Use the broker operator account from a restricted terminal. The Compose stack exposes OpenWire. ActiveMQ Classic's management retry can return an unchanged message that the broker itself moved to the DLQ once the temporary failure has been resolved. The repository's [DeadLetterOperator](../scripts/DeadLetterOperator.java) also handles a corrected JSON body and replaces the selected DLQ item in one JMS transaction.

From the CRM root in PowerShell, set `ACTIVEMQ_OPERATOR_PASSWORD` in the process environment from your local configuration. Use the host port published by `docker compose port activemq 61616` in the broker URL. Use `trainer.workload` for Reports or `workload.changes` for Workload.

```powershell
mvn dependency:build-classpath "-Dmdep.outputFile=target/operator-classpath.txt"
$classpath = (Get-Content target/operator-classpath.txt -Raw).Trim()
$env:GYM_DLQ_BROKER_URL = 'tcp://127.0.0.1:61616'
$source = 'trainer.workload'
java --class-path $classpath scripts/DeadLetterOperator.java browse $source
```

`browse` lists broker message IDs, operation IDs and reason codes. Reports entries also show available v2 metadata. Copy the broker ID for the selected item. Read its body from the restricted terminal.

```powershell
java --class-path $classpath scripts/DeadLetterOperator.java inspect $source '<JMSMessageID>'
```

For Reports replay, set `GYM_DLQ_OUTBOX_JDBC_URL`, `GYM_DLQ_OUTBOX_USER` and `GYM_DLQ_OUTBOX_PASSWORD` in that terminal. Use a MySQL account with `SELECT` on the CRM schema's `workload_outbox`. The JDBC URL must reach the CRM database from the operator host. Compose keeps MySQL on its private network, so use an authorized connection to that network or a private tunnel. Include connection and socket timeouts in the URL. Workload replay uses broker credentials only.

For an infrastructure failure, restore connectivity first and use the original valid JSON. For a Reports content error, save a protected UTF-8 JSON file with the fields from the verified outbox operation. Use the row's `operation_id` as `eventId`, `id` as `sequence` and `transaction_id` as `transactionId`. The operator maps `REPORT_ADD`, `REPORT_DELETE` and `REPORT_PROFILE` to the v2 event types. It checks the corrected fields against the outbox and compares any usable original identity in the body and the JMS properties. With unreadable JSON, the operator requires a v2 type and a usable operation ID from the broker. Missing evidence, conflicting identity or an unavailable outbox leaves the item in the DLQ. For Workload preserve the original `operationId`, `sequence` and command type.

```powershell
java --class-path $classpath scripts/DeadLetterOperator.java replay $source '<JMSMessageID>' '<corrected-json-file>'
```

Replay consumes the selected DLQ item and sends the verified event to the source queue in the same JMS transaction. A rejected publish rolls back consumption. A successful replay confirms broker acceptance. Verify that the item disappears from the DLQ and check the consumer result and the report through CRM. CRM dispatch, Reports consumption and operator replay log the same internal transaction UUID and operation ID. If the commit outcome is uncertain, check the DLQ and the report before retrying.

The CRM integration test `CrmReportsJmsIT` exercises the real operator and the 120 → 165 → 165 sequence against the local Reports JAR and temporary infrastructure. The separate Workload and Reports JMS suites exercise direct resends in their respective consumers.

## Phase checks

| Phase | CRM | Workload | Reports | Validation |
| --- | --- | --- | --- | --- |
| 0 | C0 captures HTTP status, filters and sync semantics | W0 documents add, cancel, profile, rebuild and query messages | R0 preserves v1 events and minutes-only queries | Clean baseline compilation and valid and invalid JSON in the three contracts |
| 1 | C1 starts ActiveMQ Classic and configures queue permissions and persistent storage | W1 uses H2 independently and shared MySQL in Docker | R1 uses shared MongoDB and configurable listener concurrency | Standalone contexts, live Classic and two healthy replicas per deployment |
| 2 | C2 builds payloads from committed outbox entries | W2 reuses change, duplicate and profile rules | R2 retries document version conflicts and keeps the highest profile revision | Real database tests for concurrent updates, duplicate delivery and late profiles |
| 3 | C3 dispatches one mode through the transactional outbox | W3 isolates invalid changes and rolls back transient failures | R3 quarantines invalid v2 deliveries without updating MongoDB | Broker recovery, bounded consumer retry and DLQ inspection with reason codes |
| 4 | C4 uses correlated JMS queries and checks rebuild acknowledgements | W4 commits rebuild cuts and ignores covered changes | R4 uses the report service for JMS and standalone HTTP | Reverse-order replies, timeout, empty and populated snapshots, and lost acknowledgement |
| 5 | C5 validates the two public API modes separately | W5 verifies the shared projection, restart, cancellation and recovery | R5 verifies simultaneous updates, deduplication and report queries | Surefire coverage gate and separate Failsafe integration suites on real infrastructure |

## Test commands

Run mvn clean verify in CRM and .\\mvnw.cmd clean verify in Workload and Reports. These commands require Docker for Failsafe and use the broker policy from the CRM checkout. Run clean test jacoco:report for each project to check coverage without Docker. JaCoCo measures Surefire only and enforces the 80 percent line threshold during verify.

To include the CRM-to-Reports outbox and operator acceptance tests, pass the built Reports JAR to CRM. Pass the Workload JAR as well to run the parity fixture with two Reports processes, the same CRM agenda cut, and the Workload reference. The fixture starts its own databases and broker.

```powershell
Push-Location ../gym-reports
.\mvnw.cmd clean verify
Pop-Location
Push-Location ../gym-workload
.\mvnw.cmd clean verify
Pop-Location
mvn clean verify '-Dgym.reports.jar=../gym-reports/target/gym-reports-1.0-SNAPSHOT.jar' '-Dgym.workload.jar=../gym-workload/target/gym-workload-0.0.1-SNAPSHOT.jar'
```
