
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

    private static final String ANA = "ana.rojas";
    private static final String LUZ = "luz.castro";
    private static final LocalDate DATE = LocalDate.of(2026, 10, 20);
    private final TrainingType yoga = mock(TrainingType.class);
    private final Trainer ana = mock(Trainer.class);
    private final Trainee luz = mock(Trainee.class);
    private final Training training = mock(Training.class);
    private final Authentication authentication = mock(Authentication.class);
    private final ApiAccessService access = mock(ApiAccessService.class);
    private final TrainingService trainings = mock(TrainingService.class);
    private final ApiMapper mapper = new ApiMapper();

    @BeforeEach
    void agenda() {
        when(yoga.getName()).thenReturn("YOGA");
        when(yoga.getId()).thenReturn(3L);
        when(luz.getUsername()).thenReturn(LUZ);
        when(luz.getFirstName()).thenReturn("Luz");
        when(luz.getLastName()).thenReturn("Castro");
        when(luz.getAddress()).thenReturn("Bogota");
        when(luz.getDateOfBirth()).thenReturn(DATE.minusYears(25));
        when(luz.isActive()).thenReturn(true);
        when(luz.getTrainers()).thenReturn(Set.of(ana));
        when(ana.getUsername()).thenReturn(ANA);
        when(ana.getFirstName()).thenReturn("Ana");
        when(ana.getLastName()).thenReturn("Rojas");
        when(ana.getTrainees()).thenReturn(Set.of(luz));
        when(ana.getSpecialization()).thenReturn(yoga);
        when(ana.isActive()).thenReturn(true);
        when(training.getTrainee()).thenReturn(luz);
        when(training.getTrainer()).thenReturn(ana);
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
        when(service.registerTrainee("Luz", "Castro", birthDate, "Bogota"))
                .thenReturn(new RegistrationResult<>(luz, LUZ, "generated"));
        var response = controller.register(new ApiDtos.TraineeRegistrationRequest("Luz", "Castro", birthDate, "Bogota"));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody()).isEqualTo(new ApiDtos.CredentialsResponse(LUZ, "generated"));

        when(service.selectTrainee(LUZ)).thenReturn(luz);
        var trainerSummary = new ApiDtos.TrainerSummary(ANA, "Ana", "Rojas", "YOGA");
        assertThat(controller.get(authentication, LUZ)).isEqualTo(
                new ApiDtos.TraineeProfileResponse("Luz", "Castro", birthDate, "Bogota", true, List.of(trainerSummary)));
        when(service.updateTrainee(LUZ, "Luz", "Castro", birthDate, "Bogota", true)).thenReturn(luz);
        assertThat(controller.update(authentication, LUZ,
                new ApiDtos.TraineeUpdateRequest("Luz", "Castro", birthDate, "Bogota", true))).isEqualTo(
                new ApiDtos.TraineeUpdateResponse(LUZ, "Luz", "Castro", birthDate, "Bogota", true, List.of(trainerSummary)));
        when(service.selectActiveUnassignedTrainers(LUZ)).thenReturn(List.of(ana));
        assertThat(controller.availableTrainers(authentication, LUZ)).containsExactly(trainerSummary);
        assertThat(controller.replaceTrainers(authentication, LUZ, new ApiDtos.TrainerAssignmentsRequest(List.of(ANA))))
                .containsExactly(trainerSummary);
        verify(service).replaceTrainers(LUZ, List.of(ANA));

        when(trainings.selectTraineeTrainings(LUZ, DATE, DATE, ANA, "YOGA")).thenReturn(List.of(training));
        assertThat(controller.trainings(authentication, LUZ, DATE, DATE, ANA, "YOGA"))
                .containsExactly(new ApiDtos.TrainingResponse("Yoga", DATE, "YOGA", 45, LUZ, ANA));
        assertThat(controller.delete(authentication, LUZ)).isEqualTo(new ApiDtos.MessageResponse("Trainee deleted"));
        verify(service).deleteTrainee(LUZ);
        verify(access, org.mockito.Mockito.times(6)).requireActiveSelf(authentication, LUZ);
    }

    @Test
    void preservesAnaProfileAndAuthenticatedTrainingContract() {
        TrainerService service = mock(TrainerService.class);
        var controller = new TrainerController(service, trainings, mapper, access);
        when(service.registerTrainer("Ana", "Rojas", "YOGA")).thenReturn(new RegistrationResult<>(ana, ANA, "generated"));
        assertThat(controller.register(new ApiDtos.TrainerRegistrationRequest("Ana", "Rojas", "YOGA")).getStatusCode())
                .isEqualTo(HttpStatus.CREATED);
        when(service.selectTrainer(ANA)).thenReturn(ana);
        var traineeSummary = new ApiDtos.TraineeSummary(LUZ, "Luz", "Castro");
        assertThat(controller.get(authentication, ANA)).isEqualTo(
                new ApiDtos.TrainerProfileResponse("Ana", "Rojas", "YOGA", true, List.of(traineeSummary)));
        when(service.updateTrainer(ANA, "Ana", "Rojas", true)).thenReturn(ana);
        assertThat(controller.update(authentication, ANA, new ApiDtos.TrainerUpdateRequest("Ana", "Rojas", true)))
                .isEqualTo(new ApiDtos.TrainerUpdateResponse(ANA, "Ana", "Rojas", "YOGA", true, List.of(traineeSummary)));
        when(trainings.selectTrainerTrainings(ANA, DATE, DATE, LUZ)).thenReturn(List.of(training));
        var expected = new ApiDtos.TrainingResponse("Yoga", DATE, "YOGA", 45, LUZ, ANA);
        assertThat(controller.trainings(authentication, ANA, DATE, DATE, LUZ)).containsExactly(expected);

        var trainingController = new TrainingController(trainings, mapper, access);
        when(trainings.createTraining(LUZ, ANA, "Yoga", DATE, 45)).thenReturn(training);
        assertThat(trainingController.create(authentication,
                new ApiDtos.TrainingCreateRequest(LUZ, ANA, "Yoga", DATE, 45))).isEqualTo(expected);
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
        when(service.login(ANA, "generated")).thenReturn(new JwtToken("opaque-token", 60));
        var token = auth.login(new ApiDtos.LoginRequest(ANA, "generated"));
        assertThat(token.getBody()).isEqualTo(new ApiDtos.TokenResponse("opaque-token", "Bearer", 60L));
        assertThat(token.getHeaders().getCacheControl()).isEqualTo("no-store");

        assertThat(auth.changePassword(authentication, new ApiDtos.PasswordChangeRequest(ANA, "old", "new")))
                .isEqualTo(new ApiDtos.MessageResponse("Password changed"));
        verify(service).changePassword(ANA, "old", "new");
        when(access.requireActiveUserId(authentication)).thenReturn(17L);
        auth.logout(authentication);
        verify(service).logout(17L);

        var users = mock(UserService.class);
        var status = new UserController(users, access);
        assertThat(status.changeStatus(authentication, ANA, new ApiDtos.StatusUpdateRequest(false)))
                .isEqualTo(new ApiDtos.MessageResponse("User deactivated"));
        verify(users).changeStatus(ANA, false);
    }
}
