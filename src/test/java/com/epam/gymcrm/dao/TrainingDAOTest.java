package com.epam.gymcrm.dao;

import com.epam.gymcrm.model.Trainee;
import com.epam.gymcrm.model.Trainer;
import com.epam.gymcrm.model.Training;
import com.epam.gymcrm.model.TrainingType;
import com.epam.gymcrm.model.User;
import jakarta.inject.Inject;
import org.hibernate.Hibernate;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@Transactional
@ActiveProfiles("test")
class TrainingDAOTest {

    private final SessionFactory sessionFactory;
    private final TrainingDAO trainingDAO;
    private final TrainingTypeDAO trainingTypeDAO;

    @Inject
    TrainingDAOTest(
            SessionFactory sessionFactory,
            TrainingDAO trainingDAO,
            TrainingTypeDAO trainingTypeDAO) {

        this.sessionFactory = sessionFactory;
        this.trainingDAO = trainingDAO;
        this.trainingTypeDAO = trainingTypeDAO;
    }

    private Training firstTraining;

    @BeforeEach
    void setUp() {
        Session session = sessionFactory.getCurrentSession();
        TrainingType fitness = trainingTypeDAO.findByName("FITNESS").orElseThrow();
        TrainingType yoga = trainingTypeDAO.findByName("YOGA").orElseThrow();

        Trainee firstTrainee = trainee("Valentina", "Rojas", "Valentina.Rojas");
        Trainee secondTrainee = trainee("Camila", "Rodriguez", "Camila.Rodriguez");
        Trainer fitnessTrainer = trainer("Andres", "Gomez", "Andres.Gomez", fitness);
        Trainer yogaTrainer = trainer("Camilo", "Restrepo", "Camilo.Restrepo", yoga);

        session.persist(firstTrainee);
        session.persist(secondTrainee);
        session.persist(fitnessTrainer);
        session.persist(yogaTrainer);

        firstTraining = new Training(
                firstTrainee,
                fitnessTrainer,
                "Functional Strength Training",
                fitness,
                LocalDate.of(2026, 1, 10),
                60);
        Training secondTraining = new Training(
                firstTrainee,
                yogaTrainer,
                "Morning Yoga",
                yoga,
                LocalDate.of(2026, 1, 20),
                45);
        Training thirdTraining = new Training(
                firstTrainee,
                fitnessTrainer,
                "Afternoon Cardio",
                fitness,
                LocalDate.of(2026, 2, 10),
                50);
        Training otherTraineeTraining = new Training(
                secondTrainee,
                fitnessTrainer,
                "Guided Resistance Training",
                fitness,
                LocalDate.of(2026, 1, 20),
                40);

        trainingDAO.save(firstTraining);
        trainingDAO.save(secondTraining);
        trainingDAO.save(thirdTraining);
        trainingDAO.save(otherTraineeTraining);
        session.flush();
    }

    @Test
    void findsTrainingWithRequiredAssociationsInitialized() {
        Long trainingId = firstTraining.getId();
        sessionFactory.getCurrentSession().clear();

        Training found = trainingDAO.findById(trainingId).orElseThrow();

        assertEquals("Functional Strength Training", found.getTrainingName());
        assertTrue(Hibernate.isInitialized(found.getTrainee()));
        assertTrue(Hibernate.isInitialized(found.getTrainee().getUser()));
        assertTrue(Hibernate.isInitialized(found.getTrainer()));
        assertTrue(Hibernate.isInitialized(found.getTrainer().getUser()));
        assertTrue(Hibernate.isInitialized(found.getTrainer().getSpecialization()));
        assertTrue(Hibernate.isInitialized(found.getTrainingType()));
    }

    @Test
    void filtersTraineeTrainingsWithInclusiveDatesAndOptionalCriteria() {
        List<Training> allTrainings = trainingDAO.findByTraineeCriteria(
                "Valentina.Rojas", null, null, " ", null);
        List<Training> januaryTrainings = trainingDAO.findByTraineeCriteria(
                "Valentina.Rojas",
                LocalDate.of(2026, 1, 10),
                LocalDate.of(2026, 1, 20),
                null,
                null);
        List<Training> filtered = trainingDAO.findByTraineeCriteria(
                "Valentina.Rojas",
                LocalDate.of(2026, 1, 10),
                LocalDate.of(2026, 1, 20),
                "Andres.Gomez",
                "FITNESS");

        assertEquals(
                List.of("Functional Strength Training", "Morning Yoga", "Afternoon Cardio"),
                names(allTrainings));
        assertEquals(List.of("Functional Strength Training", "Morning Yoga"), names(januaryTrainings));
        assertEquals(List.of("Functional Strength Training"), names(filtered));
        assertTrue(trainingDAO.findByTraineeCriteria(
                "Valentina.Rojas", null, null, null, "ZUMBA").isEmpty());
    }

    @Test
    void filtersTrainerTrainingsByPeriodAndTraineeUsername() {
        List<Training> filtered = trainingDAO.findByTrainerCriteria(
                "Andres.Gomez",
                LocalDate.of(2026, 1, 20),
                LocalDate.of(2026, 1, 20),
                "Camila.Rodriguez");

        assertEquals(List.of("Guided Resistance Training"), names(filtered));
        assertTrue(trainingDAO.findByTrainerCriteria(
                "Javier.Salazar", null, null, null).isEmpty());
    }

    private static List<String> names(List<Training> trainings) {
        return trainings.stream()
                .map(Training::getTrainingName)
                .toList();
    }

    private static Trainee trainee(String firstName, String lastName, String username) {
        return new Trainee(
                user(firstName, lastName, username),
                LocalDate.of(1995, 4, 12),
                "20-30 Tenth Street");
    }

    private static Trainer trainer(
            String firstName,
            String lastName,
            String username,
            TrainingType specialization) {

        return new Trainer(user(firstName, lastName, username), specialization);
    }

    private static User user(String firstName, String lastName, String username) {
        return new User.Builder()
                .setFirstName(firstName)
                .setLastName(lastName)
                .setUsername(username)
                .setPassword("Abc1234567")
                .setActive(true)
                .build();
    }
}
