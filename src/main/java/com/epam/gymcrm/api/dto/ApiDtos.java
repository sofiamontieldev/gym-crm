package com.epam.gymcrm.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

public final class ApiDtos {

    private ApiDtos() {
    }

    public record TraineeRegistrationRequest(
            @NotBlank(message = "Enter a first name.") String firstName,
            @NotBlank(message = "Enter a last name.") String lastName,
            LocalDate dateOfBirth,
            String address) {
    }

    public record TrainerRegistrationRequest(
            @NotBlank(message = "Enter a first name.") String firstName,
            @NotBlank(message = "Enter a last name.") String lastName,
            @NotBlank(message = "Choose a training specialization.") @Schema(example = "FITNESS") String specialization) {
    }

    public record CredentialsResponse(String username, String password) {
    }

    public record LoginRequest(
            @NotBlank(message = "Enter a username.") String username,
            @NotBlank(message = "Enter your password.") String password) {
    }

    public record TokenResponse(
            String accessToken,
            String tokenType,
            long expiresIn) {
    }

    public record PasswordChangeRequest(
            @NotBlank(message = "Enter a username.") String username,
            @NotBlank(message = "Enter your current password.") String oldPassword,
            @NotBlank(message = "Enter a new password.")
            @Size(min = 10, max = 10, message = "The new password must contain exactly 10 characters.")
            String newPassword) {
    }

    public record TraineeUpdateRequest(
            @NotBlank(message = "Enter a first name.") String firstName,
            @NotBlank(message = "Enter a last name.") String lastName,
            LocalDate dateOfBirth,
            String address,
            boolean active) {
    }

    public record TrainerUpdateRequest(
            @NotBlank(message = "Enter a first name.") String firstName,
            @NotBlank(message = "Enter a last name.") String lastName,
            boolean active) {
    }

    public record StatusUpdateRequest(@NotNull(message = "Choose whether the account should be active.") Boolean active) {
    }

    public record TrainerAssignmentsRequest(
            @NotNull(message = "Provide a list of trainer usernames.")
            List<@NotBlank(message = "Enter a username for each trainer in the list.") String> trainerUsernames) {
    }

    public record TrainingCreateRequest(
            @NotBlank(message = "Choose a trainee for the class.") String traineeUsername,
            @NotBlank(message = "Choose a trainer for the class.") String trainerUsername,
            @NotBlank(message = "Enter a name for the class.") String trainingName,
            @NotNull(message = "Choose a date for the class.") LocalDate trainingDate,
            @Positive(message = "Training duration must be at least 1 minute.") int trainingDuration) {
    }

    public record TrainerSummary(
            String username,
            String firstName,
            String lastName,
            String specialization) {
    }

    public record TraineeSummary(String username, String firstName, String lastName) {
    }

    public record TraineeProfileResponse(
            String firstName,
            String lastName,
            LocalDate dateOfBirth,
            String address,
            boolean active,
            List<TrainerSummary> trainers) {
    }

    public record TraineeUpdateResponse(
            String username,
            String firstName,
            String lastName,
            LocalDate dateOfBirth,
            String address,
            boolean active,
            List<TrainerSummary> trainers) {
    }

    public record TrainerProfileResponse(
            String firstName,
            String lastName,
            String specialization,
            boolean active,
            List<TraineeSummary> trainees) {
    }

    public record TrainerUpdateResponse(
            String username,
            String firstName,
            String lastName,
            String specialization,
            boolean active,
            List<TraineeSummary> trainees) {
    }

    public record TrainingResponse(
            String trainingName,
            LocalDate trainingDate,
            String trainingType,
            int trainingDuration,
            @Schema(description = "Username of the trainee profile") String traineeName,
            @Schema(description = "Username of the trainer profile") String trainerName) {
    }

    public record TrainingTypeResponse(Long id, String trainingTypeName) {
    }

    public record MessageResponse(String message) {
    }
}
