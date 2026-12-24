package com.nexachat.core.database.support;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import androidx.sqlite.db.SupportSQLiteDatabase;
import androidx.sqlite.db.SupportSQLiteOpenHelper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
/** Verifies database helper creation stays off the injection thread until first open. */
public final class LazySupportSQLiteOpenHelperTest {

    @Test
    public void delegateIsNotCreatedUntilDatabaseIsRequested() {
        AtomicInteger creations = new AtomicInteger();
        SupportSQLiteOpenHelper delegate = mock(SupportSQLiteOpenHelper.class);
        SupportSQLiteDatabase database = mock(SupportSQLiteDatabase.class);
        when(delegate.getWritableDatabase()).thenReturn(database);
        LazySupportSQLiteOpenHelper helper = new LazySupportSQLiteOpenHelper("nexachat.db", () -> {
            creations.incrementAndGet();
            return delegate;
        });

        assertEquals("nexachat.db", helper.getDatabaseName());
        helper.setWriteAheadLoggingEnabled(true);
        assertEquals(0, creations.get());
        verify(delegate, never()).setWriteAheadLoggingEnabled(anyBoolean());

        assertSame(database, helper.getWritableDatabase());
        assertEquals(1, creations.get());
        verify(delegate).setWriteAheadLoggingEnabled(true);
    }

    @Test
    public void writableAndReadableShareOneDelegateAndReapplyPendingWalSetting() {
        AtomicInteger creations = new AtomicInteger();
        SupportSQLiteOpenHelper delegate = mock(SupportSQLiteOpenHelper.class);
        SupportSQLiteDatabase database = mock(SupportSQLiteDatabase.class);
        when(delegate.getWritableDatabase()).thenReturn(database);
        when(delegate.getReadableDatabase()).thenReturn(database);
        LazySupportSQLiteOpenHelper helper = new LazySupportSQLiteOpenHelper("nexachat.db", () -> {
            creations.incrementAndGet();
            return delegate;
        });
        helper.setWriteAheadLoggingEnabled(false);

        assertSame(database, helper.getWritableDatabase());
        assertSame(database, helper.getReadableDatabase());
        helper.setWriteAheadLoggingEnabled(true);

        assertEquals(1, creations.get());
        verify(delegate).setWriteAheadLoggingEnabled(false);
        verify(delegate).setWriteAheadLoggingEnabled(true);
        verify(delegate).getReadableDatabase();
    }

    @Test
    public void concurrentFirstOpensCreateExactlyOneDelegate() throws Exception {
        AtomicInteger creations = new AtomicInteger();
        SupportSQLiteOpenHelper delegate = mock(SupportSQLiteOpenHelper.class);
        SupportSQLiteDatabase database = mock(SupportSQLiteDatabase.class);
        when(delegate.getWritableDatabase()).thenAnswer(invocation -> {
            Thread.sleep(20L);
            return database;
        });
        LazySupportSQLiteOpenHelper helper = new LazySupportSQLiteOpenHelper("nexachat.db", () -> {
            creations.incrementAndGet();
            return delegate;
        });
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<SupportSQLiteDatabase>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await(5L, TimeUnit.SECONDS);
                    return helper.getWritableDatabase();
                }));
            }
            start.countDown();
            List<SupportSQLiteDatabase> results = Collections.synchronizedList(new ArrayList<>());
            for (Future<SupportSQLiteDatabase> future : futures) {
                results.add(future.get(5L, TimeUnit.SECONDS));
            }
            assertEquals(1, creations.get());
            for (SupportSQLiteDatabase result : results) {
                assertSame(database, result);
            }
            verify(delegate, times(threads)).getWritableDatabase();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void closeBeforeOpenNeverCreatesDelegateAndCloseAfterOpenClosesIt() {
        AtomicInteger creations = new AtomicInteger();
        SupportSQLiteOpenHelper delegate = mock(SupportSQLiteOpenHelper.class);
        SupportSQLiteDatabase database = mock(SupportSQLiteDatabase.class);
        when(delegate.getWritableDatabase()).thenReturn(database);
        LazySupportSQLiteOpenHelper helper = new LazySupportSQLiteOpenHelper("nexachat.db", () -> {
            creations.incrementAndGet();
            return delegate;
        });

        helper.close();
        assertEquals(0, creations.get());
        verify(delegate, never()).close();

        assertSame(database, helper.getWritableDatabase());
        helper.close();
        assertEquals(1, creations.get());
        verify(delegate, times(1)).close();
    }

    @Test
    public void creationFailurePropagatesAndDoesNotPoisonLaterAttempts() {
        AtomicInteger attempts = new AtomicInteger();
        SupportSQLiteOpenHelper delegate = mock(SupportSQLiteOpenHelper.class);
        SupportSQLiteDatabase database = mock(SupportSQLiteDatabase.class);
        when(delegate.getWritableDatabase()).thenReturn(database);
        LazySupportSQLiteOpenHelper helper = new LazySupportSQLiteOpenHelper("nexachat.db", () -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("keystore unavailable");
            }
            return delegate;
        });

        IllegalStateException failure = assertThrows(
                IllegalStateException.class, helper::getWritableDatabase);
        assertEquals("keystore unavailable", failure.getMessage());

        assertSame(database, helper.getWritableDatabase());
        assertEquals(2, attempts.get());
    }
}
