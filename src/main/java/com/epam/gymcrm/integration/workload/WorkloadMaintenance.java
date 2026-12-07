package com.epam.gymcrm.integration.workload;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

@Component
@Profile("task2")
class WorkloadMaintenance {

    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock(true);

    void holdAgendaUntilCommit() {
        lock.readLock().lock();
        try {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    lock.readLock().unlock();
                }
            });
        } catch (RuntimeException exception) {
            lock.readLock().unlock();
            throw exception;
        }
    }

    <T> T duringDelivery(Supplier<T> action, T whenBusy) {
        if (!lock.readLock().tryLock()) {
            return whenBusy;
        }
        try {
            return action.get();
        } finally {
            lock.readLock().unlock();
        }
    }

    <T> T rebuild(Supplier<T> action) {
        lock.writeLock().lock();
        try {
            return action.get();
        } finally {
            lock.writeLock().unlock();
        }
    }
}
