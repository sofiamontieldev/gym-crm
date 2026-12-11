package com.epam.gymcrm.bdd.component;

import com.epam.gymcrm.bdd.CrmHttpClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import io.restassured.response.Response;
import org.springframework.boot.test.web.server.LocalServerPort;

import static com.epam.gymcrm.bdd.CrmHttpClient.assertFieldError;
import static com.epam.gymcrm.bdd.CrmHttpClient.registeredAccount;

public class RegistrationSteps {

    private final CrmHttpClient crm;
    private String firstName;
    private String lastName;
    private String specialization;
    private Response registration;

    public RegistrationSteps(@LocalServerPort int port) {
        this.crm = new CrmHttpClient(port);
    }

    @Given("a trainee registration with the names {string} and {string}")
    public void prepareTraineeRegistration(String firstName, String lastName) {
        this.firstName = firstName;
        this.lastName = lastName;
    }

    @Given("a trainer registration for {word} {word} with specialization {string}")
    public void prepareTrainerRegistration(String firstName, String lastName, String specialization) {
        this.firstName = firstName;
        this.lastName = lastName;
        this.specialization = specialization;
    }

    @When("the trainee submits the registration")
    public void registerTrainee() {
        registration = crm.registerTrainee(firstName, lastName);
    }

    @When("the trainer submits the registration")
    public void registerTrainer() {
        registration = crm.registerTrainer(firstName, lastName, specialization);
    }

    @Then("the registration returns generated credentials")
    public void verifyRegistration() {
        registeredAccount(registration);
    }

    @Then("registration is rejected for field {string} with code {string}")
    public void verifyInvalidRegistration(String field, String code) {
        assertFieldError(registration, field, code);
    }
}
