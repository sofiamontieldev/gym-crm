# Gym CRM

Gym CRM manages trainee and trainer accounts, schedules training sessions, and exposes the public API for monthly trainer workload. CRM stores the agenda in MySQL and sends changes through ActiveMQ Classic. Gym Reports uses those changes to maintain monthly totals in MongoDB. The main deployment uses CRM and Reports. [Gym Reports](https://github.com/sofiamontieldev/gym-reports)

## Features

- **Accounts and access** · Register trainees and trainers, sign in with generated credentials, and manage profiles, passwords, and account status.
- **Trainer assignments** · View active trainers available to a trainee and replace the trainee's assigned trainer list.
- **Training agenda** · Create sessions using the trainer's specialization, browse trainee or trainer schedules, and filter by date and participant. Deleting a trainee removes their sessions and publishes the corresponding cancellations.
- **Monthly workload** · Query a trainer's accumulated minutes and hours. Reports adds new sessions, subtracts cancellations, and handles duplicate deliveries.
- **Recovery** · CRM records report events in the same transaction as the agenda change and publishes them after commit. Operators can rebuild the monthly summaries from the CRM agenda and recover eligible messages from the dead-letter queue. [Messaging operations](docs/messaging-operations.md)

## Prerequisites

- For the full platform, use Docker with Linux containers and a Compose installation that supports `up --wait`. The platform runs MySQL 8.4, MongoDB 8.0 as a single-node replica set, and ActiveMQ Classic 6.2.0.
- Keep the corresponding Task NoSQL revisions of `gym-crm` and `gym-reports` in sibling directories. The Windows launcher creates local credentials and selects ports. [Gym Reports repository](https://github.com/sofiamontieldev/gym-reports)
- For development from source, use JDK 21 and Maven 3.9. The CRM application uses Spring Boot 4.2.0.

## Quick start

Run the commands from the `gym-crm` root. Both startup options build the applications and start two Reports replicas. The health check should return `UP`.

**Windows PowerShell.** The launcher creates `data/gym-postman-reports.env` on first use and publishes CRM on port `28082` by default.

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\postman\Start-GymPostman.ps1
Invoke-RestMethod http://127.0.0.1:28082/actuator/health
```

**Docker Compose directly.** On the first run, copy `.env.example` to `.env` and set the MySQL, MongoDB, and ActiveMQ credentials listed in the template. Set `GYM_JWT_SECRET` to a Base64-encoded secret of at least 32 bytes. Set `WORKLOAD_REBUILD_KEY` to a secret of at least 32 characters if you need to rebuild reports. The default CRM port is `8080`. [Environment template](.env.example) · [Startup and shutdown guide](docs/GUIA-ARRANQUE.md)

```sh
docker compose up --build -d --wait --scale gym-reports=2 gym-crm
curl --fail http://127.0.0.1:8080/actuator/health
```

## Try the public API

Open Swagger UI on your CRM port. Registration and login are public. Use the access token returned by login as a Bearer token for the protected routes. [Swagger UI with the Windows launcher](http://127.0.0.1:28082/swagger-ui/index.html) · [Swagger UI with direct Compose](http://127.0.0.1:8080/swagger-ui/index.html)

1. Register a trainee and a trainer with specialization `YOGA` using `POST /api/v1/trainees` and `POST /api/v1/trainers`. Sign in as the trainee using `POST /api/v1/auth/login`.
2. Use `POST /api/v1/trainings` to record a 60-minute session for those two accounts. Replace the example usernames with the ones returned at registration.
3. Use `GET /api/v1/reports/trainers/{trainerUsername}/workload?year=2026&month=10` for the same trainer and month. After Reports consumes the event, the period shows `trainingDuration: 60` and `trainingHours: 1.00` for a trainer with no other sessions that month. If the report is still missing or the total is unchanged, retry the GET.

The training request uses an ISO calendar date and a positive duration in minutes.

```json
{
  "traineeUsername": "Luis.Perez",
  "trainerUsername": "Ana.Lopez",
  "trainingName": "Intro to Yoga",
  "trainingDate": "2026-10-20",
  "trainingDuration": 60
}
```

For the end-to-end regression, set `mode=reports` and `crm_base_url` to your CRM base URL in the Postman collection. Run folders `00 → 01 → 03 → 04 → 05B` in order. The total goes from **60 to 105 to 60 minutes** as the demo records two classes and deletes only the trainee with the 45-minute class. [Postman setup and Newman command](postman/pruebas-manuales-postman.md)

## API endpoints

Registration and login are public. The other business endpoints require `Authorization: Bearer <JWT>`. Profile, assignment, and schedule routes under an account's username require that account's token. Use OpenAPI for request and response schemas. [OpenAPI with the Windows launcher](http://127.0.0.1:28082/v3/api-docs) · [OpenAPI with direct Compose](http://127.0.0.1:8080/v3/api-docs)

| Area | Method and path | Success | Purpose |
| --- | --- | --- | --- |
| Accounts | `POST /api/v1/trainees` | `201` | Register a trainee and return generated credentials. |
| Accounts | `POST /api/v1/trainers` | `201` | Register a trainer with a specialization and return generated credentials. |
| Authentication | `POST /api/v1/auth/login` | `200` | Authenticate and return an access token. |
| Authentication | `PUT /api/v1/auth/password` | `200` | Change the authenticated user's password. |
| Authentication | `POST /api/v1/auth/logout` | `204` | Invalidate the authenticated user's tokens. |
| Profiles | `GET`, `PUT /api/v1/trainees/{username}` | `200` | Read or update the trainee profile. |
| Profiles | `GET`, `PUT /api/v1/trainers/{username}` | `200` | Read or update the trainer profile. Specialization is read-only after registration. |
| Profiles | `PATCH /api/v1/users/{username}/status` | `200` | Change the account's active status. |
| Profiles | `DELETE /api/v1/trainees/{username}` | `200` | Delete the trainee and their training sessions. |
| Assignments | `GET /api/v1/trainees/{username}/available-trainers` | `200` | List active trainers who are not assigned to the trainee. |
| Assignments | `PUT /api/v1/trainees/{username}/trainers` | `200` | Replace the trainee's trainer list. |
| Schedule | `POST /api/v1/trainings` | `200` | Create a training session. |
| Schedule | `GET /api/v1/trainees/{username}/trainings` | `200` | List the trainee's sessions by date range, trainer username, or training type. |
| Schedule | `GET /api/v1/trainers/{username}/trainings` | `200` | List the trainer's sessions by date range or trainee username. |
| Catalog | `GET /api/v1/training-types` | `200` | List the available training types. |
| Reports | `GET /api/v1/reports/trainers/{trainerUsername}/workload` | `200` | Return monthly minutes and hours. Filter by `year` and optionally `month`. |

`POST /internal/workload/rebuild` requires `X-Workload-Rebuild-Key` and returns the number of trainers and sessions in the snapshot. Use it to rebuild Reports from an existing agenda. A fresh Reports deployment processes training events immediately as they arrive. [Rebuild procedure](docs/messaging-operations.md#rebuild-reports-from-crm)

## Develop and verify

The `dev` profile runs on port `8080` with in-memory H2 and a development JWT key. Use it for accounts and scheduling. Use the Compose stack for the reporting flow.

```sh
mvn spring-boot:run "-Dspring-boot.run.profiles=dev"
```

Run the test commands from the CRM root in a separate terminal.

| Check | Command |
| --- | --- |
| Unit tests and coverage report | `mvn clean test jacoco:report` |
| Build, integration tests, and coverage gate | `mvn clean verify` |

`mvn clean verify` requires Docker for integration tests. JaCoCo enforces 80% unit-test line coverage and writes the report to `target/site/jacoco/index.html`. To include the CRM–Reports acceptance and dead-letter queue tests, build Reports and supply `gym.reports.jar`. The Workload parity test also requires `gym.workload.jar`. [Commands to build and supply both JARs](docs/messaging-operations.md#test-commands)

See the [Testing Guide](docs/testing.md) to run CRM component tests and CRM–Reports integration tests with Cucumber or select a single endpoint.

## Operate and contribute

CRM exposes public `/actuator/health` and `/actuator/info` endpoints. `/actuator/metrics` and `/actuator/prometheus` require a Bearer token. Keep passwords and keys in local configuration. Use the internal `transactionId` to match CRM and Reports logs. [Messaging operations](docs/messaging-operations.md)

From the CRM root, inspect logs for the default Windows launcher project. For direct Compose, omit `--env-file` and `-p`.

```sh
docker compose --env-file data/gym-postman-reports.env -p gym-postman-reports logs --tail 100 gym-crm gym-reports
```

- `src/main/java/com/epam/gymcrm/` contains the API, agenda, and JMS integrations. `src/main/resources/` contains profile configuration.
- `src/test/` contains unit, component and integration tests. `docs/` and `postman/` contain operating instructions and the end-to-end regression collection.
- Update the relevant contract and integration tests together when changing message fields or delivery behavior. The separate Workload deployment supports regression and parity checks. [JMS contracts](docs/messaging-contracts.md) · [Workload compatibility](docs/messaging-operations.md#workload-with-two-consumers)
