package com.epam.gymcrm.bdd.component;

import com.epam.gymcrm.bdd.CrmHttpClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import io.restassured.response.Response;
import org.springframework.boot.test.web.server.LocalServerPort;

import static com.epam.gymcrm.bdd.CrmHttpClient.accessToken;
import static com.epam.gymcrm.bdd.CrmHttpClient.assertFieldError;
import static com.epam.gymcrm.bdd.CrmHttpClient.registeredAccount;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;

public class AgendaSteps {

    private final CrmHttpClient crm;

    private String trainee;
    private String trainer;
    private String specialization;
    private String token;
    private CrmHttpClient.Session existingSession;
    private CrmHttpClient.Session submittedSession;
    private Response response;

    public AgendaSteps(@LocalServerPort int port) {
        this.crm = new CrmHttpClient(port);
    }

    @Given("a signed-in trainee named {word} {word}")
    public void prepareTrainee(String firstName, String lastName) {
        var account = registeredAccount(crm.registerTrainee(firstName, lastName));
        trainee = account.username();
        token = accessToken(crm.login(trainee, account.password()));
    }

    @Given("a registered trainer named {word} {word} specializing in {word}")
    public void prepareTrainer(String firstName, String lastName, String specialization) {
        this.specialization = specialization;
        trainer = registeredAccount(crm.registerTrainer(firstName, lastName, specialization)).username();
    }

    @Given("an existing {int}-minute session named {string} on {string}")
    public void prepareExistingSession(int duration, String name, String date) {
        existingSession = new CrmHttpClient.Session(name, date, duration);
        crm.createTraining(token, trainee, trainer, existingSession).then().statusCode(200);
    }

    @When("the trainee requests a {int}-minute session named {string} on {string}")
    public void scheduleSession(int duration, String name, String date) {
        submittedSession = new CrmHttpClient.Session(name, date, duration);
        response = crm.createTraining(token, trainee, trainer, submittedSession);
    }

    @When("the trainee requests their agenda from {string} through {string}")
    public void requestAgenda(String from, String through) {
        response = crm.agenda(token, trainee, from, through);
    }

    @Then("CRM schedules the session with the trainer's specialization")
    public void verifyCreatedSession() {
        response.then().statusCode(200).body("trainingType", equalTo(specialization));
    }

    @Then("the session appears in the trainee's agenda from {string} through {string}")
    public void verifyScheduledSessionInAgenda(String from, String through) {
        assertOnlySession(from, through, submittedSession);
    }

    @Then("the agenda request is rejected for field {string} with code {string}")
    public void verifyInvalidAgendaRequest(String field, String code) {
        assertFieldError(response, field, code);
    }

    @Then("the rejection explains the minimum training duration")
    public void verifyMinimumDurationMessage() {
        response.then()
                .body("detail", equalTo("Training duration must be at least 1 minute."))
                .body("errors[0].message", equalTo("trainingDuration must be greater than 0."));
    }

    @Then("only the existing session remains in the agenda from {string} through {string}")
    public void verifyAgendaPreserved(String from, String through) {
        assertOnlySession(from, through, existingSession);
    }

    private void assertOnlySession(String from, String through, CrmHttpClient.Session session) {
        crm.agenda(token, trainee, from, through).then().statusCode(200)
                .body("$", hasSize(1))
                .body("[0].trainingName", equalTo(session.name()))
                .body("[0].trainingDate", equalTo(session.date()))
                .body("[0].trainingDuration", equalTo(session.minutes()))
                .body("[0].trainingType", equalTo(specialization))
                .body("[0].trainerName", equalTo(trainer));
    }
}
