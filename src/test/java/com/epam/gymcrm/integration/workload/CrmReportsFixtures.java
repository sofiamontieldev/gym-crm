package com.epam.gymcrm.integration.workload;

import org.springframework.jms.core.JmsTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

public final class CrmReportsFixtures {

    static final String OUTBOX_USER = "crm_fixture";
    private static final String OUTBOX_DB = "gymcrm";
    private static final String PASSWORD = ClassicBroker.PASSWORD;

    private CrmReportsFixtures() {
    }

    public static GenericContainer<?> broker() {
        return ClassicBroker.container();
    }

    public static GenericContainer<?> mysql() {
        return new GenericContainer<>("mysql:8.4")
                .withEnv("MYSQL_DATABASE", OUTBOX_DB).withEnv("MYSQL_USER", OUTBOX_USER)
                .withEnv("MYSQL_PASSWORD", PASSWORD).withEnv("MYSQL_ROOT_PASSWORD", PASSWORD)
                .withExposedPorts(3306).waitingFor(Wait.forLogMessage(".*ready for connections.*port: 3306.*\\n", 1));
    }

    public static MongoDBContainer mongo() {
        return new MongoDBContainer("mongo:8.0");
    }

    public static void registerCrmProperties(DynamicPropertyRegistry registry,
                                             GenericContainer<?> broker, GenericContainer<?> mysql) {
        registry.add("spring.activemq.broker-url", () -> ClassicBroker.url(broker));
        registry.add("spring.activemq.user", () -> "crm");
        registry.add("spring.activemq.password", () -> PASSWORD);
        registry.add("spring.datasource.url", () -> outboxUrl(mysql));
        registry.add("spring.datasource.username", () -> OUTBOX_USER);
        registry.add("spring.datasource.password", () -> PASSWORD);
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
    }

    static String outboxUrl(GenericContainer<?> mysql) {
        return "jdbc:mysql://%s:%d/%s?useSSL=false&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=5000"
                .formatted(mysql.getHost(), mysql.getMappedPort(3306), OUTBOX_DB);
    }

    public static JmsTemplate operator(GenericContainer<?> broker) {
        return ClassicBroker.operator(broker);
    }

    public static Path requireReportsJar() {
        String configured = System.getProperty("gym.reports.jar", "");
        if (!configured.isBlank()) {
            try {
                Path jar = Path.of(configured).toAbsolutePath().normalize();
                if (Files.isRegularFile(jar) && Files.isReadable(jar)) {
                    return jar;
                }
            } catch (InvalidPathException invalidPath) {
                throw missingReportsJar(configured, invalidPath);
            }
        }
        throw missingReportsJar(configured, null);
    }

    private static IllegalStateException missingReportsJar(String configured, InvalidPathException cause) {
        return new IllegalStateException("""
                The Gym Reports JAR is missing or unreadable (gym.reports.jar = '%s').
                In the sibling gym-reports directory, run .\\mvnw.cmd clean verify to generate the JAR.
                Then rerun Maven from gym-crm with -Dgym.reports.jar=../gym-reports/target/gym-reports-1.0-SNAPSHOT.jar.
                """.formatted(configured), cause);
    }

    public static Process launchReports(Path log, GenericContainer<?> broker, MongoDBContainer mongo)
            throws IOException {
        var process = javaProcess("-XX:ActiveProcessorCount=2", "-Xmx512m", "-jar",
                requireReportsJar().toString(), "--spring.main.web-application-type=none",
                "--gym.reports.http.enabled=false");
        process.environment().put("SPRING_PROFILES_ACTIVE", "docker");
        process.environment().put("MONGODB_URI", mongo.getReplicaSetUrl("gym_reports"));
        process.environment().put("ACTIVEMQ_BROKER_URL", ClassicBroker.url(broker));
        process.environment().put("ACTIVEMQ_USER", "reports");
        process.environment().put("ACTIVEMQ_PASSWORD", PASSWORD);
        return process.redirectOutput(log.toFile()).start();
    }

    static ProcessBuilder javaProcess(String... arguments) {
        var command = new ArrayList<String>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(List.of("-Duser.language=en", "-Duser.country=US"));
        command.addAll(List.of(arguments));
        return new ProcessBuilder(command).redirectErrorStream(true);
    }

    public static void awaitProcessLog(Process process, Path log, String expected, Duration timeout,
                                       Predicate<String> matches) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        String observed;
        do {
            observed = Files.readString(log);
            if (matches.test(observed)) {
                return;
            }
            if (!process.isAlive()) {
                throw logFailure("Process exited with code " + process.exitValue(), log, expected, observed);
            }
            Thread.sleep(150);
        } while (System.nanoTime() < deadline);
        throw logFailure("Timed out", log, expected, observed);
    }

    private static AssertionError logFailure(String outcome, Path log, String expected, String observed) {
        String lastLine = observed.lines().reduce((previous, next) -> next).orElse("no log entries");
        return new AssertionError("%s while waiting for %s. Last log line was '%s'. See %s."
                .formatted(outcome, expected, lastLine, log.toAbsolutePath()));
    }

    public static void stop(Process process) throws InterruptedException {
        process.destroy();
        try {
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Test process did not stop. PID " + process.pid());
                }
            }
        } catch (InterruptedException interrupted) {
            process.destroyForcibly();
            throw interrupted;
        }
    }
}
