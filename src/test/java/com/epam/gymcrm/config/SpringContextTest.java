package com.epam.gymcrm.config;

import com.epam.gymcrm.facade.GymCrmFacade;
import jakarta.inject.Inject;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest
@ActiveProfiles("test")
class SpringContextTest {

    private final GymCrmFacade facade;
    private final SessionFactory sessionFactory;
    private final PlatformTransactionManager transactionManager;
    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    @Inject
    SpringContextTest(
            GymCrmFacade facade,
            SessionFactory sessionFactory,
            PlatformTransactionManager transactionManager,
            DataSource dataSource,
            JdbcTemplate jdbcTemplate) {

        this.facade = facade;
        this.sessionFactory = sessionFactory;
        this.transactionManager = transactionManager;
        this.dataSource = dataSource;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Test
    void springContextStartsWithHibernateInfrastructure() {
        assertNotNull(facade);
        assertNotNull(sessionFactory);
        assertNotNull(transactionManager);
        assertNotNull(dataSource);
        assertNotNull(jdbcTemplate);
    }

    @Test
    void hibernateCreatesTheExpectedTables() throws SQLException {
        Set<String> tables = new HashSet<>();
        try (Connection connection = dataSource.getConnection();
             ResultSet result = connection.getMetaData().getTables(null, "PUBLIC", "%", new String[]{"TABLE"})) {
            while (result.next()) {
                tables.add(result.getString("TABLE_NAME"));
            }
        }
        assertThat(tables).contains(
                "USERS",
                "TRAINEES",
                "TRAINERS",
                "TRAININGS",
                "TRAINING_TYPES",
                "TRAINEE2TRAINER");
    }
}
