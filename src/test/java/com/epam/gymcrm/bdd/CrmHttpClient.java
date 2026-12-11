package com.epam.gymcrm.bdd;

import io.restassured.config.RestAssuredConfig;
import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;

import java.time.Duration;
import java.time.YearMonth;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static io.restassured.config.HttpClientConfig.httpClientConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.blankOrNullString;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;

public final class CrmHttpClient {

    private static final RestAssuredConfig WORKLOAD_TIMEOUTS = RestAssuredConfig.config().httpClient(
            httpClientConfig().connectTimeout(Duration.ofSeconds(2)).readTimeout(Duration.ofSeconds(6)));

    private final int port;

    public CrmHttpClient(int port) {
        this.port = port;
    }

    public Response registerTrainee(String firstName, String lastName) {
        return given().port(port).contentType(ContentType.JSON)
                .body(Map.of("firstName", firstName, "lastName", lastName))
                .when().post("/api/v1/trainees");
    }

    public Response registerTrainer(String firstName, String lastName, String specialization) {
        return given().port(port).contentType(ContentType.JSON)
                .body(Map.of("firstName", firstName, "lastName", lastName, "specialization", specialization))
                .when().post("/api/v1/trainers");
    }

    public Response login(String username, String password) {
        return given().port(port).contentType(ContentType.JSON)
                .body(Map.of("username", username, "password", password))
                .when().post("/api/v1/auth/login");
    }

    public Response profile(String username, String token) {
        RequestSpecification request = given().port(port);
        if (token != null) {
            request.auth().oauth2(token);
        }
        return request.when().get("/api/v1/trainees/{username}", username);
    }

    public Response logout(String token) {
        return given().port(port).auth().oauth2(token).when().post("/api/v1/auth/logout");
    }

    public Response deleteTrainee(String username, String token) {
        return given().port(port).auth().oauth2(token).when().delete("/api/v1/trainees/{username}", username);
    }

    public Response workload(String token, String trainer, YearMonth month) {
        return given().port(port).config(WORKLOAD_TIMEOUTS).auth().oauth2(token)
                .queryParam("year", month.getYear()).queryParam("month", month.getMonthValue())
                .when().get("/api/v1/reports/trainers/{username}/workload", trainer);
    }

    public Response createTraining(String token, String trainee, String trainer, Session session) {
        return given().port(port).auth().oauth2(token).contentType(ContentType.JSON)
                .body(Map.of(
                        "traineeUsername", trainee,
                        "trainerUsername", trainer,
                        "trainingName", session.name(),
                        "trainingDate", session.date(),
                        "trainingDuration", session.minutes()))
                .when().post("/api/v1/trainings");
    }

    public Response agenda(String token, String trainee, String fromDate, String toDate) {
        return given().port(port).auth().oauth2(token)
                .queryParam("fromDate", fromDate)
                .queryParam("toDate", toDate)
                .when().get("/api/v1/trainees/{username}/trainings", trainee);
    }

    public static Account registeredAccount(Response registration) {
        registration.then().statusCode(201)
                .body("username", not(blankOrNullString()))
                .body("password.length()", equalTo(10));
        return new Account(registration.path("username"), registration.path("password"));
    }

    public static String accessToken(Response login) {
        String token = login.then().statusCode(200)
                .body("tokenType", equalTo("Bearer"))
                .extract().path("accessToken");
        assertThat(token).as("Access token returned by login").isNotBlank();
        return token;
    }

    public static void assertFieldError(Response response, String field, String code) {
        response.then().statusCode(400)
                .contentType("application/problem+json")
                .body("errors[0].field", equalTo(field))
                .body("errors[0].code", equalTo(code));
    }

    public record Account(String username, String password) {
    }

    public record Session(String name, String date, int minutes) {
    }
}
