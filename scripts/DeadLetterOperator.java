import jakarta.jms.JMSException;
import jakarta.jms.Message;
import jakarta.jms.TextMessage;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.springframework.jms.JmsException;
import org.springframework.jms.core.JmsTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

class DeadLetterOperator {

    private static final String WORKLOAD_QUEUE = "workload.changes";
    private static final String REPORTS_QUEUE = "trainer.workload";
    private static final int TIMEOUT_MILLIS = 5000;
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .build();
    private static final String USAGE =
            "Use browse <source>, inspect <source> <messageId>, or replay <source> <messageId> <correctedFile>.";

    public static void main(String[] args) {
        try {
            run(args);
        } catch (IOException exception) {
            System.err.println("Cannot read the corrected JSON file.");
            System.exit(1);
        } catch (JmsException exception) {
            System.err.println("The broker operation failed. Check connectivity and operator permissions. "
                    + "Verify the DLQ and report before retrying.");
            System.exit(1);
        } catch (IllegalArgumentException | IllegalStateException exception) {
            System.err.println(exception.getMessage());
            System.exit(1);
        }
    }

    private static void run(String[] args) throws IOException {
        if (args.length < 2 || !(WORKLOAD_QUEUE.equals(args[1]) || REPORTS_QUEUE.equals(args[1]))) {
            throw new IllegalArgumentException(USAGE);
        }

        String source = args[1];
        String dlq = "DLQ." + source;
        switch (args[0]) {
            case "browse" -> {
                if (args.length != 2) {
                    throw new IllegalArgumentException(USAGE);
                }
                browse(operatorTemplate(), dlq);
            }
            case "inspect" -> {
                if (args.length != 3) {
                    throw new IllegalArgumentException(USAGE);
                }
                String selector = selector(args[2]);
                inspect(operatorTemplate(), dlq, selector);
            }
            case "replay" -> {
                if (args.length != 4) {
                    throw new IllegalArgumentException(USAGE);
                }
                String selector = selector(args[2]);
                String body = Files.readString(Path.of(args[3]));
                replay(operatorTemplate(), source, dlq, selector, body);
            }
            default -> throw new IllegalArgumentException(USAGE);
        }
    }

    private static JmsTemplate operatorTemplate() {
        String password = System.getenv("ACTIVEMQ_OPERATOR_PASSWORD");
        if (password == null || password.isBlank()) {
            throw new IllegalArgumentException("Set ACTIVEMQ_OPERATOR_PASSWORD for the operator account.");
        }
        String broker = System.getenv().getOrDefault("GYM_DLQ_BROKER_URL", "tcp://127.0.0.1:61616");
        var factory = new ActiveMQConnectionFactory("operator", password, broker);
        factory.setConnectResponseTimeout(TIMEOUT_MILLIS);
        factory.setSendTimeout(TIMEOUT_MILLIS);
        factory.setAlwaysSyncSend(true);
        return new JmsTemplate(factory);
    }

    private static String selector(String messageId) {
        if (!messageId.matches("ID:[A-Za-z0-9:._-]+")) {
            throw new IllegalArgumentException("Provide the exact JMS message ID returned by browse.");
        }
        return "JMSMessageID = '" + messageId + "'";
    }

    private static void browse(JmsTemplate jms, String dlq) {
        jms.browse(dlq, (session, browser) -> {
            var messages = browser.getEnumeration();
            while (messages.hasMoreElements()) {
                Message message = (Message) messages.nextElement();
                String reason = switch (message.getStringProperty("failureReason")) {
                    case "INVALID_JSON" -> "INVALID_JSON";
                    case "INVALID_FIELDS" -> "INVALID_FIELDS";
                    case "CONFLICT" -> "CONFLICT";
                    case null, default -> "BROKER_DEAD_LETTER";
                };
                System.out.printf("%s operationId=%s queue=%s reason=%s%n",
                        message.getJMSMessageID(), canonicalId(message.getStringProperty("operationId")), dlq, reason);
            }
            return null;
        });
    }

    private static void inspect(JmsTemplate jms, String dlq, String selector) {
        jms.browseSelected(dlq, selector, (session, browser) -> {
            var messages = browser.getEnumeration();
            if (!messages.hasMoreElements()) {
                throw new IllegalStateException("No DLQ message matches the selected ID.");
            }
            System.out.println(textBody((Message) messages.nextElement()));
            return null;
        });
    }

