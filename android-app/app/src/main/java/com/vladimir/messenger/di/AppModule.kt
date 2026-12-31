package com.vladimir.messenger.di

import android.content.Context
import androidx.room.Room
import com.vladimir.messenger.data.local.AppDatabase
import com.vladimir.messenger.data.local.dao.ChatDao
import com.vladimir.messenger.data.local.dao.ContactDao
import com.vladimir.messenger.data.local.dao.PeerRankDao
import com.vladimir.messenger.data.local.dao.DirectoryDao
import com.vladimir.messenger.data.local.dao.AvatarDao
import com.vladimir.messenger.data.local.dao.NicknameDao
import com.vladimir.messenger.data.local.dao.FileTransferDao
import com.vladimir.messenger.data.local.dao.FileExchangePeerDao
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.dao.InboxPinDao
import com.vladimir.messenger.data.local.dao.MessageDao
import com.vladimir.messenger.data.local.dao.MtProtoProxyDao
import com.vladimir.messenger.data.repository.ChatRepository
import com.vladimir.messenger.data.repository.ContactRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase {
        return Room.databaseBuilder(context, AppDatabase::class.java, "messenger_database")
            .addMigrations(
                AppDatabase.MIGRATION_5_6,
                AppDatabase.MIGRATION_6_7,
                AppDatabase.MIGRATION_7_8,
                AppDatabase.MIGRATION_8_9,
                AppDatabase.MIGRATION_9_10,
                AppDatabase.MIGRATION_10_11,
                AppDatabase.MIGRATION_11_12,
                AppDatabase.MIGRATION_12_13,
                AppDatabase.MIGRATION_13_14,
                AppDatabase.MIGRATION_14_15,
                AppDatabase.MIGRATION_15_16,
                AppDatabase.MIGRATION_16_17,
                AppDatabase.MIGRATION_17_18,
                AppDatabase.MIGRATION_18_19,
                AppDatabase.MIGRATION_19_20,
                AppDatabase.MIGRATION_20_21,
                AppDatabase.MIGRATION_21_22,
                AppDatabase.MIGRATION_22_23,
                AppDatabase.MIGRATION_23_24,
                AppDatabase.MIGRATION_24_25,
                AppDatabase.MIGRATION_25_26,
                AppDatabase.MIGRATION_26_27,
                AppDatabase.MIGRATION_27_28,
                AppDatabase.MIGRATION_28_29,
                AppDatabase.MIGRATION_29_30,
                AppDatabase.MIGRATION_30_31,
                AppDatabase.MIGRATION_31_32,
                AppDatabase.MIGRATION_32_33,
                AppDatabase.MIGRATION_33_34,
                AppDatabase.MIGRATION_34_35,
                AppDatabase.MIGRATION_35_36,
                AppDatabase.MIGRATION_36_37,
                AppDatabase.MIGRATION_37_38,
                AppDatabase.MIGRATION_38_39,
                AppDatabase.MIGRATION_39_40,
                AppDatabase.MIGRATION_40_41,
                AppDatabase.MIGRATION_41_42,
                AppDatabase.MIGRATION_42_43,
                AppDatabase.MIGRATION_43_44,
            )
            // Никакого fallbackToDestructiveMigration(): он молча удаляет все
            // таблицы, если миграции не нашлось, — для мессенджера это тихая
            // потеря всей переписки, контактов и групп без исключения и без
            // следа в логах (docs/AUDIT_2026-10-26.md, P0-5).
            //
            // Исключение сделано только для установок версии 4 и ниже: там
            // схема ещё не совпадает ни с одной миграцией (цепочка начинается
            // с 5 -> 6), а таких устройств единицы. Для 5..38 миграции есть
            // все, поэтому любая будущая ошибка схемы должна падать громко и
            // попадать в диагностику, а не стирать данные.
            .fallbackToDestructiveMigrationFrom(1, 2, 3, 4)
            .build()
    }

    @Provides @Singleton
    fun provideChatDao(db: AppDatabase): ChatDao = db.chatDao()

    @Provides @Singleton
    fun provideContactDao(db: AppDatabase): ContactDao = db.contactDao()

    @Provides @Singleton
    fun provideContactResetDao(db: AppDatabase): com.vladimir.messenger.data.local.dao.ContactResetDao = db.contactResetDao()

    /** Ранги собеседников: знак VIP у имён и золотое кольцо у аватарок. */
    @Provides @Singleton
    fun providePeerRankDao(db: AppDatabase): PeerRankDao = db.peerRankDao()

    @Provides @Singleton
    fun provideMessageDao(db: AppDatabase): MessageDao = db.messageDao()

    @Provides @Singleton
    fun provideMessageReactionDao(
        db: AppDatabase,
    ): com.vladimir.messenger.data.local.dao.MessageReactionDao = db.messageReactionDao()

    @Provides @Singleton
    fun provideMtProtoProxyDao(db: AppDatabase): MtProtoProxyDao = db.mtProtoProxyDao()

    @Provides @Singleton
    fun provideFileTransferDao(db: AppDatabase): FileTransferDao = db.fileTransferDao()

    @Provides @Singleton
    fun provideSavedItemDao(db: AppDatabase): com.vladimir.messenger.data.local.dao.SavedItemDao =
        db.savedItemDao()

    @Provides @Singleton
    fun provideProfileHeartDao(db: AppDatabase): com.vladimir.messenger.data.local.dao.ProfileHeartDao =
        db.profileHeartDao()

    @Provides @Singleton
    fun providePostViewDao(db: AppDatabase): com.vladimir.messenger.data.local.dao.PostViewDao =
        db.postViewDao()

    @Provides @Singleton
    fun provideMessageRepostDao(db: AppDatabase): com.vladimir.messenger.data.local.dao.MessageRepostDao =
        db.messageRepostDao()

    @Provides @Singleton
    fun provideFileExchangePeerDao(db: AppDatabase): FileExchangePeerDao = db.fileExchangePeerDao()

    @Provides
    fun providePostManifestDao(db: AppDatabase): com.vladimir.messenger.data.local.dao.PostManifestDao =
        db.postManifestDao()

    @Provides
    fun providePostSignerDao(db: AppDatabase): com.vladimir.messenger.data.local.dao.PostSignerDao =
        db.postSignerDao()

    /** р250: опросы групп, тем и каналов. */
    @Provides
    fun provideGroupPollDao(db: AppDatabase): com.vladimir.messenger.data.local.dao.GroupPollDao =
        db.groupPollDao()

    /** р252: опросы личных чатов (ранг 3). */
    @Provides
    fun provideDirectPollDao(db: AppDatabase): com.vladimir.messenger.data.local.dao.DirectPollDao =
        db.directPollDao()

    @Provides @Singleton
    fun provideGroupDao(db: AppDatabase): GroupDao = db.groupDao()

    @Provides @Singleton
    fun provideInboxPinDao(db: AppDatabase): InboxPinDao = db.inboxPinDao()

    @Provides @Singleton
    fun provideDirectoryDao(db: AppDatabase): DirectoryDao = db.directoryDao()

    @Provides @Singleton
    fun provideNicknameDao(db: AppDatabase): NicknameDao = db.nicknameDao()

    @Provides @Singleton
    fun provideAvatarDao(db: AppDatabase): AvatarDao = db.avatarDao()

    @Provides @Singleton
    fun provideChatRepository(
        @ApplicationContext context: Context,
        chatDao: ChatDao,
        messageDao: MessageDao,
        groupDao: GroupDao,
        referralAttribution: com.vladimir.messenger.data.referral.ReferralAttributionSender,
        storyVideos: com.vladimir.messenger.data.story.StoryVideoDelivery,
        contactDao: ContactDao,
        db: AppDatabase,
        groupInviteInbox: com.vladimir.messenger.data.group.GroupInviteInboxStore,
    ): ChatRepository = ChatRepository(context, chatDao, messageDao, groupDao, storyVideos, referralAttribution, contactDao, db, groupInviteInbox)

    @Provides @Singleton
    fun provideContactRepository(
        @ApplicationContext context: Context,
        contactDao: ContactDao,
        chatRepository: ChatRepository,
        resetDao: com.vladimir.messenger.data.local.dao.ContactResetDao,
    ): ContactRepository = ContactRepository(contactDao, chatRepository, context, resetDao)
}
