package com.epam.gymcrm.bdd.component;

import com.epam.gymcrm.bdd.CrmHttpClient;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import io.restassured.response.Response;
import org.springframework.boot.test.web.server.LocalServerPort;

import static com.epam.gymcrm.bdd.CrmHttpClient.accessToken;
import static com.epam.gymcrm.bdd.CrmHttpClient.registeredAccount;
import static org.hamcrest.Matchers.equalTo;

public class TraineeAccountSteps {

    private static final String INCORRECT_PASSWORD = "wrong-password";

    private final CrmHttpClient crm;

    private CrmHttpClient.Account trainee;
    private String otherUsername;
    private String firstName;
    private String lastName;
    private String token;
    private Response response;

    public TraineeAccountSteps(@LocalServerPort int port) {
        this.crm = new CrmHttpClient(port);
    }

    @Given("a registered trainee named {word} {word}")
    public void registerTrainee(String firstName, String lastName) {
        this.firstName = firstName;
        this.lastName = lastName;
        trainee = registeredAccount(crm.registerTrainee(firstName, lastName));
    }

    @Given("another registered trainee named {word} {word}")
    public void registerAnotherTrainee(String firstName, String lastName) {
        otherUsername = registeredAccount(crm.registerTrainee(firstName, lastName)).username();
    }

    @Given("the trainee is signed in")
    public void signIn() {
        token = accessToken(crm.login(trainee.username(), trainee.password()));
    }

    @Given("the trainee has made {int} unsuccessful sign-in attempts")
    public void failToSignIn(int attempts) {
        for (int attempt = 0; attempt < attempts; attempt++) {
            crm.login(trainee.username(), INCORRECT_PASSWORD).then().statusCode(401);
        }
    }

    @When("the trainee logs in with the credentials from registration")
    public void logIn() {
        response = crm.login(trainee.username(), trainee.password());
    }

    @When("the trainee logs in with an incorrect password")
    public void logInWithIncorrectPassword() {
        response = crm.login(trainee.username(), INCORRECT_PASSWORD);
    }

    @When("the trainee requests their own profile")
    public void requestOwnProfile() {
        response = crm.profile(trainee.username(), token);
    }

    @When("the profile is requested without a token")
    public void requestProfileWithoutAuthentication() {
        response = crm.profile(trainee.username(), null);
    }

    @When("the signed-in trainee requests the other trainee's profile")
    public void requestOtherProfile() {
        response = crm.profile(otherUsername, token);
    }

    @When("the trainee logs out")
    public void logOut() {
        response = crm.logout(token);
    }

    @Then("the trainee receives a token that grants access to their profile")
    public void verifyProfileAccess() {
        assertOwnProfile(crm.profile(trainee.username(), accessToken(response)));
    }

    @Then("the sign-in is rejected")
    public void verifyRejectedSignIn() {
        response.then().statusCode(401)
                .contentType("application/problem+json")
                .body("detail", equalTo("Sign-in failed. Check your username and password and try again."));
    }

    @Then("the profile shows the trainee's name and active status")
    public void verifyOwnProfile() {
        assertOwnProfile(response);
    }

    @Then("sign-in is required to view the profile")
    public void verifyAuthenticationRequired() {
        response.then().statusCode(401).contentType("application/problem+json");
    }

    @Then("access to the other trainee's profile is denied")
    public void verifyAccessDenied() {
        response.then().statusCode(403).contentType("application/problem+json");
    }

    @Then("logout succeeds")
    public void verifyLogout() {
        response.then().statusCode(204);
    }

    @Then("the token issued before logout is rejected")
    public void verifyRevokedToken() {
        crm.profile(trainee.username(), token).then().statusCode(401)
                .contentType("application/problem+json");
    }

    private void assertOwnProfile(Response profile) {
        profile.then().statusCode(200)
                .body("firstName", equalTo(firstName))
                .body("lastName", equalTo(lastName))
                .body("active", equalTo(true));
    }
}
