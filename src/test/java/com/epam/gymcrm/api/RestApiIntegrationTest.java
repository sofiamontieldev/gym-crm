package com.epam.gymcrm.api;

import com.epam.gymcrm.model.Trainee;
import com.epam.gymcrm.model.User;
import io.restassured.RestAssured;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class RestApiIntegrationTest {

    private final int port;
    private final SessionFactory sessionFactory;
    private final JwtDecoder jwtDecoder;

    @Autowired
    RestApiIntegrationTest(
            @LocalServerPort int port, SessionFactory sessionFactory, JwtDecoder jwtDecoder) {
        this.port = port;
        this.sessionFactory = sessionFactory;
        this.jwtDecoder = jwtDecoder;
    }

    @BeforeEach
    void configureRestAssured() {
        RestAssured.port = port;
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void executesTheCompleteRestTaskContractWithBearerTokens(CapturedOutput output) {
        Response traineeRegistration = given()
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "firstName", "Elena",
                        "lastName", "Ramirez",
                        "dateOfBirth", "1996-03-04",
                        "address", "24 Oak Street"))
                .when().post("/api/v1/trainees")
                .then().statusCode(201)
                .header("Cache-Control", containsString("no-store"))
                .body("username", not(nullValue()))
                .body("password.length()", equalTo(10))
                .extract().response();
        String trainee = traineeRegistration.path("username");
        String traineePassword = traineeRegistration.path("password");

        Response trainerRegistration = given()
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "firstName", "Mateo",
                        "lastName", "Salazar",
                        "specialization", "YOGA"))
                .when().post("/api/v1/trainers")
                .then().statusCode(201)
                .body("username", not(nullValue()))
                .body("password.length()", equalTo(10))
                .extract().response();
        String trainer = trainerRegistration.path("username");
        String trainerPassword = trainerRegistration.path("password");

        String traineeToken = login(trainee, traineePassword);
        String trainerToken = login(trainer, trainerPassword);

        given().auth().oauth2(traineeToken)
                .when().get("/actuator/health")
                .then().statusCode(200)
                .body("status", equalTo("UP"))
                .body("components.gymDatabase.status", equalTo("UP"))
                .body("components.trainingCatalog.status", equalTo("UP"));

        given().auth().oauth2(trainerToken)
                .when().get("/actuator")
                .then().statusCode(200)
                .body("_links.health", not(nullValue()));

        given().auth().oauth2(traineeToken)
                .when().get("/actuator/prometheus")
                .then().statusCode(200)
                .body(containsString("gym_profile_registrations_total"));

        given().auth().oauth2(traineeToken)
                .when().get("/api/v1/trainees/{username}", trainee)
                .then().statusCode(200)
                .body("firstName", equalTo("Elena"))
                .body("lastName", equalTo("Ramirez"))
                .body("dateOfBirth", equalTo("1996-03-04"))
                .body("address", equalTo("24 Oak Street"))
                .body("active", equalTo(true))
                .body("trainers", hasSize(0));

        given().auth().oauth2(traineeToken)
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "firstName", "Elena",
                        "lastName", "Mendoza",
                        "dateOfBirth", "1996-03-04",
                        "address", "12 Pine Avenue",
                        "active", true))
                .when().put("/api/v1/trainees/{username}", trainee)
                .then().statusCode(200)
                .body("username", equalTo(trainee))
                .body("lastName", equalTo("Mendoza"));

        given().auth().oauth2(trainerToken)
                .contentType(ContentType.JSON)
                .body(Map.of("firstName", "Mateo", "lastName", "Restrepo", "active", true))
                .when().put("/api/v1/trainers/{username}", trainer)
                .then().statusCode(200)
                .body("username", equalTo(trainer))
                .body("lastName", equalTo("Restrepo"))
                .body("specialization", equalTo("YOGA"));

        given().auth().oauth2(traineeToken)
                .when().get("/api/v1/trainees/{username}/available-trainers", trainee)
                .then().statusCode(200)
                .body("username[0]", equalTo(trainer));

        given().auth().oauth2(traineeToken)
                .contentType(ContentType.JSON)
                .body(Map.of("trainerUsernames", List.of(trainer)))
                .when().put("/api/v1/trainees/{username}/trainers", trainee)
                .then().statusCode(200)
                .body("username[0]", equalTo(trainer));

        given().auth().oauth2(trainerToken)
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "traineeUsername", trainee,
                        "trainerUsername", trainer,
                        "trainingName", "Morning Yoga",
                        "trainingDate", "2026-10-15",
                        "trainingDuration", 60))
                .when().post("/api/v1/trainings")
                .then().statusCode(200)
                .body("trainingType", equalTo("YOGA"));

        given().auth().oauth2(traineeToken)
                .queryParam("fromDate", "2026-10-01")
                .queryParam("toDate", "2026-10-31")
                .queryParam("trainerName", trainer)
                .queryParam("trainingType", "YOGA")
                .when().get("/api/v1/trainees/{username}/trainings", trainee)
                .then().statusCode(200)
                .body("trainingName[0]", equalTo("Morning Yoga"))
                .body("trainerName[0]", equalTo(trainer));

        given().auth().oauth2(trainerToken)
                .queryParam("traineeName", trainee)
                .when().get("/api/v1/trainers/{username}/trainings", trainer)
                .then().statusCode(200)
                .body("trainingName[0]", equalTo("Morning Yoga"))
                .body("traineeName[0]", equalTo(trainee));

        given().auth().oauth2(traineeToken)
                .when().get("/api/v1/training-types")
                .then().statusCode(200)
                .body("id", hasSize(5));

        String changedPassword = "NewPass123";
        given().auth().oauth2(traineeToken)
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "username", trainee,
                        "oldPassword", traineePassword,
                        "newPassword", changedPassword))
                .when().put("/api/v1/auth/password")
                .then().statusCode(200);

        given().auth().oauth2(traineeToken)
                .when().get("/api/v1/trainees/{username}", trainee)
                .then().statusCode(401);

        String changedToken = login(trainee, changedPassword);
        given().auth().oauth2(changedToken)
                .when().delete("/api/v1/trainees/{username}", trainee)
                .then().statusCode(200);

        String logs = output.getAll();
        assertThat(logs.lines()).anySatisfy(line ->
                assertThat(line).contains(" INFO ", "HTTP POST /api/v1/trainings completed with status 200"));
        assertThat(List.of(traineePassword, trainerPassword, changedPassword, traineeToken, trainerToken,
                        changedToken, "24 Oak Street", "12 Pine Avenue", "Morning Yoga").stream()
                .anyMatch(logs::contains))
                .as("Successful HTTP logs omit passwords, issued tokens and private request content")
                .isFalse();
    }

    @Test
    void exposesPublicSwaggerAndConsistentClientErrors() {
        given().when().get("/v3/api-docs")
                .then().statusCode(200)
                .body("paths.'/api/v1/trainees'.post", not(nullValue()))
                .body("components.securitySchemes.bearerAuth.scheme", equalTo("bearer"))
                .body("components.securitySchemes.bearerAuth.bearerFormat", equalTo("JWT"));

        given().contentType(ContentType.JSON).header("Accept-Language", "es-CO")
                .body(Map.of("firstName", "", "lastName", "Herrera"))
                .when().post("/api/v1/trainees")
                .then().statusCode(400)
                .contentType("application/problem+json")
                .body("detail", equalTo("Enter a first name."))
                .body("errors[0].field", equalTo("firstName"))
                .body("errors[0].code", equalTo("NotBlank"))
                .body("errors[0].message", equalTo("firstName must contain a non-whitespace character."))
                .body("transactionId", not(nullValue()));

        given().contentType(ContentType.JSON)
                .body(Map.of("username", "unknown", "password", "bad-password"))
                .when().post("/api/v1/auth/login")
                .then().statusCode(401)
                .contentType("application/problem+json")
                .body("detail", equalTo("Sign-in failed. Check your username and password and try again."));
    }

    @Test
    void exposesActionableErrorsForInvalidTrainingAndProfileFields() {
        Credentials trainee = registerTrainee("Luz", "Mendoza");
        String token = login(trainee.username(), trainee.password());

        given().auth().oauth2(token).contentType(ContentType.JSON)
                .body(Map.of("traineeUsername", trainee.username(), "trainerUsername", "Ana.Rojas",
                        "trainingName", "Yoga", "trainingDate", "2026-10-20", "trainingDuration", 0))
                .when().post("/api/v1/trainings")
                .then().statusCode(400)
                .body("detail", equalTo("Training duration must be at least 1 minute."))
                .body("errors[0].field", equalTo("trainingDuration"))
                .body("errors[0].code", equalTo("Positive"))
                .body("errors[0].message", equalTo("trainingDuration must be greater than 0."))
                .body("transactionId", not(nullValue()));

        given().contentType(ContentType.JSON).body(Map.of("firstName", "", "lastName", ""))
                .when().post("/api/v1/trainees")
                .then().statusCode(400)
                .body("detail", equalTo("Correct the listed fields and try again."))
                .body("errors.field", equalTo(List.of("firstName", "lastName")))
                .body("errors.message", equalTo(List.of("firstName must contain a non-whitespace character.",
                        "lastName must contain a non-whitespace character.")));

        String submittedValue = "private.fixture.value";
        given().contentType(ContentType.JSON)
                .body(Map.of("firstName", "Ana", "lastName", "Rojas", "specialization", submittedValue))
                .when().post("/api/v1/trainers")
                .then().statusCode(400)
                .body("detail", equalTo("Choose a training specialization from the catalog."))
                .body("errors[0].field", equalTo("specialization"))
                .body("errors[0].code", equalTo("UnsupportedValue"))
                .body("errors[0].message",
                        equalTo("specialization does not match an entry in the training type catalog."))
                .body(not(containsString(submittedValue)));
    }

    @Test
    void preservesHttpStatusAndAllowHeaderForMvcErrors() {
        Credentials trainee = registerTrainee("Ines", "Lopez");
        String token = login(trainee.username(), trainee.password());

        given().auth().oauth2(token).contentType(ContentType.JSON).body("{")
                .when().post("/api/v1/trainings")
                .then().statusCode(400).contentType("application/problem+json");

        given().auth().oauth2(token).contentType(ContentType.TEXT).body("invalid format")
                .when().post("/api/v1/trainings")
                .then().statusCode(415).contentType("application/problem+json");

        given().auth().oauth2(token).header("X-Transaction-Id", "http-method-test")
                .when().delete("/api/v1/trainings")
                .then().statusCode(405).header("Allow", containsString("POST"))
                .body("transactionId", equalTo("http-method-test"));

        given().auth().oauth2(token)
                .when().get("/api/v1/route-does-not-exist")
                .then().statusCode(404).contentType("application/problem+json");
    }

    @Test
    void enforcesThePublicEndpointAllowlistAndRejectsBasicAuthentication() {
        given().when().get("/api/v1/training-types").then().statusCode(401);
        given().when().get("/actuator/health")
                .then().statusCode(200).body("status", equalTo("UP"));
        given().when().get("/actuator/info").then().statusCode(200);
        given().when().get("/actuator/prometheus").then().statusCode(401);
        given().header("Accept-Language", "es-CO")
                .when().get("/actuator")
                .then().statusCode(401)
                .contentType("application/problem+json")
                .header("WWW-Authenticate", equalTo("Bearer"))
                .body("type", equalTo("/problems/authentication-required"))
                .body("detail", equalTo("Sign in to get an access token and send it as a Bearer token."));
        given().auth().oauth2("invalid-test-token")
                .when().get("/actuator")
                .then().statusCode(401)
                .header("WWW-Authenticate", equalTo("Bearer error=\"invalid_token\""))
                .body("type", equalTo("/problems/invalid-access-token"))
                .body("detail", equalTo("Your access token is invalid or expired. Sign in again to get a new one."));
        given().when().get("/v3/api-docs").then().statusCode(200);
        given().when().get("/h2-console/").then().statusCode(401);
        given().auth().preemptive().basic("unknown", "bad-password")
                .when().get("/api/v1/training-types")
                .then().statusCode(401);
    }

    @Test
    void preventsAuthenticatedUserFromOperatingOnAnotherProfile() {
        Credentials first = registerTrainee("Laura", "Gomez");
        Credentials second = registerTrainee("Daniel", "Torres");
        String token = login(first.username(), first.password());

        given().auth().oauth2(token)
                .when().get("/api/v1/trainees/{username}", second.username())
                .then().statusCode(403)
                .contentType("application/problem+json");
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void blocksAnAccountAfterThreeFailedLogins(CapturedOutput output) {
        Credentials credentials = registerTrainee("Bruna", "Castro");
        String incorrectPassword = "Wrong12345";

        for (int attempt = 0; attempt < 3; attempt++) {
            given().contentType(ContentType.JSON)
                    .body(Map.of(
                            "username", credentials.username(),
                            "password", incorrectPassword))
                    .when().post("/api/v1/auth/login")
                    .then().statusCode(401)
                    .body("detail", equalTo("Sign-in failed. Check your username and password and try again."));
        }

        given().contentType(ContentType.JSON)
                .body(Map.of(
                        "username", credentials.username(),
                        "password", credentials.password()))
                .when().post("/api/v1/auth/login")
                .then().statusCode(401);

        String logs = output.getAll();
        assertThat(logs.lines()).anySatisfy(line ->
                assertThat(line).contains(" WARN ", "HTTP POST /api/v1/auth/login completed with status 401"));
        assertThat(List.of(incorrectPassword, credentials.password()).stream().anyMatch(logs::contains))
                .as("Rejected sign-in logs omit both passwords")
                .isFalse();
    }

    @Test
    void logoutInvalidatesEveryTokenPreviouslyIssuedToTheUser() {
        Credentials credentials = registerTrainee("Paula", "Mora");
        String firstToken = login(credentials.username(), credentials.password());
        String secondToken = login(credentials.username(), credentials.password());

        given().auth().oauth2(firstToken)
                .when().post("/api/v1/auth/logout")
                .then().statusCode(204);

        given().auth().oauth2(firstToken)
                .when().get("/api/v1/training-types")
                .then().statusCode(401);
        given().auth().oauth2(secondToken)
                .when().get("/api/v1/training-types")
                .then().statusCode(401);
    }

    @Test
    void loginIssuesUserIdAsTokenSubject() {
        Credentials credentials = registerTrainee("Monica", "Paz");
        Jwt token = jwtDecoder.decode(login(credentials.username(), credentials.password()));
        User user = sessionFactory.fromTransaction(session -> session.createSelectionQuery(
                        "from User where username = :username", User.class)
                .setParameter("username", credentials.username())
                .getSingleResult());

        assertEquals(user.getId().toString(), token.getSubject());
        assertEquals("user_id", token.getClaimAsString("sub_type"));
    }

    @Test
    void formerAccountTokenCannotAccessReplacementWithTheSameUsernameAndVersion() {
        Credentials credentials = registerTrainee("Rosa", "Navas");
        String formerToken = login(credentials.username(), credentials.password());
        Jwt formerJwt = jwtDecoder.decode(formerToken);
        Long formerId = Long.valueOf(formerJwt.getSubject());
        User formerUser = sessionFactory.fromTransaction(session -> session.find(User.class, formerId));

        given().auth().oauth2(formerToken)
                .when().delete("/api/v1/trainees/{username}", credentials.username())
                .then().statusCode(200);

        User replacement = new User.Builder()
                .setFirstName(formerUser.getFirstName())
                .setLastName(formerUser.getLastName())
                .setUsername(credentials.username())
                .setPassword(formerUser.getPasswordHash())
                .setRole(formerUser.getRole())
                .setActive(true)
                .build();
        sessionFactory.inTransaction(session ->
                session.persist(new Trainee(replacement, LocalDate.of(1996, 3, 4), "24 Oak Street")));

        String replacementToken = login(credentials.username(), credentials.password());
        Jwt replacementJwt = jwtDecoder.decode(replacementToken);
        assertNotEquals(formerJwt.getSubject(), replacementJwt.getSubject());
        assertEquals(formerJwt.getClaims().get("ver"), replacementJwt.getClaims().get("ver"));

        given().auth().oauth2(formerToken)
                .when().get("/api/v1/trainees/{username}", credentials.username())
                .then().statusCode(401);
        given().auth().oauth2(replacementToken)
                .when().get("/api/v1/trainees/{username}", credentials.username())
                .then().statusCode(200);
    }

    @Test
    void deactivationInvalidatesTheCurrentTokenAndPreventsNewLogin() {
        Credentials credentials = registerTrainee("Lucia", "Vega");
        String token = login(credentials.username(), credentials.password());

        given().auth().oauth2(token)
                .contentType(ContentType.JSON)
                .body(Map.of("active", false))
                .when().patch("/api/v1/users/{username}/status", credentials.username())
                .then().statusCode(200);

        given().auth().oauth2(token)
                .when().get("/api/v1/trainees/{username}", credentials.username())
                .then().statusCode(401);
        given().contentType(ContentType.JSON)
                .body(Map.of(
                        "username", credentials.username(),
                        "password", credentials.password()))
                .when().post("/api/v1/auth/login")
                .then().statusCode(401);
    }

    @Test
    void handlesCorsPreflightBeforeAuthentication() {
        given().header("Origin", "http://localhost:3000")
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "Authorization")
                .when().options("/api/v1/training-types")
                .then().statusCode(200)
                .header("Access-Control-Allow-Origin", "http://localhost:3000")
                .header("Access-Control-Allow-Headers", containsString("Authorization"));

        given().header("Origin", "https://untrusted.example")
                .header("Access-Control-Request-Method", "GET")
                .when().options("/api/v1/training-types")
                .then().statusCode(403)
                .header("Access-Control-Allow-Origin", nullValue());
    }

    private static String login(String username, String password) {
        return given().contentType(ContentType.JSON)
                .body(Map.of("username", username, "password", password))
                .when().post("/api/v1/auth/login")
                .then().statusCode(200)
                .header("Cache-Control", containsString("no-store"))
                .body("tokenType", equalTo("Bearer"))
                .body("expiresIn", equalTo(1800))
                .body("accessToken", not(nullValue()))
                .extract().path("accessToken");
    }

    private static Credentials registerTrainee(String firstName, String lastName) {
        Response response = given()
                .contentType(ContentType.JSON)
                .body(Map.of(
                        "firstName", firstName,
                        "lastName", lastName,
                        "dateOfBirth", "1996-03-04",
                        "address", "24 Oak Street"))
                .when().post("/api/v1/trainees")
                .then().statusCode(201)
                .extract().response();

        return new Credentials(response.path("username"), response.path("password"));
    }

    private record Credentials(String username, String password) {
    }
}
