package com.nexachat.core.database.support;

import android.content.Context;
import androidx.room.Room;
import com.nexachat.core.storage.TokenCipher;
import dagger.Module;
import dagger.Provides;
import dagger.hilt.InstallIn;
import dagger.hilt.android.qualifiers.ApplicationContext;
import dagger.hilt.components.SingletonComponent;
import javax.inject.Singleton;
import com.nexachat.core.database.AppDatabase;
import com.nexachat.core.database.dao.CallLogDao;
import com.nexachat.core.database.dao.ComposerDraftDao;
import com.nexachat.core.database.dao.ConversationDao;
import com.nexachat.core.database.dao.KeysetTrustDao;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.dao.MessageTranslationDao;
import com.nexachat.core.database.dao.OfflineOutboxDao;
import com.nexachat.core.database.dao.OutboxDao;
import com.nexachat.core.database.dao.PinDao;
import com.nexachat.core.database.dao.ReactionDao;
import com.nexachat.core.database.dao.StarDao;
import com.nexachat.core.database.dao.UserDao;
/**
 * Room providers. The database file name is explicit so debug inspection and
 * backup rules can point at one stable artifact.
 *
 * <p>The database is opened through SQLCipher (audit F-01): the passphrase is sealed
 * with the existing keystore {@link TokenCipher} and a plaintext legacy database is
 * migrated to encrypted before Room opens it — see {@link DatabaseEncryption}.
 */
@Module
@InstallIn(SingletonComponent.class)
public final class DatabaseModule {
    private DatabaseModule() {}

    @Provides
    @Singleton
    public static AppDatabase provideAppDatabase(
            @ApplicationContext Context context, TokenCipher cipher) {
        DatabasePassphraseStore passphraseStore = new DatabasePassphraseStore(context, cipher);
        return Room.databaseBuilder(context, AppDatabase.class, DatabaseEncryption.DB_NAME)
                .openHelperFactory(DatabaseEncryption.lazyEncryptedFactory(
                        context, passphraseStore::passphrase))
                .addMigrations(AppDatabase.ALL_MIGRATIONS)
                .addCallback(AppDatabase.SYNC_CACHE_CALLBACK)
                .build();
    }

    @Provides
    @Singleton
    public static MessageDao provideMessageDao(AppDatabase database) {
        return database.messageDao();
    }

    @Provides
    @Singleton
    public static ConversationDao provideConversationDao(AppDatabase database) {
        return database.conversationDao();
    }

    @Provides
    @Singleton
    public static StarDao provideStarDao(AppDatabase database) {
        return database.starDao();
    }

    @Provides
    @Singleton
    public static OutboxDao provideOutboxDao(AppDatabase database) {
        return database.outboxDao();
    }

    @Provides
    @Singleton
    public static ReactionDao provideReactionDao(AppDatabase database) {
        return database.reactionDao();
    }

    @Provides
    @Singleton
    public static PinDao providePinDao(AppDatabase database) {
        return database.pinDao();
    }

    @Provides
    @Singleton
    public static UserDao provideUserDao(AppDatabase database) {
        return database.userDao();
    }

    @Provides
    @Singleton
    public static CallLogDao provideCallLogDao(AppDatabase database) {
        return database.callLogDao();
    }

    @Provides
    @Singleton
    public static OfflineOutboxDao provideOfflineOutboxDao(AppDatabase database) {
        return database.offlineOutboxDao();
    }

    @Provides
    @Singleton
    public static KeysetTrustDao provideKeysetTrustDao(AppDatabase database) {
        return database.keysetTrustDao();
    }

    @Provides
    @Singleton
    public static MessageTranslationDao provideMessageTranslationDao(AppDatabase database) {
        return database.messageTranslationDao();
    }

    @Provides
    @Singleton
    public static ComposerDraftDao provideComposerDraftDao(AppDatabase database) {
        return database.composerDraftDao();
    }
}
