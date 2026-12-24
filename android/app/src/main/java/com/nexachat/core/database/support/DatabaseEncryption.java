package com.nexachat.core.database.support;

import android.content.Context;
import android.database.Cursor;
import androidx.annotation.NonNull;
import androidx.sqlite.db.SupportSQLiteOpenHelper;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import net.zetetic.database.sqlcipher.SQLiteDatabase;
import net.zetetic.database.sqlcipher.SQLiteNotADatabaseException;
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory;
/**
 * SQLCipher at-rest encryption for the Room database (security audit F-01: decrypted
 * message text previously sat in a plaintext SQLite file).
 *
 * <p><b>Fresh installs</b> need no special handling: Room opens through
 * {@link SupportOpenHelperFactory} with the sealed passphrase, so SQLCipher creates
 * {@link #DB_NAME} encrypted from the first write.
 *
 * <p><b>Upgrades</b>: an existing plaintext database is detected by its 16-byte
 * {@code "SQLite format 3\0"} header and converted before Room opens it:
 * the plaintext file is opened with SQLCipher without a key, its WAL is checkpointed,
 * a new file is ATTACHed keyed with the raw passphrase, {@code sqlcipher_export()}
 * copies schema and data, {@code user_version}/{@code application_id} are copied
 * explicitly, per-table row counts are verified, and only then is the encrypted file
 * renamed over the plaintext one. The plaintext file is never deleted before the
 * encrypted copy has verified, so a failure anywhere leaves the original database
 * untouched and the exception fails closed — history is never wiped.
 *
 * <p>The Room schema version is intentionally unchanged: a cipher change is not a
 * schema change, so no {@code @Database} version bump and no migration SQL is needed.
 */
public final class DatabaseEncryption {

    /** Stable database file name; debug inspection and backup rules point at it. */
    public static final String DB_NAME = "nexachat.db";

    private static final byte[] PLAINTEXT_SQLITE_HEADER =
            "SQLite format 3\0".getBytes(StandardCharsets.US_ASCII);
    private static final String TMP_SUFFIX = ".encrypting";
    private static final String ATTACHED_NAME = "encrypted";
    private static final String[] SIDECAR_SUFFIXES = {"-wal", "-shm", "-journal"};

    private DatabaseEncryption() {}

    /** Loads the SQLCipher native library. Idempotent; must precede any SQLCipher call. */
    public static void loadNativeLibs(@NonNull Context context) {
        // sqlcipher-android bundles libsqlcipher.so in the AAR and no longer provides
        // SQLiteDatabase.loadLibs(); the app loads it explicitly.
        System.loadLibrary("sqlcipher");
    }

    /**
     * Room open-helper factory backed by SQLCipher. The plaintext-to-encrypted upgrade
     * runs inside {@code create()} — i.e. on Room's database-open thread, immediately
     * before the encrypted open — and only for the production database name, so test
     * databases with other names are untouched. DAOs and repositories are unchanged.
     *
     * <p>The passphrase is wrapped in the {@code "x'<64 hex chars>'"} form before being
     * handed to the factory: a raw byte[] password goes through SQLCipher's PBKDF2
     * passphrase lane, while the hex-literal form is taken verbatim as the 256-bit
     * raw key. The plaintext migration below ATTACHes with that same raw-key form —
     * both lanes must derive the identical key or Room cannot open a migrated file
     * (device-verified: byte[] open of an x'hex'-keyed file fails with NOTADB).
     */
    public static SupportSQLiteOpenHelper.Factory encryptedFactory(
            @NonNull Context context, @NonNull byte[] passphrase) {
        return configuration -> createEncryptedHelper(context, configuration, passphrase);
    }

    /**
     * Lazy variant for production: the passphrase supplier, SQLCipher native load,
     * existing-file key check and plaintext migration run when Room first opens the
     * database on its query executor, never during Application/Activity injection.
     */
    public static SupportSQLiteOpenHelper.Factory lazyEncryptedFactory(
            @NonNull Context context, @NonNull Supplier<byte[]> passphraseSupplier) {
        Context appContext = Objects.requireNonNull(context, "context")
                .getApplicationContext();
        Context resolved = appContext == null ? context : appContext;
        Objects.requireNonNull(passphraseSupplier, "passphraseSupplier");
        return configuration -> new LazySupportSQLiteOpenHelper(
                Objects.requireNonNull(configuration.name, "configuration.name"),
                () -> createEncryptedHelper(resolved, configuration, passphraseSupplier.get()));
    }

