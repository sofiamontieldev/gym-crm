
package com.epam.gymcrm.api;

import com.epam.gymcrm.api.dto.ApiDtos;
import com.epam.gymcrm.model.Trainee;
import com.epam.gymcrm.model.Trainer;
import com.epam.gymcrm.model.Training;
import com.epam.gymcrm.model.TrainingType;
import com.epam.gymcrm.security.ApiAccessService;
import com.epam.gymcrm.security.JwtToken;
import com.epam.gymcrm.service.AuthenticationService;
import com.epam.gymcrm.service.RegistrationResult;
import com.epam.gymcrm.service.TraineeService;
import com.epam.gymcrm.service.TrainerService;
import com.epam.gymcrm.service.TrainingService;
import com.epam.gymcrm.service.TrainingTypeService;
import com.epam.gymcrm.service.UserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgendaApiTest {

    private static final String TRAINER_USERNAME = "ana.rojas";
    private static final String TRAINEE_USERNAME = "luz.castro";
    private static final LocalDate DATE = LocalDate.of(2026, 10, 20);
    private final TrainingType yoga = mock(TrainingType.class);
    private final Trainer trainer = mock(Trainer.class);
    private final Trainee trainee = mock(Trainee.class);
    private final Training training = mock(Training.class);
    private final Authentication authentication = mock(Authentication.class);
    private final ApiAccessService access = mock(ApiAccessService.class);
    private final TrainingService trainings = mock(TrainingService.class);
    private final ApiMapper mapper = new ApiMapper();

    @BeforeEach
    void agenda() {
        when(yoga.getName()).thenReturn("YOGA");
        when(yoga.getId()).thenReturn(3L);
        when(trainee.getUsername()).thenReturn(TRAINEE_USERNAME);
        when(trainee.getFirstName()).thenReturn("Luz");
        when(trainee.getLastName()).thenReturn("Castro");
        when(trainee.getAddress()).thenReturn("24 Oak Street");
        when(trainee.getDateOfBirth()).thenReturn(DATE.minusYears(25));
        when(trainee.isActive()).thenReturn(true);
        when(trainee.getTrainers()).thenReturn(Set.of(trainer));
        when(trainer.getUsername()).thenReturn(TRAINER_USERNAME);
        when(trainer.getFirstName()).thenReturn("Ana");
        when(trainer.getLastName()).thenReturn("Rojas");
        when(trainer.getTrainees()).thenReturn(Set.of(trainee));
        when(trainer.getSpecialization()).thenReturn(yoga);
        when(trainer.isActive()).thenReturn(true);
        when(training.getTrainee()).thenReturn(trainee);
        when(training.getTrainer()).thenReturn(trainer);
        when(training.getTrainingType()).thenReturn(yoga);
        when(training.getTrainingName()).thenReturn("Yoga");
        when(training.getTrainingDate()).thenReturn(DATE);
        when(training.getTrainingDuration()).thenReturn(45);
    }

    @Test
    void preservesLuzProfileRegistrationAssignmentsAndTrainingResponses() {
        TraineeService service = mock(TraineeService.class);
        var controller = new TraineeController(service, trainings, mapper, access);
        LocalDate birthDate = DATE.minusYears(25);
        when(service.registerTrainee("Luz", "Castro", birthDate, "24 Oak Street"))
                .thenReturn(new RegistrationResult<>(trainee, TRAINEE_USERNAME, "generated"));
        var response = controller.register(new ApiDtos.TraineeRegistrationRequest("Luz", "Castro", birthDate, "24 Oak Street"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody()).isEqualTo(new ApiDtos.CredentialsResponse(TRAINEE_USERNAME, "generated"));

        when(service.selectTrainee(TRAINEE_USERNAME)).thenReturn(trainee);
        var trainerSummary = new ApiDtos.TrainerSummary(TRAINER_USERNAME, "Ana", "Rojas", "YOGA");
        assertThat(controller.get(authentication, TRAINEE_USERNAME)).isEqualTo(
                new ApiDtos.TraineeProfileResponse("Luz", "Castro", birthDate, "24 Oak Street", true, List.of(trainerSummary)));
        when(service.updateTrainee(TRAINEE_USERNAME, "Luz", "Castro", birthDate, "24 Oak Street", true)).thenReturn(trainee);
        assertThat(controller.update(authentication, TRAINEE_USERNAME,
                new ApiDtos.TraineeUpdateRequest("Luz", "Castro", birthDate, "24 Oak Street", true))).isEqualTo(
                new ApiDtos.TraineeUpdateResponse(TRAINEE_USERNAME, "Luz", "Castro", birthDate, "24 Oak Street", true, List.of(trainerSummary)));
        when(service.selectActiveUnassignedTrainers(TRAINEE_USERNAME)).thenReturn(List.of(trainer));
        assertThat(controller.availableTrainers(authentication, TRAINEE_USERNAME)).containsExactly(trainerSummary);
        assertThat(controller.replaceTrainers(authentication, TRAINEE_USERNAME, new ApiDtos.TrainerAssignmentsRequest(List.of(TRAINER_USERNAME))))
                .containsExactly(trainerSummary);
        verify(service).replaceTrainers(TRAINEE_USERNAME, List.of(TRAINER_USERNAME));

        when(trainings.selectTraineeTrainings(TRAINEE_USERNAME, DATE, DATE, TRAINER_USERNAME, "YOGA")).thenReturn(List.of(training));
        assertThat(controller.trainings(authentication, TRAINEE_USERNAME, DATE, DATE, TRAINER_USERNAME, "YOGA"))
                .containsExactly(new ApiDtos.TrainingResponse("Yoga", DATE, "YOGA", 45, TRAINEE_USERNAME, TRAINER_USERNAME));
        assertThat(controller.delete(authentication, TRAINEE_USERNAME)).isEqualTo(new ApiDtos.MessageResponse("Trainee deleted"));
        verify(service).deleteTrainee(TRAINEE_USERNAME);
        verify(access, org.mockito.Mockito.times(6)).requireActiveSelf(authentication, TRAINEE_USERNAME);
    }

    @Test
    void preservesAnaProfileAndAuthenticatedTrainingContract() {
        TrainerService service = mock(TrainerService.class);
        var controller = new TrainerController(service, trainings, mapper, access);
        when(service.registerTrainer("Ana", "Rojas", "YOGA")).thenReturn(new RegistrationResult<>(trainer, TRAINER_USERNAME, "generated"));
        assertThat(controller.register(new ApiDtos.TrainerRegistrationRequest("Ana", "Rojas", "YOGA")).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        when(service.selectTrainer(TRAINER_USERNAME)).thenReturn(trainer);
        var traineeSummary = new ApiDtos.TraineeSummary(TRAINEE_USERNAME, "Luz", "Castro");
        assertThat(controller.get(authentication, TRAINER_USERNAME)).isEqualTo(
                new ApiDtos.TrainerProfileResponse("Ana", "Rojas", "YOGA", true, List.of(traineeSummary)));
        when(service.updateTrainer(TRAINER_USERNAME, "Ana", "Rojas", true)).thenReturn(trainer);
        assertThat(controller.update(authentication, TRAINER_USERNAME, new ApiDtos.TrainerUpdateRequest("Ana", "Rojas", true)))
                .isEqualTo(new ApiDtos.TrainerUpdateResponse(TRAINER_USERNAME, "Ana", "Rojas", "YOGA", true, List.of(traineeSummary)));
        when(trainings.selectTrainerTrainings(TRAINER_USERNAME, DATE, DATE, TRAINEE_USERNAME)).thenReturn(List.of(training));
        var expected = new ApiDtos.TrainingResponse("Yoga", DATE, "YOGA", 45, TRAINEE_USERNAME, TRAINER_USERNAME);
        assertThat(controller.trainings(authentication, TRAINER_USERNAME, DATE, DATE, TRAINEE_USERNAME)).containsExactly(expected);

        var trainingController = new TrainingController(trainings, mapper, access);
        when(trainings.createTraining(TRAINEE_USERNAME, TRAINER_USERNAME, "Yoga", DATE, 45)).thenReturn(training);
        assertThat(trainingController.create(authentication,
                new ApiDtos.TrainingCreateRequest(TRAINEE_USERNAME, TRAINER_USERNAME, "Yoga", DATE, 45))).isEqualTo(expected);
        verify(access).requireActive(authentication);

        var typeService = mock(TrainingTypeService.class);
        when(typeService.findAll()).thenReturn(List.of(yoga));
        assertThat(new TrainingTypeController(typeService, mapper, access).findAll(authentication))
                .containsExactly(new ApiDtos.TrainingTypeResponse(3L, "YOGA"));
    }

    @Test
    void preservesAnaLoginPasswordLogoutAndStatusResponses() {
        AuthenticationService service = mock(AuthenticationService.class);
        var auth = new AuthController(service, access);
        when(service.login(TRAINER_USERNAME, "generated")).thenReturn(new JwtToken("opaque-token", 60));
        var token = auth.login(new ApiDtos.LoginRequest(TRAINER_USERNAME, "generated"));
        assertThat(token.getBody()).isEqualTo(new ApiDtos.TokenResponse("opaque-token", "Bearer", 60L));
        assertThat(token.getHeaders().getCacheControl()).isEqualTo("no-store");

        assertThat(auth.changePassword(authentication, new ApiDtos.PasswordChangeRequest(TRAINER_USERNAME, "old", "new")))
                .isEqualTo(new ApiDtos.MessageResponse("Password changed"));
        verify(service).changePassword(TRAINER_USERNAME, "old", "new");
        when(access.requireActiveUserId(authentication)).thenReturn(17L);
        auth.logout(authentication);
        verify(service).logout(17L);

        var users = mock(UserService.class);
        var status = new UserController(users, access);
        assertThat(status.changeStatus(authentication, TRAINER_USERNAME, new ApiDtos.StatusUpdateRequest(false)))
                .isEqualTo(new ApiDtos.MessageResponse("User deactivated"));
        verify(users).changeStatus(TRAINER_USERNAME, false);
    }
}
