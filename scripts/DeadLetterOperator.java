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
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

class DeadLetterOperator {

    private static final String WORKLOAD_QUEUE = "workload.changes";
    private static final String REPORTS_QUEUE = "trainer.workload";
    private static final String REPORTS_TYPE = "trainer-workload-v2";
    private static final String VERIFIED_OUTBOX = """
            select id, operation_id, transaction_id, kind, trainer_username, trainer_first_name,
                   trainer_last_name, active, training_id, training_date, training_duration
            from workload_outbox where operation_id = ?
            """;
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
                    case "INVALID_TYPE" -> "INVALID_TYPE";
                    case "INVALID_JSON" -> "INVALID_JSON";
                    case "INVALID_FIELDS" -> "INVALID_FIELDS";
                    case "IDENTITY_MISMATCH" -> "IDENTITY_MISMATCH";
                    case "CONFLICT" -> "CONFLICT";
                    case null, default -> "BROKER_DEAD_LETTER";
                };
                System.out.printf("%s operationId=%s queue=%s reason=%s",
                        message.getJMSMessageID(), canonicalId(message.getStringProperty("operationId")), dlq, reason);
                if (dlq.equals("DLQ." + REPORTS_QUEUE)) {
                    String type = REPORTS_TYPE.equals(message.getStringProperty("_type")) ? REPORTS_TYPE : "unverified";
                    System.out.printf(" type=%s sequence=%s trainingId=%s transactionId=%s", type,
                            positiveHeader(message, "sequence"), positiveHeader(message, "trainingId"),
                            canonicalId(message.getStringProperty("transactionId")));
                }
                System.out.println();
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
        ObjectNode expected = reports ? reportsOutboxEvent(operationId) : null;
        if (reports) {
            verifyCorrection(expected, corrected);
        } else {
            validateWorkloadFields(corrected);
        }
        String replacementBody = reports ? JSON.writeValueAsString(expected) : body;

        jms.setSessionTransacted(true);
        jms.execute(session -> {
            try (var consumer = session.createConsumer(session.createQueue(dlq), selector)) {
                try {
                    Message existing = consumer.receive(TIMEOUT_MILLIS);
                    if (existing == null) {
                        throw new IllegalStateException("No DLQ message matches the selected ID.");
                    }
                    int attempt = reports ? existing.getIntProperty("JMSXDeliveryCount") : 0;
                    var replacement = session.createTextMessage(replacementBody);
                    replacement.setStringProperty("operationId", operationId);
                    if (reports) {
                        verifyReportsIdentity(existing, expected);
                        setReportsProperties(replacement, expected);
                    } else {
                        verifyWorkloadIdentity(existing, corrected, operationId);
                    }
                    try (var producer = session.createProducer(session.createQueue(source))) {
                        producer.send(replacement);
                    }
                    session.commit();
                    if (reports) {
                        System.out.printf("Replayed operationId=%s source=%s transactionId=%s attempt=%d result=sent%n",
                                operationId, source, stringField(expected, "transactionId"), attempt);
                    } else {
                        System.out.printf("Replayed operationId=%s source=%s%n", operationId, source);
                    }
                    return null;
                } catch (JMSException | RuntimeException exception) {
                    try {
                        session.rollback();
                    } catch (JMSException rollback) {
                        exception.addSuppressed(rollback);
                    }
                    throw exception;
                }
            }
        }, true);
    }

    private static String textBody(Message message) throws JMSException {
        if (message instanceof TextMessage text && text.getText() != null) {
            return text.getText();
        }
        throw new IllegalArgumentException("The selected message has no text body.");
    }

    private static void validateWorkloadFields(JsonNode corrected) {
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

    private static void verifyWorkloadIdentity(Message existing, JsonNode corrected, String operationId)
            throws JMSException {
        JsonNode original = readObject(textBody(existing));
        String headerId = canonicalId(existing.getStringProperty("operationId"));
        String bodyId = canonicalId(stringField(original, "operationId"));
        if (headerId == null && bodyId == null) {
            throw new IllegalArgumentException("The original operation ID cannot be verified. Leave the item in the DLQ.");
        }
        if ((headerId != null && !headerId.equals(operationId)) || (bodyId != null && !bodyId.equals(operationId))) {
            throw new IllegalArgumentException("The corrected operation ID differs from the original.");
        }
        if (original == null) {
            return;
        }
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

    private static ObjectNode reportsOutboxEvent(String operationId) {
        String url = requiredEnvironment("GYM_DLQ_OUTBOX_JDBC_URL");
        String user = requiredEnvironment("GYM_DLQ_OUTBOX_USER");
        String password = requiredEnvironment("GYM_DLQ_OUTBOX_PASSWORD");
        try (var connection = DriverManager.getConnection(url, user, password)) {
            connection.setReadOnly(true);
            try (var statement = connection.prepareStatement(VERIFIED_OUTBOX)) {
                statement.setQueryTimeout(TIMEOUT_MILLIS / 1000);
                statement.setString(1, operationId);
                try (var row = statement.executeQuery()) {
                    if (!row.next() || !operationId.equals(row.getString("operation_id"))) {
                        throw unverifiable("No matching CRM outbox operation");
                    }
                    long sequence = row.getLong("id");
                    String transactionId = row.getString("transaction_id");
                    String eventType = switch (row.getString("kind")) {
                        case "REPORT_ADD" -> "TRAINING_ADDED";
                        case "REPORT_DELETE" -> "TRAINING_CANCELLED";
                        case "REPORT_PROFILE" -> "TRAINER_STATUS_CHANGED";
                        default -> throw unverifiable("The outbox operation is for a different route");
                    };
                    String canonicalTransaction = canonicalId(transactionId);
                    if (canonicalTransaction == null || !canonicalTransaction.equals(transactionId) || sequence < 1) {
                        throw unverifiable("The outbox row has no valid v2 identity");
                    }
                    var expected = JSON.createObjectNode()
                            .put("eventId", operationId).put("eventType", eventType)
                            .put("sequence", sequence).put("transactionId", transactionId)
                            .put("trainerUsername", outboxText(row.getString("trainer_username")))
                            .put("trainerFirstName", outboxText(row.getString("trainer_first_name")))
                            .put("trainerLastName", outboxText(row.getString("trainer_last_name")))
                            .put("trainerStatus", row.getBoolean("active") ? "ACTIVE" : "INACTIVE");
                    if ("TRAINER_STATUS_CHANGED".equals(eventType)) {
                        return expected.put("profileRevision", sequence);
                    }
                    long trainingId = row.getLong("training_id");
                    var date = row.getObject("training_date", LocalDate.class);
                    int minutes = row.getInt("training_duration");
                    if (trainingId < 1 || date == null || date.getYear() < 1 || date.getYear() > 9999 || minutes < 1) {
                        throw unverifiable("The outbox row has no valid class details");
                    }
                    return expected.put("trainingId", trainingId).put("trainingDate", date.toString())
                            .put("trainingDuration", minutes);
                }
            }
        } catch (SQLException exception) {
            throw unverifiable("Cannot read the CRM outbox. Check its JDBC endpoint and read permissions");
        }
    }

    private static void verifyCorrection(ObjectNode expected, JsonNode corrected) {
        for (String field : expected.propertyNames()) {
            JsonNode value = corrected.path(field);
            JsonNode required = expected.path(field);
            boolean matches = required.isIntegralNumber()
                    ? Objects.equals(positiveValue(required), positiveValue(value))
                    : required.equals(value);
            if (!matches) {
                throw unverifiable("The corrected " + field + " differs from the CRM outbox");
            }
        }
        for (String field : new String[]{"trainingId", "trainingDate", "trainingDuration", "profileRevision"}) {
            if (!expected.has(field) && corrected.hasNonNull(field)) {
                throw unverifiable("The corrected event has an inapplicable " + field);
            }
        }
    }

    private static void verifyReportsIdentity(Message existing, ObjectNode expected) throws JMSException {
        if (!REPORTS_TYPE.equals(existing.getStringProperty("_type"))) {
            throw unverifiable("The DLQ message does not identify the Reports v2 contract");
        }
        JsonNode original = existing instanceof TextMessage text ? readObject(text.getText()) : null;
        String headerId = canonicalId(existing.getStringProperty("operationId"));
        String bodyId = canonicalId(stringField(original, "eventId"));
        if (headerId == null && bodyId == null) {
            throw unverifiable("The original operation ID cannot be verified");
        }
        String operationId = stringField(expected, "eventId");
        verifyEvidence(headerId, operationId, "operationId");
        verifyEvidence(bodyId, operationId, "eventId");
        verifyEvidence(positiveHeader(existing, "sequence"), positiveValue(expected.path("sequence")), "sequence");
        verifyEvidence(positiveHeader(existing, "trainingId"), positiveValue(expected.path("trainingId")), "trainingId");
        String transactionId = stringField(expected, "transactionId");
        verifyEvidence(canonicalId(existing.getStringProperty("transactionId")), transactionId, "transactionId");
        if (original != null) {
            verifyEvidence(positiveValue(original.path("sequence")), positiveValue(expected.path("sequence")), "sequence");
            verifyEvidence(positiveValue(original.path("trainingId")), positiveValue(expected.path("trainingId")), "trainingId");
            verifyEvidence(canonicalId(stringField(original, "transactionId")), transactionId, "transactionId");
            verifyEvidence(stringField(original, "eventType"), stringField(expected, "eventType"), "eventType");
            verifyEvidence(stringField(original, "trainerUsername"), stringField(expected, "trainerUsername"), "trainerUsername");
        }
    }

    private static void setReportsProperties(Message replacement, ObjectNode event) throws JMSException {
        replacement.setStringProperty("_type", REPORTS_TYPE);
        replacement.setLongProperty("sequence", event.path("sequence").longValue());
        replacement.setStringProperty("transactionId", stringField(event, "transactionId"));
        if (event.has("trainingId")) {
            replacement.setLongProperty("trainingId", event.path("trainingId").longValue());
        }
    }

    private static void verifyEvidence(Object actual, Object expected, String field) {
        if (actual != null && !actual.equals(expected)) {
            throw unverifiable("The DLQ " + field + " differs from the CRM outbox");
        }
    }

    private static Long positiveHeader(Message message, String field) throws JMSException {
        return message.getObjectProperty(field) instanceof Long value && value > 0 ? value : null;
    }

    private static Long positiveValue(JsonNode value) {
        return value.isIntegralNumber() && value.canConvertToLong() && value.longValue() > 0 ? value.longValue() : null;
    }

    private static String outboxText(String value) {
        if (value == null || value.isBlank()) {
            throw unverifiable("The outbox row has incomplete trainer details");
        }
        return value;
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw unverifiable("Set " + name + " for read access to the CRM outbox");
        }
        return value;
    }

    private static IllegalArgumentException unverifiable(String reason) {
        return new IllegalArgumentException(reason + ". The DLQ item was not replayed.");
    }

    private static void requirePositive(JsonNode value, String field) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() < 1) {
            throw new IllegalArgumentException("The corrected " + field + " must be a positive integer.");
        }
    }

    private static JsonNode readObject(String text) {
        if (text == null) {
            return null;
        }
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
