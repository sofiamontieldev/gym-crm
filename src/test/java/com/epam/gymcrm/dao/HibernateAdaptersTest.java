
package com.epam.gymcrm.dao;

import com.epam.gymcrm.model.Trainee;
import com.epam.gymcrm.model.Trainer;
import com.epam.gymcrm.model.Training;
import com.epam.gymcrm.model.TrainingType;
import com.epam.gymcrm.model.User;
import jakarta.persistence.LockModeType;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.query.SelectionQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class HibernateAdaptersTest {

    private final SessionFactory factory = mock(SessionFactory.class);
    private final Session session = mock(Session.class);

    @BeforeEach
    void session() {
        when(factory.getCurrentSession()).thenReturn(session);
    }

    @Test
    void retrievesAnaTrainingWithOptionalFiltersAndPersistsByIdentity() {
        var repository = new TrainingDAO(factory);
        var training = mock(Training.class);
        var query = query(Training.class, training);

        when(training.getId()).thenReturn(null);
        repository.save(training);
        verify(session).persist(training);
        when(training.getId()).thenReturn(12L);
        repository.save(training);
        verify(session).merge(training);

        assertThat(repository.findById(12L)).contains(training);
        assertThat(repository.findAll()).containsExactly(training);
        LocalDate from = LocalDate.of(2026, 10, 1);
        LocalDate to = from.plusDays(30);
        assertThat(repository.findByTraineeCriteria("luz.castro", from, to, "ana.rojas", "YOGA"))
                .containsExactly(training);
        assertThat(repository.findByTrainerCriteria("ana.rojas", from, to, "luz.castro")).containsExactly(training);
        verify(session).createSelectionQuery(contains("and trainingType.name = :trainingTypeName"), eq(Training.class));
        verify(query).setParameter("trainingTypeName", "YOGA");
        verify(query, org.mockito.Mockito.times(2)).setParameter("fromDate", from);

        assertThat(repository.findByTraineeCriteria("luz.castro", null, null, "", null)).containsExactly(training);
        assertThat(repository.findByTrainerCriteria("ana.rojas", null, null, "")).containsExactly(training);
    }

    @Test
    void persistsAndFetchesLuzTraineeWithHerAssignedTrainer() {
        var repository = new TraineeDAO(factory);
        var trainee = mock(Trainee.class);
        var trainer = mock(Trainer.class);
        query(Trainee.class, trainee);

        when(trainee.getId()).thenReturn(null);
        repository.save(trainee);
        verify(session).persist(trainee);
        when(trainee.getId()).thenReturn(13L);
        repository.save(trainee);
        verify(session).merge(trainee);
        assertThat(repository.findById(13L)).contains(trainee);
        assertThat(repository.findByUsername("luz.castro")).contains(trainee);
        assertThat(repository.findProfileByUsername("luz.castro")).contains(trainee);
        assertThat(repository.findAll()).containsExactly(trainee);
        repository.lockForUpdates(trainee);
        verify(session).lock(trainee, LockModeType.PESSIMISTIC_WRITE);
        repository.replaceTrainers(trainee, List.of(trainer));
        verify(trainee).replaceTrainers(List.of(trainer));
        repository.delete(trainee);
        verify(session).remove(trainee);
    }

    @Test
    void retrievesAnaTrainerAndDeduplicatesTheAssignmentLookup() {
        var repository = new TrainerDAO(factory);
        var trainer = mock(Trainer.class);
        var query = query(Trainer.class, trainer);
        var trainee = mock(Trainee.class);

        when(trainer.getId()).thenReturn(null);
        repository.save(trainer);
        verify(session).persist(trainer);
        when(trainer.getId()).thenReturn(17L);
        repository.save(trainer);
        verify(session).merge(trainer);
        assertThat(repository.findById(17L)).contains(trainer);
        assertThat(repository.findByUsername("ana.rojas")).contains(trainer);
        assertThat(repository.findProfileByUsername("ana.rojas")).contains(trainer);
        assertThat(repository.findAll()).containsExactly(trainer);
        assertThat(repository.findAllByUsernames(List.of())).isEmpty();
        assertThat(repository.findAllByUsernames(List.of("ana.rojas", "ana.rojas"))).containsExactly(trainer);
        verify(query).setParameter("usernames", Set.of("ana.rojas"));
        assertThat(repository.findActiveNotAssignedTo(trainee)).containsExactly(trainer);
        verify(query).setParameter("trainee", trainee);
    }

    @Test
    void locksAnaCredentialsForUpdatesAndReadsTrainingTypes() {
        var repository = new UserDAO(factory);
        var user = mock(User.class);
        var users = query(User.class, user);
        var counts = query(Long.class, 1L);
        when(session.find(User.class, 18L)).thenReturn(user);
        when(session.find(User.class, 18L, LockModeType.PESSIMISTIC_WRITE)).thenReturn(user);

        assertThat(repository.findById(18L)).contains(user);
        assertThat(repository.findById(19L)).isEmpty();
        assertThat(repository.findByIdForUpdate(18L)).contains(user);
        assertThat(repository.findByUsername("ana.rojas")).contains(user);
        assertThat(repository.findByUsernameForUpdate("ana.rojas")).contains(user);
        verify(users).setLockMode(LockModeType.PESSIMISTIC_WRITE);
        assertThat(repository.existsByUsername("ana.rojas")).isTrue();
        when(counts.getSingleResult()).thenReturn(0L);
        assertThat(repository.existsByUsername("maria.cano")).isFalse();

        var type = mock(TrainingType.class);
        var types = new TrainingTypeDAO(factory);
        query(TrainingType.class, type);
        assertThat(types.findByName("YOGA")).contains(type);
        assertThat(types.findAll()).containsExactly(type);
    }

    @SuppressWarnings("unchecked")
    private <T> SelectionQuery<T> query(Class<T> type, T result) {
        SelectionQuery<T> query = mock(SelectionQuery.class, RETURNS_SELF);
        when(session.createSelectionQuery(anyString(), eq(type))).thenReturn(query);
        when(query.uniqueResultOptional()).thenReturn(Optional.of(result));
        when(query.getSingleResult()).thenReturn(result);
        when(query.getResultList()).thenReturn(List.of(result));
        return query;
    }
}
