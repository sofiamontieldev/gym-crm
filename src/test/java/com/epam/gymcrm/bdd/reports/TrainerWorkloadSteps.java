package com.epam.gymcrm.bdd.reports;

import com.epam.gymcrm.api.TransactionLoggingFilter;
import com.epam.gymcrm.bdd.CrmHttpClient;
import io.cucumber.java.Before;
import io.cucumber.java.Scenario;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import io.restassured.response.Response;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.YearMonth;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.epam.gymcrm.bdd.CrmHttpClient.accessToken;
import static com.epam.gymcrm.bdd.CrmHttpClient.registeredAccount;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

public class TrainerWorkloadSteps {

    private static final YearMonth MONTH = YearMonth.of(2026, 10);
    private static final Duration PROJECTION_TIMEOUT = Duration.ofSeconds(40);
    private static final JsonMapper JSON = JsonMapper.shared();

    private final CrmHttpClient crm;
    private final ReportsRuntime reports;

    private Scenario scenario;
    private String trainer;
    private SignedInTrainee firstTrainee;
    private SignedInTrainee secondTrainee;
    private CrmHttpClient.Session retainedSession;
    private Response reply;
    private long outageWaitMillis;

    public TrainerWorkloadSteps(@LocalServerPort int port, ReportsRuntime reports) {
        this.crm = new CrmHttpClient(port);
        this.reports = reports;
    }

    @Before
    public void rememberScenario(Scenario scenario) {
        this.scenario = scenario;
    }

    @Given("a registered trainer named {word} {word}")
    public void registerTrainer(String firstName, String lastName) {
        trainer = registeredAccount(crm.registerTrainer(firstName, lastName, "FITNESS")).username();
    }

    @Given("a signed-in trainee named {word} {word}")
    public void signInFirstTrainee(String firstName, String lastName) {
        firstTrainee = registerAndSignIn(firstName, lastName);
    }

    @Given("another signed-in trainee named {word} {word}")
    public void signInSecondTrainee(String firstName, String lastName) {
        secondTrainee = registerAndSignIn(firstName, lastName);
    }

