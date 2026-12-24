package com.nexachat.core.database.support;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.sqlite.db.SupportSQLiteDatabase;
import androidx.sqlite.db.SupportSQLiteOpenHelper;
import java.util.Objects;
/**
 * Defers creating the real {@link SupportSQLiteOpenHelper} until Room first opens a
 * connection on its own executor. Room calls {@code Factory.create()} during
 * {@code databaseBuilder().build()}, which may run on the main thread during Hilt
 * injection; with this wrapper the AndroidKeyStore passphrase unseal, SQLCipher native
 * load, existing-database key check and plaintext migration all run off the main thread.
 *
 * <p>Room owns lifecycle serialization, and the wrapper also guards creation so the
 * delegate is built at most once even if two callers race the first open.
 */
public final class LazySupportSQLiteOpenHelper implements SupportSQLiteOpenHelper {

    public interface DelegateFactory {
        @NonNull
        SupportSQLiteOpenHelper create();
    }

    private final String databaseName;
    private final DelegateFactory delegateFactory;
    @Nullable private SupportSQLiteOpenHelper delegate;
    @Nullable private Boolean writeAheadLoggingEnabled;

    public LazySupportSQLiteOpenHelper(
            @NonNull String databaseName, @NonNull DelegateFactory delegateFactory) {
        this.databaseName = Objects.requireNonNull(databaseName, "databaseName");
        this.delegateFactory = Objects.requireNonNull(delegateFactory, "delegateFactory");
    }

    @Override
    public String getDatabaseName() {
        return databaseName;
    }

    @Override
    public synchronized void setWriteAheadLoggingEnabled(boolean enabled) {
        if (delegate != null) {
            delegate.setWriteAheadLoggingEnabled(enabled);
            return;
        }
        writeAheadLoggingEnabled = enabled;
    }

    @Override
    public synchronized SupportSQLiteDatabase getWritableDatabase() {
        return delegate().getWritableDatabase();
    }

    @Override
    public synchronized SupportSQLiteDatabase getReadableDatabase() {
        return delegate().getReadableDatabase();
    }

    @Override
    public synchronized void close() {
        SupportSQLiteOpenHelper current = delegate;
        delegate = null;
        if (current != null) {
            current.close();
        }
    }

    private SupportSQLiteOpenHelper delegate() {
        if (delegate == null) {
            SupportSQLiteOpenHelper created = Objects.requireNonNull(
                    delegateFactory.create(), "delegateFactory returned null");
            if (writeAheadLoggingEnabled != null) {
                created.setWriteAheadLoggingEnabled(writeAheadLoggingEnabled);
            }
            delegate = created;
        }
        return delegate;
    }
}