    private static void replay(JmsTemplate jms, String source, String dlq, String selector, String body) {
        boolean reports = REPORTS_QUEUE.equals(source);
        JsonNode corrected = readObject(body);
        if (corrected == null) {
            throw new IllegalArgumentException("The corrected file must contain a single JSON object.");
        }
        String idField = reports ? "eventId" : "operationId";
        String operationId = canonicalId(stringField(corrected, idField));
        if (operationId == null) {
            throw new IllegalArgumentException("The corrected message must contain a canonical UUID in " + idField + ".");
        }
        validateReplayFields(corrected, reports);

        jms.setSessionTransacted(true);
        jms.execute(session -> {
            try (var consumer = session.createConsumer(session.createQueue(dlq), selector)) {
                Message existing = consumer.receive(TIMEOUT_MILLIS);
                if (existing == null) {
                    throw new IllegalStateException("No DLQ message matches the selected ID.");
                }
                verifyIdentity(existing, corrected, idField, operationId, reports);
                var replacement = session.createTextMessage(body);
                replacement.setStringProperty("operationId", operationId);
                if (reports) {
                    replacement.setStringProperty("_type", "trainer-workload-v1");
                }
                try (var producer = session.createProducer(session.createQueue(source))) {
                    producer.send(replacement);
                    session.commit();
                }
                System.out.printf("Replayed operationId=%s source=%s%n", operationId, source);
                return null;
            }
        }, true);
    }

    private static String textBody(Message message) throws JMSException {
        if (message instanceof TextMessage text && text.getText() != null) {
            return text.getText();
        }
        throw new IllegalArgumentException("The selected message has no text body.");
    }

    private static void validateReplayFields(JsonNode corrected, boolean reports) {
        if (reports) {
            switch (corrected.path("eventType").asString("")) {
                case "TRAINING_ADDED" -> requirePositive(corrected.path("trainingDuration"), "trainingDuration");
                case "TRAINER_STATUS_CHANGED" -> { }
                default -> throw new IllegalArgumentException("The corrected message has an unsupported eventType.");
            }
            return;
        }

        requirePositive(corrected.path("sequence"), "sequence");
        boolean hasChange = corrected.path("change").isObject();
        boolean hasProfile = corrected.path("profile").isObject();
        if (hasChange == hasProfile) {
            throw new IllegalArgumentException("Provide exactly one Workload change or profile.");
        }
        if (hasChange) {
            requirePositive(corrected.path("change").path("trainingDuration"), "change.trainingDuration");
        }
    }

    private static void verifyIdentity(Message existing, JsonNode corrected, String idField, String operationId,
            boolean reports) throws JMSException {
        JsonNode original = readObject(textBody(existing));
        String headerId = canonicalId(existing.getStringProperty("operationId"));
        String bodyId = canonicalId(stringField(original, idField));
        if (headerId == null && bodyId == null) {
            throw new IllegalArgumentException("The original operation ID cannot be verified. Leave the item in the DLQ.");
        }
        if ((headerId != null && !headerId.equals(operationId)) || (bodyId != null && !bodyId.equals(operationId))) {
            throw new IllegalArgumentException("The corrected operation ID differs from the original.");
        }
        if (original == null) {
            return;
        }
        if (reports) {
            String originalType = stringField(original, "eventType");
            if (originalType != null && !originalType.equals(stringField(corrected, "eventType"))) {
                throw new IllegalArgumentException("The corrected event type differs from the original.");
            }
        } else {
            JsonNode sequence = original.path("sequence");
            if (sequence.isIntegralNumber() && sequence.canConvertToLong()
                    && sequence.longValue() != corrected.path("sequence").longValue()) {
                throw new IllegalArgumentException("The corrected sequence differs from the original.");
            }
            if (original.path("change").isObject() && !corrected.path("change").isObject()
                    || original.path("profile").isObject() && !corrected.path("profile").isObject()) {
                throw new IllegalArgumentException("The corrected Workload command type differs from the original.");
            }
        }
    }

    private static void requirePositive(JsonNode value, String field) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 1) {
            throw new IllegalArgumentException("The corrected " + field + " must be a positive integer.");
        }
    }

    private static JsonNode readObject(String text) {
        try {
            var value = JSON.readTree(text);
            return value != null && value.isObject() ? value : null;
        } catch (JacksonException exception) {
            return null;
        }
    }

    private static String stringField(JsonNode object, String name) {
        if (object == null) {
            return null;
        }
        var value = object.path(name);
        return value.isString() ? value.asString() : null;
    }

    private static String canonicalId(String value) {
        if (value == null || value.length() != 36) {
            return null;
        }
        try {
            return UUID.fromString(value).toString();
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }
}