    private static SupportSQLiteOpenHelper createEncryptedHelper(
            @NonNull Context context,
            @NonNull SupportSQLiteOpenHelper.Configuration configuration,
            @NonNull byte[] passphrase) {
        byte[] key = rawKey(passphrase);
        if (DB_NAME.equals(configuration.name)) {
            loadNativeLibs(context);
            File file = context.getDatabasePath(DB_NAME);
            if (file.isFile() && file.length() > 0 && !hasPlaintextSqliteHeader(file)) {
                key = existingDatabaseKey(file, passphrase, key);
            } else {
                migratePlaintextDatabaseIfNeeded(context, passphrase);
            }
        }
        return new SupportOpenHelperFactory(key).create(configuration);
    }

    /**
     * Early development installs used SQLCipher's passphrase derivation with the
     * same sealed bytes. Select the encoding before Room can run migrations.
     * Never rekey, recreate or invoke a destructive corruption handler here.
     */
    private static byte[] existingDatabaseKey(File file, byte[] passphrase, byte[] raw) {
        try {
            verifyReadable(file, raw);
            return raw;
        } catch (SQLiteNotADatabaseException incompatibleKey) {
            verifyReadable(file, passphrase);
            return passphrase.clone();
        }
    }

    private static void verifyReadable(File file, byte[] key) {
        SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getAbsolutePath(), key.clone(),
                null, SQLiteDatabase.OPEN_READONLY, (database, error) -> {
                    throw error;
                }, null);
        try {
            queryLong(db, "SELECT COUNT(*) FROM sqlite_master");
        } finally {
            db.close();
        }
    }

    /**
     * Converts an existing plaintext {@link #DB_NAME} to SQLCipher in place. No-op for
     * fresh installs (missing/empty file) and for files that are already encrypted.
     *
     * @throws IllegalStateException on any failure; the original plaintext database is
     *         left in place in that case.
     */
    public static void migratePlaintextDatabaseIfNeeded(
            @NonNull Context context, @NonNull byte[] passphrase) {
        File dbFile = context.getDatabasePath(DB_NAME);
        if (!dbFile.isFile() || dbFile.length() == 0 || !hasPlaintextSqliteHeader(dbFile)) {
            return;
        }
        File tmp = new File(dbFile.getParentFile(), DB_NAME + TMP_SUFFIX);
        deleteWithSidecars(tmp);
        SQLiteDatabase plain = null;
        try {
            // sqlcipher-android does not create the ATTACH target: the staging file
            // must exist before the database can be attached (device-verified —
            // a missing file fails ATTACH with SQLITE_CANTOPEN).
            if (!tmp.createNewFile()) {
                throw new IOException("Could not create the migration staging file " + tmp);
            }
            // No key: SQLCipher reads a plaintext file as-is when no PRAGMA key is set.
            // (The 4-arg openDatabase overload is gone in sqlcipher-android; the 6-arg
            // form treats a null password as an empty key, i.e. still no PRAGMA key.)
            plain = SQLiteDatabase.openDatabase(
                    dbFile.getAbsolutePath(), (String) null, null, SQLiteDatabase.OPEN_READWRITE,
                    null, null);
            checkpointWal(plain);
            // Raw key form: x'<64 hex chars>' — the 32-byte passphrase used directly.
            plain.execSQL("ATTACH DATABASE '" + tmp.getAbsolutePath() + "' AS " + ATTACHED_NAME
                    + " KEY \"x'" + toHex(passphrase) + "'\"");
            runStatementReturningRow(plain, "SELECT sqlcipher_export('" + ATTACHED_NAME + "')");
            copyPragmaLong(plain, "user_version");
            copyPragmaLong(plain, "application_id");
            verifySameRowCounts(plain);
            plain.execSQL("DETACH DATABASE " + ATTACHED_NAME);
            plain.close();
            plain = null;
            // rename(2) replaces the target atomically on Linux; if it fails the
            // plaintext file is still there and we fail closed below.
            if (!tmp.renameTo(dbFile)) {
                throw new IOException("Could not move the encrypted database into place");
            }
            deleteSidecars(dbFile);
            deleteWithSidecars(tmp);
        } catch (Exception failure) {
            if (plain != null) {
                try {
                    plain.close();
                } catch (RuntimeException ignored) {
                    // original failure wins
                }
            }
            deleteWithSidecars(tmp);
            throw new IllegalStateException(
                    "SQLCipher migration of the plaintext " + DB_NAME
                            + " failed; the original plaintext database was left untouched",
                    failure);
        }
    }

    /** Folds any WAL content into the main file so the export sees every row. */
    private static void checkpointWal(SQLiteDatabase db) {
        Cursor cursor = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null);
        try {
            cursor.moveToFirst();
        } finally {
            cursor.close();
        }
    }

    /** Copies a numeric PRAGMA (e.g. user_version) from main to the attached database. */
    private static void copyPragmaLong(SQLiteDatabase db, String pragma) {
        long value = queryLong(db, "PRAGMA main." + pragma);
        // A PRAGMA assignment still returns a row, so it must run as a query:
        // execSQL rejects result-producing statements on this library.
        runStatementReturningRow(db, "PRAGMA " + ATTACHED_NAME + "." + pragma + " = " + value);
    }

    /** Runs a statement that produces a row: execSQL rejects those on this library. */
    private static void runStatementReturningRow(SQLiteDatabase db, String sql) {
        Cursor cursor = db.rawQuery(sql, null);
        try {
            cursor.moveToFirst();
        } finally {
            cursor.close();
        }
    }

    /** Compares row counts of every user table between main and the attached copy. */
    private static void verifySameRowCounts(SQLiteDatabase db) {
        List<String> tables = new ArrayList<>();
        Cursor cursor = db.rawQuery(
                "SELECT name FROM main.sqlite_master WHERE type = 'table'"
                        + " AND name NOT LIKE 'sqlite_%'",
                null);
        try {
            while (cursor.moveToNext()) {
                tables.add(cursor.getString(0));
            }
        } finally {
            cursor.close();
        }
        for (String table : tables) {
            String quoted = '"' + table.replace("\"", "\"\"") + '"';
            long expected = queryLong(db, "SELECT COUNT(*) FROM main." + quoted);
            long actual = queryLong(db, "SELECT COUNT(*) FROM " + ATTACHED_NAME + "." + quoted);
            if (expected != actual) {
                throw new IllegalStateException(
                        "Row count mismatch after export for table " + table + ": "
                                + expected + " != " + actual);
            }
        }
    }

    private static long queryLong(SQLiteDatabase db, String sql) {
        Cursor cursor = db.rawQuery(sql, null);
        try {
            if (!cursor.moveToFirst()) {
                throw new IllegalStateException("Query returned no row: " + sql);
            }
            return cursor.getLong(0);
        } finally {
            cursor.close();
        }
    }

    /** Package-private for JVM unit tests; the migration trigger. */
    public static boolean hasPlaintextSqliteHeader(File dbFile) {
        byte[] header = new byte[PLAINTEXT_SQLITE_HEADER.length];
        try (FileInputStream in = new FileInputStream(dbFile)) {
            int read = 0;
            while (read < header.length) {
                int n = in.read(header, read, header.length - read);
                if (n < 0) {
                    return false;
                }
                read += n;
            }
        } catch (IOException e) {
            return false;
        }
        return Arrays.equals(header, PLAINTEXT_SQLITE_HEADER);
    }

    private static void deleteSidecars(File dbFile) {
        File dir = dbFile.getParentFile();
        for (String suffix : SIDECAR_SUFFIXES) {
            File sidecar = new File(dir, dbFile.getName() + suffix);
            if (sidecar.exists()) {
                sidecar.delete();
            }
        }
    }

    private static void deleteWithSidecars(File dbFile) {
        deleteSidecars(dbFile);
        if (dbFile.exists()) {
            dbFile.delete();
        }
    }

    /** The passphrase as SQLCipher's raw-key literal: the same bytes the ATTACH uses. */
    private static byte[] rawKey(byte[] passphrase) {
        return ("x'" + toHex(passphrase) + "'").getBytes(StandardCharsets.US_ASCII);
    }

    /** Package-private for JVM unit tests. */
    public static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
