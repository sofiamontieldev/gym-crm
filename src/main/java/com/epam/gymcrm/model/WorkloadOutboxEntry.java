package com.epam.gymcrm.model;

import com.epam.gymcrm.integration.reports.EventType;
import com.epam.gymcrm.integration.reports.TrainerStatus;
import com.epam.gymcrm.integration.reports.TrainerWorkloadEvent;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "workload_outbox", indexes = @Index(
        name = "ix_workload_outbox_due", columnList = "delivery_state,available_at,lease_until"))
public class WorkloadOutboxEntry {

    public enum Kind { ADD, DELETE, PROFILE, REPORT_ADD, REPORT_PROFILE }

    public enum DeliveryState { PENDING, SENT, REJECTED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "operation_id", unique = true, nullable = false, length = 36)
    private String operationId;

    @Column(name = "transaction_id", nullable = false, length = 64)
    private String transactionId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Kind kind;

    @Column(name = "training_id")
    private Long trainingId;

    @Column(name = "trainer_username", nullable = false)
    private String trainerUsername;

    @Column(name = "trainer_first_name", nullable = false)
    private String trainerFirstName;

    @Column(name = "trainer_last_name", nullable = false)
    private String trainerLastName;

    @Column(nullable = false)
    private boolean active;

    @Column(name = "training_date")
    private LocalDate trainingDate;

    @Column(name = "training_duration")
    private Integer trainingDuration;

    @Enumerated(EnumType.STRING)
    @Column(name = "delivery_state", nullable = false, length = 12)
    private DeliveryState deliveryState = DeliveryState.PENDING;

    @Column(name = "available_at", nullable = false)
    private Instant availableAt;

    @Column(name = "lease_until")
    private Instant leaseUntil;

    @Column(name = "lease_id", length = 36)
    private String leaseId;

    @Column(nullable = false)
    private int attempts;

    protected WorkloadOutboxEntry() {
    }

    public static WorkloadOutboxEntry training(Kind kind, Training training, String transactionId, Instant now) {
        Trainer trainer = training.getTrainer();
        WorkloadOutboxEntry entry = new WorkloadOutboxEntry(kind, trainer.getUsername(), trainer.getFirstName(),
                trainer.getLastName(), trainer.isActive(), transactionId, now);
        entry.trainingId = training.getId();
        entry.trainingDate = training.getTrainingDate();
        entry.trainingDuration = training.getTrainingDuration();
        return entry;
    }

    public static WorkloadOutboxEntry profile(String username, String firstName, String lastName, boolean active,
                                              String transactionId, Instant now) {
        return new WorkloadOutboxEntry(Kind.PROFILE, username, firstName, lastName, active, transactionId, now);
    }

    public static WorkloadOutboxEntry report(TrainerWorkloadEvent event, String transactionId, Instant now) {
        Kind kind = event.eventType() == EventType.TRAINING_ADDED ? Kind.REPORT_ADD : Kind.REPORT_PROFILE;
        var entry = new WorkloadOutboxEntry(kind, event.trainerUsername(), event.trainerFirstName(),
                event.trainerLastName(), event.trainerStatus() == TrainerStatus.ACTIVE, transactionId, now);
        entry.operationId = event.eventId().toString();
        entry.trainingDate = event.trainingDate();
        entry.trainingDuration = event.trainingDuration();
        return entry;
    }

    private WorkloadOutboxEntry(Kind kind, String username, String firstName, String lastName, boolean active,
                                String transactionId, Instant now) {
        this.kind = kind;
        this.trainerUsername = username;
        this.trainerFirstName = firstName;
        this.trainerLastName = lastName;
        this.active = active;
        this.transactionId = transactionId;
        this.operationId = UUID.randomUUID().toString();
        this.availableAt = now;
    }

    public Long id() { return id; }
    public String operationId() { return operationId; }
    public String transactionId() { return transactionId; }
    public Kind kind() { return kind; }
    public Long trainingId() { return trainingId; }
    public String trainerUsername() { return trainerUsername; }
    public String trainerFirstName() { return trainerFirstName; }
    public String trainerLastName() { return trainerLastName; }
    public boolean active() { return active; }
    public LocalDate trainingDate() { return trainingDate; }
    public Integer trainingDuration() { return trainingDuration; }
    public int attempts() { return attempts; }
}
