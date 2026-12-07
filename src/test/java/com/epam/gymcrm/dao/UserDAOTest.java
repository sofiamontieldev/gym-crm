package com.epam.gymcrm.dao;

import com.epam.gymcrm.model.User;
import com.epam.gymcrm.model.UserRole;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@Transactional
@ActiveProfiles("test")
class UserDAOTest {

    private final SessionFactory sessionFactory;
    private final UserDAO userDAO;

    @Inject
    UserDAOTest(SessionFactory sessionFactory, UserDAO userDAO) {
        this.sessionFactory = sessionFactory;
        this.userDAO = userDAO;
    }

    @Test
    void findsExistingUserByUsername() {
        User user = sampleUser();
        sessionFactory.getCurrentSession().persist(user);

        User found = userDAO.findByUsername("Alicia.Torres").orElseThrow();

        assertEquals(user.getId(), found.getId());
        assertTrue(userDAO.existsByUsername("Alicia.Torres"));
    }

    @Test
    void returnsEmptyForUnknownUsername() {
        assertTrue(userDAO.findByUsername("Usuario.Inexistente").isEmpty());
        assertFalse(userDAO.existsByUsername("Usuario.Inexistente"));
    }

    @Test
    void findsByIdAndAcquiresWriteLockForUpdates() {
        User user = sampleUser();
        var session = sessionFactory.getCurrentSession();
        session.persist(user);
        session.flush();
        session.clear();

        assertEquals(user.getUsername(), userDAO.findById(user.getId()).orElseThrow().getUsername());
        User lockedUser = userDAO.findByIdForUpdate(user.getId()).orElseThrow();
        assertEquals(LockModeType.PESSIMISTIC_WRITE, session.getLockMode(lockedUser));
        assertTrue(userDAO.findById(Long.MAX_VALUE).isEmpty());
        assertTrue(userDAO.findByIdForUpdate(Long.MAX_VALUE).isEmpty());
    }

    private static User sampleUser() {
        return new User.Builder()
                .setFirstName("Alicia")
                .setLastName("Torres")
                .setUsername("Alicia.Torres")
                .setPassword("Abc1234567")
                .setRole(UserRole.TRAINEE)
                .setActive(true)
                .build();
    }
}
