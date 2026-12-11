# CRM JMS contracts

The authenticated CRM endpoint GET /api/v1/reports/trainers/{trainerUsername}/workload accepts an optional year (1–9999) and a month (1–12) with a year. An unknown trainer returns 404. Invalid filters return 400. A known trainer without matches returns 200 with an empty periods array. Before initialization, Workload returns 503. A missing broker returns 503 in both modes. A reply timeout returns 504 with Workload and 503 in Reports.

With Workload, a successful agenda write confirms CRM's database commit. X-Workload-Sync: pending indicates the projection may still lag after the commit.

Every command uses a persistent JMS TextMessage containing JSON. Dates use ISO 8601. Change messages carry a stable UUID in the body and the operationId JMS property. Queries and snapshots use a temporary JMSReplyTo queue and an opaque UUID in JMSCorrelationID. Replies echo that UUID and include numeric status and a body on success.

The [operations guide](messaging-operations.md) covers startup, reconstruction and DLQ recovery. The sibling Workload repository documents change commands in `docs/messaging-contract.md`. The sibling Reports repository documents events and queries in `docs/contracts/`.

Reports events set `_type=trainer-workload-v2`. They identify the outbox row with `sequence`, propagate the internal log UUID as `transactionId`, and carry `trainingId` for adds and cancellations. The body and JMS properties agree on these identifiers. See the [Reports event contract](../../gym-reports/docs/contracts/trainer-workload-v2.md).

| Flow | Default queue | Valid JSON | Invalid JSON and outcome |
| --- | --- | --- | --- |
| Changes | workload.changes | See the Workload contract | Missing trainingDuration sends the ADD or DELETE to DLQ.workload.changes |
| Reports events | trainer.workload | See the Reports v2 contract | Missing trainingDuration on TRAINING_ADDED or TRAINING_CANCELLED sends it to DLQ.trainer.workload |
| Query | workload.queries or reports.queries | {"trainerUsername":"ana.rojas","year":2026,"month":10} | {"trainerUsername":"ana.rojas","month":10} returns status 400 |
| Workload rebuild | workload.rebuild | {"rebuildId":"d489f76c-8f71-44e3-bf16-47d3c93c9f29","cutoff":0,"snapshot":{"trainers":[],"trainings":[]}} | {"cutoff":-1,"snapshot":null} returns status 400 |

Successful report reply in either mode

    {"status":200,"body":{"trainerUsername":"ana.rojas","firstName":"Ana","lastName":"Rojas","status":"ACTIVE","unit":"MINUTES","periods":[{"year":2026,"month":10,"trainingDuration":165,"trainingHours":2.75}]}}

Periods in both modes contain year, month, trainingDuration in minutes, and trainingHours rounded to two decimals. For an empty selection, both modes return the same trainer and status with an empty periods array.

Example Reports response to an unknown trainer

    {"type":"about:blank","title":"Not Found","status":404,"detail":"No workload report was found for this trainer.","instance":"/api/v1/reports/trainers/maria.cano/workload","transactionId":"f21beb54-6f42-4cd8-ab04-6a708c78c3d7"}

Both modes use the same detail for a missing report. A month without a year returns status 400 with detail "Provide a year when filtering by month." and an entry for `year` in `errors`. Before the initial Workload snapshot, status 503 uses detail "Workload is temporarily unavailable". A missing broker returns 503. A request with no reply before the configured deadline returns 504 with Workload and 503 in Reports.

HTTP validation problems use `detail` for the caller and include an `errors` array when specific fields can be identified. Each entry has `field`, `code`, and `message`. Rejected values and exception text from request parsing are omitted.

    {"status":400,"detail":"Training duration must be at least 1 minute.","errors":[{"field":"trainingDuration","code":"Positive","message":"trainingDuration must be greater than 0."}]}

Successful rebuild replies include the submitted rebuildId and cutoff in body. CRM checks both values before marking its cut as sent.

    {"status":200,"body":{"rebuildId":"d489f76c-8f71-44e3-bf16-47d3c93c9f29","cutoff":0}}

The public administrative response includes the snapshot counts.

    {"trainers":0,"trainings":0}