    @Given("the trainer already has a reported {int}-minute session named {string}")
    public void seedReport(int minutes, String name) throws IOException, InterruptedException {
        bookFirstSession(minutes, name);
        verifyWorkload(minutes, BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(60), 2, RoundingMode.HALF_UP));
    }

    @When("the first trainee books a {int}-minute session named {string}")
    public void bookFirstSession(int minutes, String name) throws IOException, InterruptedException {
        retainedSession = new CrmHttpClient.Session(name, MONTH.atDay(15).toString(), minutes);
        book(firstTrainee, retainedSession);
    }

    @When("the second trainee books a {int}-minute session named {string} in the same month")
    public void bookSecondSession(int minutes, String name) throws IOException, InterruptedException {
        book(secondTrainee, new CrmHttpClient.Session(name, MONTH.atDay(20).toString(), minutes));
    }

    @When("the second trainee deletes their own account")
    public void deleteSecondTrainee() {
        crm.deleteTrainee(secondTrainee.username(), secondTrainee.token()).then().statusCode(200);
    }

    @When("the trainee requests the workload of an unknown trainer")
    public void queryUnknownTrainer() {
        reply = crm.workload(firstTrainee.token(), "unknown-trainer-" + UUID.randomUUID(), MONTH);
    }

    @When("the trainee requests the workload while Reports is stopped")
    public void queryDuringOutage() throws IOException, InterruptedException {
        try {
            reports.stop();
            reports.verifyBrokerAvailable();
            long started = System.nanoTime();
            reply = crm.workload(firstTrainee.token(), trainer, MONTH);
            outageWaitMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            reports.verifyBrokerAvailable();
        } finally {
            reports.start();
        }
    }

    @Then("the reported workload is {int} minutes and {bigdecimal} hours")
    public void verifyWorkload(int expectedMinutes, BigDecimal expectedHours) throws InterruptedException {
        long deadline = System.nanoTime() + PROJECTION_TIMEOUT.toNanos();
        Response observed;
        do {
            observed = crm.workload(firstTrainee.token(), trainer, MONTH);
            if (hasExpectedPeriod(observed, expectedMinutes, expectedHours)) {
                scenario.log("CRM returned %d minutes and %s hours for %s."
                        .formatted(expectedMinutes, expectedHours.toPlainString(), MONTH));
                return;
            }
            Thread.sleep(150);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Expected CRM to return %d minutes and %s hours for %s in %s."
                .formatted(expectedMinutes, expectedHours.toPlainString(), trainer, MONTH)
                + " Last observed HTTP " + observed.statusCode() + " with body " + observed.asString());
    }

    @Then("the first trainee still has only their original session in the agenda")
    public void verifyRetainedAgenda() {
        crm.agenda(firstTrainee.token(), firstTrainee.username(),
                        MONTH.atDay(1).toString(), MONTH.atEndOfMonth().toString())
                .then().statusCode(200)
                .body("$", hasSize(1))
                .body("[0].trainingName", equalTo(retainedSession.name()))
                .body("[0].trainingDate", equalTo(retainedSession.date()))
                .body("[0].trainingDuration", equalTo(retainedSession.minutes()))
                .body("[0].trainerName", equalTo(trainer));
    }

    @Then("CRM reports that no workload was found for the trainer")
    public void verifyMissingWorkload() throws IOException, InterruptedException {
        reply.then().statusCode(404).contentType("application/problem+json")
                .body("detail", equalTo("No workload report was found for this trainer."));
        UUID trace = UUID.fromString(reply.header(TransactionLoggingFilter.HEADER));
        reports.awaitQueryStatus(trace, 404);
        scenario.log("Reports returned 404 on reports.queries for HTTP transaction " + trace + ".");
    }

    @Then("CRM reports that Reports is unavailable after the query times out")
    public void verifyServiceUnavailable() {
        reply.then().statusCode(503).contentType("application/problem+json")
                .body("detail", equalTo("gym-reports is unavailable"));
        assertThat(outageWaitMillis).as("Elapsed time in milliseconds with Reports stopped and ActiveMQ available")
                .isGreaterThanOrEqualTo(CrmReportsSpring.REQUEST_TIMEOUT_MILLIS);
        scenario.log("ActiveMQ remained available and CRM returned 503 after " + outageWaitMillis + " ms.");
    }

    private SignedInTrainee registerAndSignIn(String firstName, String lastName) {
        var account = registeredAccount(crm.registerTrainee(firstName, lastName));
        return new SignedInTrainee(account.username(), accessToken(crm.login(account.username(), account.password())));
    }

    private void book(SignedInTrainee trainee, CrmHttpClient.Session session)
            throws IOException, InterruptedException {
        Response booking = crm.createTraining(trainee.token(), trainee.username(), trainer, session);
        booking.then().statusCode(200);
        UUID trace = UUID.fromString(booking.header(TransactionLoggingFilter.HEADER));
        reports.awaitTrainingProcessed(trace);
        scenario.log("CRM accepted the booking and Reports logged its processing at INFO for transaction " + trace + ".");
    }

    private boolean hasExpectedPeriod(Response observed, int expectedMinutes, BigDecimal expectedHours) {
        if (observed.statusCode() != 200) {
            return false;
        }
        var report = JSON.readTree(observed.asString());
        var periods = report.path("periods");
        var period = periods.path(0);
        var minutes = period.path("trainingDuration");
        var hours = period.path("trainingHours");
        return trainer.equals(report.path("trainerUsername").asString())
                && periods.isArray() && periods.size() == 1
                && period.path("year").asInt() == MONTH.getYear()
                && period.path("month").asInt() == MONTH.getMonthValue()
                && minutes.isIntegralNumber() && minutes.longValue() == expectedMinutes
                && hours.isNumber() && hours.decimalValue().compareTo(expectedHours) == 0;
    }

    private record SignedInTrainee(String username, String token) {
    }
}
