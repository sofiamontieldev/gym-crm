package com.epam.gymcrm.model;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "workload_agenda_fence")
public class WorkloadAgendaFence {

    @Id
    private Integer id;

    protected WorkloadAgendaFence() {
    }
}
