# Testing Guide

Use [full verification](#a-run-the-full-verification) to check both services and their coverage. For a focused run, test [one endpoint](#b-test-a-single-endpoint), [both services together](#c-test-crm-and-reports-together) or [one component](#run-one-component).

## Prerequisites

Use PowerShell, JDK 21 and Maven 3.9 for CRM. Reports includes its own Maven wrapper. Keep `gym-crm` and `gym-reports` side by side. Replace `C:\Projects\epam-sp` in the examples with their parent directory on your machine.

Start Docker with Linux containers for full verification, the Reports component suite and the cross-service suite. Testcontainers starts temporary infrastructure. Reports reads the broker configuration from `../gym-crm/docker/activemq/activemq.xml`. The test suites start their own applications, so you can leave Docker Compose stopped.

| Cucumber suite | Run from | What it checks | Test environment |
| --- | --- | --- | --- |
| `CrmComponentIT` | `gym-crm` | Registration, login and lockout, profile permissions, logout, training creation and agenda filters | CRM on a random HTTP port with in-memory H2 |
| `ReportsComponentIT` | `gym-reports` | Monthly totals and filters, cancellations, duplicate and out-of-order events, profile changes and dead-letter reasons | Reports with ActiveMQ Classic and a MongoDB replica set |
| `CrmReportsIntegrationIT` | `gym-crm` | Training changes and workload queries through the public CRM API, including missing data and service recovery | CRM, the Reports JAR, MySQL, ActiveMQ Classic and MongoDB |

## A. Run the full verification

Build Reports first. Passing the resulting JAR to CRM enables the cross-service suite. Running `mvn clean verify` in CRM alone excludes that suite.

```powershell
Set-Location 'C:\Projects\epam-sp\gym-reports' -ErrorAction Stop
.\mvnw.cmd clean verify
if ($LASTEXITCODE -ne 0) { throw 'Gym Reports verification failed.' }

Set-Location '..\gym-crm' -ErrorAction Stop
mvn clean verify '-Dgym.reports.jar=../gym-reports/target/gym-reports-1.0-SNAPSHOT.jar'
if ($LASTEXITCODE -ne 0) { throw 'Gym CRM verification failed.' }
```

Expect `BUILD SUCCESS` in both repositories. Check the [three Cucumber reports](#reports-and-coverage) for executed scenarios and the JaCoCo results for each service. The optional Workload parity test requires a separate `gym.workload.jar` and may appear as skipped. See [Messaging test commands](messaging-operations.md#test-commands) for that comparison and broker recovery checks.

## B. Test a single endpoint

This example selects the three scenarios for `POST /api/v1/auth/login`. Expect a successful login, rejection of an incorrect password and a temporary lockout after three failed attempts.

```powershell
Set-Location 'C:\Projects\epam-sp\gym-crm' -ErrorAction Stop
mvn test-compile failsafe:integration-test failsafe:verify '-Dit.test=CrmComponentIT' '-Dgroups=post_login'
if ($LASTEXITCODE -ne 0) { throw 'Login scenario verification failed.' }
```

The feature files use `@post_login`. Pass the tag without `@` to `-Dgroups`. For another endpoint, replace `post_login` in the command above. The tag identifies the behavior under test, so a scenario that signs in only to prepare a booking uses the booking tag.

| CRM component endpoint | Group |
| --- | --- |
| `POST /api/v1/trainees` | `post_trainees` |
| `POST /api/v1/trainers` | `post_trainers` |
| `POST /api/v1/auth/login` | `post_login` |
| `POST /api/v1/auth/logout` | `post_logout` |
| `GET /api/v1/trainees/{username}` | `get_trainee_profile` |
| `POST /api/v1/trainings` | `post_trainings` |
| `GET /api/v1/trainees/{username}/trainings` | `get_trainee_trainings` |

In `CrmReportsIntegrationIT`, `get_trainer_workload` covers `GET /api/v1/reports/trainers/{trainerUsername}/workload`. In `ReportsComponentIT`, use `get_trainer_workload` for JMS queries or `trainer_workload` for event processing and rejected deliveries. Add the group filter to the command for the corresponding suite.

## C. Test CRM and Reports together

Use the Reports JAR built in step A. Rebuild it after changing Reports.

```powershell
Set-Location 'C:\Projects\epam-sp\gym-crm' -ErrorAction Stop
mvn test-compile failsafe:integration-test failsafe:verify '-Dit.test=CrmReportsIntegrationIT' '-Dgym.reports.jar=../gym-reports/target/gym-reports-1.0-SNAPSHOT.jar'
if ($LASTEXITCODE -ne 0) { throw 'CRM and Reports integration verification failed.' }
```

Expect three passing scenarios in `crm-reports-integration.html`.

1. A 60-minute booking and a 45-minute booking for the same trainer and month bring the total to 105 minutes. Deleting the second trainee brings it back to 60. Check the sequence **60 → 105 → 60 minutes** and **1.00 → 1.75 → 1.00 hours**. The first booking stays on the agenda.
2. A workload query for an unknown trainer returns `404`.
3. When Reports stops responding, CRM returns `503` after the query times out. Once Reports restarts, the original workload is available again.

## Run one component

From `gym-crm`, run the 15 CRM HTTP scenarios with H2.

```powershell
mvn test-compile failsafe:integration-test failsafe:verify '-Dit.test=CrmComponentIT'
```

From `gym-reports`, run the 12 Reports JMS scenarios with Docker running.

```powershell
.\mvnw.cmd test-compile failsafe:integration-test failsafe:verify '-Dit.test=ReportsComponentIT'
```

## Run unit tests

Run these from the indicated repository roots. Both commands run Surefire and generate a JaCoCo report without Docker. The `clean` phase removes previous build outputs, including the Reports JAR in `gym-reports`.

| Directory | PowerShell command |
| --- | --- |
| `gym-crm` | `mvn clean test jacoco:report` |
| `gym-reports` | `.\mvnw.cmd clean test jacoco:report` |

## Reports and coverage

Open the HTML files in a browser. Paths below are relative to the indicated repository.

| Result | Repository | Path |
| --- | --- | --- |
| CRM component scenarios | `gym-crm` | `target/cucumber/crm-component.html` |
| Reports component scenarios | `gym-reports` | `target/cucumber/reports-component.html` |
| Cross-service scenarios | `gym-crm` | `target/cucumber/crm-reports-integration.html` |
| Surefire unit test results | Each | `target/surefire-reports/` |
| Failsafe component and integration results | Each | `target/failsafe-reports/` |
| JaCoCo unit test coverage | Each | `target/site/jacoco/index.html` |

In the **Total** row of each JaCoCo report, find **Lines** and the **Missed** column immediately to its left. Calculate `100 × (Lines - Missed) / Lines`. During `verify`, JaCoCo enforces **at least 80% unit-test line coverage per repository**. Cucumber runs through Failsafe and contributes its own scenario results.

A filtered run replaces the HTML report for the selected suite. Repeat step A after the individual checks to regenerate all three complete reports.

## Troubleshooting

| Symptom | What to check |
| --- | --- |
| Maven `clean` cannot delete a Cucumber report on Windows | Wait for any other test run in the same repository to finish. Close any viewer holding the file open, then retry the command. |
| Testcontainers cannot connect to Docker | Run `docker version` from the same terminal. Confirm that the server responds and Docker is using Linux containers. |
| Reports cannot find the broker configuration | Check that the sibling CRM checkout contains `docker/activemq/activemq.xml` and run the command from the Reports root. |
| Missing or unreadable Reports JAR, or no cross-service report | Run the Reports build in step A, check `gym-reports/target/gym-reports-1.0-SNAPSHOT.jar` and pass `-Dgym.reports.jar` from the CRM root. |
| A filter selects zero scenarios | Check the suite name and tag spelling. Omit `@` from the group, then run the entire suite without `-Dgroups` to confirm discovery. |
