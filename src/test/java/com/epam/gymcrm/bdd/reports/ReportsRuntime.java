package com.epam.gymcrm.bdd.reports;

import com.epam.gymcrm.integration.workload.CrmReportsFixtures;
import org.springframework.jms.core.JmsTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MongoDBContainer;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Predicate;

final class ReportsRuntime {

    private static final String QUERY_QUEUE = "reports.queries";
    private static final String STARTED = "Started GymReportsApplication";

    private final GenericContainer<?> broker;
    private final MongoDBContainer mongo;
    private final JmsTemplate operator;

    private Process process;
    private Path log;

    ReportsRuntime(GenericContainer<?> broker, MongoDBContainer mongo) {
        this.broker = broker;
        this.mongo = mongo;
        this.operator = CrmReportsFixtures.operator(broker);
    }

    void start() throws IOException, InterruptedException {
        if (process != null && process.isAlive()) {
            return;
        }
        Path directory = Files.createDirectories(Path.of("target", "reports-integration"));
        log = Files.createTempFile(directory, "reports-", ".log");
        process = CrmReportsFixtures.launchReports(log, broker, mongo);
        try {
            CrmReportsFixtures.awaitProcessLog(process, log, STARTED, Duration.ofSeconds(90),
                    output -> output.contains(STARTED));
        } catch (IOException | InterruptedException | AssertionError failure) {
            try {
                stop();
            } catch (InterruptedException | RuntimeException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    void stop() throws InterruptedException {
        if (process != null) {
            CrmReportsFixtures.stop(process);
            process = null;
        }
    }

    void verifyBrokerAvailable() {
        operator.browse(QUERY_QUEUE, (session, browser) -> browser.getEnumeration().hasMoreElements());
    }

    void awaitQueryStatus(UUID trace, int status) throws IOException, InterruptedException {
        String outcome = "status=" + status;
        awaitTrace(trace, QUERY_QUEUE + " with " + outcome,
                line -> line.contains(QUERY_QUEUE) && line.stripTrailing().endsWith(outcome));
    }

    void awaitTrainingProcessed(UUID trace) throws IOException, InterruptedException {
        awaitTrace(trace, "an INFO log for the processed training",
                line -> line.contains(" INFO ") && line.contains("queue=trainer.workload ")
                        && line.contains("type=TRAINING_ADDED result=processed"));
    }

    private void awaitTrace(UUID trace, String expected, Predicate<String> matches)
            throws IOException, InterruptedException {
        String transaction = "[tx:" + trace + "]";
        CrmReportsFixtures.awaitProcessLog(process, log, expected + " for transaction " + trace, Duration.ofSeconds(20),
                output -> output.lines().anyMatch(line -> line.contains(transaction) && matches.test(line)));
    }
}
