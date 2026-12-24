package com.nexachat.attachment.support;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import com.nexachat.attachment.service.StorageService;
/** Coordinates non-transactional storage files with the database transaction. */
public final class StorageTransactionCleanup {

    private static final Logger log = LoggerFactory.getLogger(StorageTransactionCleanup.class);

    private StorageTransactionCleanup() {
    }

    /**
     * Runs storage I/O with a caller transaction suspended. {@link #bind} runs
     * after this returns so that transaction can still delete the object on rollback.
     */
    public static <T> T outsideCallerTransaction(PlatformTransactionManager transactionManager,
                                                 Supplier<T> work) {
        TransactionTemplate suspended = new TransactionTemplate(transactionManager);
        suspended.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
        return suspended.execute(status -> work.get());
    }

    /** Bind a newly stored object, including transaction-start and commit failures. */
    public static <T> T bind(StorageService storageService, String storageKey,
                             TransactionTemplate transaction, Supplier<T> bind) {
        return bindIfUnreferenced(storageService, storageKey, transaction, null, bind);
    }

    /**
     * For a replayable destination the callback must take the same owner lock
     * as the writer before checking for a committed reference. The lock stays
     * held through object deletion, even if the original transaction has ended.
     */
    public static <T> T bindIfUnreferenced(StorageService storageService, String storageKey,
                                           TransactionTemplate transaction,
                                           BooleanSupplier lockAndCheckReference, Supplier<T> bind) {
        boolean[] registered = {false};
        try {
            return transaction.execute(status -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int outcome) {
                        // An afterCommit listener may throw after the row is durable.
                        // Never compensate a committed (or uncertain) reference.
                        if (outcome == STATUS_ROLLED_BACK) {
                            onRollback(storageService, storageKey, transaction, lockAndCheckReference);
                        } else if (outcome != STATUS_COMMITTED) {
                            log.warn("Stored file {} retained after uncertain transaction outcome", storageKey);
                        }
                    }
                });
                registered[0] = true;
                T result = bind.get();
                if (status.isRollbackOnly()) {
                    throw new UnexpectedRollbackException("Stored object bind marked rollback-only");
                }
                return result;
            });
        } catch (RuntimeException | Error failure) {
            // A joined transaction may still be running. Once registered, only
            // its completion callback may compensate. Presigned copies are
            // created inside bind, so a start failure cannot own the shared key.
            if (!registered[0] && lockAndCheckReference == null) {
                deleteSafely(storageService, storageKey, "bind failure");
            }
            throw failure;
        }
    }

    public static void deleteOnRollback(StorageService storageService, String storageKey) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    deleteSafely(storageService, storageKey, "rollback");
                }
            }
        });
    }

    public static void deleteAfterCommit(StorageService storageService, String storageKey) {
        if (storageKey == null) {
            return;
        }
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteSafely(storageService, storageKey, "commit");
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteSafely(storageService, storageKey, "commit");
            }
        });
    }

    private static void onRollback(StorageService storage, String key, TransactionTemplate bindTx,
                                   BooleanSupplier lockAndCheckReference) {
        if (lockAndCheckReference == null) {
            deleteSafely(storage, key, "rollback");
            return;
        }
        try {
            // afterCompletion can still have the rolled-back connection bound.
            // Start fresh and read *after* waiting for the writer's lock.
            TransactionTemplate cleanup = new TransactionTemplate(bindTx.getTransactionManager());
            cleanup.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            cleanup.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            cleanup.executeWithoutResult(status -> {
                if (!lockAndCheckReference.getAsBoolean()) {
                    storage.deleteIfExists(key);
                }
            });
        } catch (RuntimeException | Error ex) {
            log.warn("Could not safely clean up {} after rollback", key, ex);
        }
    }

    private static void deleteSafely(StorageService storageService, String storageKey, String outcome) {
        try {
            storageService.deleteIfExists(storageKey);
        } catch (RuntimeException | Error ex) {
            log.warn("Could not delete stored file {} after transaction {}", storageKey, outcome, ex);
        }
    }
}
