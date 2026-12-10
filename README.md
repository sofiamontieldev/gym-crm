# Gym CRM

CRM exposes the public API for accounts, scheduling, and trainer reports. It stores the schedule in MySQL and uses ActiveMQ Classic for both JMS integration modes. In task2, Workload consumes changes and queries. In Reports mode, Reports handles trainer events and queries.

## Quick start with Docker Compose

Start Docker and place `gym-workload` and `gym-reports` beside `gym-crm`. From `gym-crm`, copy [.env.example](.env.example) to `.env` and set the passwords and keys for your environment.

**CRM with Workload**

```sh
docker compose --profile task2 up --build -d --wait --scale gym-workload=2 main-task2
```

On a fresh database, run the protected [initial rebuild](docs/messaging-operations.md#workload-with-two-consumers). The report endpoint returns `503` until Workload applies the first snapshot.

**CRM with Reports**

```sh
docker compose up --build -d --wait --scale reports=2 main
```

In either mode, check [CRM health](http://127.0.0.1:8080/actuator/health) at the configured CRM port and use the CRM API for scheduling and report queries. Stop the current stack with `docker compose down` (include `--profile task2` for Workload) before switching modes.

Use the [Windows startup guide](docs/GUIA-ARRANQUE.md) for the Docker launcher and the [Postman guide](postman/pruebas-manuales-postman.md) for manual regression tests. See the [messaging operations guide](docs/messaging-operations.md) for rebuilds, manual DLQ recovery and automated checks, and the [JMS contracts](docs/messaging-contracts.md) for message examples.

## Run CRM without Docker

From the repository root, use JDK 21 and Maven 3.9.

```bash
mvn spring-boot:run "-Dspring-boot.run.profiles=dev"
```

The `dev` profile uses in-memory H2 and a development JWT signing key. Use it to test accounts and scheduling at [localhost:8080](http://localhost:8080/swagger-ui/index.html). The report endpoint is available in the integrated Docker stacks.

Run `mvn clean verify` to execute the tests and check the 80% line coverage requirement. JaCoCo writes the report to `target/site/jacoco/index.html`.

## Test the main workflow

Run these commands in PowerShell 7 with CRM running. If you started the `task2` stack, load the schedule into Workload first.

```powershell
$crm = 'http://localhost:8080'
$trainee = Invoke-RestMethod "$crm/api/v1/trainees" -Method Post -ContentType 'application/json' `
    -Body '{"firstName":"Luis","lastName":"Perez","dateOfBirth":"1995-04-12","address":"Bogota"}'
$trainer = Invoke-RestMethod "$crm/api/v1/trainers" -Method Post -ContentType 'application/json' `
    -Body '{"firstName":"Ana","lastName":"Lopez","specialization":"YOGA"}'

$login = Invoke-RestMethod "$crm/api/v1/auth/login" -Method Post -ContentType 'application/json' `
    -Body (@{ username = $trainee.username; password = $trainee.password } | ConvertTo-Json)
$auth = @{ Authorization = "Bearer $($login.accessToken)" }

$session = @{
    traineeUsername = $trainee.username
    trainerUsername = $trainer.username
    trainingName = 'Intro to Yoga'
    trainingDate = '2026-12-03'
    trainingDuration = 45
} | ConvertTo-Json
Invoke-RestMethod "$crm/api/v1/trainings" -Method Post -ContentType 'application/json' `
    -Headers $auth -Body $session
Invoke-RestMethod "$crm/api/v1/trainees/$($trainee.username)/trainings" -Headers $auth
```

Registration returns HTTP `201` with generated credentials. Keep each password from its registration response. Login returns HTTP `200` with a token that expires after 30 minutes by default.

```json
{"username": "Luis.Perez", "password": "A9b3D7x2Q!"}
```

```json
{"accessToken": "<JWT>", "tokenType": "Bearer", "expiresIn": 1800}
```

Creating a training returns HTTP `200` with the training object. The schedule query returns HTTP `200` with an array of those objects. The training type matches the trainer's specialization. Send `trainingDuration` as a positive integer in minutes.

```json
{
  "trainingName": "Intro to Yoga",
  "trainingDate": "2026-12-03",
  "trainingType": "YOGA",
  "trainingDuration": 45,
  "traineeName": "Luis.Perez",
  "trainerName": "Ana.Lopez"
}
```

In the `task2` stack, query the monthly report with the same user token.

```powershell
$reportUrl = "$crm/api/v1/reports/trainers/$($trainer.username)/workload?year=2026&month=12"
Invoke-RestMethod $reportUrl -Headers $auth | ConvertTo-Json -Depth 5
```

The 45-minute session produces this HTTP `200` response.

```json
{
  "trainerUsername": "Ana.Lopez",
  "firstName": "Ana",
  "lastName": "Lopez",
  "status": "ACTIVE",
  "unit": "MINUTES",
  "periods": [{"year": 2026, "month": 12, "trainingDuration": 45, "trainingHours": 0.75}]
}
```

In the Reports stack, the same endpoint returns totals in minutes and omits `trainingHours`. In `task2`, a response with `X-Workload-Sync: pending` means CRM has saved the schedule change and will retry delivery. The report updates after Workload applies the change.

## API reference

Send `Content-Type: application/json` for requests with a body and `Authorization: Bearer <JWT>` for protected routes. Profile and schedule routes under a username require that account's token. Registration and login are public.

| Method and path | Success | Request or response |
| --- | --- | --- |
| `POST /api/v1/trainees` | `201` | Registers a trainee and returns `username` and `password`. The `dateOfBirth` and `address` fields are optional. |
| `POST /api/v1/trainers` | `201` | Registers a trainer and returns `username` and `password`. The allowed values for `specialization` are `FITNESS`, `YOGA`, `ZUMBA`, `STRETCHING`, and `RESISTANCE`. |
| `POST /api/v1/auth/login` | `200` | Takes `username` and `password`. Returns `accessToken`, `tokenType`, and `expiresIn` in seconds. |
| `PUT /api/v1/auth/password` | `200` | Changes the password and returns `{"message":"Password changed"}`. |
| `POST /api/v1/auth/logout` | `204` | Invalidates the account's tokens. Empty response body. |
| `GET /api/v1/trainees/{username}` | `200` | Returns `firstName`, `lastName`, `dateOfBirth`, `address`, `active`, and `trainers`. |
| `PUT /api/v1/trainees/{username}` | `200` | Updates the profile and returns the same fields as GET, plus `username`. |
| `DELETE /api/v1/trainees/{username}` | `200` | Deletes the trainee and their training sessions. Returns `{"message":"Trainee deleted"}`. |
| `GET /api/v1/trainers/{username}` | `200` | Returns `firstName`, `lastName`, `specialization`, `active`, and `trainees`. |
| `PUT /api/v1/trainers/{username}` | `200` | Updates the profile and returns the same fields as GET, plus `username`. |
| `GET /api/v1/trainees/{username}/available-trainers` | `200` | Lists active trainers who are available for assignment to the trainee. |
| `PUT /api/v1/trainees/{username}/trainers` | `200` | Replaces the assigned trainers and returns the updated list. An empty array clears the assignments. |
| `GET /api/v1/trainees/{username}/trainings` | `200` | Lists training sessions. Optional filters are `fromDate`, `toDate`, `trainerName`, and `trainingType`. |
| `GET /api/v1/trainers/{username}/trainings` | `200` | Lists training sessions. Optional filters are `fromDate`, `toDate`, and `traineeName`. |
| `POST /api/v1/trainings` | `200` | Creates and returns a training session. Any active user can call it. |
| `PATCH /api/v1/users/{username}/status` | `200` | Changes the account status and returns `{"message":"User deactivated"}` or `{"message":"User activated"}`. |
| `GET /api/v1/training-types` | `200` | Lists training types with `id` and `trainingTypeName`. |
| `GET /api/v1/reports/trainers/{trainerUsername}/workload` | `200` | Returns a report in the integrated stacks. Optional filters are `year` (1–9999) and `month` (1–12). Filtering by `month` requires `year`. |
| `POST /internal/workload/rebuild` | `200` | Loads the schedule into Workload in `task2`. Uses `X-Workload-Rebuild-Key` and returns `trainers` and `trainings` counts. |

Dates use `YYYY-MM-DD`. The `trainerName` and `traineeName` filters take usernames. Trainer lists include `username`, `firstName`, `lastName`, and `specialization`. Trainee lists include `username`, `firstName`, and `lastName`.

### JSON update requests

| Method and path | Example body |
| --- | --- |
| `PUT /api/v1/auth/password` | `{"username":"Luis.Perez","oldPassword":"A9b3D7x2Q!","newPassword":"GymDemo42!"}` |
| `PUT /api/v1/trainees/Luis.Perez` | `{"firstName":"Luis","lastName":"Perez","dateOfBirth":"1995-04-12","address":"Bogota","active":true}` |
| `PUT /api/v1/trainers/Ana.Lopez` | `{"firstName":"Ana","lastName":"Lopez","active":true}` |
| `PUT /api/v1/trainees/Luis.Perez/trainers` | `{"trainerUsernames":["Ana.Lopez"]}` |
| `PATCH /api/v1/users/Luis.Perez/status` | `{"active":false}` |

The new password must be 10 characters long. Changing it, logging out, or deactivating the account invalidates the account's tokens.

### Errors and diagnostics

| Code | Meaning |
| --- | --- |
| `400` | Invalid JSON, missing required fields, or invalid filters. |
| `401` | Invalid credentials, inactive account, or missing, invalid, or expired token. |
| `403` | The request targets another user's account or supplies an invalid rebuild key. |
| `404` | The requested resource does not exist. |
| `405` | The route does not support the HTTP method used. |
| `409` | A `PATCH` requests the account's current status. |
| `415` | The endpoint does not support the request's content type. |
| `502` | CRM receives an unexpected response from Workload. |
| `503` | The workload service is unavailable or Workload is waiting for the initial schedule. |
| `504` | The call to Workload timed out. |

Errors use `application/problem+json` with English messages. Use the `X-Transaction-Id` response header to find the request in CRM and Workload logs.

A failed sign-in returns `401` with `Sign-in failed. Check your username and password and try again.` On a protected route, an invalid or expired token returns `401` with problem type `/problems/invalid-access-token` and `WWW-Authenticate: Bearer error="invalid_token"`.

A request without a token on a protected route returns `401` with `WWW-Authenticate: Bearer` and this response body.

```json
{
  "type": "/problems/authentication-required",
  "title": "Unauthorized",
  "status": 401,
  "detail": "Sign in to get an access token and send it as a Bearer token.",
  "instance": "/api/v1/training-types",
  "transactionId": "bd82a925-fbd3-4f16-80b7-522e0bc323ec"
}
```

[OpenAPI](http://localhost:8080/v3/api-docs), [health](http://localhost:8080/actuator/health), and [application info](http://localhost:8080/actuator/info) are public. `/actuator/metrics` and `/actuator/prometheus` require a valid JWT.
