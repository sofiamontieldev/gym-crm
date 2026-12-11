package com.epam.gymcrm.bdd.reports;

import com.epam.gymcrm.integration.workload.CrmReportsFixtures;
import io.cucumber.spring.CucumberContextConfiguration;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MongoDBContainer;

@CucumberContextConfiguration
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "gym.integrations.reports.enabled=true",
        "eureka.client.enabled=false",
        "gym.messaging.request-timeout=" + CrmReportsSpring.REQUEST_TIMEOUT_MILLIS + "ms"
})
@ActiveProfiles("test")
@Import(CrmReportsSpring.Environment.class)
public class CrmReportsSpring {

    static final long REQUEST_TIMEOUT_MILLIS = 2_000;

    @TestConfiguration(proxyBeanMethods = false)
    static class Environment {

        @Bean(initMethod = "start", destroyMethod = "stop")
        GenericContainer<?> reportsIntegrationBroker() {
            return CrmReportsFixtures.broker();
        }

        @Bean(initMethod = "start", destroyMethod = "stop")
        GenericContainer<?> reportsIntegrationMysql() {
            return CrmReportsFixtures.mysql();
        }

        @Bean(initMethod = "start", destroyMethod = "stop")
        MongoDBContainer reportsIntegrationMongo() {
            return CrmReportsFixtures.mongo();
        }

        @Bean
        DynamicPropertyRegistrar crmReportsProperties(
                @Qualifier("reportsIntegrationBroker") GenericContainer<?> broker,
                @Qualifier("reportsIntegrationMysql") GenericContainer<?> mysql) {
            return registry -> CrmReportsFixtures.registerCrmProperties(registry, broker, mysql);
        }

        @Bean(initMethod = "start", destroyMethod = "stop")
        ReportsRuntime reportsRuntime(@Qualifier("reportsIntegrationBroker") GenericContainer<?> broker,
                                      MongoDBContainer mongo) {
            return new ReportsRuntime(broker, mongo);
        }
    }
}
