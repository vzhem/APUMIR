package com.vladimir.messenger.data.group

import android.util.Log
import com.vladimir.messenger.ui.theme.AvatarStore
import com.vladimir.messenger.data.local.MessagePinPolicy
import com.vladimir.messenger.data.local.dao.DirectoryDao
import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.dao.MessageDao
import com.vladimir.messenger.data.local.dao.MessagePinMutation
import com.vladimir.messenger.data.local.dao.AvatarDao
import com.vladimir.messenger.data.local.dao.NicknameDao
import com.vladimir.messenger.data.local.entity.DirectoryEntity
import com.vladimir.messenger.data.local.entity.AvatarEntity
import com.vladimir.messenger.data.local.entity.NicknameEntity
import com.vladimir.messenger.data.local.entity.GroupEntity
import com.vladimir.messenger.data.local.entity.GroupInviteEntity
import com.vladimir.messenger.data.local.entity.GroupJoinRequestEntity
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import com.vladimir.messenger.data.local.entity.GroupMessageStatEntity
import com.vladimir.messenger.data.local.entity.GroupTopicEntity
import com.vladimir.messenger.data.local.entity.MessageEntity
import com.vladimir.messenger.data.local.dao.PostManifestDao
import com.vladimir.messenger.data.local.dao.PostSignerDao
import com.vladimir.messenger.data.local.entity.PostManifestEntity
import com.vladimir.messenger.data.local.entity.PostSignerEntity
import com.vladimir.messenger.data.swarm.Ed25519
import com.vladimir.messenger.data.swarm.ManifestPart
import com.vladimir.messenger.data.swarm.PostManifest
import com.vladimir.messenger.data.swarm.SwarmBuffer
import com.vladimir.messenger.data.swarm.SwarmPolicy
import com.vladimir.messenger.data.link.ShortLinks
import com.vladimir.messenger.data.profile.Birthday
import com.vladimir.messenger.data.textcolor.TextColorSettingsStore
import com.vladimir.messenger.util.ChatPreviews
import com.vladimir.messenger.util.GroupInviteRef
import com.vladimir.messenger.util.InlineImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.transform
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

/**
 * Вся логика раздела «Группы»: создание, темы, заявки, приглашения, права,
 * закрепы и статистика.
 *
 * Транспорт намеренно вынесен в [GroupDelivery], а идентификация и имя — во
 * внедрённые лямбды, поэтому класс проверяется обычными JVM-тестами без
 * Android и без ядра.
 */
class GroupRepository(
    private val groupDao: GroupDao,
    private val messageDao: MessageDao,
    private val delivery: GroupDelivery,
    private val myNodeId: () -> String?,
    private val myDisplayName: () -> String,
    /** Порог ранга: создание групп доступно с ранга «Проводник» и выше. */
    private val canCreateGroups: () -> Boolean,
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val directoryDao: DirectoryDao,
    private val contactIds: suspend () -> List<String>,
    private val nicknameDao: NicknameDao,
    /** Моё @имя без собаки (null - имени ещё нет). */
    private val myUsername: () -> String?,
    /** Время моей регистрации имени. */
    private val myRegisteredAt: () -> Long,
    /** Система сняла моё имя из-за более раннего владельца: UI предложит новое. */
    private val onUsernameConflict: () -> Unit,
    /** Присланные аватары контактов. */
    private val avatarDao: AvatarDao,
    /** Мой сжатый аватар (JPEG base64) или null, если аватара нет. */
    private val myAvatarB64: () -> String?,
    /**
     * Мой день рождения с галочкой видимости (null - дата не задана).
     * Скрытая дата в рассылку не попадает: см. [publishMyBirthday].
     */
    private val myBirthday: () -> com.vladimir.messenger.data.profile.Birthday? = { null },
    /**
     * Пришла чужая дата рождения (или отзыв: день и месяц нулевые).
     * По умолчанию ничего не делает — так живут JVM-тесты без Android.
     */
    private val onPeerBirthday: (nodeId: String, day: Int, month: Int, updatedAtMs: Long) -> Unit =
        { _, _, _, _ -> },
    /** Мой эмодзи-статус (пустая строка — статуса нет). */
    private val myEmojiStatus: () -> String = { "" },
    /** Мой цвет имени; рассылается вместе с @именем и сообщениями. */
    private val myNameColor: () -> String = { "" },
    /** Присланный цвет имени участника/контакта. */
    private val onPeerNameColor: (nodeId: String, colorId: String) -> Unit = { _, _ -> },
    /** Пришёл чужой эмодзи-статус (пустой значок — отзыв). */
    private val onPeerEmojiStatus: (nodeId: String, emoji: String, updatedAtMs: Long) -> Unit =
        { _, _, _ -> },
    /**
     * Узнали настоящее @имя узла: контакт с заглушкой вместо имени должен
     * переименоваться, а его двойники от прежних установок - схлопнуться.
     * По умолчанию ничего не делает, чтобы JVM-тесты обходились без Android.
     */
    private val onNicknameLearned: suspend (ownerId: String, name: String) -> Unit =
        { _, _ -> },
    /**
     * Куда уходят фоновые рассылки (каталог, @имя, аватар).
     *
     * Раньше создание группы ЖДАЛО, пока каталог разойдётся по всем контактам:
     * на слабой сети это десятки секунд с крутилкой на экране, хотя сама
     * группа уже была записана в базу. Теперь рассылка живёт своей жизнью, а
     * экран открывается сразу.
     */
    private val backgroundScope: CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
    /**
     * Рой постов (этап 1, docs/CHANNEL_SWARM_DESIGN.md): манифесты постов,
     * закреплённые ключи подписантов и подпись моих манифестов. Без
     * хранилищ (null) всё работает по-старому: посты без манифестов, досылка
     * только от владельца.
     */
    private val manifestDao: PostManifestDao? = null,
    private val signerDao: PostSignerDao? = null,
    /** Подписать манифест моим ключом личности; null - подпись недоступна. */
    private val signManifest: (PostManifest) -> PostManifest? = { null },
    /** Мой открытый ключ подписи (32 байта) или null. */
    private val myPostKey: () -> ByteArray? = { null },
    /** Соседи по рою в порядке предпочтения (свои, проверенные, стабильные…). */
    private val orderPeers: suspend (List<String>) -> List<String> = { it },
    /**
     * Счётчики через владельца (рой, этап 3): просьба о сводке `pcreq` и сама
     * сводка `pcnt` разбираются здесь, а считает и применяет их
     * PostCounterRepository. Без обработчиков пакеты молча отбрасываются.
     */
    private val onCountersRequest: suspend (senderId: String, packet: GroupWire.Packet.CountersRequest) -> Unit = { _, _ -> },
    private val onCounters: suspend (senderId: String, packet: GroupWire.Packet.Counters) -> Unit = { _, _ -> },
    /**
     * Короткие ссылки (data.link.LinkShortener): спрятать длинную ссылку за
     * кодом и узнать, куда ведёт код. Оба вызова ходят на наш сервис; null -
     * сервис недоступен. Без них (по умолчанию) ссылки остаются длинными, а
     * короткие не разворачиваются - так работают JVM-тесты.
     */
    private val shortenLink: suspend (target: String) -> String? = { null },
    private val expandShortLink: suspend (code: String) -> String? = { null },
    /**
     * Место под пересылку (ползунок «Место под пересылку», байт), которое я
     * объявляю контактам пакетом `cap`; 0 - не объявлять. Присланное чужое
     * объявление уходит в [onPeerCapabilities] (рейтинг узлов). По умолчанию
     * ничего не объявляется и не учитывается - так живут JVM-тесты.
     */
    private val myOfferedStorageBytes: () -> Long = { 0L },
    private val onPeerCapabilities: (nodeId: String, offeredBytes: Long) -> Unit = { _, _ -> },
    /**
     * Файлы группы роем (этап 9, GroupFileSwarm): просьба о файле `fwant`,
     * объявление «файл у меня» `fhave` и новое сообщение с визиткой файла
     * (`APUFILE1:`), по которой участник решает, тянуть ли файл. По
     * умолчанию ничего не делают - так живут JVM-тесты.
     */
    private val onFileWant: suspend (senderId: String, packet: GroupWire.Packet.FileWant) -> Unit = { _, _ -> },
    private val onFileHave: suspend (senderId: String, packet: GroupWire.Packet.FileHave) -> Unit = { _, _ -> },
    private val onFileNone: suspend (senderId: String, packet: GroupWire.Packet.FileNone) -> Unit = { _, _ -> },
    /** Группу покинули или удалили: рой убирает её файлы и просьбы (этап 11). */
    private val onGroupGone: suspend (groupId: String) -> Unit = { _ -> },
    private val onFileCard: suspend (groupId: String, messageId: String, authorId: String, sentAtMs: Long, info: com.vladimir.messenger.util.GroupFileMarker.Info) -> Unit =
        { _, _, _, _, _ -> },
    /**
     * Рой APK (docs/UPDATE_SEEDING.md): объявление «я раздаю обновление»
     * `upk`, просьба «пришли мне обновление» `upwant`, ответ «нет этой
     * версии» `upnone` и запрос «есть что-нибудь новее?» `upask`. По
     * умолчанию ничего не делают — так живут JVM-тесты.
     */
    private val onUpdatePack: suspend (senderId: String, packet: GroupWire.Packet.UpdatePack) -> Unit = { _, _ -> },
    private val onUpdateWant: suspend (senderId: String, packet: GroupWire.Packet.UpdateWant) -> Unit = { _, _ -> },
    private val onUpdateNone: suspend (senderId: String, packet: GroupWire.Packet.UpdateNone) -> Unit = { _, _ -> },
    private val onUpdateAsk: suspend (senderId: String, packet: GroupWire.Packet.UpdateAsk) -> Unit = { _, _ -> },
    /**
     * Раунд 133: дифф-патч обновления в рое — объявление «я раздаю патч»
     * `uppk` и просьба «пришли патч» `uppwant`. По умолчанию ничего не
     * делают — так живут JVM-тесты.
     */
    private val onUpdatePatchPack: suspend (senderId: String, packet: GroupWire.Packet.UpdatePatchPack) -> Unit = { _, _ -> },
    private val onUpdatePatchWant: suspend (senderId: String, packet: GroupWire.Packet.UpdatePatchWant) -> Unit = { _, _ -> },
    /**
     * Раздача пакетов функций роем (docs/FEATURE_PACKS.md): объявление
     * «пакет у меня» `fpk`, просьба `fpwant`, отказ `fpnone`, вопрос
     * `fpask`. По умолчанию ничего не делают — так живут JVM-тесты.
     */
    private val onFeaturePackHave: suspend (senderId: String, packet: GroupWire.Packet.FeaturePackHave) -> Unit = { _, _ -> },
    private val onFeaturePackWant: suspend (senderId: String, packet: GroupWire.Packet.FeaturePackWant) -> Unit = { _, _ -> },
    private val onFeaturePackNone: suspend (senderId: String, packet: GroupWire.Packet.FeaturePackNone) -> Unit = { _, _ -> },
    private val onFeaturePackAsk: suspend (senderId: String, packet: GroupWire.Packet.FeaturePackAsk) -> Unit = { _, _ -> },
    /**
     * Когда узел последний раз выходил на связь по наблюдениям ЭТОГО телефона
     * (`PeerRatingStore`), миллисекунды эпохи; null - этот телефон его ни
     * разу не видел. Нужно наследованию владения: «владелец удалился» здесь
     * видно только по долгому молчанию (GroupOwnership). По умолчанию null -
     * так живут JVM-тесты, и захват прав в них недоступен.
     */
    private val peerLastSeenMs: suspend (nodeId: String) -> Long? = { null },
    /**
     * Раунд 137: очередь «удалить у всех» - команда хранится на телефоне и
     * досылается через помпу, пока не дойдёт до всех (эпидемией - через тех,
     * кто в сети).
     */
    private val deletionOutbox: com.vladimir.messenger.data.repository.DeletionOutbox? = null,
    /**
     * Очередь заявок на вступление: заявка хранится на телефоне и повторяется,
     * пока владелец не ответит. null - хранилища нет (JVM-тесты): отправка одноразовая.
     */
    private val joinOutbox: GroupJoinOutbox? = null,
    /** История «Моих заявок» на этом телефоне: что подано, когда, и чем закончилось. */
    private val myJoinStore: MyJoinRequestStore? = null,
    /**
     * р250: опросы групп, тем и каналов.
     *
     * null - хранилища нет (так живут JVM-тесты ядра): сообщения, ответы и
     * медленный режим работают, а опросы молча недоступны, как без него
     * работали манифесты роя.
     */
    private val pollDao: com.vladimir.messenger.data.local.dao.GroupPollDao? = null,
    private val isDeferredCancelled: (String, String) -> Boolean = { _, _ -> false },
    /** Android context for local text/name colour preferences; null in JVM tests. */
    private val appContext: android.content.Context? = null,
) {
    private val notificationReads = com.vladimir.messenger.data.repository.IncomingGroupNotificationReads.forContext(groupDao, appContext)

    /** Раунд 137: что уже ретранслировали (и когда) - без повторного шторма. */
    private val deletionRelayedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /**
     * Досылка постов и сообщений: вынесена в [GroupBackfill] - аудит 2026-10-26,
     * п. 4.1. Здесь только проводка; окно частоты [seedRate] общее с ответом на
     * просьбы о постах, поэтому оно осталось здесь и передаётся одним объектом.
     * Ленивая, потому что строится из методов этого класса.
     */
    private val topicIngress: GroupTopicIngress by lazy { GroupTopicIngress(groupDao, clock) }

    private val groupAvatars: GroupAvatarReplication by lazy {
        GroupAvatarReplication(
            groupDao = groupDao,
            avatarDao = avatarDao,
            nodeId = { myId() },
            clock = clock,
            memberMask = ::effectiveMemberMask,
            recipients = { groupId, me -> allRecipients(groupId, me) },
            deliver = { groupId, envelope, targets -> delivery.deliver(groupId, envelope, targets) },
        )
    }

    private val backfill: GroupBackfill by lazy {
        GroupBackfill(
            groupDao = groupDao,
            messageDao = messageDao,
            manifestDao = manifestDao,
            signerDao = signerDao,
            clock = clock,
            myNodeId = { myId() },
            deliver = { groupId, envelope, recipients -> delivery.deliver(groupId, envelope, recipients) },
            recipients = { groupId, me -> allRecipients(groupId, me) },
            orderPeers = { peers -> orderPeers(peers) },
            swarmGroup = { group -> groupSwarm(group) },
            toManifest = { row -> toManifest(row) },
            seedRate = seedRate,
            limits = GroupBackfill.BackfillLimits(
                postsRequestGapMs = POSTS_REQUEST_GAP_MS,
                postsRequestSlackMs = POSTS_REQUEST_SLACK_MS,
                backfillPosts = BACKFILL_POSTS,
                swarmRequestPool = SWARM_REQUEST_POOL,
                swarmRequestPeers = SWARM_REQUEST_PEERS,
                ownerAskOneIn = OWNER_ASK_ONE_IN,
                rosterLimit = ROSTER_LIMIT,
                repeatMs = BACKFILL_REPEAT_MS,
                maxPackets = MAX_BACKFILL_PACKETS,
                packetGapMs = BACKFILL_PACKET_GAP_MS,
                maxManifests = MAX_BACKFILL_MANIFESTS,
                manifestSentPrefix = MANIFEST_SENT_PREFIX,
                trackedTopics = MAX_TRACKED_TOPICS,
            ),
        )
    }

    /**
     * Досылка «карточка + темы + состав»: вынесена в [GroupInfoResync] -
     * та же кнопка, но работающая сама (адресно по просьбе участника и тихими
     * проходами с бюджетом). Здесь только проводка; хранилище отметок живёт в
     * SharedPreferences, а в JVM-тестах (контекста нет) — в памяти.
     */
    private val infoResync: GroupInfoResync by lazy {
        GroupInfoResync(
            groupDao = groupDao,
            myNodeId = { myId() },
            clock = clock,
            deliver = { groupId, envelope, recipients ->
                // р229: тень зеркала не рассылает ничего (как в broadcast) -
                // иначе ответ на принятый кадр уходил бы обратно активному.
                val shadow = com.vladimir.messenger.data.mirror.MirrorHub.isApplyingFrame() &&
                    !com.vladimir.messenger.data.mirror.MirrorHub.isActiveDevice()
                if (!shadow) delivery.deliver(groupId, envelope, recipients)
            },
            publishRoster = { groupId -> publishRoster(groupId, adminsChanged = true) },
            store = appContext?.let { GroupInfoResync.PrefsStore(it) } ?: GroupInfoResync.MemoryStore(),
        )
    }

    /**
     * Заявки на вступление: вынесены в [GroupJoinRequests] - аудит 2026-10-26,
     * п. 4.1. Здесь только проводка: очередь, история, время, мой узел, веер
     * доставки и вступление в группу (оно остаётся в репозитории). Ленивая,
     * потому что строится из методов этого класса.
     */
    private val joinRequests: GroupJoinRequests by lazy {
        GroupJoinRequests(
            groupDao = groupDao,
            joinOutbox = joinOutbox,
            myJoinStore = myJoinStore,
            clock = clock,
            myNodeId = { myId() },
            myName = { myDisplayName() },
            backgroundScope = backgroundScope,
            deliver = { groupId, envelope, recipients -> delivery.deliver(groupId, envelope, recipients) },
            admit = { group, nodeId, displayName, slug -> admitMember(group, nodeId, displayName, slug) },
            noteLimit = MAX_NOTE_CHARS,
        )
    }

    /**
     * Комментарии большого канала (рой, этап 4): вынесены в [GroupComments] -
     * аудит 2026-10-26, п. 4.1. Здесь только проводка: время, мой узел, веер
     * доставки, получатели, порядок соседей и общие числа роя. Ленивая, потому
     * что строится из методов этого класса.
     */
    private val comments: GroupComments by lazy {
        GroupComments(
            groupDao = groupDao,
            messageDao = messageDao,
            manifestDao = manifestDao,
            clock = clock,
            nodeId = { myId() },
            deliver = { groupId, envelope, recipients -> delivery.deliver(groupId, envelope, recipients) },
            recipients = { groupId, me -> allRecipients(groupId, me) },
            orderPeers = { peers -> orderPeers(peers) },
            relayFanout = RELAY_FANOUT,
            commentNeighbours = COMMENT_NEIGHBOURS,
            backfillGapMs = BACKFILL_PACKET_GAP_MS,
            maxTrackedTopics = MAX_TRACKED_TOPICS,
            deliverWakeable = { groupId, envelope, targets, wake -> delivery.deliver(groupId, envelope, targets, wake) },
        )
    }

    /** Медленный режим и SOS: те же правила, что были здесь, но в своём файле. */
    private val modes: GroupModes by lazy {
        GroupModes(
            groupDao = groupDao,
            messageDao = messageDao,
            clock = clock,
            nodeId = { myId() },
            backgroundScope = backgroundScope,
            deliver = { groupId, envelope, recipients -> delivery.deliver(groupId, envelope, recipients) },
            recipients = { groupId, me -> allRecipients(groupId, me) },
            memberMask = { effectiveMemberMask(it) },
            sendMessage = { groupId, topicId, text -> sendMessage(groupId, topicId, text, sos = true) },
        )
    }

    /**
     * Опросы (р250): вынесены в [GroupPolls] - аудит 2026-10-26, п. 4.1.
     * Здесь только проводка: что читать/писать, кого звать и как рассылать.
     * Ленивая, потому что строится из методов этого класса.
     */
    private val polls: GroupPolls by lazy {
        GroupPolls(
            pollDao = pollDao,
            groupDao = groupDao,
            clock = clock,
            nodeId = { myId() },
            backgroundScope = backgroundScope,
            deliver = { groupId, envelope, recipients -> delivery.deliver(groupId, envelope, recipients) },
            recipients = { groupId, me -> allRecipients(groupId, me) },
            memberMask = { effectiveMemberMask(it) },
        )
    }

    /**
     * Мой идентификатор, спрошенный у ядра ОДИН раз.
     *
     * `myNodeId()` уходит в ядро и ждёт его внутренний замок. Он вызывается в
     * горячих местах: `toSummary` зовёт его для КАЖДОЙ группы при каждом
     * обновлении списка, а левая колонка на экране группы показывает все
     * группы разом. На входе в группу это давало пачку вызовов в ядро подряд
     * и «Приложение не отвечает». Идентификатор за время работы не меняется,
     * поэтому первое ненулевое значение запоминаем навсегда.
     */
    @Volatile
    private var cachedNodeId: String? = null

    private fun myId(): String? {
        cachedNodeId?.let { return it }
        val fresh = myNodeId()?.takeIf { it.isNotBlank() }
        if (fresh != null) cachedNodeId = fresh
        return fresh
    }

    /**
     * Узлы, для которых состав уже запрашивали: повторно не спрашиваем,
     * чтобы одно неизвестное имя не породило поток запросов.
     */
    private val rosterAsked: MutableSet<String> =
        java.util.Collections.synchronizedSet(mutableSetOf())

    /**
     * Пакет состава может обогнать карточку группы/решение о вступлении.
     * Держим такой пакет до появления локальной строки группы и участника,
     * вместо того чтобы безвозвратно выбросить его из обработчика.
     */
    private data class PendingRoster(
        val senderId: String,
        val packet: GroupWire.Packet.Roster,
    )

    private val pendingRosters = java.util.concurrent.ConcurrentHashMap<String, MutableList<PendingRoster>>()

    /**
     * Когда последний раз рассылали каталог, @имя и аватар.
     *
     * Эти три рассылки ничего не решают в переписке: они лишь помогают
     * знакомым увидеть мои публичные группы, моё @имя и мою картинку. Раньше
     * каталог уходил при КАЖДОМ открытии раздела «Группы», то есть по десятку
     * раз за вечер и всегда по мобильному интернету. Теперь между рассылками
     * выдерживается пауза, а важные события (создал группу, сменил имя или
     * аватар) шлют сразу через force = true.
     */
    private var lastDirectoryPublishMs: Long = 0L
    private var lastNicknamePublishMs: Long = 0L
    private var lastAvatarPublishMs: Long = 0L
    private var lastCapabilitiesPublishMs: Long = 0L
    private var lastBirthdayPublishMs: Long = 0L
    private var lastEmojiStatusPublishMs: Long = 0L
    /** Когда последний раз просили конкретный узел представиться. */
    private val lastWhoIsAskedMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Для экранов: доступно ли текущему рангу создание групп и каналов. */
    fun canCreateGroupsNow(): Boolean = canCreateGroups()

    /**
     * Создание группы или канала. Возвращает ошибку, если ранг не даёт права
     * создавать сообщества, — правило FileTransferRankPolicy (с 10, «Проводник»).
     */
    suspend fun createGroup(
        title: String,
        about: String,
        isPublic: Boolean,
        topicsEnabled: Boolean,
        /**
         * true - создаём канал: та же доставка и те же участники, но посты
         * пишут администраторы, а обсуждение живёт в комментариях под постом.
         */
        isChannel: Boolean = false,
    ): Result<GroupSummary> {
        if (!canCreateGroups()) {
            return Result.failure(
                IllegalStateException("Создание групп и каналов доступно с ранга «Проводник»")
            )
        }
        val me = myId()
            ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))

        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            return Result.failure(IllegalArgumentException("Название группы не может быть пустым"))
        }
        if (cleanTitle.length > MAX_TITLE_CHARS) {
            return Result.failure(IllegalArgumentException("Название длиннее $MAX_TITLE_CHARS символов"))
        }

        val now = clock()
        val groupId = idFactory()
        val slug = GroupInviteLinks.newSlug()
        val myName = myDisplayName()

        groupDao.insertGroup(
            GroupEntity(
                id = groupId,
                title = cleanTitle,
                about = about.trim().take(MAX_ABOUT_CHARS),
                ownerId = me,
                ownerName = myName,
                isPublic = isPublic,
                topicsEnabled = topicsEnabled,
                isChannel = isChannel,
                createdAtMs = now,
                memberCount = 1,
                inviteSlug = slug,
                memberPermissions = GroupPermissions.Member.DEFAULT,
            )
        )
        groupDao.insertMember(
            GroupMemberEntity(
                groupId = groupId,
                nodeId = me,
                displayName = myName,
                role = GroupRole.OWNER,
                joinedAtMs = now,
                permissions = GroupPermissions.Admin.ALL,
            )
        )
        groupDao.insertInvite(
            GroupInviteEntity(
                slug = slug,
                groupId = groupId,
                createdBy = me,
                createdAtMs = now,
                // В частной группе даже по ссылке нужно одобрение администратора.
                requestApproval = !isPublic,
            )
        )
        if (topicsEnabled) {
            groupDao.insertTopic(
                GroupTopicEntity(
                    id = idFactory(),
                    groupId = groupId,
                    name = GENERAL_TOPIC_NAME,
                    ownerId = me,
                    ownerName = myName,
                    createdAtMs = now,
                    isGeneral = true,
                )
            )
        }

        Log.i(TAG, "group created id=$groupId public=$isPublic topics=$topicsEnabled")
        // Рассылка каталога - в фон. Группа уже в базе, ждать сеть незачем.
        if (isPublic) {
            backgroundScope.launch {
                runCatching { publishMyDirectory(force = true) }
                    .onFailure { Log.w(TAG, "directory publish failed: ${it.message}") }
            }
        }
        return runCatching { requireSummary(groupId) }
    }

    // ── Список групп ──────────────────────────────────────────────────────────

    // ВАЖНО: `map` у холодного потока исполняется на потоке СОБИРАТЕЛЯ, а
    // toSummary ходит в базу (участник, счётчик заявок). Без flowOn это чтение
    // с диска происходило на главном потоке и подвешивало экран - тот же класс
    // аварии, что и в ObserveNetworkStatusUseCase.
    fun observeGroups(): Flow<List<GroupSummary>> =
        groupDao.observeGroups()
            .map { list -> list.map { toSummary(it) } }
            .flowOn(Dispatchers.IO)

    fun observeGroup(groupId: String): Flow<GroupSummary?> =
        groupDao.observeGroup(groupId)
            .map { it?.let { g -> toSummary(g) } }
            .flowOn(Dispatchers.IO)

    suspend fun summary(groupId: String): GroupSummary? =
        groupDao.getGroupById(groupId)?.let { toSummary(it) }

    private suspend fun requireSummary(groupId: String): GroupSummary =
        toSummary(groupDao.getGroupById(groupId) ?: error("group $groupId vanished"))

    /** Каналы этого телефона - для раздела «Каналы» на главном экране. */
    fun observeChannels(): Flow<List<GroupSummary>> =
        groupDao.observeChannels()
            .map { list -> list.map { toSummary(it) } }
            .flowOn(Dispatchers.IO)

    /** Сетевой каталог: чужие публичные группы и каналы для поиска. */
    fun observeDirectory(): Flow<List<DirectoryEntity>> = directoryDao.observeAll()

    /**
     * Роевая публикация каталога: владелец рассказывает контактам о своих
     * публичных группах и каналах, контакты передают запись дальше (hops не
     * больше [MAX_DIR_HOPS) - так поиск находит созданное другими людьми без
     * центрального сервера.
     */
    suspend fun publishMyDirectory(force: Boolean = false) {
        if (!force && !dueNow(lastDirectoryPublishMs, GOSSIP_MIN_INTERVAL_MS)) {
            Log.i(TAG, "dir publish skipped: too soon")
            return
        }
        val me = myId() ?: return
        val ids = contactIds()
        if (ids.isEmpty()) return
        for (g in groupDao.getOwnPublishable(me)) {
            val approval = groupDao.getInviteBySlug(g.inviteSlug)?.requestApproval ?: !g.isPublic
            val envelope = GroupWire.buildDirectory(
                groupId = g.id,
                title = g.title,
                about = g.about,
                ownerId = me,
                slug = g.inviteSlug,
                isChannel = g.isChannel,
                needsApproval = approval,
                hops = 0,
            )
            runCatching { delivery.deliver(g.id, envelope, ids) }
                .onFailure { Log.w(TAG, "dir publish failed: ${it.message}") }
        }
        lastDirectoryPublishMs = clock()
    }

    /**
     * Роевая публикация моего @имени: контакты сохраняют в реестр и передают
     * дальше, поэтому сеть знает, кто и когда зарегистрировал имя.
     */
    suspend fun publishMyNickname(force: Boolean = false) {
        if (!force && !dueNow(lastNicknamePublishMs, GOSSIP_MIN_INTERVAL_MS)) return
        val me = myId() ?: return
        val nameColor = myNameColor()
        val registeredName = myUsername()
        // Без @имени цвет всё равно должен попасть в адресные книги. Для этой
        // цели объявляем обычное отображаемое имя только когда цвет выбран;
        // пустой профильный цвет сохраняет прежний путь.
        val name = registeredName ?: myDisplayName().trim()
            .takeIf { nameColor.isNotBlank() && it.isNotEmpty() && !it.startsWith("Contact ") }
            ?: return
        val ids = contactIds()
        if (ids.isEmpty()) return
        val envelope = GroupWire.buildNick(
            ownerId = me,
            name = name,
            registeredAtMs = if (registeredName != null) myRegisteredAt() else 0L,
            hops = 0,
            nameColor = nameColor,
        )
        runCatching { delivery.deliver("nicknames", envelope, ids) }
            .onFailure { Log.w(TAG, "nick publish failed: ${it.message}") }
        lastNicknamePublishMs = clock()
    }

    /**
     * Роевая публикация моего аватара: контакты сохраняют и показывают вместо
     * инициалов. Маленький JPEG, отправляем нечасто.
     */
    suspend fun publishMyAvatar(force: Boolean = false) {
        if (!force && !dueNow(lastAvatarPublishMs, GOSSIP_MIN_INTERVAL_MS)) return
        val me = myId() ?: return
        val b64 = myAvatarB64() ?: return
        val ids = contactIds()
        if (ids.isEmpty()) return
        val envelope = GroupWire.buildAvatar(
            ownerId = me,
            dataB64 = b64,
            updatedAtMs = clock(),
            hops = 0,
        )
        runCatching { delivery.deliver("avatars", envelope, ids) }
            .onFailure { Log.w(TAG, "avatar publish failed: ${it.message}") }
        lastAvatarPublishMs = clock()
    }

    /**
     * Объявить контактам свой день рождения (`bday`).
     *
     * Едет только видимая дата и только напрямую своим контактам: эпидемии у
     * неё нет, чтобы дата не разошлась дальше, чем человек разрешил. Если дата
     * скрыта или её нет, по кругу ничего не уходит — а вот по смене настройки
     * (force) уходит короткий отзыв, иначе у друзей осталась бы старая дата.
     * Год рождения не отправляется никогда.
     */
    suspend fun publishMyBirthday(force: Boolean = false) {
        val me = myId() ?: return
        val birthday = myBirthday()
        val visible = birthday != null && birthday.visible && Birthday.isComplete(birthday)
        if (!force && !visible) return
        if (!force && !dueNow(lastBirthdayPublishMs, GOSSIP_MIN_INTERVAL_MS)) return
        val ids = contactIds()
        if (ids.isEmpty()) return
        val envelope = if (visible) {
            GroupWire.buildBirthday(
                ownerId = me,
                day = birthday!!.day,
                month = birthday.month,
                updatedAtMs = clock(),
            )
        } else {
            // Отзыв: человек скрыл дату (или убрал её) — у друзей она исчезает.
            GroupWire.buildBirthday(ownerId = me, day = 0, month = 0, updatedAtMs = clock())
        }
        runCatching { delivery.deliver("birthdays", envelope, ids) }
            .onFailure { Log.w(TAG, "birthday publish failed: ${it.message}") }
        lastBirthdayPublishMs = clock()
    }

    /**
     * Объявить свой эмодзи-статус (`emst`): как @имя и аватар, это публичный
     * признак человека. Уходит контактам, а они передают дальше с ограничением
     * прыжков — статус виден и тем, с кем прямой связи ещё не было. Пустой
     * статус тоже объявляется: это отзыв, у всех он должен убраться.
     */
    suspend fun publishMyEmojiStatus(force: Boolean = false) {
        if (!force && !dueNow(lastEmojiStatusPublishMs, GOSSIP_MIN_INTERVAL_MS)) return
        val me = myId() ?: return
        val ids = contactIds()
        if (ids.isEmpty()) return
        val envelope = GroupWire.buildEmojiStatus(
            ownerId = me,
            emoji = myEmojiStatus(),
            updatedAtMs = clock(),
            hops = 0,
        )
        runCatching { delivery.deliver("emoji-status", envelope, ids) }
            .onFailure { Log.w(TAG, "emoji status publish failed: ${it.message}") }
        lastEmojiStatusPublishMs = clock()
    }

    /** Чужой эмодзи-статус: сохранить и передать дальше, кроме отправителя. */
    private suspend fun handleEmojiStatus(packet: GroupWire.Packet.EmojiStatus, senderId: String) {
        if (packet.ownerId == myId()) return // свой из сети не храним
        runCatching { onPeerEmojiStatus(packet.ownerId, packet.emoji, packet.updatedAtMs) }
            .onFailure { Log.w(TAG, "emoji status apply failed: ${it.message}") }
        if (packet.hops < MAX_DIR_HOPS) {
            val next = contactIds().filter { it != senderId }
            if (next.isNotEmpty()) {
                val envelope = GroupWire.buildEmojiStatus(
                    ownerId = packet.ownerId,
                    emoji = packet.emoji,
                    updatedAtMs = packet.updatedAtMs,
                    hops = packet.hops + 1,
                )
                runCatching { delivery.deliver("emoji-status", envelope, next) }
            }
        }
    }

    /**
     * Объявить контактам, сколько места под пересылку я отдаю (`cap`).
     *
     * Адресно контактам, без эпидемии: это самооценка, у получателя она
     * стоит не больше 10 баллов рейтинга и взвешена наблюдаемой
     * доступностью (PeerStats.storageBonus). Раз в несколько часов и сразу
     * после смены ползунка (force).
     */
    suspend fun publishMyCapabilities(force: Boolean = false) {
        if (!force && !dueNow(lastCapabilitiesPublishMs, GOSSIP_MIN_INTERVAL_MS)) return
        val me = myId() ?: return
        val offered = myOfferedStorageBytes()
        if (offered <= 0L) return
        val ids = contactIds()
        if (ids.isEmpty()) return
        val envelope = GroupWire.buildCapabilities(nodeId = me, offeredBytes = offered, atMs = clock())
        runCatching { delivery.deliver("capabilities", envelope, ids) }
            .onFailure { Log.w(TAG, "capabilities publish failed: ${it.message}") }
        lastCapabilitiesPublishMs = clock()
        Log.i(TAG, "capabilities published offered=$offered peers=${ids.size}")
    }

    /**
     * Попросить узел представиться: прислать @имя и аватар.
     *
     * Зовём, когда собеседник показан техническим именем. Один запрос на узел
     * не чаще [WHOIS_MIN_INTERVAL_MS], чтобы переписка не превращалась в поток
     * служебных пакетов.
     */
    suspend fun requestIdentity(peerId: String) {
        if (peerId.isBlank()) return
        val me = myId() ?: return
        if (peerId == me) return
        val last = lastWhoIsAskedMs[peerId] ?: 0L
        if (last != 0L && clock() - last < WHOIS_MIN_INTERVAL_MS) return
        lastWhoIsAskedMs[peerId] = clock()
        val envelope = GroupWire.buildWhoIs(me)
        runCatching { delivery.deliver("whois", envelope, listOf(peerId)) }
            .onFailure { Log.w(TAG, "whois send failed: ${it.message}") }
        Log.i(TAG, "whois asked peer=$peerId")
    }

    /** Адресный ответ на «представься»: моё имя и мой аватар. */
    private suspend fun sendMyIdentityTo(peerId: String) {
        if (peerId.isBlank()) return
        val me = myId() ?: return
        // Раунд 175: узел без @никнейма раньше молчал на «представься» - ему
        // нечего было ответить, и собеседник навсегда оставался с набором
        // букв и цифр. Отвечаем видимым именем, если оно настоящее (заглушка
        // «Contact a1b2c3d4» не едет). registeredAtMs = 0: такая заявка
        // никогда не отберёт настоящий @ник у его владельца.
        val fallbackName = myDisplayName().trim()
            .takeIf { it.isNotEmpty() && !it.startsWith("Contact ") }
        (myUsername() ?: fallbackName)?.let { name ->
            val envelope = GroupWire.buildNick(
                ownerId = me,
                name = name,
                registeredAtMs = myRegisteredAt(),
                hops = 0,
                nameColor = myNameColor(),
            )
            runCatching { delivery.deliver("nicknames", envelope, listOf(peerId)) }
                .onFailure { Log.w(TAG, "whois nick reply failed: ${it.message}") }
        }
        myAvatarB64()?.let { b64 ->
            val envelope = GroupWire.buildAvatar(
                ownerId = me,
                dataB64 = b64,
                updatedAtMs = clock(),
                hops = 0,
            )
            runCatching { delivery.deliver("avatars", envelope, listOf(peerId)) }
                .onFailure { Log.w(TAG, "whois avatar reply failed: ${it.message}") }
        }
        // День рождения — только если владелец разрешил его показывать: иначе
        // ответ «представься» стал бы лазейкой в обход галочки.
        myBirthday()?.takeIf { it.visible && Birthday.isComplete(it) }?.let { birthday ->
            val envelope = GroupWire.buildBirthday(
                ownerId = me,
                day = birthday.day,
                month = birthday.month,
                updatedAtMs = clock(),
            )
            runCatching { delivery.deliver("birthdays", envelope, listOf(peerId)) }
                .onFailure { Log.w(TAG, "whois birthday reply failed: ${it.message}") }
        }
        // Эмодзи-статус — публичный признак, как имя и аватар: отвечаем им же.
        val emojiStatus = myEmojiStatus()
        if (emojiStatus.isNotBlank()) {
            val envelope = GroupWire.buildEmojiStatus(
                ownerId = me,
                emoji = emojiStatus,
                updatedAtMs = clock(),
                hops = 0,
            )
            runCatching { delivery.deliver("emoji-status", envelope, listOf(peerId)) }
                .onFailure { Log.w(TAG, "whois emoji status reply failed: ${it.message}") }
        }
    }

    /** Пора ли повторять фоновую рассылку. */
    private fun dueNow(lastMs: Long, minIntervalMs: Long): Boolean =
        lastMs == 0L || clock() - lastMs >= minIntervalMs

    /** Аватары из базы - в витрину для экранов. */
    suspend fun loadAvatars() {
        val rows = runCatching { avatarDao.all() }.getOrDefault(emptyList())
        AvatarStore.putAll(rows.associate { it.ownerId to it.dataB64 })
    }

    private suspend fun handleAvatar(packet: GroupWire.Packet.Avatar, senderId: String) {
        if (groupAvatars.receive(packet, senderId)) return
        if (packet.ownerId == myId()) return // свой из сети не храним
        if (packet.dataB64.length > 40_000) return // защита от мусора
        val older = avatarDao.byOwner(packet.ownerId)
        if (older == null || packet.updatedAtMs >= older.updatedAtMs) {
            avatarDao.upsert(
                AvatarEntity(
                    ownerId = packet.ownerId,
                    dataB64 = packet.dataB64,
                    updatedAtMs = packet.updatedAtMs,
                )
            )
            AvatarStore.put(packet.ownerId, packet.dataB64)
        }
        // Эпидемия дальше, кроме отправителя.
        if (packet.hops < MAX_DIR_HOPS) {
            val next = contactIds().filter { it != senderId }
            if (next.isNotEmpty()) {
                val envelope = GroupWire.buildAvatar(
                    ownerId = packet.ownerId,
                    dataB64 = packet.dataB64,
                    updatedAtMs = packet.updatedAtMs,
                    hops = packet.hops + 1,
                )
                runCatching { delivery.deliver("avatars", envelope, next) }
            }
        }
    }

    suspend fun saveGroupAvatar(groupId: String, dataB64: String): Result<Unit> =
        groupAvatars.save(groupId, dataB64)

    suspend fun publishGroupAvatar(groupId: String, dataB64: String): Result<Unit> =
        groupAvatars.publish(groupId, dataB64)

    /** Room protects the current install; Keystore protects the next login after logout. */
    private suspend fun isNicknameSuppressed(ownerId: String, normalizedName: String): Boolean =
        nicknameDao.isSuppressed(ownerId, normalizedName) ||
            appContext?.let {
                com.vladimir.messenger.data.security.NicknameRevocationHistory
                    .isRevoked(it, ownerId, normalizedName)
            } == true

    private suspend fun handleNick(packet: GroupWire.Packet.Nick, senderId: String) {
        // A local cleanup is a revocation, not just a database delete.  Check
        // before touching contacts, colours, or the registry so a replayed gossip
        // packet cannot resurrect the dead address through a side effect.
        val normalizedName = packet.name.trim().trimStart('@').trim().lowercase()
        if (packet.ownerId.isBlank() || normalizedName.isBlank() ||
            isNicknameSuppressed(packet.ownerId, normalizedName)
        ) {
            return
        }

        // @имя человека - самое надёжное, что о нём известно: оно приходит
        // роевой рассылкой и переживает переустановку. Записываем его в контакт
        // и подменяем им заглушку «Contact a1b2c3d4», из-за которой собеседник
        // так и висел набором букв и цифр, даже когда имя уже было известно.
        runCatching { onNicknameLearned(packet.ownerId, packet.name) }
            .onFailure { Log.w(TAG, "nick apply failed: ${it.message}") }
        if (packet.nameColor.isNotBlank()) {
            runCatching { onPeerNameColor(packet.ownerId, packet.nameColor) }
                .onFailure { Log.w(TAG, "nick colour apply failed: ${it.message}") }
        }
        // Cleanup may have happened while contact/chat reconciliation was
        // running.  Recheck immediately before persistence and gossip-forward.
        if (isNicknameSuppressed(packet.ownerId, normalizedName)) return
        nicknameDao.upsert(
            NicknameEntity(
                ownerId = packet.ownerId,
                name = normalizedName,
                registeredAtMs = packet.registeredAtMs,
            )
        )
        // Спор об имени: такое же имя у чужого владельца. Прав тот, у кого
        // регистрация раньше (при равенстве времени - тот, у кого id меньше).
        val me = myId() ?: return
        val mine = myUsername() ?: return
        val oldProfileFromThisDevice = appContext?.let {
            com.vladimir.messenger.data.security.DeviceIdentityHistory
                .wasCreatedOnThisDevice(it, packet.ownerId)
        } == true
        if (packet.ownerId != me && !oldProfileFromThisDevice && normalizedName.equals(mine, ignoreCase = true)) {
            val myAt = myRegisteredAt()
            val iLost = packet.registeredAtMs < myAt ||
                (packet.registeredAtMs == myAt && packet.ownerId < me)
            if (iLost) {
                Log.w(TAG, "username @$mine lost to ${packet.ownerId}, clearing")
                onUsernameConflict()
            }
        }
        // Эпидемия дальше, кроме отправителя.  Do not forward a packet that
        // was revoked between the upsert and this point.
        if (!isNicknameSuppressed(packet.ownerId, normalizedName) && packet.hops < MAX_DIR_HOPS) {
            val next = contactIds().filter { it != senderId }
            if (next.isNotEmpty()) {
                val envelope = GroupWire.buildNick(
                    ownerId = packet.ownerId,
                    name = normalizedName,
                    registeredAtMs = packet.registeredAtMs,
                    hops = packet.hops + 1,
                    nameColor = packet.nameColor,
                )
                runCatching { delivery.deliver("nicknames", envelope, next) }
            }
        }
    }

    private suspend fun handleDirectory(packet: GroupWire.Packet.Directory, senderId: String) {
        if (packet.groupId.isBlank() || packet.title.isBlank()) return
        if (packet.ownerId == myId()) return // своё не храним
        directoryDao.upsert(
            DirectoryEntity(
                groupId = packet.groupId,
                title = packet.title,
                about = packet.about,
                ownerId = packet.ownerId,
                slug = packet.slug,
                isChannel = packet.isChannel,
                needsApproval = packet.needsApproval,
                hops = packet.hops,
                updatedAtMs = clock(),
            )
        )
        // Эпидемия: передаём дальше, пока дальность позволяет, кроме отправителя.
        if (packet.hops < MAX_DIR_HOPS) {
            val next = contactIds().filter { it != senderId }
            if (next.isNotEmpty()) {
                val envelope = GroupWire.buildDirectory(
                    groupId = packet.groupId,
                    title = packet.title,
                    about = packet.about,
                    ownerId = packet.ownerId,
                    slug = packet.slug,
                    isChannel = packet.isChannel,
                    needsApproval = packet.needsApproval,
                    hops = packet.hops + 1,
                )
                runCatching { delivery.deliver(packet.groupId, envelope, next) }
            }
        }
    }

    private suspend fun toSummary(g: GroupEntity): GroupSummary {
        val me = myId().orEmpty()
        val mine = groupDao.getMember(g.id, me)
        return GroupSummary(
            id = g.id,
            title = g.title,
            about = g.about,
            ownerId = g.ownerId,
            isPublic = g.isPublic,
            topicsEnabled = g.topicsEnabled,
            isChannel = g.isChannel,
            memberPermissions = g.memberPermissions,
            memberCount = g.memberCount,
            unreadCount = g.unreadCount,
            lastMessagePreview = g.lastMessagePreview,
            lastMessageAtMs = g.lastMessageAtMs,
            myRole = when {
                mine == null || mine.isBanned -> GroupRole.MEMBER
                mine.nodeId == g.ownerId -> GroupRole.OWNER
                mine.role == GroupRole.ADMIN -> GroupRole.ADMIN
                else -> GroupRole.MEMBER
            },
            pendingRequests = if (!g.isLeft && GroupAuthority.isActiveOwnerOrAdmin(
                    g.ownerId, mine?.nodeId, mine?.role, mine?.isBanned == true,
                )) {
                groupDao.countPendingRequests(g.id)
            } else {
                0
            },
            // р250: медленный режим - экран чата показывает остаток ожидания.
            slowModeSeconds = g.slowModeSeconds,
            quietHours = g.quietHours,
            memberListVisible = g.memberListVisible,
            // Кнопка SOS: видимость, число тревог и кто вправе нажимать.
            sosEnabled = g.sosEnabled,
            sosMessageCount = GroupSos.clampCount(g.sosMessageCount),
            sosPressRole = GroupSos.normalizePressRole(g.sosPressRole),
            sosText = g.sosText,
            wallpaper = g.wallpaper,
            wallpaperRevision = g.wallpaperRevision,
            mutedUntilMs = g.mutedUntilMs,
            isLeft = g.isLeft,
        )
    }

    // ── Темы ──────────────────────────────────────────────────────────────────

    fun observeTopics(groupId: String): Flow<List<TopicSummary>> =
        groupDao.observeTopics(groupId)
            .map { list -> list.map { toTopicSummary(it) } }
            .flowOn(Dispatchers.IO)

    private fun toTopicSummary(t: GroupTopicEntity) = TopicSummary(
        id = t.id,
        groupId = t.groupId,
        name = t.name,
        iconEmoji = t.iconEmoji,
        messageCount = t.messageCount,
        unreadCount = t.unreadCount,
        lastMessagePreview = t.lastMessagePreview,
        lastMessageAtMs = t.lastMessageAtMs,
        isClosed = t.isClosed,
        isGeneral = t.isGeneral,
    )

    /**
     * Новая тема. Создавать могут владелец и администраторы с правом
     * MANAGE_TOPICS. Счётчик сообщений темы начинается с нуля.
     */
    suspend fun createTopic(
        groupId: String,
        name: String,
        iconEmoji: String = "",
    ): Result<TopicSummary> {
        val clean = name.trim()
        if (clean.isEmpty()) {
            return Result.failure(IllegalArgumentException("Название темы не может быть пустым"))
        }
        if (clean.length > MAX_TOPIC_CHARS) {
            return Result.failure(IllegalArgumentException("Название темы длиннее $MAX_TOPIC_CHARS символов"))
        }
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.canManageTopics(group.ownerId, me, member.role, member.permissions, member.isBanned)) {
            return Result.failure(SecurityException("Нет права управлять темами"))
        }

        val now = clock()
        val topicId = idFactory()
        groupDao.insertTopic(
            GroupTopicEntity(
                id = topicId,
                groupId = groupId,
                name = clean,
                ownerId = me,
                ownerName = member.displayName,
                iconEmoji = iconEmoji,
                createdAtMs = now,
            )
        )
        broadcast(
            groupId,
            GroupWire.buildTopicCreated(groupId, topicId, clean, iconEmoji),
            excludeSelf = true,
        )
        return runCatching { toTopicSummary(groupDao.getTopicById(topicId) ?: error("topic vanished")) }
    }

    suspend fun renameTopic(topicId: String, name: String): Result<Unit> = withTopicAdminRight(topicId) {
        val clean = name.trim()
        if (clean.isEmpty()) {
            return@withTopicAdminRight Result.failure(IllegalArgumentException("Пустое название"))
        }
        groupDao.renameTopic(topicId, clean.take(MAX_TOPIC_CHARS))
        Result.success(Unit)
    }

    /**
     * Раунд 260: правка темы из шапки (имя + значок) одним действием и
     * рассылкой TopicUpdated, чтобы остальные устройства обновились сразу.
     */
    suspend fun updateTopic(topicId: String, name: String, iconEmoji: String): Result<Unit> =
        withTopicAdminRight(topicId) {
            val clean = name.trim()
            if (clean.isEmpty()) {
                return@withTopicAdminRight Result.failure(IllegalArgumentException("Пустое название"))
            }
            val topic = groupDao.getTopicById(topicId)
                ?: return@withTopicAdminRight Result.failure(IllegalStateException("Тема не найдена"))
            groupDao.renameTopic(topicId, clean.take(MAX_TOPIC_CHARS))
            groupDao.updateTopicIcon(topicId, iconEmoji.take(16))
            broadcast(
                topic.groupId,
                GroupWire.buildTopicUpdated(topic.groupId, topicId, clean, iconEmoji),
                excludeSelf = true,
            )
            Result.success(Unit)
        }

    suspend fun setTopicClosed(topicId: String, closed: Boolean): Result<Unit> =
        withTopicAdminRight(topicId) {
            groupDao.updateTopicClosed(topicId, closed)
            Result.success(Unit)
        }

    /** Общая обёртка: действие над темой требует права MANAGE_TOPICS. */
    private suspend fun withTopicAdminRight(
        topicId: String,
        block: suspend () -> Result<Unit>,
    ): Result<Unit> {
        val topic = groupDao.getTopicById(topicId)
            ?: return Result.failure(IllegalStateException("Тема не найдена"))
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(topic.groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(topic.groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.canManageTopics(group.ownerId, me, member.role, member.permissions, member.isBanned)) {
            return Result.failure(SecurityException("Нет права управлять темами"))
        }
        return block()
    }

    // ── Отправка сообщения ────────────────────────────────────────────────────

    /** Раунд 203: адресаты «Поделиться в APU» - группы и каналы, где я остался. */
    suspend fun forwardGroups(): List<com.vladimir.messenger.data.local.entity.GroupEntity> =
        groupDao.getGroups().filter { !it.isLeft }

    /** Раунд 203: группа/канал по id - тап по источнику пересылки. */
    suspend fun forwardGroupById(groupId: String): com.vladimir.messenger.data.local.entity.GroupEntity? =
        groupDao.getGroupById(groupId)

    /** Раунд 203: темы группы (посты канала); пустой список - если тем нет. */
    suspend fun forwardTopics(groupId: String): List<com.vladimir.messenger.data.local.entity.GroupTopicEntity> {
        val topics = groupDao.getTopics(groupId)
        if (topics.isNotEmpty()) return topics
        return groupDao.getGeneralTopic(groupId)?.let { listOf(it) } ?: emptyList()
    }

    /**
     * Сообщение в тему. [photos] - фотографии поста (jpeg base64), каждая
     * уходит отдельными пакетами-кусками ВСЛЕД за текстом: один пакет с
     * целой фотографией не проходит через публичный брокер (потолок ~10 КБ),
     * а куски по [InlineImage.MAX_PART_B64_CHARS] проходят. В тексте
     * остаётся пометка «фотографий: n», по ней лента ждёт куски.
     *
     * Длинный текст (рой, этап 3) режется так же: в самом сообщении остаётся
     * первый кусок и пометка «продолжение в n кусках», остальные куски идут
     * отдельными пакетами той же темы ПЕРЕД кусками фото - слова важнее.
     * Раньше пост длиннее ~3 500 знаков через брокер не проходил вовсе.
     */
    data class DeferredGroupPlan(val topicId: String, val senderName: String, val recipients: List<String>)

    /** Snapshot current recipients; no message/manifest is published before the reveal time. */
    suspend fun prepareDeferred(groupId: String, topicId: String, text: String): DeferredGroupPlan {
        val me = myId() ?: error("Идентичность узла ещё не готова")
        check(canAcceptDeferred(groupId, topicId, me, text)) { "Нет права отправлять в эту тему" }
        val group = groupDao.getGroupById(groupId) ?: error("Группа не найдена")
        val member = groupDao.getMember(groupId, me) ?: error("Вы не участник")
        if (group.isLeft) error("Вы не состоите в этой группе")
        if (!GroupAuthority.isActiveOwnerOrAdmin(group.ownerId, me, member.role, member.isBanned)) {
            check(slowModeWaitMs(group, me, clock()) <= 0) { "Медленный режим" }
        }
        val topic = resolveTopic(group, topicId) ?: error("Тема не найдена")
        return DeferredGroupPlan(topic.id, myDisplayName().take(160), allRecipients(groupId, me))
    }

    /** Validate both before durable pre-delivery and again at reveal (membership may change). */
    suspend fun canAcceptDeferred(groupId: String, topicId: String, sender: String, text: String, localNodeId: String = myId().orEmpty()): Boolean {
        if (text.isBlank() || text.length > MAX_MESSAGE_CHARS) return false
        val group = groupDao.getGroupById(groupId) ?: return false
        if (group.isLeft || localNodeId.isBlank()) return false
        val local = groupDao.getMember(groupId, localNodeId) ?: return false
        val author = groupDao.getMember(groupId, sender)
        if (!GroupAuthority.isActiveParticipant(group.ownerId, localNodeId, local.role, local.isBanned) ||
            (author == null && sender != group.ownerId) || (author != null && !GroupAuthority.isActiveParticipant(
                group.ownerId, sender, author.role, author.isBanned,
            ))
        ) return false
        val topic = resolveTopic(group, topicId) ?: return false
        if (topic.groupId != groupId) return false
        val admin = GroupAuthority.isActiveOwnerOrAdmin(
            group.ownerId, sender, author?.role, author?.isBanned == true,
        )
        if (!admin && GroupQuietSchedule.decode(group.quietHours)?.blocks(clock()) == true) return false
        val mask = GroupPermissions.effectiveMemberPermissions(author?.permissions ?: 0L, effectiveMemberMask(group))
        return (admin || GroupPermissions.has(mask, GroupPermissions.Member.SEND_MESSAGES)) && (!topic.isClosed || admin)
    }

    /** Plain group packets are built only at/after reveal; long text keeps the existing part format. */
    fun deferredPackets(letter: com.vladimir.messenger.data.schedule.DeferredWire.Letter): List<String> {
        val chunks = InlineImage.splitText(letter.text)
        require(chunks.size - 1 <= InlineImage.MAX_TEXT_PARTS)
        val head = InlineImage.headContent(chunks.first(), 0, chunks.size - 1, 0)
        val bodies = listOf(head) + chunks.drop(1).mapIndexed { i, text ->
            InlineImage.buildTextPart(letter.id, 0, i + 1, chunks.size - 1, text)
        }
        return bodies.mapIndexed { i, body ->
            GroupWire.buildMessage(letter.groupId, letter.topicId, body,
                if (i == 0) letter.id else "${letter.id}_part$i", letter.senderName)
        }
    }

    /** Publish using normal permission checks and counters, but without a network dependency. */
    suspend fun revealDeferred(sender: String, letter: com.vladimir.messenger.data.schedule.DeferredWire.Letter, localNodeId: String) {
        if (!canAcceptDeferred(letter.groupId, letter.topicId, sender, letter.text, localNodeId)) return
        deferredPackets(letter).forEach { wire ->
            val packet = GroupWire.parse(wire) as? GroupWire.Packet.Message ?: error("Invalid scheduled group packet")
            handleIncoming(sender, packet, packet.messageId, localNodeId)
        }
    }

    suspend fun sendMessage(
        groupId: String,
        topicId: String,
        text: String,
        photos: List<String> = emptyList(),
        /** р250: сообщение с цитатой ответа (старые клиенты видят обычное сообщение). */
        reply: ReplyTarget? = null,
        /** р250: опрос, приклеенный к сообщению или посту канала. */
        poll: PollDraft? = null,
        /** Внутренний признак SOS; формат и право проверяются по настройкам группы. */
        sos: Boolean = false,
        /** Optional explicit scope colour; null resolves the local group/topic setting. */
        textColorOverride: String? = null,
        /** Optional explicit profile/name colour; null resolves the local profile setting. */
        senderNameColorOverride: String? = null,
    ): Result<String> {
        val attached = photos.filter { it.isNotBlank() }.take(InlineImage.MAX_PHOTOS)
        // Визитка файла (этап 9) - служебная строка: из слов её вынимаем и
        // ставим в конец тела, после пометок о продолжении и фотографиях.
        val fileCard = com.vladimir.messenger.util.GroupFileMarker.line(text)
        val words = InlineImage.stripImage(text)
        if (!GroupContentPermissionPolicy.sosModeMatches(words, sos)) return Result.failure(SecurityException("Недопустимый формат SOS-сообщения"))
        if (words.isEmpty() && attached.isEmpty() && fileCard == null) {
            return Result.failure(IllegalArgumentException("Пустое сообщение"))
        }
        if (words.length > MAX_MESSAGE_CHARS) {
            return Result.failure(IllegalArgumentException("Сообщение длиннее $MAX_MESSAGE_CHARS символов"))
        }
        val chunks = InlineImage.splitText(words)
        val textTail = chunks.drop(1)
        if (textTail.size > InlineImage.MAX_TEXT_PARTS) {
            return Result.failure(IllegalArgumentException("Сообщение слишком длинное: сократите текст"))
        }
        val head = InlineImage.headContent(chunks.first(), 0, textTail.size, attached.size)
        val body = if (fileCard == null) head else if (head.isEmpty()) fileCard else head + "\n" + fileCard
        if (body.isEmpty()) return Result.failure(IllegalArgumentException("Пустое сообщение"))
        // Куски фото - по InlineImage.MAX_PART_B64_CHARS на каждый, до трёх на
        // фото. Манифест поста вмещает не больше PostManifest.MAX_PARTS кусков
        // (столько понимают и прошлые версии): очень длинный текст вместе с
        // шестью фото туда не помещается - честно отказываем сразу, а не
        // теряем куски молча.
        val photoParts = attached.sumOf { (it.length + InlineImage.MAX_PART_B64_CHARS - 1) / InlineImage.MAX_PART_B64_CHARS }
        if (textTail.size + photoParts > PostManifest.MAX_PARTS) {
            return Result.failure(
                IllegalArgumentException("Слишком длинный текст для поста с таким числом фото: сократите текст или уберите фото"),
            )
        }
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
        if (member == null && me != group.ownerId) return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupPeerAccessPolicy.localActive(group, me, member)) {
            return Result.failure(SecurityException("Вы ограничены в этой группе"))
        }
        val senderName = member?.displayName?.takeIf { it.isNotBlank() } ?: myDisplayName()
        val isAdmin = GroupAuthority.isActiveOwnerOrAdmin(group.ownerId, me, member?.role, member?.isBanned == true)
        if (sos && !GroupContentPermissionPolicy.sosAllowed(group, me, member)) return Result.failure(SecurityException("Нажимать SOS в этой группе вам не разрешено"))
        val schedule = GroupQuietSchedule.decode(group.quietHours)
        if (!sos && !isAdmin && schedule?.blocks(clock()) == true) {
            return Result.failure(SecurityException(schedule.notice()))
        }
        val memberMask = GroupPermissions.effectiveMemberPermissions(member?.permissions ?: 0L, effectiveMemberMask(group))
        GroupContentPermissionPolicy.denial(memberMask, isAdmin, sos, attached.isNotEmpty(), fileCard, words)
            ?.let { return Result.failure(SecurityException(it)) }

        val topic = resolveTopic(group, topicId)
            ?: return Result.failure(IllegalStateException("Тема не найдена"))
        val effectiveTextColor = TextColorSettingsStore.normalize(textColorOverride)
            .takeIf { it.isNotBlank() }
            ?: appContext?.let {
                TextColorSettingsStore.textColor(
                    context = it,
                    scope = TextColorSettingsStore.groupScope(groupId, topic.id, group.isChannel),
                )
            }.orEmpty()
        val effectiveNameColor = TextColorSettingsStore.normalize(senderNameColorOverride)
            .takeIf { it.isNotBlank() }
            ?: appContext?.let { TextColorSettingsStore.ownNameColor(it) }.orEmpty()
        if (!sos && topic.isClosed && !isAdmin) {
            return Result.failure(SecurityException("Тема закрыта для новых сообщений"))
        }

        val now = clock()
        val messageId = idFactory()
        // р250: опрос - право «Опросы» из вкладки «Разрешения». Владелец и
        // администраторы создают опросы всегда: ограничения участников на них
        // не распространяются (как и на закрепы).
        if (poll != null && !isAdmin &&
            !GroupPermissions.has(memberMask, GroupPermissions.Member.SEND_POLLS)
        ) {
            return Result.failure(SecurityException("Опросы в этой группе запрещены"))
        }
        // р250: медленный режим. Считаем от моего предыдущего сообщения: чужой
        // разговор не должен наказывать участника. Владелец и администраторы
        // пишут без паузы - им приходится гасить всплески сразу.
        if (!sos && !isAdmin) {
            val waitMs = slowModeWaitMs(group, me, now)
            if (waitMs > 0L) {
                val seconds = (waitMs + 999L) / 1000L
                return Result.failure(SecurityException("Медленный режим: подождите $seconds с"))
            }
        }
        // Пост канала - первое сообщение своей темы; всё остальное в теме -
        // комментарии, они роем не ходят и манифеста не получают.
        val isChannelPost = group.isChannel && isAdmin &&
            messageDao.countTopicMessages(groupId, topic.id) == 0
        messageDao.insertMessage(
            MessageEntity(
                id = messageId,
                chatId = groupId,
                senderId = me,
                content = body,
                timestamp = now,
                status = "SENT",
                isFromMe = true,
                channel = "GROUP",
                recipientId = "",
                topicId = topic.id,
                textColor = effectiveTextColor,
                senderNameColor = effectiveNameColor,
                // р250: цитата ответа пишется сразу - своя лента должна
                // показывать ответ без ожидания второго конверта.
                replyToId = reply?.messageId,
                replyAuthor = reply?.author.orEmpty(),
                replyText = if (reply == null) "" else GroupWire.replyPreview(reply.text),
            )
        )
        registerOutgoing(groupId, topic, body, me, now)
        com.vladimir.messenger.service.OutgoingPiggybackCoordinator.onUserOutgoing(now)
        // Куски текста и фотографий ложатся в базу СРАЗУ: лента автора
        // показывает пост целиком, не дожидаясь, пока веер уйдёт по сети.
        // Сначала текст, потом фото - в таком же порядке они и уходят.
        val partTexts = ArrayList<String>()
        textTail.forEachIndexed { i, piece ->
            partTexts.add(InlineImage.buildTextPart(messageId, 0, i + 1, textTail.size, piece))
        }
        attached.forEachIndexed { photoIndex, b64 ->
            partTexts.addAll(InlineImage.splitPhoto(photoIndex + 1, b64))
        }
        val partRows = ArrayList<MessageEntity>()
        for (partText in partTexts) {
            val row = MessageEntity(
                id = idFactory(),
                chatId = groupId,
                senderId = me,
                content = partText,
                // Время чуть позже текста, чтобы порядок в теме сохранился.
                timestamp = now + 1 + partRows.size,
                status = "SENT",
                isFromMe = true,
                channel = "GROUP",
                recipientId = "",
                topicId = topic.id,
                textColor = effectiveTextColor,
                senderNameColor = effectiveNameColor,
            )
            messageDao.insertMessage(row)
            partRows.add(row)
        }

        // Рой: пост канала от владельца или администратора получает подписанный
        // манифест. По нему подписчики принимают текст и куски от кого угодно и
        // сами досылают пост опоздавшим. Этап 5: то же - сообщение большой
        // группы от любого участника (получатели верят подписи автора, а
        // ключ автора закреплён за ним самим). Маленькие группы и личные
        // сообщения роем не ходят.
        val groupSwarm = !group.isChannel && groupSwarm(group)
        // SOS роем не ходит: манифест и первая волна задержали бы сигнал у
        // остальных участников, а тревоге нужен прямой веер всем и сразу.
        val manifest = if (sos) null else if (isChannelPost || groupSwarm) {
            signManifest(
                PostManifest.build(
                    groupId = groupId,
                    topicId = topic.id,
                    messageId = messageId,
                    authorId = me,
                    sentAtMs = now,
                    text = body,
                    parts = partRows.map { it.id to it.content },
                ),
            )?.also { storeManifest(it) }
        } else {
            null
        }
        // Кому пост уходит целиком (текст и куски). Этап 2 роя: когда умеющих
        // рой (предъявивших ключ подписи) больше K, автор шлёт полный пост
        // только первой волне - K лучших по ярусу - и всем старым телефонам
        // (они манифеста не понимают и иначе остались бы без поста). Манифест
        // уходит волне; дальше его разносят сами собравшие пост (по R соседей
        // каждый), а куски тянут полосами друг у друга. Пока умеющих рой не
        // больше K, всё как в этапе 1: полный пост и манифест - всем.
        val wave = swarmWave(groupId, me, manifest)
        // Комментарий на большом канале (рой, этап 4): не всем подписчикам, а
        // сборщикам (владельцу и администраторам), тем, кто сейчас читает эту
        // ветку, и небольшой выборке соседей. Остальные получат его от
        // сборщика, открыв комментарии. На маленьком канале - всем, как раньше.
        val commentRoute = if (group.isChannel && !isChannelPost) commentTargets(group, me, topic.id) else null
        val fullRecipients = commentRoute ?: wave?.full ?: allRecipients(groupId, me)
        // Сообщение уже сохранено. Ожидание сетевого веера/бюджета не
        // должно удерживать кнопку отправки после окончания медленного режима.
        // Scope репозитория переживает уход с экрана; путь доставки не меняем.
        backgroundScope.launch {
            runCatching {
                delivery.deliver(
                    groupId,
                    // Id сообщения уходит в конверт: у получателей строка ляжет под тем
                    // же id, и закреп (Pin) найдёт её на всех телефонах. Имя - чтобы
                    // получатель сразу знал, кто написал, даже без списка участников.
                    GroupWire.buildMessage(
                        groupId = groupId,
                        topicId = topic.id,
                        text = body,
                        messageId = messageId,
                        senderName = senderName,
                        textColor = effectiveTextColor,
                        senderNameColor = effectiveNameColor,
                    ),
                    fullRecipients,
                    wakeOnUnreachable = GroupPushWakePolicy.shouldWakeForMessageText(body),
                )
            }.onSuccess { report ->
                Log.i(TAG, "group message id=$messageId fanout_accepted=${report.accepted}/${report.attempted}")
            }.onFailure { Log.w(TAG, "group message fanout failed id=$messageId: ${it.message}") }
        }
        // Куски текста и фотографий разлетаются в фоне: до двух десятков
        // вееров подряд, и экран не должен ждать их (а viewModelScope не
        // должен их обрывать, когда человек уйдёт с экрана). Голова текста
        // поставлена на отправку отдельно от частей.
        if (partRows.isNotEmpty()) {
            backgroundScope.launch {
                for (row in partRows) {
                    runCatching {
                        delivery.deliver(
                            groupId,
                            GroupWire.buildMessage(
                                groupId = groupId,
                                topicId = topic.id,
                                text = row.content,
                                messageId = row.id,
                                senderName = senderName,
                                textColor = effectiveTextColor,
                                senderNameColor = effectiveNameColor,
                            ),
                            fullRecipients,
                        )
                    }.onFailure { Log.w(TAG, "photo part fanout failed: ${it.message}") }
                }
                Log.i(TAG, "parts sent group=$groupId topic=${topic.id} text=${textTail.size} parts=${partRows.size}")
            }
        }
        if (manifest != null) {
            backgroundScope.launch {
                runCatching {
                    // Манифест - первой волне (на маленьком канале - всем):
                    // получившие его становятся сидами и разносят дальше.
                    delivery.deliver(groupId, GroupWire.buildPostManifest(manifest), wave?.wave ?: fullRecipients)
                }.onFailure { Log.w(TAG, "manifest fanout failed: ${it.message}") }
            }
        }
        Log.i(
            TAG,
            "group message id=$messageId group=$groupId topic=${topic.id} parts=${partRows.size} " +
                "fanout=queued swarmRest=${wave?.rest ?: 0} " +
                "viaHubs=${commentRoute != null} manifest=${manifest != null} via=${delivery.name}",
        )
        // ── р250: цитата ответа - своим конвертом, сразу за сообщением ──
        if (reply != null) {
            backgroundScope.launch {
                runCatching {
                    delivery.deliver(
                        groupId,
                        GroupWire.buildReply(
                            groupId = groupId,
                            messageId = messageId,
                            replyToId = reply.messageId,
                            replyAuthor = reply.author,
                            replyText = reply.text,
                        ),
                        fullRecipients,
                    )
                }.onFailure { Log.w(TAG, "reply fanout failed: ${it.message}") }
            }
        }
        // ── р250: опрос приклеиваем к тому же сообщению (посту) ──
        if (poll != null) {
            val pollId = pollIdOf(messageId)
            storePoll(
                com.vladimir.messenger.data.local.entity.GroupPollEntity(
                    pollId = pollId,
                    groupId = groupId,
                    topicId = topic.id,
                    messageId = messageId,
                    question = poll.question.trim(),
                    optionsCsv = GroupWire.encodeOptions(poll.options),
                    anonymous = poll.anonymous,
                    multiChoice = poll.multiChoice,
                    creatorId = me,
                    createdAtMs = now,
                ),
            )
            backgroundScope.launch {
                runCatching {
                    delivery.deliver(
                        groupId,
                        GroupWire.buildPoll(
                            groupId = groupId,
                            topicId = topic.id,
                            pollId = pollId,
                            messageId = messageId,
                            question = poll.question.trim(),
                            options = poll.options,
                            anonymous = poll.anonymous,
                            multiChoice = poll.multiChoice,
                        ),
                        fullRecipients,
                    )
                }.onFailure { Log.w(TAG, "poll fanout failed: ${it.message}") }
            }
        }
        return Result.success(messageId)
    }

    // ── р250: ответы, опросы и медленный режим ──────────────────────────────
    //
    // Все три возможности добавлены НОВЫМИ видами конверта, а не полями в
    // старых: `msg` из 5–9 частей и `info` из 9–10 частей разбирают прежние
    // версии приложения, и любое новое поле сделало бы пакет для них битым -
    // сообщение (или обновление группы) просто пропало бы. Ломать ничего не
    // надо: неизвестный вид старые телефоны молча отбрасывают, поэтому у них
    // ответ показывается текстом без цитаты, опрос - постом без карточки, а
    // медленный режим действует только на тех, кто его получил.

    /** р250: на какое сообщение отвечаем (цитата над пузырём). */
    data class ReplyTarget(
        val messageId: String,
        /** Имя автора исходного сообщения - его видит вся группа. */
        val author: String,
        val text: String,
    )

    // ── опросы: правила живут в GroupPolls, здесь только вход ───────────────

    /** Опрос всегда привязан к сообщению: id опроса выводится из id сообщения. */
    private fun pollIdOf(messageId: String): String = polls.pollIdOf(messageId)

    /** Записать опрос; повторная доставка того же опроса итоги не сбрасывает. */
    private suspend fun storePoll(poll: com.vladimir.messenger.data.local.entity.GroupPollEntity) =
        polls.storePoll(poll)

    /**
     * Сколько миллисекунд ЭТОМУ участнику осталось ждать перед следующим
     * сообщением (0 - можно писать). Отсчёт от моего предыдущего сообщения в
     * группе: тема не важна, иначе режим обходили переходом в другую тему.
     */
    // ── медленный режим и SOS: правила живут в GroupModes ──────────────────

    suspend fun slowModeWaitMs(groupId: String, me: String): Long = modes.remainingMs(groupId, me)

    private suspend fun slowModeWaitMs(group: GroupEntity, me: String, now: Long): Long =
        modes.remainingMs(group, me, now)

    /** Only authorized shared backgrounds enter this bounded fragment assembler. */
    private val wallpaperParts = GroupWallpaperParts()
    private val wallpaperRequests = java.util.concurrent.ConcurrentHashMap<String, Long>()

    suspend fun setWallpaper(groupId: String, value: String): Result<Unit> = runCatching {
        require(GroupWallpaper.valid(value)) { "Некорректный фон" }
        val me = myId() ?: error("Идентичность узла ещё не готова")
        val group = groupDao.getGroupById(groupId) ?: error("Группа не найдена")
        check(!group.isLeft) { "Вы не состоите в этой группе" }
        val actor = groupDao.getMember(groupId, me) ?: error("Вы не участник")
        check(GroupWallpaper.canChange(group.ownerId, me, actor.role, actor.permissions, actor.isBanned)) { "Нет права менять общий фон" }
        val timestamp = maxOf(clock(), (group.wallpaperRevision.substringBefore('-').toLongOrNull() ?: 0) + 1)
        val revision = "$timestamp-${UUID.randomUUID().toString().replace("-", "")}"
        check(GroupWallpaper.validRevision(revision, clock()))
        check(groupDao.setWallpaper(groupId, value, revision) == 1) { "Фон уже изменён. Повторите выбор." }
        var failed = false
        for (packet in GroupWire.buildWallpaper(groupId, revision, value)) {
            if (!delivery.deliver(groupId, packet, allRecipients(groupId, me)).allAccepted) failed = true
        }
        check(!failed) { "Фон сохранён, но отправка не принята для части участников. Он будет запрошен при открытии чата." }
    }

    suspend fun requestWallpaper(groupId: String) {
        val me = myId() ?: return
        val group = groupDao.getGroupById(groupId) ?: return
        if (group.isLeft) return
        val member = groupDao.getMember(groupId, me) ?: return
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, member.role, member.isBanned)) return
        val ownerBanned = groupDao.getMember(groupId, group.ownerId)?.isBanned == true
        val targets = ((if (ownerBanned) emptyList() else listOf(group.ownerId)) +
            groupDao.getMembers(groupId).filter {
                GroupAuthority.isActiveOwnerOrAdmin(group.ownerId, it.nodeId, it.role, it.isBanned)
            }.map { it.nodeId }).distinct().filter { it != me }.take(4)
        delivery.deliver(groupId, GroupWire.buildWallpaperRequest(groupId), targets)
    }

    private suspend fun sendWallpaper(group: GroupEntity, recipient: String) {
        if (group.wallpaperRevision.isBlank()) return
        for (packet in GroupWire.buildWallpaper(group.id, group.wallpaperRevision, group.wallpaper)) {
            delivery.deliver(group.id, packet, listOf(recipient))
        }
    }

    suspend fun setMemberListVisible(groupId: String, visible: Boolean): Result<Unit> = runCatching {
        val me = myId() ?: error("Идентичность узла ещё не готова")
        val group = groupDao.getGroupById(groupId) ?: error("Группа не найдена")
        check(!group.isLeft) { "Вы не состоите в этой группе" }
        val actor = groupDao.getMember(groupId, me) ?: error("Вы не участник")
        check(GroupAuthority.isActiveOwnerOrAdmin(group.ownerId, me, actor.role, actor.isBanned) &&
            GroupAuthority.canChangeInfo(
                group.ownerId, me, actor.role, actor.permissions, effectiveMemberMask(group), actor.isBanned,
            )) {
            "Нет права менять настройки группы"
        }
        groupDao.setMemberListVisible(groupId, visible)
        backgroundScope.launch {
            runCatching { delivery.deliver(groupId, GroupWire.buildMemberListVisibility(groupId, visible), allRecipients(groupId, me)) }
                .onFailure { Log.w(TAG, "member visibility fanout failed: ${it.message}") }
        }
        Unit
    }

    suspend fun setQuietHours(groupId: String, schedule: String): Result<Unit> = runCatching {
        require(schedule.isEmpty() || GroupQuietSchedule.decode(schedule) != null) { "Некорректное расписание" }
        val me = myId() ?: error("Идентичность узла ещё не готова")
        val group = groupDao.getGroupById(groupId) ?: error("Группа не найдена")
        check(!group.isLeft) { "Вы не состоите в этой группе" }
        val member = groupDao.getMember(groupId, me) ?: error("Вы не участник")
        check(GroupAuthority.isActiveOwnerOrAdmin(group.ownerId, me, member.role, member.isBanned) &&
            GroupAuthority.canChangeInfo(
                group.ownerId, me, member.role, member.permissions, effectiveMemberMask(group), member.isBanned,
            )) {
            "Менять расписание вправе администратор"
        }
        groupDao.setQuietHours(groupId, schedule)
        backgroundScope.launch {
            runCatching { delivery.deliver(groupId, GroupWire.buildQuietHours(groupId, schedule), allRecipients(groupId, me)) }
                .onFailure { Log.w(TAG, "quiet hours fanout failed: ${it.message}") }
        }
        Unit
    }

    /**
     * Включить (или выключить) медленный режим: [seconds] секунд между
     * сообщениями участника, 0 - выключен. Менять вправе владелец и
     * администратор с правом «Изменять информацию» - как название и описание.
     */
    suspend fun setSlowMode(groupId: String, seconds: Int): Result<Unit> =
        modes.setSlowMode(groupId, seconds)

    /**
     * Настройки красной кнопки SOS: показывать ли кнопку, сколько тревожных
     * сообщений уходит за одно нажатие (3..5) и кто вправе нажимать.
     */
    suspend fun setSosSettings(
        groupId: String,
        enabled: Boolean,
        count: Int,
        pressRole: String,
    ): Result<Unit> = modes.setSosSettings(groupId, enabled, count, pressRole)

    /** Нажатие красной кнопки SOS: уходит [GroupEntity.sosMessageCount] тревог подряд. */
    suspend fun sendSos(groupId: String, topicId: String): Result<Int> = modes.sendSos(groupId, topicId)

    /** Свой текст тревожного сообщения; пусто - вернуть текст по умолчанию. */
    suspend fun setSosText(groupId: String, text: String): Result<Unit> = modes.setSosText(groupId, text)

    /** Сколько миллисекунд этому телефону ещё нельзя нажимать SOS в группе. */
    suspend fun sosCooldownRemainingMs(groupId: String): Long = modes.sosCooldownRemainingMs(groupId)

    /** Проголосовать (или отозвать голос): [choices] - номера вариантов, пусто - отозвать. */
    suspend fun votePoll(groupId: String, pollId: String, choices: List<Int>): Result<Unit> =
        polls.votePoll(groupId, pollId, choices)

    /** Закрыть опрос: автор, владелец или администратор. */
    suspend fun closePoll(groupId: String, pollId: String): Result<Unit> =
        polls.closePoll(groupId, pollId)

    /** Опросы группы (канала) в виде доменных моделей: ключ - id сообщения. */
    fun observePolls(groupId: String): Flow<Map<String, PollSummary>> = polls.observePolls(groupId)

    // ── р250: приём новых конвертов ─────────────────────────────────────────

    private val groupReplies = roomGroupReplyIngress(groupDao, messageDao, ::myId, PENDING_REPLIES, PENDING_TTL_MS, clock)

    private suspend fun handlePoll(senderId: String, packet: GroupWire.Packet.Poll) =
        polls.handlePoll(senderId, packet)

    private suspend fun handlePollVote(senderId: String, packet: GroupWire.Packet.PollVote) =
        polls.handlePollVote(senderId, packet)

    private suspend fun handlePollClose(senderId: String, packet: GroupWire.Packet.PollClose) =
        polls.handlePollClose(senderId, packet)

    private suspend fun handleSlowMode(senderId: String, packet: GroupWire.Packet.SlowMode) =
        modes.handleSlowMode(senderId, packet)

    private suspend fun handleSosSettings(senderId: String, packet: GroupWire.Packet.SosSettings) =
        modes.handleSosSettings(senderId, packet)

    private suspend fun handleSosText(senderId: String, packet: GroupWire.Packet.SosText) =
        modes.handleSosText(senderId, packet)

    // ── Сообщения обычных групп роем (этап 5) ────────────────────────────────
    //
    // В группе больше порога участников сообщение ходит как пост канала: автор
    // подписывает манифест, шлёт сообщение целиком первой волне (лучшим по
    // ярусу из умеющих рой) и всем старым телефонам, манифест - волне; сиды
    // разносят манифест дальше (`pman`) и отдают куски по `mwant`. Отличия от
    // канала: писать может любой участник, поэтому манифест принимается от
    // любого участника группы по его собственному ключу (ключ закреплён за
    // узлом им самим - `pkeys`, манифест от него самого - или спрошен `pkreq`
    // с именем узла); в теме много сообщений, поэтому манифест ищут по id
    // сообщения, а не по теме; пропущенное за время офлайна добирается
    // просьбой `mreq` к соседям, а не `preq` к владельцу.

    /** Идут ли сообщения этой группы роем: обычная группа больше порога участников. */
    private suspend fun groupSwarm(group: GroupEntity): Boolean =
        !group.isChannel && manifestDao != null &&
            SwarmPolicy.groupSwarm(maxOf(group.memberCount, groupDao.countMembers(group.id)))

    /** Кому шлём пост целиком ([full] = старые телефоны + первая волна [wave]); [rest] - сколько ждут роя. */
    private class SwarmWave(val full: List<String>, val wave: List<String>, val rest: Int)

    // ── Комментарии большого канала (этап 4): правила живут в GroupComments ───
    //
    // Здесь только тонкие входы: путь комментария (сборщик, опись ветки,
    // точечная досылка, живые читатели, число комментариев) переехал в
    // GroupComments, у методов прежние имена и сигнатуры.

    /** Идёт ли обсуждение этого канала через сборщиков: больше порога подписчиков. */
    private suspend fun commentsViaHubs(group: GroupEntity): Boolean = comments.commentsViaHubs(group)

    /** Кому уходит мой комментарий: null - всем (маленький канал, по-старому). */
    private suspend fun commentTargets(group: GroupEntity, me: String, topicId: String): List<String>? =
        comments.commentTargets(group, me, topicId)

    /**
     * Комментарий ли это (или кусок длинного комментария) к посту, который у
     * меня уже есть: решает GroupComments по манифесту, а без него - по самому
     * раннему текстовому сообщению темы.
     */
    private suspend fun isCommentPacket(
        groupId: String,
        packet: GroupWire.Packet.Message,
        localId: String,
        isPart: Boolean,
    ): Boolean = comments.isCommentPacket(groupId, packet, localId, isPart)

    /**
     * Открыли комментарии поста на большом канале: попросить у сборщика
     * последние штуки и опись ветки. Не чаще раза в полминуты на тему;
     * [older] - просьба «показать ещё».
     */
    suspend fun requestComments(groupId: String, topicId: String, older: Boolean = false) =
        comments.requestComments(groupId, topicId, older)

    /** Число комментариев по темам от сборщика; темы, о которых он не говорил, отсутствуют. */
    val commentCounts: StateFlow<Map<String, Int>> get() = comments.counts

    /** Сборщик получил живой комментарий: передать его читателям ветки. */
    private suspend fun relayComment(
        group: GroupEntity,
        packet: GroupWire.Packet.Message,
        authorId: String,
        from: String,
        sentAt: Long,
    ) = comments.relayComment(group, packet, authorId, from, sentAt)

    /** Сборщик: ответить на просьбу о комментариях. */
    private suspend fun serveComments(senderId: String, packet: GroupWire.Packet.CommentsRequest) =
        comments.serveComments(senderId, packet)

    /** Сборщик: вдогонку сводке счётчиков - число комментариев тех же постов. */
    private suspend fun serveCommentCounts(senderId: String, packet: GroupWire.Packet.CountersRequest) =
        comments.serveCommentCounts(senderId, packet)

    /** Опись ветки от сборщика: запомнить число и попросить точечно недостающее. */
    private suspend fun applyCommentIds(senderId: String, packet: GroupWire.Packet.CommentIds) =
        comments.applyCommentIds(senderId, packet)

    /** Число комментариев от сборщика: запомнить, если он вправе его называть. */
    private suspend fun applyCommentCounts(senderId: String, packet: GroupWire.Packet.CommentCounts) =
        comments.applyCommentCounts(senderId, packet)


    /** Current active fanout targets; fail closed when local membership is stale or left. */
    private suspend fun allRecipients(groupId: String, me: String): List<String> =
        activeGroupFanoutRecipients(groupDao, groupId, me, excludeLocal = true).orEmpty()

    /**
     * Разбить подписчиков на первую волну и «только манифест».
     *
     * Умеющие рой - те, кто предъявил ключ подписи (`post_signers`, сам за
     * себя): старые телефоны в этот список не попадают и получают полный пост
     * по-старому. Первая волна - K лучших по ярусу из умеющих рой. Пока
     * умеющих рой не больше K, деление ничего не меняет (все в волне), и
     * канал ведёт себя как раньше; отличие появляется только на больших
     * каналах. Без манифеста (подпись недоступна) деления нет.
     */
    private suspend fun swarmWave(groupId: String, me: String, manifest: PostManifest?): SwarmWave? {
        if (manifest == null) return null
        val dao = signerDao ?: return null
        val all = allRecipients(groupId, me)
        val capable = dao.allSelfAttestedIds().toHashSet()
        val swarmers = all.filter { it in capable }
        if (swarmers.size <= FIRST_WAVE) return null
        val legacy = all.filter { it !in capable }
        val wave = orderPeers(swarmers).take(FIRST_WAVE)
        return SwarmWave(full = legacy + wave, wave = wave, rest = swarmers.size - wave.size)
    }

    // ── Удаление сообщения и модерация (раунд 135+) ──────────────────────────

    private suspend fun canMemberModerate(group: GroupEntity, nodeId: String): Boolean {
        if (group.isLeft) return false
        val member = groupDao.getMember(group.id, nodeId)
        return GroupAuthority.canModerateMessages(
            groupOwnerId = group.ownerId,
            actorId = nodeId,
            actorRole = member?.role,
            adminMask = member?.permissions ?: 0L,
            isBanned = member?.isBanned == true,
        )
    }

    private suspend fun refreshGroupLastPreview(groupId: String) {
        val latest = messageDao.getLatest(groupId)
        if (latest != null) {
            groupDao.updateGroupLastMessage(groupId, preview(latest.content), latest.timestamp)
        } else {
            groupDao.updateGroupLastMessage(groupId, "", 0L)
        }
    }

    /**
     * Удалить сообщение ТОЛЬКО У СЕБЯ: у остальных остаётся. Куски длинного
     * текста (InlineImage-хвосты) стираются вместе с головой. Если в канале
     * удаляется головное сообщение поста, стирается и тема поста вместе со
     * своими частями.
     */
    suspend fun deleteMessageForMe(groupId: String, messageId: String) {
        val message = messageDao.getMessageById(messageId) ?: return
        if (message.chatId != groupId) return
        val group = groupDao.getGroupById(groupId)
        val topicId = message.topicId.orEmpty()
        if (group?.isChannel == true && topicId.isNotBlank() &&
            messageDao.firstTextMessageIdInTopic(groupId, topicId) == messageId
        ) {
            messageDao.deleteTopicMessages(groupId, topicId)
            groupDao.deleteTopic(topicId)
            refreshGroupLastPreview(groupId)
            return
        }
        val stale = messageDao.getByContentPattern(groupId, InlineImage.textPartPattern(messageId))
            .filter { InlineImage.parseTextPart(it.content)?.headId == messageId }
        for (row in stale) messageDao.deleteById(row.id)
        messageDao.deleteById(messageId)
        // р250: вместе с сообщением уходит и приклеенный к нему опрос (с голосами).
        polls.deleteForMessage(messageId)
        refreshGroupLastPreview(groupId)
    }

    /**
     * Удалить сообщение У ВСЕХ. Права: автор сообщения, владелец или
     * администратор группы/канала. У себя стираем сразу; остальным уходит
     * короткий пакет `msdel`.
     */
    suspend fun deleteMessageForAll(groupId: String, messageId: String): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, member.role, member.isBanned)) {
            return Result.failure(SecurityException("Вы ограничены в этой группе"))
        }
        val message = messageDao.getMessageById(messageId)
            ?: return Result.failure(IllegalStateException("Сообщение не найдено"))
        if (message.chatId != groupId) {
            return Result.failure(IllegalArgumentException("Сообщение из другой группы"))
        }
        if (message.senderId != me && !canMemberModerate(group, me)) {
            return Result.failure(SecurityException("Удалять у всех может автор, владелец или администратор"))
        }
        deleteMessageForMe(groupId, messageId)
        // Раунд 137: конверт несёт «кто удалял» - получатели ретрансляции
        // проверяют права по нему, а не по отправителю пакета. Команда
        // остаётся в очереди: помпа будет досылать её тем, до кого веер
        // пока не добрался (никого нет в сети - команда просто ждёт).
        val envelope = GroupWire.buildMessageDelete(groupId, messageId, me)
        broadcast(groupId, envelope, excludeSelf = true)
        deletionOutbox?.add(
            com.vladimir.messenger.data.repository.DeletionOutbox.Entry(
                targetId = messageId,
                kind = com.vladimir.messenger.data.repository.DeletionOutbox.KIND_GROUP,
                chatId = groupId,
                peerId = "",
                deleterId = me,
                atMs = clock(),
                lastTryMs = clock(),
                attempts = 1,
                tried = emptyList(),
                targetAuthorId = message.senderId,
            ),
        )
        return Result.success(Unit)
    }

    /** Сколько обычных сообщений этого автора в группе или канале. */
    suspend fun countMessagesByAuthor(groupId: String, authorId: String): Int =
        runCatching { messageDao.countMessagesBySenderInChat(groupId, authorId) }.getOrDefault(0)

    /**
     * Удалить ВСЕ сообщения конкретного автора в группе или канале у всех.
     * Доступно владельцу, администраторам и самому автору.
     */
    suspend fun deleteAllMessagesFromAuthor(groupId: String, authorId: String): Result<Int> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, member.role, member.isBanned)) {
            return Result.failure(SecurityException("Вы ограничены в этой группе"))
        }
        if (authorId.isBlank()) return Result.failure(IllegalArgumentException("Не указан автор"))
        if (authorId != me && !canMemberModerate(group, me)) {
            return Result.failure(SecurityException("Удалять все сообщения автора может владелец или администратор"))
        }
        val ids = messageDao.getMessageIdsBySenderInChat(groupId, authorId)
        if (group.isChannel) {
            for (topic in groupDao.getTopics(groupId)) {
                val headId = messageDao.firstTextMessageIdInTopic(groupId, topic.id) ?: continue
                val head = messageDao.getMessageById(headId) ?: continue
                if (head.senderId == authorId) {
                    messageDao.deleteTopicMessages(groupId, topic.id)
                    groupDao.deleteTopic(topic.id)
                }
            }
        }
        messageDao.deleteMessagesBySenderInChat(groupId, authorId)
        refreshGroupLastPreview(groupId)

        val bulkTarget = GroupWire.DELETE_BY_AUTHOR_PREFIX + authorId
        val bulkEnvelope = GroupWire.buildMessageDelete(groupId, bulkTarget, me)
        broadcast(groupId, bulkEnvelope, excludeSelf = true)
        deletionOutbox?.add(
            com.vladimir.messenger.data.repository.DeletionOutbox.Entry(
                targetId = bulkTarget,
                kind = com.vladimir.messenger.data.repository.DeletionOutbox.KIND_GROUP,
                chatId = groupId,
                peerId = "",
                deleterId = me,
                atMs = clock(),
                lastTryMs = clock(),
                attempts = 1,
                tried = emptyList(),
                targetAuthorId = authorId,
            ),
        )
        // Для обратной совместимости с прошлыми версиями досылаем и точечные удаления.
        if (ids.isNotEmpty()) {
            backgroundScope.launch {
                for (id in ids.take(40)) {
                    runCatching {
                        broadcast(groupId, GroupWire.buildMessageDelete(groupId, id, me), excludeSelf = true)
                    }
                }
            }
        }
        return Result.success(ids.size)
    }

    /**
     * Удалить ВСЕ сообщения в группе или канале у всех участников.
     * Доступно владельцу и администраторам.
     */
    suspend fun deleteAllMessagesInGroup(groupId: String): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, member.role, member.isBanned)) {
            return Result.failure(SecurityException("Вы ограничены в этой группе"))
        }
        if (!canMemberModerate(group, me)) {
            return Result.failure(SecurityException("Очистить все сообщения может только владелец или администратор"))
        }
        messageDao.deleteGroupMessages(groupId)
        if (group.isChannel) {
            for (topic in groupDao.getTopics(groupId)) {
                groupDao.deleteTopic(topic.id)
            }
        } else {
            for (topic in groupDao.getTopics(groupId)) {
                groupDao.markTopicRead(groupId, topic.id)
            }
        }
        notificationReads.group(groupId)
        groupDao.updateGroupLastMessage(groupId, "", 0L)

        val envelope = GroupWire.buildMessageDelete(groupId, GroupWire.DELETE_ALL_MARKER, me)
        broadcast(groupId, envelope, excludeSelf = true)
        deletionOutbox?.add(
            com.vladimir.messenger.data.repository.DeletionOutbox.Entry(
                targetId = GroupWire.DELETE_ALL_MARKER,
                kind = com.vladimir.messenger.data.repository.DeletionOutbox.KIND_GROUP,
                chatId = groupId,
                peerId = "",
                deleterId = me,
                atMs = clock(),
                lastTryMs = clock(),
                attempts = 1,
                tried = emptyList(),
            ),
        )
        return Result.success(Unit)
    }

    // ── Заявки на вступление: правила живут в GroupJoinRequests ──────────────
    //
    // Здесь только тонкие входы: очередь заявок, история «Мои заявки» и
    // решения по ним переехали в GroupJoinRequests, у методов прежние имена
    // и сигнатуры.

    /**
     * Заявка на вступление: сначала в очередь телефона, потом первая попытка.
     * Неудачная попытка не теряет заявку - помпа повторит её, когда адресат
     * появится в сети (или через рой соседей).
     */
    private suspend fun sendJoinRequestDurable(
        groupId: String,
        displayName: String,
        note: String,
        slug: String,
        recipients: List<String>,
        isChannel: Boolean = false,
        knownTitle: String = "",
    ) = joinRequests.sendJoinRequestDurable(
        groupId = groupId,
        displayName = displayName,
        note = note,
        slug = slug,
        recipients = recipients,
        isChannel = isChannel,
        knownTitle = knownTitle,
    )

    /** Чужое решение по заявке: обновить свою копию и передать дальше по рою. */
    private suspend fun handleForeignDecision(packet: GroupWire.Packet.JoinDecision, senderId: String) =
        joinRequests.handleForeignDecision(packet, senderId)

    /** Снять свою заявку: очередь перестаёт её досылать, история удаляется. */
    suspend fun cancelMyJoinRequest(groupId: String) = joinRequests.cancelMyJoinRequest(groupId)

    /** Отправить заявку снова прямо сейчас (не дожидаясь помпы). */
    suspend fun resendMyJoinRequest(groupId: String): Boolean = joinRequests.resendMyJoinRequest(groupId)

    /** Мои заявки, новые сверху. Перечитываются при каждом изменении истории. */
    fun observeMyJoinRequests(): Flow<List<MyJoinRequestSummary>> = joinRequests.observeMyJoinRequests()

    /** Адресаты моей заявки: владелец и админы, которым я её отправлял. */
    private fun isAddresseeOfMyRequest(groupId: String, nodeId: String): Boolean =
        joinRequests.isAddresseeOfMyRequest(groupId, nodeId)

    /** Спросить адресатов напрямую, решена ли моя заявка. */
    private suspend fun requestJoinStatus(groupId: String) = joinRequests.requestJoinStatus(groupId)

    /**
     * Помпа заявок на вступление: досылает сохранённые заявки владельцам и
     * администраторам, пока те не ответят.
     */
    suspend fun pumpJoinRequests() = joinRequests.pumpJoinRequests()

    /**
     * Раунд 137: досылка сохранённых «удалить у всех» из помпы сервиса.
     * Каждый круг - не больше двух адресатам, которых ещё не пробовали;
     * получатель, применив удаление, тоже ретранслирует, так что команда
     * добирается до всех через тех, кто в сети, а при полном офлайне -
     * просто ждёт в очереди (неделю, потом сгорает).
     */
    suspend fun pumpDeletions() {
        val outbox = deletionOutbox ?: return
        val now = clock()
        val due = outbox.due(now, DELETION_RETRY_MS, DELETION_TTL_MS)
            .filter { it.kind == com.vladimir.messenger.data.repository.DeletionOutbox.KIND_GROUP }
        for (entry in due) {
            val group = groupDao.getGroupById(entry.chatId)
            if (group == null) {
                outbox.remove(entry.kind, entry.chatId, entry.targetId)
                continue
            }
            val me = myId().orEmpty()
            val actor = groupDao.getMember(entry.chatId, me)
            val targetAuthorId = when {
                entry.targetId == GroupWire.DELETE_ALL_MARKER -> null
                entry.targetId.startsWith(GroupWire.DELETE_BY_AUTHOR_PREFIX) ->
                    entry.targetId.removePrefix(GroupWire.DELETE_BY_AUTHOR_PREFIX).takeIf { it.isNotBlank() }
                else -> entry.targetAuthorId.takeIf { it.isNotBlank() }
            }
            if (group.isLeft || entry.deleterId != me || !GroupAuthority.canDeleteMessages(
                    groupOwnerId = group.ownerId,
                    actorId = me,
                    actorRole = actor?.role,
                    adminMask = actor?.permissions ?: 0L,
                    isBanned = actor?.isBanned == true,
                    targetAuthorId = targetAuthorId,
                )) {
                // Revalidate the current moderator grant (or the sender's own
                // author identity) before any stale durable command is replayed.
                // Old single-delete rows lack author metadata and therefore
                // fail closed unless the sender still has moderation rights.
                outbox.remove(entry.kind, entry.chatId, entry.targetId)
                continue
            }
            val candidates = activeGroupFanoutRecipients(groupDao, entry.chatId, me, excludeLocal = true)
                .orEmpty()
                .filter { it !in entry.tried }
            if (candidates.isEmpty()) {
                outbox.remove(entry.kind, entry.chatId, entry.targetId)
                continue
            }
            val targets = runCatching { orderPeers(candidates) }.getOrDefault(candidates).take(2)
            val envelope = GroupWire.buildMessageDelete(entry.chatId, entry.targetId, entry.deleterId)
            runCatching { delivery.deliver(entry.chatId, envelope, targets) }
            for (target in targets) outbox.markTried(entry, now, target)
        }
    }

    /**
     * Ретрансляция «удалить у всех» (раунд 137): применить - мало, надо ещё
     * ПОНЕСТИ дальше. Неаутентифицированный `deleterId` не доказывает исходного
     * автора, поэтому новые ретрансляторы только владельцы/администраторы с
     * правом модерации, и каждый подписывает операцию своей транспортной
     * идентичностью. Один раз в час и не больше трёх соседей; команда также
     * кладётся в очередь для досылки офлайн-узлам.
     */
    private suspend fun relayMessageDelete(groupId: String, messageId: String, fromId: String) {
        val outbox = deletionOutbox ?: return
        val group = groupDao.getGroupById(groupId) ?: return
        val me = myId().orEmpty()
        // A relay is a fresh action by this device, not proof of the claimed
        // deleter in the incoming packet. Only a current moderator may relay,
        // and every hop names that authenticated moderator as its actor.
        if (!canMemberModerate(group, me)) return
        val now = clock()
        val key = "$groupId|$messageId"
        val last = deletionRelayedAt[key] ?: 0L
        if (now - last < DELETION_RELAY_INTERVAL_MS) return
        deletionRelayedAt[key] = now
        if (deletionRelayedAt.size > 256) {
            val oldest = deletionRelayedAt.entries.minByOrNull { it.value } ?: return
            deletionRelayedAt.remove(oldest.key)
        }
        val candidates = activeGroupFanoutRecipients(groupDao, groupId, me, excludeLocal = true)
            .orEmpty()
            .filter { it != fromId }
        val targets = runCatching { orderPeers(candidates) }.getOrDefault(candidates)
            .shuffled().take(DELETION_RELAY_FANOUT)
        if (targets.isEmpty()) return
        val envelope = GroupWire.buildMessageDelete(groupId, messageId, me)
        runCatching { delivery.deliver(groupId, envelope, targets) }
        outbox.add(
            com.vladimir.messenger.data.repository.DeletionOutbox.Entry(
                targetId = messageId,
                kind = com.vladimir.messenger.data.repository.DeletionOutbox.KIND_GROUP,
                chatId = groupId,
                peerId = "",
                deleterId = me,
                atMs = now,
                lastTryMs = now,
                attempts = 1,
                tried = targets,
            ),
        )
        Log.i(TAG, "message delete relayed id=$messageId group=$groupId to ${targets.size} node(s)")
    }

    // ── Правка сообщения ──────────────────────────────────────────────────────

    /**
     * Изменить текст своего сообщения (поста). Владелец группы может править
     * любое сообщение. Фотографии поста остаются прежними: меняются слова.
     * У поста канала вместе с текстом обновляется и заголовок темы.
     *
     * Длинный новый текст режется на куски, как при отправке: в конверте
     * правки едут первый кусок и пометка «продолжение в n кусках правки r»,
     * остальные куски - отдельными пакетами той же темы. Куски прежней
     * редакции у автора удаляются, у получателей - по номеру правки
     * перестают подклеиваться. Чужой пост владелец может укоротить, но не
     * удлинить сверх одного куска: его куски получатели не признали бы
     * (они принимают куски только от автора поста).
     */
    suspend fun editMessage(groupId: String, messageId: String, newText: String): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        val member = groupDao.getMember(groupId, me)
        if (group.isLeft || (member == null && me != group.ownerId)) {
            return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        }
        if (!GroupPeerAccessPolicy.localActive(group, me, member)) {
            return Result.failure(SecurityException("Вы ограничены в этой группе"))
        }
        val schedule = GroupQuietSchedule.decode(group.quietHours)
        if (!GroupAuthority.isActiveOwnerOrAdmin(group.ownerId, me, member?.role, member?.isBanned == true) &&
            schedule?.blocks(clock()) == true) {
            return Result.failure(SecurityException(schedule.notice()))
        }
        val message = messageDao.getMessageById(messageId)
            ?: return Result.failure(IllegalStateException("Сообщение не найдено"))
        if (message.chatId != groupId) {
            return Result.failure(IllegalArgumentException("Сообщение из другой группы"))
        }
        if (!GroupAuthority.canEditMessage(
                group.ownerId, me, member?.role, member?.isBanned == true, message.senderId,
            )
        ) return Result.failure(SecurityException("Править может только автор или владелец"))
        val words = InlineImage.stripImage(newText)
        if (words.length > MAX_MESSAGE_CHARS) {
            return Result.failure(IllegalArgumentException("Сообщение длиннее $MAX_MESSAGE_CHARS символов"))
        }
        val chunks = InlineImage.splitText(words)
        val textTail = chunks.drop(1)
        if (textTail.size > InlineImage.MAX_TEXT_PARTS) {
            return Result.failure(IllegalArgumentException("Сообщение слишком длинное: сократите текст"))
        }
        if (textTail.isNotEmpty() && message.senderId != me) {
            return Result.failure(IllegalArgumentException("Такой длинный текст чужого поста может задать только его автор"))
        }
        val now = clock()
        val rev = if (textTail.isEmpty()) 0 else InlineImage.revisionAt(now)
        // В конверте едут только слова (и пометка о продолжении): фотографии у
        // получателей уже есть, а пакет с ними не прошёл бы через брокер.
        val wireText = InlineImage.headContent(chunks.first(), rev, textTail.size, 0)
        val content = InlineImage.replaceText(message.content, wireText)
        if (content.isBlank()) return Result.failure(IllegalArgumentException("Пустое сообщение"))
        if (!GroupContentPermissionPolicy.canSend(group, me, member, content)) {
            return Result.failure(SecurityException("Текущие права не позволяют изменить это сообщение"))
        }
        val topicIdValue = message.topicId.orEmpty()
        // Куски прежней редакции больше не нужны - ни в ленте, ни в манифесте.
        val stale = messageDao.getByContentPattern(groupId, InlineImage.textPartPattern(messageId))
            .filter { InlineImage.parseTextPart(it.content)?.headId == messageId }
        val partRows = ArrayList<MessageEntity>()
        textTail.forEachIndexed { i, piece ->
            val row = MessageEntity(
                id = idFactory(),
                chatId = groupId,
                senderId = me,
                content = InlineImage.buildTextPart(messageId, rev, i + 1, textTail.size, piece),
                timestamp = now + 1 + i,
                status = "SENT",
                isFromMe = true,
                channel = "GROUP",
                recipientId = "",
                topicId = topicIdValue,
                textColor = message.textColor,
                senderNameColor = message.senderNameColor,
            )
            messageDao.insertMessage(row)
            partRows.add(row)
        }
        for (row in stale) messageDao.deleteById(row.id)
        applyEdit(message, content)
        // Кому не доехало — дослать при появлении узла в сети.
        val editEnvelope = GroupWire.buildEdit(groupId, topicIdValue, messageId, wireText)
        GroupEditResend.remember(
            groupId, editEnvelope, broadcast(groupId, editEnvelope, excludeSelf = true).notAccepted, now,
        )
        if (partRows.isNotEmpty()) {
            val senderName = member?.displayName?.takeIf { it.isNotBlank() } ?: myDisplayName()
            backgroundScope.launch {
                for (row in partRows) {
                    runCatching {
                        broadcast(
                            groupId,
                            GroupWire.buildMessage(
                                groupId = groupId,
                                topicId = topicIdValue,
                                text = row.content,
                                messageId = row.id,
                                senderName = senderName,
                                textColor = row.textColor,
                                senderNameColor = row.senderNameColor,
                            ),
                            excludeSelf = true,
                        )
                    }.onFailure { Log.w(TAG, "edit text part fanout failed: ${it.message}") }
                }
                Log.i(TAG, "edit text parts sent id=$messageId parts=${partRows.size}")
            }
        }
        // Рой: у поста с манифестом после правки другой хэш текста. Автор
        // подписывает новый манифест (правка +1), иначе сиды перестали бы
        // принимать исправленный текст. Владелец, правящий чужой пост, свой
        // манифест выпустить не может (ключ автора не его) - такой пост
        // дальше раздаёт только он сам, как до роя.
        val known = manifestDao?.get(messageId)
        if (known != null && message.senderId == me) {
            // Части манифеста: новые куски текста, затем прежние части без
            // кусков старого текста (куски фото остаются).
            val staleIds = stale.map { it.id }.toHashSet()
            val kept = PostManifest.parseParts(known.parts).orEmpty().filter { it.messageId !in staleIds }
            val fresh = partRows.map { ManifestPart(it.id, PostManifest.sha256(it.content).copyOf(PostManifest.SHA16_BYTES)) }
            val manifest = signManifest(
                PostManifest(
                    groupId = groupId,
                    topicId = known.topicId,
                    messageId = messageId,
                    authorId = me,
                    sentAtMs = known.sentAtMs,
                    textSha = PostManifest.sha256(content),
                    parts = (fresh + kept).take(PostManifest.MAX_PARTS),
                    revision = known.revision + 1,
                ),
            )
            if (manifest != null) {
                storeManifest(manifest)
                backgroundScope.launch {
                    runCatching {
                        broadcast(groupId, GroupWire.buildPostManifest(manifest), excludeSelf = true)
                    }.onFailure { Log.w(TAG, "manifest re-sign fanout failed: ${it.message}") }
                }
            }
        }
        Log.i(TAG, "message edited id=$messageId group=$groupId")
        return Result.success(Unit)
    }

    /** Записать новый текст и, если это пост канала, переименовать его тему. */
    private suspend fun applyEdit(message: MessageEntity, content: String) {
        messageDao.updateContentEdited(message.id, content, System.currentTimeMillis())
        val topicId = message.topicId ?: return
        val topic = groupDao.getTopicById(topicId) ?: return
        val group = groupDao.getGroupById(message.chatId) ?: return
        if (!group.isChannel) return
        // Заголовок поста - первая строка текста: правится вместе с ним.
        val first = messageDao.getTopicMessages(message.chatId, topicId)
            .firstOrNull { !InlineImage.isPart(it.content) } ?: return
        if (first.id != message.id) return
        val title = postTitle(content)
        if (title != topic.name) groupDao.renameTopic(topicId, title)
    }

    // ── Досылка: старые посты и сообщения группы - правила в GroupBackfill ───
    //
    // Здесь только тонкие входы: просьба о постах канала и о сообщениях темы
    // большой группы, а также ответы сида. Всё это переехало в GroupBackfill.

    /**
     * Попросить у владельца канала последние посты: вступивший позже видел
     * пустую ленту. Не чаще раза в полминуты на канал.
     */
    suspend fun requestPosts(groupId: String) = backfill.requestPosts(groupId)

    /**
     * Добрать сообщения темы большой группы, пропущенные в офлайне: в маленькой
     * группе они приходят всем напрямую, в большой - спрашиваем соседей сами.
     */
    suspend fun requestGroupMessages(groupId: String, topicId: String) =
        backfill.requestGroupMessages(groupId, topicId)

    /** Ответ сида на просьбу о постах канала. */
    private suspend fun backfillPosts(group: GroupEntity, nodeId: String, limit: Int, have: Set<String>) =
        backfill.backfillPosts(group, nodeId, limit, have)

    /** Ответ сида на просьбу о сообщениях темы большой группы. */
    private suspend fun serveGroupMessages(senderId: String, packet: GroupWire.Packet.ManifestsRequest) =
        backfill.serveGroupMessages(senderId, packet)

    // ── Рой постов (этап 1) ───────────────────────────────────────────────────

    /** Куски и тексты, пришедшие раньше своего манифеста: ключ - id сообщения. */
    private class PendingPiece(
        val senderId: String,
        val packet: GroupWire.Packet.Message,
        val transportId: String,
    )

    private val pendingPieces = SwarmBuffer<PendingPiece>(PENDING_PIECES, PENDING_TTL_MS, clock)

    /** Манифесты, чей ключ подписанта ещё не закреплён: ключ - id поста. */
    private val pendingManifests = SwarmBuffer<Pair<String, PostManifest>>(PENDING_MANIFESTS, PENDING_TTL_MS, clock)

    /** Сколько чужих просьб о досылке я обслуживаю как сид (не владелец). */
    private val seedRate = RateWindow(SEED_REPLIES_PER_MINUTE, 60_000L)

    private sealed class SwarmVerdict {
        class Verified(val manifest: PostManifest) : SwarmVerdict()
        object Wait : SwarmVerdict()
        object Reject : SwarmVerdict()
    }

    /**
     * Судьба чужой пересылки поста (не от владельца): есть проверенный
     * манифест и хэш сходится - принимаем; манифеста ещё нет - ждём; манифест
     * есть, но хэш не сходится - отбрасываем.
     */
    private suspend fun swarmVerdict(group: GroupEntity, packet: GroupWire.Packet.Message, localId: String): SwarmVerdict {
        val dao = manifestDao ?: return SwarmVerdict.Reject
        val isPart = InlineImage.isPart(packet.text)
        // Кусок фото ищет манифест своей темы (у поста канала тема одна),
        // текст поста - манифест по своему id. В группе (этап 5) в теме
        // сообщений много: кусок текста называет голову сам, кусок фото
        // ищем среди свежих манифестов темы по своему id.
        val row = when {
            !isPart -> dao.get(localId)
            group.isChannel -> dao.getByTopic(packet.topicId)
            else -> {
                val head = InlineImage.parseTextPart(packet.text)?.headId
                if (head != null) dao.get(head) else groupPartManifest(packet.topicId, localId)
            }
        }
        val manifest = row?.let(::toManifest) ?: return SwarmVerdict.Wait
        if (manifest.groupId != packet.groupId || manifest.topicId != packet.topicId) return SwarmVerdict.Reject
        if (manifest.authorId != packet.authorId) return SwarmVerdict.Reject
        val ok = if (isPart) manifest.matchesPart(localId, packet.text) else manifest.matchesText(packet.text)
        if (!ok) return SwarmVerdict.Reject
        return SwarmVerdict.Verified(manifest)
    }

    /** Манифест сообщения группы, которому принадлежит кусок [partId]: ищем среди свежих манифестов темы. */
    private suspend fun groupPartManifest(topicId: String, partId: String): PostManifestEntity? {
        val dao = manifestDao ?: return null
        val needle = partId + ":"
        return dao.latestForTopic(topicId, GROUP_PART_LOOKUP).firstOrNull { row ->
            row.parts.split(',').any { it.startsWith(needle) }
        }
    }

    /**
     * Пришёл манифест поста. Подпись сверяется с ключом, который закреплён за
     * автором (сам автор предъявил его или владелец канала заверил).
     * Неизвестный ключ - манифест ждёт `pkeys`; битая подпись - тишина.
     */
    private suspend fun handleManifest(senderId: String, manifest: PostManifest) {
        val dao = manifestDao ?: return
        val me = myId().orEmpty()
        val group = groupDao.getGroupById(manifest.groupId) ?: return
        if (group.isLeft) return
        val localMember = groupDao.getMember(manifest.groupId, me) ?: return
        if (!GroupAuthority.isActiveParticipant(
                group.ownerId, me, localMember.role, localMember.isBanned,
            )) return
        val relayMember = groupDao.getMember(group.id, senderId)
        val publicSeed = group.isChannel && group.isPublic && relayMember == null
        if (senderId != group.ownerId && !publicSeed &&
            !GroupAuthority.isActiveParticipant(
                group.ownerId, senderId, relayMember?.role, relayMember?.isBanned == true,
            )) return
        // Канал - всегда; обычная группа - только большая (этап 5): в
        // маленькой сообщения ходят всем напрямую, и манифест там лишний.
        val swarmGroup = !group.isChannel && groupSwarm(group)
        if (!group.isChannel && !swarmGroup) return
        // Кто прислал манифест - у того пост есть (сид раздаёт манифест, только
        // собрав пост): запоминаем, у кого просить полосы. Повторный манифест
        // от другого сида - ещё один адрес, где пост точно есть.
        noteSeed(seedKey(group, manifest), senderId)
        // Уже есть такой же или более новый манифест этого поста - ничего не делаем.
        val known = dao.get(manifest.messageId)
        if (known != null && known.revision >= manifest.revision) return
        if (!manifest.verifySignature()) {
            Log.w(TAG, "manifest with bad signature dropped post=${manifest.messageId} from=$senderId")
            return
        }
        // Подписывать вправе владелец и администраторы канала; в группе -
        // любой не забаненный участник. Автора, которого ещё нет в моём
        // списке участников (список в пути), не отвергаем, а ждём вместе с
        // ключом.
        val author = groupDao.getMember(manifest.groupId, manifest.authorId)
        if (manifest.authorId != group.ownerId) {
            if (author == null) {
                pendingManifests.put(manifest.messageId, senderId to manifest)
                Log.i(TAG, "manifest buffered until roster post=${manifest.messageId}")
                return
            }
            if (author.isBanned) {
                Log.w(TAG, "manifest from banned author dropped post=${manifest.messageId}")
                return
            }
            if (!swarmGroup && !GroupAuthority.isActiveOwnerOrAdmin(
                    group.ownerId, manifest.authorId, author.role, author.isBanned,
                )) {
                Log.w(TAG, "manifest from non-admin author dropped post=${manifest.messageId}")
                return
            }
        }
        // Автор прислал манифест сам: его ключ закрепляем за ним (подлинность
        // отправителя гарантирует ядро). Иначе ключ должен быть уже закреплён.
        if (senderId == manifest.authorId) {
            val fresh = pinSigner(manifest.authorId, manifest.authorId, manifest.signerPublicKey)
            if (fresh && swarmGroup) replyKey(group, senderId)
        } else if (!signerKnown(group, manifest.authorId, manifest.signerPublicKey)) {
            pendingManifests.put(manifest.messageId, senderId to manifest)
            // Ключи знают владелец и сам автор: спрашиваем обоих, но не чаще
            // раза за запуск на пару «канал|автор». В группе просьба называет
            // автора: владелец отвечает его ключом, если тот ему предъявлялся.
            val keyTargets = activeGroupPeerTargets(groupDao, group.id, me, listOf(group.ownerId, manifest.authorId)).orEmpty()
            if (keyTargets.isNotEmpty() && pkeysAsked.add(manifest.groupId + '|' + manifest.authorId)) {
                delivery.deliver(group.id, GroupWire.buildPostKeysRequest(group.id, if (swarmGroup) manifest.authorId else ""), keyTargets)
            }
            Log.i(TAG, "manifest buffered until signer key post=${manifest.messageId}")
            return
        }
        storeManifest(manifest)
        Log.i(TAG, "manifest accepted post=${manifest.messageId} rev=${manifest.revision} group=${group.id} from=$senderId")
        // Более новая правка текста, чем у нас: сам текст придёт (или уже
        // пришёл) конвертом edit; манифест лишь перестаёт отвергать его хэш.
        releasePendingPieces(manifest)
        // Владелец должен знать, что этот телефон умеет рой (иначе он шлёт мне
        // пост целиком, как старому): предъявляем ему свой ключ, раз за запуск.
        announceKey(group)
        // Этап 2: манифест есть, а поста (или его кусков) нет - тянем куски
        // полосами у сидов. Всё собрали - сами раздаём манифест дальше.
        afterManifestAccepted(group, manifest, senderId)
    }

    // ── Рой, этап 2: полосы кусков и раздача манифеста ───────────────────────

    /** Посты (topicId), которые сейчас тянем полосами. */
    private val fetching = HashSet<String>()

    /**
     * Кто прислал манифест или куски поста: у них пост есть - у них и просим
     * полосы. Ключ - тема (пост канала: в теме он один) или id сообщения
     * (группа, этап 5: в теме сообщений много), см. [seedKey].
     */
    private val topicSeeds = HashMap<String, LinkedHashSet<String>>()

    /** Ключ сидов и сборки: у поста канала - тема, у сообщения группы - его id. */
    private fun seedKey(group: GroupEntity, manifest: PostManifest): String =
        if (group.isChannel) manifest.topicId else manifest.messageId

    private fun noteSeed(key: String, nodeId: String) {
        if (nodeId.isBlank() || nodeId == cachedNodeId) return
        synchronized(topicSeeds) {
            if (topicSeeds.size >= MAX_TRACKED_TOPICS && key !in topicSeeds) topicSeeds.clear()
            topicSeeds.getOrPut(key) { LinkedHashSet<String>() }.add(nodeId)
        }
    }

    private fun seedsOf(key: String): List<String> =
        synchronized(topicSeeds) { topicSeeds[key]?.toList().orEmpty() }

    /** Одновременно тянем не больше стольких постов: лента наполняется, телефон не захлёбывается. */
    private val fetchSlots = Semaphore(FETCH_PARALLEL)

    /** Посты, чей манифест мы уже раздавали дальше (по разу на запуск). */
    private val manifestRelayed = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Каналы, владельцу которых в этом запуске уже предъявлен мой ключ. */
    private val keyAnnounced = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Сколько кусков в минуту я отдаю по `pwant` (защита телефона, §4). */
    private val pieceRate = RateWindow(PIECES_PER_MINUTE, 60_000L)

    /** Сколько полос отдаю одновременно. */
    private val serveSlots = Semaphore(SERVE_PARALLEL)

    /**
     * Предъявить владельцу канала мой ключ подписи: по нему владелец узнаёт,
     * что телефон умеет рой, и при публикации шлёт ему манифест, а не весь
     * пост. Раз за запуск на канал; владелец и старые телефоны (без ключа)
     * ничего не шлют.
     */
    private suspend fun announceKey(group: GroupEntity) {
        val me = myId() ?: return
        val current = groupDao.getGroupById(group.id) ?: return
        if (current.ownerId == me || current.isLeft || (!current.isChannel && !groupSwarm(current))) return
        val actor = groupDao.getMember(current.id, me)
        val candidates = listOf(current.ownerId) + GroupPostKeyPolicy.activeAdminIds(
            current.ownerId, me, groupDao.getMembers(current.id),
        )
        val targets = candidates.distinct().filter { target ->
            GroupPostKeyPolicy.mayExchange(current, me, actor, target, groupDao.getMember(current.id, target))
        }
        if (targets.isEmpty() || !keyAnnounced.add(current.id)) return
        val mine = myPostKey() ?: return
        // Владельцу и действующим администраторам сообщаем, что телефон умеет рой.
        delivery.deliver(current.id, GroupWire.buildPostKeys(current.id, listOf(me to mine)), targets)
    }

    /** Все ли части поста (текст и куски) уже в базе. */
    private suspend fun isManifestComplete(group: GroupEntity, manifest: PostManifest): Boolean =
        pieceIdsHave(group.id, manifest).size >= 1 + manifest.parts.size

    /** Манифест принят: пост либо уже есть (тогда, может быть, раздаём дальше), либо тянем куски. */
    private suspend fun afterManifestAccepted(group: GroupEntity, manifest: PostManifest, from: String) {
        if (isManifestComplete(group, manifest)) {
            maybeRelay(group, manifest, from)
            return
        }
        scheduleFetch(group, manifest, from)
    }

    /**
     * Раздавать ли манифест дальше. От автора манифест приходит либо всем
     * (маленький канал - повтор никому не нужен), либо первой волне большого
     * канала - тогда волна и есть начало эстафеты. От сида - всегда дальше:
     * так эстафета и идёт.
     */
    private suspend fun maybeRelay(group: GroupEntity, manifest: PostManifest, from: String) {
        val members = maxOf(group.memberCount, groupDao.countMembers(group.id))
        if (from != manifest.authorId || members > FIRST_WAVE) onPostComplete(group, manifest)
    }

    /**
     * Запустить сбор поста по манифесту: несколько раундов `pwant` к разным
     * сидам, пока пост не соберётся или раунды не кончатся. Между раундами
     * пауза - куски идут через брокер и приходят не мгновенно. Один сбор на
     * пост за раз; параллельно - не больше [FETCH_PARALLEL] постов.
     */
    private fun scheduleFetch(group: GroupEntity, manifest: PostManifest, from: String) {
        val key = seedKey(group, manifest)
        synchronized(fetching) {
            if (!fetching.add(key)) return
        }
        backgroundScope.launch {
            try {
                fetchSlots.withPermit { fetchPieces(group, manifest, from) }
            } catch (e: Exception) {
                Log.w(TAG, "piece fetch failed: ${e.message}")
            } finally {
                synchronized(fetching) { fetching.remove(key) }
            }
        }
    }

    private suspend fun fetchPieces(group: GroupEntity, manifest: PostManifest, from: String) {
        val me = myId() ?: return
        // Свежий пост, а манифест прислал сам автор: значит, автор шлёт мне и
        // сам пост (я в первой волне или канал маленький), куски уже в пути -
        // терпеливо ждём их, а не дёргаем соседей, у которых их тоже ещё нет.
        val patient = from == manifest.authorId && clock() - manifest.sentAtMs < FRESH_POST_MS
        if (patient) {
            repeat(AUTHOR_WAIT_POLLS) {
                kotlinx.coroutines.delay(AUTHOR_WAIT_POLL_MS)
                if (isManifestComplete(group, manifest)) {
                    maybeRelay(group, manifest, from)
                    return
                }
            }
        }
        repeat(FETCH_ROUNDS) { round ->
            // Небольшая случайная пауза перед первым раундом: пост от сида
            // мог идти следом за манифестом и просто ещё не доехал.
            kotlinx.coroutines.delay(
                when {
                    round > 0 -> FETCH_ROUND_MS
                    patient -> 0L
                    else -> FETCH_FIRST_DELAY_MS + (0L..1_500L).random()
                },
            )
            val have = pieceIdsHave(group.id, manifest)
            if (have.size >= 1 + manifest.parts.size) {
                maybeRelay(group, manifest, from)
                return
            }
            // Сиды: сначала те, у кого пост точно есть (прислали манифест или
            // куски), в случайном порядке; полос - по числу таких сидов, но не
            // меньше двух: недостающие места занимают лучшие соседи, у которых
            // пост, возможно, уже есть. Состав каждый раунд другой, чтобы
            // мёртвый сид не стопорил. Автора и владельца бережём: к ним идём
            // только в последнем раунде или когда больше спросить некого.
            val last = round == FETCH_ROUNDS - 1
            val known = seedsOf(seedKey(group, manifest))
                .filter { it != me && it != manifest.authorId && it != group.ownerId }
                .shuffled()
            val stripes = known.size.coerceIn(MIN_STRIPES, GroupWire.MAX_STRIPES)
            val pool = LinkedHashSet<String>()
            // В последнем раунде автор - первая полоса: у него пост есть наверняка.
            if (last && manifest.authorId != me) pool.add(manifest.authorId)
            pool.addAll(known)
            if (pool.size < stripes) {
                pool.addAll(
                    orderPeers(
                        allRecipients(group.id, me).filter {
                            it !in pool && it != manifest.authorId && it != group.ownerId
                        },
                    ).take(SWARM_REQUEST_POOL).shuffled(),
                )
            }
            if (pool.isEmpty()) {
                pool.add(manifest.authorId)
                pool.add(group.ownerId)
            }
            pool.remove(me)
            val seeds = activeGroupPeerTargets(groupDao, group.id, me, pool.toList().take(stripes)) ?: return
            if (seeds.isEmpty()) return
            // Пост канала просим по теме (`pwant`), сообщение группы - по его
            // id (`mwant`): в теме группы сообщений много.
            val wantId = if (group.isChannel) "" else manifest.messageId
            seeds.forEachIndexed { k, seed ->
                delivery.deliver(
                    group.id,
                    GroupWire.buildPieceWant(group.id, manifest.topicId, k, seeds.size, have, wantId),
                    listOf(seed),
                )
            }
            Log.i(TAG, "pwant sent topic=${manifest.topicId} post=${manifest.messageId.take(8)} round=$round seeds=${seeds.size} have=${have.size}")
        }
        // Раунды кончились: если пост всё же собрался - раздаём; если нет,
        // остаток доберёт обычный preq при открытии канала.
        if (isManifestComplete(group, manifest)) maybeRelay(group, manifest, from)
    }

    /** Id сообщений поста (текст и куски), которые уже лежат в базе. */
    private suspend fun pieceIdsHave(groupId: String, manifest: PostManifest): List<String> {
        val ids = ArrayList<String>()
        if (messageDao.messageExists(manifest.messageId)) ids.add(manifest.messageId)
        for (part in manifest.parts) if (messageDao.messageExists(part.messageId)) ids.add(part.messageId)
        return ids
    }

    /**
     * Пост собран целиком: раздать его манифест R соседям (не автору, не
     * владельцу). Один раз на пост за запуск и только для свежих постов:
     * старый пост, дособранный через `preq`, все давно получили. Получатель
     * без поста попросит куски полосами - в том числе у меня.
     */
    private suspend fun onPostComplete(group: GroupEntity, manifest: PostManifest) {
        if (clock() - manifest.sentAtMs > FRESH_POST_MS) return
        if (!manifestRelayed.add(manifest.messageId)) return
        val me = myId() ?: return
        // В группе (этап 5) владелец - обычный участник: ему сообщение тоже
        // нужно, эстафета его не обходит; в канале владелец и так всё имеет.
        val candidates = allRecipients(group.id, me)
            .filter { it != manifest.authorId && (!group.isChannel || it != group.ownerId) }
        if (candidates.isEmpty()) return
        // Этап 3: сначала те, кто точно умеет рой - соседи, предъявившие свой
        // ключ подписи (прислали `pkeys` или манифест). Старому телефону
        // манифест бесполезен (он его молча отбросит), и место в эстафете
        // лучше отдать тому, кто понесёт её дальше. Среди умеющих - лучшим по
        // ярусу чуть больше шансов: они надёжнее раздают. Остаток добираем
        // случайными участниками, о которых ничего не известно.
        val capable = signerDao?.allSelfAttestedIds()?.toHashSet().orEmpty()
        val known = candidates.filter { it in capable }
        val unknown = candidates.filter { it !in capable }
        val top = orderPeers(known).take(RELAY_FANOUT * 2).shuffled().take(RELAY_FANOUT / 2)
        val moreKnown = known.filter { it !in top }.shuffled().take(RELAY_FANOUT - top.size)
        val rest = unknown.shuffled().take(RELAY_FANOUT - top.size - moreKnown.size)
        var targets = top + moreKnown + rest
        kotlinx.coroutines.delay((1_000L..5_000L).random())
        targets = activeGroupPeerTargets(groupDao, group.id, me, targets) ?: return
        delivery.deliver(group.id, GroupWire.buildPostManifest(manifest), targets)
        // Вслед за манифестом - сам текст (голова, один пакет): получатель
        // видит сообщение сразу и не тратит круг «полоса - ответ» на то, что
        // весит не больше манифеста; куски фото он по-прежнему тянет сам.
        // Пришедший раньше манифеста текст подождёт его в буфере.
        val head = messageDao.getMessageById(manifest.messageId)
        if (head != null && head.chatId == group.id) {
            val authorName = groupDao.getMember(group.id, manifest.authorId)?.displayName.orEmpty()
            delivery.deliver(
                group.id,
                GroupWire.buildMessage(
                    groupId = group.id,
                    topicId = manifest.topicId,
                    text = head.content,
                    messageId = head.id,
                    senderName = authorName,
                    authorId = manifest.authorId,
                    sentAtMs = manifest.sentAtMs,
                    textColor = head.textColor,
                    senderNameColor = head.senderNameColor,
                ),
                targets,
                wakeOnUnreachable = GroupPushWakePolicy.shouldWakeForMessageText(head.content),
            )
        }
        Log.i(TAG, "manifest relayed post=${manifest.messageId} to=${targets.size} known=${top.size + moreKnown.size}")
    }

    /**
     * Просьба прислать полосу кусков: отвечаю, если пост (хотя бы текст) у
     * меня есть и просящий - участник. Полоса k из m: номер 0 - текст, дальше
     * куски в порядке манифеста; шлю те, чей номер ≡ k (mod m), которых у
     * просящего нет и которые есть у меня (как в торренте, раздаю и неполное).
     */
    private suspend fun handlePieceWant(senderId: String, packet: GroupWire.Packet.PieceWant) {
        val dao = manifestDao ?: return
        val me = myId() ?: return
        val group = groupDao.getGroupById(packet.groupId) ?: return
        // Пост канала просят по теме (`pwant`), сообщение группы - по id
        // (`mwant`, этап 5); перепутанный вид - не отвечаем.
        if (group.isLeft || group.isChannel != packet.messageId.isBlank()) return
        if (!group.isChannel && !groupSwarm(group)) return
        val localMember = groupDao.getMember(packet.groupId, me) ?: return
        if (!GroupAuthority.isActiveParticipant(
                group.ownerId, me, localMember.role, localMember.isBanned,
            )) return
        // Закрытый канал - только известным участникам; открытый - любому
        // (на большом канале список участников до всех не доходит, а вступить
        // в открытый канал и так может каждый). Забаненным - никогда.
        val requester = groupDao.getMember(packet.groupId, senderId)
        if (requester == null) {
            if (!group.isPublic) return
        } else if (!GroupAuthority.isActiveParticipant(
                group.ownerId, senderId, requester.role, requester.isBanned,
            )) return
        val row = if (group.isChannel) dao.getByTopic(packet.topicId) else dao.get(packet.messageId)
        val manifest = row?.let(::toManifest) ?: return
        if (manifest.groupId != group.id || manifest.topicId != packet.topicId) return
        if (!messageDao.messageExists(manifest.messageId)) return
        // Предел отдачи (§4): не больше нескольких полос разом и не больше
        // стольких-то кусков в минуту. Лишние просьбы молча отбрасываем -
        // просящий через раунд спросит другого сида.
        if (!serveSlots.tryAcquire()) {
            Log.i(TAG, "pwant throttled topic=${packet.topicId} from=$senderId")
            return
        }
        backgroundScope.launch {
            try {
                // Строки берём по id, а не всей темой: в теме большой группы
                // (этап 5) тысячи сообщений, а нужны голова и до 24 кусков.
                val post = messageDao.getMessageById(manifest.messageId) ?: return@launch
                if (post.chatId != group.id) return@launch
                val ordered = listOf(manifest.messageId) + manifest.parts.map { it.messageId }
                val wanted = GroupWire.stripe(ordered, packet.stripe, packet.stripes, packet.have.toHashSet())
                val authorName = groupDao.getMember(group.id, manifest.authorId)?.displayName.orEmpty()
                var sent = 0
                // Манифест не шлём: просящий просит по нему - он у него есть.
                for (id in wanted) {
                    val row = messageDao.getMessageById(id) ?: continue
                    if (row.chatId != group.id) continue
                    if (!pieceRate.allow(clock())) break
                    if (sent > 0) kotlinx.coroutines.delay(BACKFILL_PACKET_GAP_MS)
                    if (activeGroupPeerTargets(groupDao, group.id, me, listOf(senderId)).isNullOrEmpty()) return@launch
                    delivery.deliver(
                        group.id,
                        GroupWire.buildMessage(
                            groupId = group.id,
                            topicId = packet.topicId,
                            text = row.content,
                            messageId = row.id,
                            senderName = authorName,
                            authorId = manifest.authorId,
                            sentAtMs = if (row.id == post.id) manifest.sentAtMs else row.timestamp,
                            textColor = row.textColor,
                            senderNameColor = row.senderNameColor,
                        ),
                        listOf(senderId),
                    )
                    sent++
                }
                Log.i(TAG, "pwant served topic=${packet.topicId} stripe=${packet.stripe}/${packet.stripes} to=$senderId pieces=$sent")
            } catch (e: Exception) {
                Log.w(TAG, "pwant serve failed: ${e.message}")
            } finally {
                serveSlots.release()
            }
        }
    }

    /** Заверенные ключи: свой - от самого узла, чужие - только от владельца канала. */
    private suspend fun handlePostKeys(senderId: String, packet: GroupWire.Packet.PostKeys) {
        signerDao ?: return
        val me = myId().orEmpty()
        val group = groupDao.getGroupById(packet.groupId) ?: return
        if (group.isLeft) return
        val localMember = groupDao.getMember(packet.groupId, me) ?: return
        if (!GroupAuthority.isActiveParticipant(
                group.ownerId, me, localMember.role, localMember.isBanned,
            )) return
        val fromOwner = senderId == group.ownerId
        val sender = groupDao.getMember(packet.groupId, senderId)
        if (sender?.isBanned == true) return
        val activeSender = GroupAuthority.isActiveParticipant(
            group.ownerId, senderId, sender?.role, sender?.isBanned == true,
        )
        // Чужим ключи не закрепляем: таблица не должна расти от случайных
        // пакетов. Исключение - подписчик открытого канала без полной roster
        // записи: он может предъявить только собственный ключ, не чужие.
        if (!activeSender && !(group.isPublic && sender == null && !fromOwner)) return
        val activeAdmins = if (fromOwner) GroupPostKeyPolicy.activeAdminIds(
            group.ownerId, "", groupDao.getMembers(group.id),
        ).toHashSet() else emptySet()
        var senderKeyNew = false
        for ((nodeId, key) in packet.keys) {
            if (nodeId == senderId) {
                if (pinSigner(nodeId, nodeId, key)) senderKeyNew = true
            } else if (fromOwner && nodeId in activeAdmins) {
                pinSigner(nodeId, group.ownerId, key)
            }
        }
        // Владелец прислал ключи (обычно при приёме) - отвечаем своим: так он
        // узнаёт, что этот телефон умеет рой. В большой группе (этап 5) так
        // же отвечаем любому участнику, чей ключ узнали впервые: авторы
        // должны знать умеющих рой, чтобы слать им не всё, а манифест.
        if (fromOwner) {
            announceKey(group)
        } else if (senderKeyNew && !group.isChannel && groupSwarm(group)) {
            replyKey(group, senderId)
        }
        // Ключ мог быть последним, чего ждали отложенные манифесты.
        val ready = pendingManifests.take { (_, m) -> m.groupId == packet.groupId }
        for ((from, manifest) in ready) handleManifest(from, manifest)
    }

    /**
     * Разослать мой ключ подписи и ключи администраторов: владелец - новичку
     * и всем по запросу. [about] - чей ключ ещё просили (группа, этап 5):
     * владелец добавляет его, если узел предъявлял ключ сам.
     */
    private suspend fun sendPostKeys(group: GroupEntity, nodeId: String, about: String = "") {
        val dao = signerDao ?: return
        val me = myId() ?: return
        val current = groupDao.getGroupById(group.id) ?: return
        val actor = groupDao.getMember(current.id, me)
        val recipient = groupDao.getMember(current.id, nodeId)
        if (!GroupPostKeyPolicy.mayRespond(current, me, actor, nodeId, recipient)) return
        val mine = myPostKey() ?: return
        val keys = ArrayList<Pair<String, ByteArray>>()
        keys.add(me to mine)
        if (current.ownerId == me) {
            val adminIds = GroupPostKeyPolicy.activeAdminIds(
                current.ownerId, me, groupDao.getMembers(current.id),
            )
            val wanted = if (about.isNotBlank() && about != me && about !in adminIds) adminIds + about else adminIds
            if (wanted.isNotEmpty()) {
                dao.selfAttested(wanted).forEach { row ->
                    PostManifest.unb64(row.publicKey)?.let { keys.add(row.nodeId to it) }
                }
            }
        }
        delivery.deliver(current.id, GroupWire.buildPostKeys(current.id, keys), listOf(nodeId))
    }

    /** Группы|узлы, чей ключ мы уже спрашивали у владельца в этом запуске. */
    private val pkeysAsked = java.util.Collections.synchronizedSet(HashSet<String>())

    private suspend fun pinSigner(nodeId: String, attestedBy: String, key: ByteArray): Boolean {
        val dao = signerDao ?: return false
        if (key.size != Ed25519.PUBLIC_KEY_BYTES) return false
        val encoded = PostManifest.b64(key)
        val current = dao.get(nodeId, attestedBy)
        if (current?.publicKey == encoded) return false
        dao.put(PostSignerEntity(nodeId, attestedBy, encoded, clock()))
        return true
    }

    /**
     * Ответить своим ключом узлу, чей ключ я только что узнал (группа,
     * этап 5). В группе пишут все, и автору, чтобы делить участников на
     * первую волну и остальных, нужно знать, кто умеет рой; владельцу об
     * этом сообщает `announceKey`, а прочим авторам - этот ответ. Обмен
     * гаснет сам: второй раз тот же ключ новостью не будет.
     */
    private suspend fun replyKey(group: GroupEntity, nodeId: String) {
        val me = myId() ?: return
        if (nodeId == me || nodeId.isBlank()) return
        val current = groupDao.getGroupById(group.id) ?: return
        val actor = groupDao.getMember(current.id, me)
        val recipient = groupDao.getMember(current.id, nodeId)
        if (!GroupPostKeyPolicy.mayExchange(current, me, actor, nodeId, recipient)) return
        val mine = myPostKey() ?: return
        delivery.deliver(current.id, GroupWire.buildPostKeys(current.id, listOf(me to mine)), listOf(nodeId))
    }

    /** Закреплён ли за [nodeId] именно этот ключ - им самим или владельцем канала. */
    private suspend fun signerKnown(group: GroupEntity, nodeId: String, key: ByteArray): Boolean {
        val dao = signerDao ?: return false
        val encoded = PostManifest.b64(key)
        if (dao.get(nodeId, nodeId)?.publicKey == encoded) return true
        return dao.get(nodeId, group.ownerId)?.publicKey == encoded
    }

    private suspend fun storeManifest(manifest: PostManifest) {
        val dao = manifestDao ?: return
        dao.put(
            PostManifestEntity(
                messageId = manifest.messageId,
                groupId = manifest.groupId,
                topicId = manifest.topicId,
                authorId = manifest.authorId,
                sentAtMs = manifest.sentAtMs,
                textSha = PostManifest.hex(manifest.textSha),
                parts = manifest.partsWire(),
                revision = manifest.revision,
                signerKey = PostManifest.b64(manifest.signerPublicKey),
                signature = PostManifest.b64(manifest.signature),
                receivedAtMs = clock(),
            ),
        )
    }

    private fun toManifest(row: PostManifestEntity): PostManifest? {
        val textSha = PostManifest.unhex(row.textSha) ?: return null
        val parts = PostManifest.parseParts(row.parts) ?: return null
        val key = PostManifest.unb64(row.signerKey) ?: return null
        val sig = PostManifest.unb64(row.signature) ?: return null
        return PostManifest(
            groupId = row.groupId,
            topicId = row.topicId,
            messageId = row.messageId,
            authorId = row.authorId,
            sentAtMs = row.sentAtMs,
            textSha = textSha,
            parts = parts,
            revision = row.revision,
            signerPublicKey = key,
            signature = sig,
        )
    }

    /** Манифест доехал: прогоняем куски, что ждали его, обычным путём. */
    private suspend fun releasePendingPieces(manifest: PostManifest) {
        // Ждавшие манифеста куски темы: в теме группы (этап 5) сообщений много,
        // поэтому отпускаем только те, что этому манифесту принадлежат (по id
        // головы или куска); чужие ждут своего манифеста дальше.
        val mine = HashSet<String>(manifest.parts.size + 1)
        mine.add(manifest.messageId)
        manifest.parts.forEach { mine.add(it.messageId) }
        val waiting = pendingPieces.take { it.packet.topicId == manifest.topicId && it.packet.messageId in mine }
        for (piece in waiting) {
            runCatching { handleIncoming(piece.senderId, piece.packet, piece.transportId) }
                .onFailure { Log.w(TAG, "buffered piece failed: ${it.message}") }
        }
        if (waiting.isNotEmpty()) Log.i(TAG, "released ${waiting.size} buffered pieces topic=${manifest.topicId}")
    }


    /** Заголовок поста канала - первая строка текста без служебных строк. */
    private fun postTitle(content: String): String =
        InlineImage.stripImage(content).lineSequence().firstOrNull().orEmpty().trim()
            .take(POST_TITLE_CHARS).ifBlank { "Пост" }

    /** Тема по умолчанию: если тем нет или id пустой — пишем в General. */
    private suspend fun resolveTopic(group: GroupEntity, topicId: String): GroupTopicEntity? {
        if (!group.topicsEnabled) {
            return groupDao.getGeneralTopic(group.id) ?: groupDao.getTopics(group.id).firstOrNull()
        }
        if (topicId.isNotBlank()) return groupDao.getTopicById(topicId)
        return groupDao.getGeneralTopic(group.id)
    }

    private suspend fun registerOutgoing(
        groupId: String,
        topic: GroupTopicEntity,
        body: String,
        senderId: String,
        now: Long,
    ) {
        groupDao.registerTopicMessage(topic.id, preview(body), now)
        groupDao.updateGroupLastMessage(groupId, preview(body), now)
        registerStats(groupId, topic.id, senderId, now)
    }

    // ── Приём групповых событий ───────────────────────────────────────────────

    suspend fun handleIncoming(senderId: String, packet: GroupWire.Packet, messageId: String, localNodeId: String? = null) {
        val me = localNodeId ?: myId().orEmpty()
        when (packet) {
            is GroupWire.Packet.Message -> {
                // New colour metadata is wrapped in the existing text field so
                // old clients still accept and deliver the 5/7/9-field packet.
                val styled = com.vladimir.messenger.data.textcolor.TextColorWire.decode(packet.text)
                val packet = if (styled != null) {
                    packet.copy(
                        text = styled.text,
                        textColor = styled.textColor,
                        senderNameColor = styled.nameColor,
                    )
                } else packet
                val group = groupDao.getGroupById(packet.groupId) ?: return
                val member = groupDao.getMember(packet.groupId, me)
                if (!GroupPeerAccessPolicy.localActive(group, me, member)) return
                // Сообщение хранится под id отправителя, если он пришёл в
                // конверте: иначе закреп и ответы не найдут его на этом
                // телефоне. Для старых конвертов остаётся транспортный id.
                val localId = packet.messageId.ifBlank { messageId }
                if (isDeferredCancelled(senderId, localId)) return
                if (messageDao.messageExists(localId)) return
                val now = clock()
                // Досылку чужого поста принимаем от владельца или по проверенному
                // манифесту; при отсутствии манифеста ждём в буфере.
                var relayed = packet.authorId.isNotBlank() && senderId == group.ownerId
                var verifiedBy: PostManifest? = null
                // Комментарий большого канала (этап 4) досылает и администратор
                // (сборщик), не только владелец: доверяем ему как владельцу -
                // он и так пишет посты от имени канала. Куски и посты
                // администратор досылает только по манифесту, как все.
                val isPart = InlineImage.isPart(packet.text)
                val isComment = group.isChannel && isCommentPacket(group.id, packet, localId, isPart)
                if (packet.authorId.isNotBlank() && !relayed && isComment) {
                    val relayActor = groupDao.getMember(group.id, senderId)
                    val fromAdmin = GroupAuthority.isActiveOwnerOrAdmin(
                        group.ownerId, senderId, relayActor?.role, relayActor?.isBanned == true,
                    )
                    if (fromAdmin) relayed = true
                }
                // Пересылка с автором в конверте (канал - всегда; группа -
                // когда она большая, этап 5): судьбу решает манифест.
                val swarmGroup = packet.authorId.isNotBlank() && !relayed && !group.isChannel && groupSwarm(group)
                if (packet.authorId.isNotBlank() && !relayed && (group.isChannel || swarmGroup) && manifestDao != null) {
                    when (val verdict = swarmVerdict(group, packet, localId)) {
                        is SwarmVerdict.Verified -> {
                            relayed = true
                            verifiedBy = verdict.manifest
                            noteSeed(seedKey(group, verdict.manifest), senderId)
                        }
                        SwarmVerdict.Wait -> {
                            pendingPieces.put(localId, PendingPiece(senderId, packet, messageId))
                            Log.i(TAG, "piece buffered until manifest id=$localId group=${group.id}")
                            return
                        }
                        SwarmVerdict.Reject -> {
                            Log.w(TAG, "relayed piece rejected id=$localId group=${group.id} from=$senderId")
                            return
                        }
                    }
                }
                val authorId = if (relayed) packet.authorId else senderId
                if (isDeferredCancelled(authorId, localId)) return
                val authorMember = groupDao.getMember(packet.groupId, authorId)
                val senderMember = if (senderId == authorId) authorMember else groupDao.getMember(packet.groupId, senderId)
                val authorMask = GroupPermissions.effectiveMemberPermissions(
                    authorMember?.permissions ?: 0L,
                    effectiveMemberMask(group),
                )
                if (!GroupContentPermissionPolicy.allowsIncoming(
                        group = group,
                        senderId = senderId,
                        sender = senderMember,
                        authorId = authorId,
                        author = authorMember,
                        memberMask = authorMask,
                        content = packet.text,
                        isCommentRelay = relayed && isComment,
                    )
                ) return
                val isMine = authorId == me
                // Время поста: из подписанного манифеста, если он есть, - сид мог
                // получить пост «вживую» и хранить его под своим временем приёма.
                val sentAt = when {
                    verifiedBy != null && !isPart && verifiedBy.sentAtMs in 1L..now -> verifiedBy.sentAtMs
                    relayed && packet.sentAtMs in 1L..now -> packet.sentAtMs
                    else -> now
                }
                val inserted = messageDao.insertMessageIgnore(
                    MessageEntity(
                        id = localId,
                        chatId = packet.groupId,
                        senderId = authorId,
                        content = packet.text,
                        timestamp = sentAt,
                        notificationPending = com.vladimir.messenger.data.notification.NotificationArrivalPolicy.groupMessage(
                            isMine, isPart, relayed, swarmGroup, sentAt, now, FRESH_POST_MS,
                        ),
                        status = if (isMine) "SENT" else "RECEIVED",
                        isFromMe = isMine,
                        channel = "GROUP",
                        recipientId = if (isMine) "" else me,
                        topicId = packet.topicId,
                        textColor = packet.textColor,
                        senderNameColor = packet.senderNameColor,
                    )
                )
                if (inserted == -1L) return // fallback and offline reveal can arrive concurrently
                if (isDeferredCancelled(authorId, localId)) {
                    messageDao.deleteByIdChatAndSender(localId, packet.groupId, authorId)
                    return
                }
                GroupPushWake.onMessageCommitted(appContext, com.vladimir.messenger.data.notification.NotificationArrivalPolicy.groupMessage(isMine, isPart, relayed, swarmGroup, sentAt, now, FRESH_POST_MS))
                // р250: цитата ответа могла приехать раньше самого сообщения -
                // забираем её из буфера (как куски поста ждут манифест).
                groupReplies.parentInserted(packet.groupId, localId)
                if (packet.senderNameColor.isNotBlank()) {
                    onPeerNameColor(authorId, packet.senderNameColor)
                }
                rememberSender(packet.groupId, authorId, packet.senderName, now)
                // Файл, приложенный к сообщению (этап 9): сам файл не пришёл -
                // только визитка; рой решает, просить ли его у автора сейчас.
                if (!isMine && !isPart) {
                    com.vladimir.messenger.util.GroupFileMarker.parse(packet.text)?.let { card ->
                        backgroundScope.launch {
                            runCatching { onFileCard(packet.groupId, localId, authorId, sentAt, card) }
                                .onFailure { Log.w(TAG, "file card hook failed: ${it.message}") }
                        }
                    }
                }
                // Я сборщик большого канала, а это живой комментарий (или кусок
                // длинного комментария) от автора: передаю его тем, кто читает
                // ветку сейчас (этап 4).
                if (!relayed && isComment && !isMine &&
                    GroupAuthority.isActiveOwnerOrAdmin(group.ownerId, me, member?.role, member?.isBanned == true) &&
                    commentsViaHubs(group)) {
                    backgroundScope.launch {
                        runCatching { relayComment(group, packet.copy(messageId = localId), authorId, senderId, sentAt) }
                            .onFailure { Log.w(TAG, "comment relay failed: ${it.message}") }
                    }
                }
                // Кусок фотографии - не сообщение: он не двигает счётчики
                // непрочитанного, превью и статистику. Досланные старые посты
                // тоже не считаются новыми: человек их не пропускал.
                if (isPart || relayed) {
                    // Досланный пост темы, которой у нас ещё нет (список тем
                    // разминулся в пути или пришёл раньше вступления): заводим
                    // тему сами, иначе пост не попадёт в ленту. Только от
                    // владельца или по проверенному манифесту - relayed это
                    // уже гарантирует.
                    if (relayed && !isPart && !isComment && groupDao.getTopicById(packet.topicId) == null) {
                        groupDao.insertTopic(
                            GroupTopicEntity(
                                id = packet.topicId,
                                groupId = packet.groupId,
                                name = postTitle(packet.text),
                                ownerId = authorId,
                                ownerName = packet.senderName,
                                createdAtMs = sentAt,
                            )
                        )
                    }
                    // Свежий пост, пришедший через рой (не от автора, а от
                    // сида), для читателя новый: считаем его непрочитанным, как
                    // обычное сообщение. Старая досылка (пост давний) - нет:
                    // человек её не пропускал. Досланное сообщение большой
                    // группы (этап 5) - пропускал: его просят только «новее
                    // моего последнего», поэтому оно новое в любом возрасте.
                    val fresh = relayed && !isPart && (swarmGroup || now - sentAt < FRESH_POST_MS)
                    if (!fresh) {
                        Log.i(TAG, "group ${if (isPart) "photo part" else "backfilled post"} in group=${group.id} topic=${packet.topicId}")
                        return
                    }
                    // Свежий пост целиком собран: я - сид, эстафету манифеста
                    // веду дальше (см. maybeRelay); пост без фото собран сразу.
                    val complete = verifiedBy
                    if (complete != null && !InlineImage.expectsParts(packet.text)) {
                        maybeRelay(group, complete, senderId)
                    }
                }
                // Своё сообщение, вернувшееся от соседа (например, добранное
                // после переустановки), непрочитанным не считаем.
                val topic = groupDao.getTopicById(packet.topicId)
                    ?: if (group.isChannel && !isPart && !isComment) {
                        GroupTopicEntity(packet.topicId, packet.groupId, postTitle(packet.text), authorId, packet.senderName, createdAtMs = sentAt)
                            .also { groupDao.insertTopic(it) }
                    } else null
                if (topic != null) {
                    groupDao.registerTopicMessage(topic.id, preview(packet.text), now)
                    if (!isMine) groupDao.incrementTopicUnread(topic.id)
                }
                // Превью группы - за самым свежим сообщением: досланное старое
                // (сообщение группы, добранное после офлайна) его не сдвигает.
                val current = group.lastMessageAtMs ?: 0L
                if (!relayed || sentAt >= current) {
                    groupDao.updateGroupLastMessage(packet.groupId, preview(packet.text), if (relayed) sentAt else now)
                }
                if (!isMine) groupDao.incrementGroupUnread(packet.groupId)
                registerStats(packet.groupId, packet.topicId, authorId, now)
                Log.i(TAG, "group message in group=${group.id} topic=${packet.topicId} from=$senderId")
            }

            is GroupWire.Packet.Edit -> {
                val applied = incomingEdit.apply(
                    senderId, me, packet.groupId, packet.topicId, packet.messageId, packet.text,
                )
                if (applied) Log.i(TAG, "message edit applied id=${packet.messageId} group=${packet.groupId}")
            }

            // Раунд 135+: автор, владелец или администратор стёр сообщение (или все сообщения автора/группы) у всех.
            is GroupWire.Packet.MessageDelete -> {
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft) return
                val localMember = groupDao.getMember(packet.groupId, me) ?: return
                if (!GroupAuthority.isActiveParticipant(
                        group.ownerId, me, localMember.role, localMember.isBanned,
                    )) return
                val actor = groupDao.getMember(packet.groupId, senderId)
                val actorRole = actor?.role
                val actorMask = actor?.permissions ?: 0L
                val actorIsBanned = actor?.isBanned == true
                // `deleterId` is an unauthenticated legacy claim. Author and
                // moderator rights are evaluated only for the verified router sender.
                fun mayDelete(targetAuthorId: String?): Boolean = GroupAuthority.canDeleteMessages(
                    groupOwnerId = group.ownerId,
                    actorId = senderId,
                    actorRole = actorRole,
                    adminMask = actorMask,
                    isBanned = actorIsBanned,
                    targetAuthorId = targetAuthorId,
                )
                when {
                    packet.messageId == GroupWire.DELETE_ALL_MARKER -> {
                        if (!mayDelete(null)) return
                        messageDao.deleteGroupMessages(packet.groupId)
                        if (group.isChannel) {
                            for (topic in groupDao.getTopics(packet.groupId)) {
                                groupDao.deleteTopic(topic.id)
                            }
                        } else {
                            for (topic in groupDao.getTopics(packet.groupId)) {
                                groupDao.markTopicRead(packet.groupId, topic.id)
                            }
                        }
                        notificationReads.group(packet.groupId)
                        groupDao.updateGroupLastMessage(packet.groupId, "", 0L)
                        relayMessageDelete(group.id, packet.messageId, senderId)
                        Log.i(TAG, "delete all messages applied group=${group.id} actor=$senderId")
                    }
                    packet.messageId.startsWith(GroupWire.DELETE_BY_AUTHOR_PREFIX) -> {
                        val authorId = packet.messageId.removePrefix(GroupWire.DELETE_BY_AUTHOR_PREFIX)
                        if (authorId.isBlank() || !mayDelete(authorId)) return
                        if (group.isChannel) {
                            for (topic in groupDao.getTopics(packet.groupId)) {
                                val headId = messageDao.firstTextMessageIdInTopic(packet.groupId, topic.id) ?: continue
                                val head = messageDao.getMessageById(headId) ?: continue
                                if (head.senderId == authorId) {
                                    messageDao.deleteTopicMessages(packet.groupId, topic.id)
                                    groupDao.deleteTopic(topic.id)
                                }
                            }
                        }
                        messageDao.deleteMessagesBySenderInChat(packet.groupId, authorId)
                        refreshGroupLastPreview(packet.groupId)
                        relayMessageDelete(group.id, packet.messageId, senderId)
                        Log.i(TAG, "delete author messages applied author=$authorId group=${group.id} actor=$senderId")
                    }
                    else -> {
                        val message = messageDao.getMessageById(packet.messageId) ?: return
                        if (message.chatId != packet.groupId || !mayDelete(message.senderId)) return
                        deleteMessageForMe(packet.groupId, packet.messageId)
                        relayMessageDelete(group.id, packet.messageId, senderId)
                        Log.i(TAG, "message delete applied id=${packet.messageId} group=${group.id} actor=$senderId")
                    }
                }
            }

            is GroupWire.Packet.PostsRequest -> {
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft || !group.isChannel) return
                val localMember = groupDao.getMember(packet.groupId, me) ?: return
                if (!GroupAuthority.isActiveParticipant(
                        group.ownerId, me, localMember.role, localMember.isBanned,
                    )) return
                // Отвечает владелец - и любой участник с манифестами (рой).
                // Закрытый канал - только известным участникам; открытый -
                // любому (на большом канале список участников до всех не
                // доходит). Забаненным - никогда. Сид (не владелец) отвечает
                // не чаще нескольких раз в минуту.
                val requester = groupDao.getMember(packet.groupId, senderId)
                if (requester?.isBanned == true) return
                if (requester == null && (!group.isPublic || group.ownerId == me)) return
                if (group.ownerId != me && !seedRate.allow(clock())) {
                    Log.i(TAG, "posts request throttled group=${group.id} from=$senderId")
                    return
                }
                // Веер по сети - в фоне: приём пакетов не должен ждать.
                backgroundScope.launch {
                    runCatching { backfillPosts(group, senderId, packet.limit, packet.have.toSet()) }
                        .onFailure { Log.w(TAG, "posts backfill failed: ${it.message}") }
                }
            }

            is GroupWire.Packet.PostManifest -> handleManifest(senderId, packet.manifest)

            is GroupWire.Packet.PostKeys -> handlePostKeys(senderId, packet)

            is GroupWire.Packet.PieceWant -> handlePieceWant(senderId, packet)

            // Файлы группы (этап 9): просьба о файле и «файл у меня» - в фоне,
            // подготовка передачи читает и шифрует файл целиком.
            is GroupWire.Packet.FileWant -> backgroundScope.launch {
                runCatching { onFileWant(senderId, packet) }
                    .onFailure { Log.w(TAG, "file want failed: ${it.message}") }
            }

            is GroupWire.Packet.FileHave -> backgroundScope.launch {
                runCatching { onFileHave(senderId, packet) }
                    .onFailure { Log.w(TAG, "file have failed: ${it.message}") }
            }

            is GroupWire.Packet.FileNone -> backgroundScope.launch {
                runCatching { onFileNone(senderId, packet) }
                    .onFailure { Log.w(TAG, "file none failed: ${it.message}") }
            }

            // Рой APK (docs/UPDATE_SEEDING.md): объявление, просьба и отказ —
            // в фоне; куски самого APK идут файловой машиной (K2), не здесь.
            is GroupWire.Packet.UpdatePack -> backgroundScope.launch {
                runCatching { onUpdatePack(senderId, packet) }
                    .onFailure { Log.w(TAG, "update pack failed: ${it.message}") }
            }

            is GroupWire.Packet.UpdateWant -> backgroundScope.launch {
                runCatching { onUpdateWant(senderId, packet) }
                    .onFailure { Log.w(TAG, "update want failed: ${it.message}") }
            }

            is GroupWire.Packet.UpdateNone -> backgroundScope.launch {
                runCatching { onUpdateNone(senderId, packet) }
                    .onFailure { Log.w(TAG, "update none failed: ${it.message}") }
            }

            // «Проверить новую версию»: узел спрашивает, есть ли у нас что-то
            // новее его версии; сид ответит одним `upk` ему лично.
            is GroupWire.Packet.UpdateAsk -> backgroundScope.launch {
                runCatching { onUpdateAsk(senderId, packet) }
                    .onFailure { Log.w(TAG, "update ask failed: ${it.message}") }
            }

            // Раздача пакетов функций роем: объявление, просьба, отказ и
            // вопрос — в фоне; сами zip идут файловой машиной (`packseed`).
            is GroupWire.Packet.FeaturePackHave -> backgroundScope.launch {
                runCatching { onFeaturePackHave(senderId, packet) }
                    .onFailure { Log.w(TAG, "feature pack have failed: ${it.message}") }
            }

            is GroupWire.Packet.FeaturePackWant -> backgroundScope.launch {
                runCatching { onFeaturePackWant(senderId, packet) }
                    .onFailure { Log.w(TAG, "feature pack want failed: ${it.message}") }
            }

            is GroupWire.Packet.FeaturePackNone -> backgroundScope.launch {
                runCatching { onFeaturePackNone(senderId, packet) }
                    .onFailure { Log.w(TAG, "feature pack none failed: ${it.message}") }
            }

            is GroupWire.Packet.FeaturePackAsk -> backgroundScope.launch {
                runCatching { onFeaturePackAsk(senderId, packet) }
                    .onFailure { Log.w(TAG, "feature pack ask failed: ${it.message}") }
            }

            // Раунд 133: дифф-патч обновления — объявление и просьба, в фоне;
            // сам патч идёт файловой машиной (кусочки в `apkseed`), не здесь.
            is GroupWire.Packet.UpdatePatchPack -> backgroundScope.launch {
                runCatching { onUpdatePatchPack(senderId, packet) }
                    .onFailure { Log.w(TAG, "update patch pack failed: ${it.message}") }
            }

            is GroupWire.Packet.UpdatePatchWant -> backgroundScope.launch {
                runCatching { onUpdatePatchWant(senderId, packet) }
                    .onFailure { Log.w(TAG, "update patch want failed: ${it.message}") }
            }

            // Счётчики через владельца (этап 3): сводку считает и применяет
            // PostCounterRepository; сеть - в фоне, приём пакетов не ждёт.
            is GroupWire.Packet.CountersRequest -> backgroundScope.launch {
                runCatching { onCountersRequest(senderId, packet) }
                    .onFailure { Log.w(TAG, "counters serve failed: ${it.message}") }
                // Вдогонку сводке - число комментариев тех же постов (этап 4).
                runCatching { serveCommentCounts(senderId, packet) }
                    .onFailure { Log.w(TAG, "comment counts serve failed: ${it.message}") }
            }

            is GroupWire.Packet.Counters -> backgroundScope.launch {
                runCatching { onCounters(senderId, packet) }
                    .onFailure { Log.w(TAG, "counters apply failed: ${it.message}") }
            }

            // Комментарии большого канала (этап 4): просьба к сборщику, опись
            // ветки и число комментариев - всё в фоне, приём пакетов не ждёт.
            is GroupWire.Packet.CommentsRequest -> backgroundScope.launch {
                runCatching { serveComments(senderId, packet) }
                    .onFailure { Log.w(TAG, "comments serve failed: ${it.message}") }
            }

            is GroupWire.Packet.CommentIds -> backgroundScope.launch {
                runCatching { applyCommentIds(senderId, packet) }
                    .onFailure { Log.w(TAG, "comment ids failed: ${it.message}") }
            }

            is GroupWire.Packet.CommentCounts -> backgroundScope.launch {
                runCatching { applyCommentCounts(senderId, packet) }
                    .onFailure { Log.w(TAG, "comment counts failed: ${it.message}") }
            }

            is GroupWire.Packet.Peers -> {
                // Выборку соседей и число подписчиков принимаем только от
                // владельца: она заменяет полный список на большом канале.
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.ownerId != senderId) return
                if (groupDao.getMember(packet.groupId, me) == null) return
                val now = clock()
                for (nodeId in packet.nodeIds) {
                    if (nodeId == me || groupDao.getMember(packet.groupId, nodeId) != null) continue
                    groupDao.insertMember(
                        GroupMemberEntity(
                            groupId = packet.groupId,
                            nodeId = nodeId,
                            displayName = "",
                            role = GroupRole.MEMBER,
                            joinedAtMs = now,
                        )
                    )
                }
                // Число подписчиков - от владельца: локальная таблица на большом
                // канале заведомо неполная.
                if (packet.memberCount > 0) groupDao.updateMemberCount(packet.groupId, packet.memberCount)
                Log.i(TAG, "peers applied group=${group.id} count=${packet.memberCount} sample=${packet.nodeIds.size}")
            }

            is GroupWire.Packet.PostKeysRequest -> {
                // Отвечают владелец и администраторы: у них есть что
                // предъявить. В канале обычный участник постов не подписывает;
                // в большой группе (этап 5) просьба называет автора - он
                // отвечает своим ключом сам, а владелец и администраторы -
                // своими и его, если он им предъявлялся.
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft) return
                val swarmGroup = !group.isChannel && groupSwarm(group)
                if (!group.isChannel && !swarmGroup) return
                val member = groupDao.getMember(packet.groupId, me) ?: return
                val requester = groupDao.getMember(packet.groupId, senderId) ?: return
                if (!GroupAuthority.isActiveParticipant(
                        group.ownerId, me, member.role, member.isBanned,
                    ) || !GroupAuthority.isActiveParticipant(
                        group.ownerId, senderId, requester.role, requester.isBanned,
                    )) return
                if (packet.nodeId == me) {
                    val mine = myPostKey() ?: return
                    val targets = activeGroupPeerTargets(groupDao, group.id, me, listOf(senderId)).orEmpty()
                    if (targets.isNotEmpty()) delivery.deliver(group.id, GroupWire.buildPostKeys(group.id, listOf(me to mine)), targets)
                    return
                }
                if (!GroupAuthority.isActiveOwnerOrAdmin(group.ownerId, me, member.role, member.isBanned)) return
                sendPostKeys(group, senderId, packet.nodeId)
            }

            is GroupWire.Packet.ManifestsRequest -> {
                // Сосед добирает пропущенные сообщения темы большой группы
                // (этап 5): отвечаю в фоне, с паузами между пакетами.
                backgroundScope.launch {
                    runCatching { serveGroupMessages(senderId, packet) }
                        .onFailure { Log.w(TAG, "group messages serve failed: ${it.message}") }
                }
            }

            is GroupWire.Packet.TopicCreated -> topicIngress.create(me, senderId, packet)

            is GroupWire.Packet.TopicUpdated -> topicIngress.update(me, senderId, packet)

            is GroupWire.Packet.JoinRequest -> {
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft) return
                val mine = groupDao.getMember(packet.groupId, me) ?: return
                if (!GroupAuthority.canInvite(
                        group.ownerId, me, mine.role, mine.permissions, 0L, mine.isBanned,
                    )) return
                val existing = groupDao.getJoinRequest(packet.groupId, senderId)
                val rejoin = GroupMembershipTransitions.inspectJoinRequest(
                    groupDao, packet.groupId, senderId, existing, packet.requestedAtMs,
                )
                if (rejoin.ignore) return
                val priorMember = rejoin.priorMember
                val banned = priorMember?.isBanned == true
                if (banned) {
                    Log.i(TAG, "join request dropped: node is banned, node=$senderId")
                    return
                }

                // Ссылку проверяем по СВОЕЙ базе: только у владельца есть её запись.
                val invite = if (packet.slug.isNotBlank()) {
                    groupDao.getInviteBySlug(packet.slug)
                } else {
                    null
                }
                val admitAtOnce = invite != null &&
                    invite.groupId == packet.groupId &&
                    !invite.revoked &&
                    !invite.requestApproval &&
                    (invite.expiresAtMs == null || invite.expiresAtMs > clock()) &&
                    (invite.maxUses <= 0 || invite.useCount < invite.maxUses)

                if (admitAtOnce) {
                    admitMember(group, senderId, packet.displayName, packet.slug)
                    GroupMembershipTransitions.recordAutomaticApproval(
                        groupDao, packet.groupId, senderId, existing != null, clock(), me,
                    )
                } else {
                    if (rejoin.staleApprovedMember) {
                        GroupMembershipTransitions.removeStaleMemberForReentry(
                            groupDao, packet.groupId, senderId,
                        ) { publishRoster(packet.groupId) }
                    }
                    groupDao.insertJoinRequest(
                        GroupJoinRequestEntity(
                            groupId = packet.groupId,
                            nodeId = senderId,
                            displayName = packet.displayName,
                            note = packet.note,
                            requestedAtMs = if (packet.requestedAtMs > 0L) packet.requestedAtMs else clock(),
                        )
                    )
                    Log.i(TAG, "join request queued group=${packet.groupId} node=$senderId")
                    GroupMembershipTransitions.sendJoinInfo(groupDao, group, senderId) { envelope ->
                        delivery.deliver(packet.groupId, envelope, listOf(senderId))
                    }
                }
            }

            is GroupWire.Packet.JoinStatusQuery -> {
                // Отвечаем только самому абоненту и только если сами решали заявку.
                if (packet.requesterId != senderId) return
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft) return
                val mine = groupDao.getMember(packet.groupId, me) ?: return
                if (!GroupAuthority.canInvite(
                        group.ownerId, me, mine.role, mine.permissions, 0L, mine.isBanned,
                    )) return
                val decided = groupDao.getJoinRequest(packet.groupId, senderId)
                    ?.takeIf { it.status == "APPROVED" || it.status == "REJECTED" } ?: return
                runCatching {
                    delivery.deliver(
                        packet.groupId,
                        GroupWire.buildJoinDecision(packet.groupId, senderId, decided.status == "APPROVED"),
                        listOf(senderId),
                    )
                }
            }

            // Карточка группы для «Моих заявок»: правила - в GroupJoinRequests.
            is GroupWire.Packet.JoinInfo -> joinRequests.handleJoinInfo(senderId, packet)

            is GroupWire.Packet.JoinDecision -> {
                if (packet.nodeId != me) {
                    // Чужая заявка: решение разносим по рою, свою копию заявки обновляем.
                    handleForeignDecision(packet, senderId)
                    return
                }
                // The saved addressee list is only routing state. Recheck the
                // sender against the current owner ID/admin mask so a demoted
                // or banned former inviter cannot approve an old request.
                val group = groupDao.getGroupById(packet.groupId)
                if (group == null) {
                    requestJoinStatus(packet.groupId)
                    return
                }
                val sender = groupDao.getMember(packet.groupId, senderId)
                val currentlyAuthorized = GroupAuthority.canManageInvites(
                    groupOwnerId = group.ownerId,
                    actorId = senderId,
                    actorRole = sender?.role,
                    adminMask = sender?.permissions ?: 0L,
                    isBanned = sender?.isBanned == true,
                )
                if (!currentlyAuthorized || !isAddresseeOfMyRequest(packet.groupId, senderId)) {
                    requestJoinStatus(packet.groupId)
                    return
                }
                // Current authority and original request recipient both match:
                // now persist the decision and, on approval, restore membership.
                joinRequests.acceptMyDecision(packet.groupId, senderId, packet.approved)
                if (packet.approved) {
                    groupDao.updateJoinRequestStatus(packet.groupId, me, "APPROVED", clock(), senderId)
                    if (groupDao.getMember(packet.groupId, me) == null) {
                        groupDao.insertMember(
                            GroupMemberEntity(
                                groupId = packet.groupId,
                                nodeId = me,
                                displayName = myDisplayName(),
                                role = GroupRole.MEMBER,
                                joinedAtMs = clock(),
                            )
                        )
                        groupDao.clearLeft(packet.groupId)
                        groupDao.bumpMemberCount(packet.groupId)
                        Log.i(TAG, "join approved into group=${group.id}")
                    }
                    // The decision may arrive before the roster or the roster
                    // may have been lost while this phone was offline. Ask the
                    // owner/admins after durable membership is present.
                    backgroundScope.launch { runCatching { requestRoster(packet.groupId) } }
                    drainPendingRosters(packet.groupId, me)
                } else {
                    groupDao.updateJoinRequestStatus(
                        packet.groupId, me, "REJECTED", clock(), senderId,
                    )
                }
            }

            is GroupWire.Packet.Pin -> {
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft) return
                val localMember = groupDao.getMember(packet.groupId, me) ?: return
                if (!GroupAuthority.isActiveParticipant(
                        group.ownerId, me, localMember.role, localMember.isBanned,
                    )) return
                val sender = groupDao.getMember(packet.groupId, senderId)
                if (!GroupAuthority.canPinMessages(
                        group.ownerId, senderId, sender?.role, sender?.permissions ?: 0L, sender?.isBanned == true,
                    )) {
                    Log.w(TAG, "unauthorized group pin ignored group=${packet.groupId} sender=$senderId")
                    return
                }
                val message = messageDao.getMessageById(packet.messageId) ?: return
                if (message.chatId != packet.groupId || message.topicId.orEmpty() != packet.topicId) {
                    Log.w(TAG, "group pin target mismatch ignored group=${packet.groupId}")
                    return
                }
                if (packet.pinned && group.isChannel &&
                    messageDao.firstTextMessageIdInTopic(packet.groupId, packet.topicId) == packet.messageId
                ) {
                    Log.w(TAG, "channel post pin ignored in discussion group=${packet.groupId}")
                    return
                }
                val result = messageDao.updatePinnedWithinTopicLimit(
                    chatId = packet.groupId,
                    topicId = packet.topicId,
                    messageId = packet.messageId,
                    pinned = packet.pinned,
                    atMs = if (packet.pinned) clock() else null,
                    by = if (packet.pinned) senderId else null,
                )
                when (result) {
                    MessagePinMutation.LIMIT_REACHED ->
                        Log.w(TAG, "group pin limit exceeded group=${packet.groupId} topic=${packet.topicId}")
                    MessagePinMutation.SCOPE_CONFLICT ->
                        Log.w(TAG, "group pin scope conflict ignored group=${packet.groupId} message=${packet.messageId}")
                    else -> Unit
                }
            }

            is GroupWire.Packet.GroupInfoRequest ->
                infoResync.respondGroupInfoRequest(packet.groupId, senderId, me)
            is GroupWire.Packet.RosterRequest -> {
                // Отвечают текущий владелец и активные администраторы: у них состав полный.
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft) return
                val member = groupDao.getMember(packet.groupId, me) ?: return
                val requester = groupDao.getMember(packet.groupId, senderId) ?: return
                if (!GroupAuthority.isActiveParticipant(
                        group.ownerId, senderId, requester.role, requester.isBanned,
                    ) || !GroupAuthority.isActiveOwnerOrAdmin(
                        group.ownerId, me, member.role, member.isBanned,
                    )) return
                publishRoster(packet.groupId, newcomer = senderId)
                Log.i(TAG, "roster resent group=${packet.groupId} to=$senderId")
            }

            is GroupWire.Packet.GroupDeleted -> {
                // Стираем копию, только если пакет прислал текущий владелец;
                // заблокированная owner identity не выполняет операций.
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.ownerId != senderId || groupDao.getMember(group.id, senderId)?.isBanned == true) return
                deleteGroupLocally(packet.groupId)
            }

            is GroupWire.Packet.GroupInfo -> {
                val current = groupDao.getGroupById(packet.groupId)
                if (applyDelegatedGroupProfile(groupDao, packet, senderId, current, ::effectiveMemberMask)) return
                val currentGroup = current
                if (currentGroup == null) {
                    // Группы ещё нет - вставляем. Конфликта нет, каскада нет.
                    groupDao.insertGroup(
                        GroupEntity(
                            id = packet.groupId,
                            title = packet.title.ifBlank { "Группа" },
                            about = packet.about,
                            ownerId = packet.ownerId,
                            isPublic = packet.isPublic,
                            topicsEnabled = packet.topicsEnabled,
                            isChannel = packet.isChannel,
                            createdAtMs = clock(),
                            memberCount = 1,
                            inviteSlug = packet.inviteSlug,
                        )
                    )
                } else {
                    // Группа уже есть - ТОЛЬКО UPDATE: перезапись строки стёрла бы
                    // участников и темы каскадом по внешнему ключу.
                    groupDao.updateGroupFromOwner(
                        groupId = packet.groupId,
                        title = packet.title.ifBlank { currentGroup.title },
                        about = packet.about,
                        inviteSlug = packet.inviteSlug,
                        isPublic = packet.isPublic,
                        topicsEnabled = packet.topicsEnabled,
                    )
                }
                // A delayed owner card is not a rejoin authorization. An
                // explicit approved JoinDecision clears left-state and restores
                // membership; until then keep this retained conversation left.
                if (current?.isLeft == true) return
                // Карточка и roster могут прийти в любом порядке. Если info
                // пришёл первым, сразу создаём собственную строку участника;
                // если группа уже была в базе, но строка была потеряна,
                // восстанавливаем её тем же безопасным UPDATE-путём.
                if (groupDao.getMember(packet.groupId, me) == null) {
                    groupDao.insertMember(
                        GroupMemberEntity(
                            groupId = packet.groupId,
                            nodeId = me,
                            displayName = myDisplayName(),
                            role = if (me == packet.ownerId) GroupRole.OWNER else GroupRole.MEMBER,
                            joinedAtMs = clock(),
                        )
                    )
                    groupDao.bumpMemberCount(packet.groupId)
                }
                // Применяем roster, который обогнал карточку, теперь когда
                // локальная группа и членство уже известны.
                drainPendingRosters(packet.groupId, me)
                // Запрашиваем после применения info: отдельный пакет настройки
                // мог обогнать карточку группы на другом транспорте. Заодно
                // забираем актуальный roster, если вступление было пропущено.
                if (senderId == packet.ownerId && senderId != me) {
                    backgroundScope.launch {
                        runCatching { delivery.deliver(packet.groupId, GroupWire.buildQuietHoursRequest(packet.groupId), listOf(senderId)) }
                        runCatching { delivery.deliver(packet.groupId, GroupWire.buildMemberListVisibilityRequest(packet.groupId), listOf(senderId)) }
                        runCatching { requestWallpaper(packet.groupId) }
                        runCatching { requestRoster(packet.groupId) }
                    }
                }
                Log.i(TAG, "group info applied group=${packet.groupId} title=${packet.title}")
            }

            is GroupWire.Packet.MemberLeft ->
                GroupMembershipTransitions.applyMemberLeft(groupDao, senderId, packet)

            is GroupWire.Packet.Kick -> {
                if (!applyIncomingGroupKick(groupDao, senderId, packet, me)) return
                if (packet.nodeId == me) {
                    Log.i(TAG, "kicked from group=${packet.groupId} by=$senderId")
                } else {
                    Log.i(TAG, "member block applied group=${packet.groupId} node=${packet.nodeId} by=$senderId")
                }
            }
            is GroupWire.Packet.BlockMutation -> applyIncomingGroupBlockMutation(groupDao, senderId, packet, me)

            is GroupWire.Packet.MemberRestrict -> {
                if (!applyIncomingGroupRestriction(groupDao, senderId, packet, me)) return
                Log.i(TAG, "member restrict applied group=${packet.groupId} node=${packet.nodeId} by=$senderId")
            }

            // ── р250: ответы, опросы и медленный режим ──
            is GroupWire.Packet.Reply -> groupReplies.receive(senderId, packet)

            is GroupWire.Packet.Poll -> handlePoll(senderId, packet)

            is GroupWire.Packet.PollVote -> handlePollVote(senderId, packet)

            is GroupWire.Packet.PollClose -> handlePollClose(senderId, packet)

            is GroupWire.Packet.WallpaperRequest -> {
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft) return
                val actor = groupDao.getMember(group.id, me) ?: return
                if (!GroupAuthority.canChangeInfo(
                        group.ownerId, me, actor.role, actor.permissions, effectiveMemberMask(group), actor.isBanned,
                    )) return
                val requester = groupDao.getMember(group.id, senderId) ?: return
                if (!GroupAuthority.isActiveParticipant(
                        group.ownerId, senderId, requester.role, requester.isBanned,
                    )) return
                val key = "${group.id}/$senderId"
                val now = clock()
                if (now - (wallpaperRequests[key] ?: 0) < 30_000) return
                if (wallpaperRequests.size > 1024) wallpaperRequests.entries.removeAll { now - it.value > 60_000 }
                if (wallpaperRequests.size >= 1024) wallpaperRequests.keys.firstOrNull()?.let { wallpaperRequests.remove(it) }
                wallpaperRequests[key] = now
                sendWallpaper(group, senderId)
            }
            is GroupWire.Packet.Wallpaper -> {
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft) return
                val mine = groupDao.getMember(group.id, me) ?: return
                if (!GroupAuthority.isActiveParticipant(
                        group.ownerId, me, mine.role, mine.isBanned,
                    ) || packet.revision <= group.wallpaperRevision) return
                val actor = groupDao.getMember(group.id, senderId)
                if (!GroupWallpaper.canChange(
                        group.ownerId, senderId, actor?.role, actor?.permissions ?: 0L, actor?.isBanned == true,
                    )) return
                val value = wallpaperParts.receive(group.id, senderId, packet.revision, packet.index,
                    packet.total, packet.data, clock()) ?: return
                groupDao.setWallpaper(group.id, value, packet.revision)
            }

            is GroupWire.Packet.MemberListVisibilityRequest -> {
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft || group.ownerId != me) return
                val local = groupDao.getMember(group.id, me) ?: return
                if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned)) return
                val member = groupDao.getMember(group.id, senderId) ?: return
                if (!GroupAuthority.isActiveParticipant(group.ownerId, senderId, member.role, member.isBanned)) return
                delivery.deliver(group.id, GroupWire.buildMemberListVisibility(group.id, group.memberListVisible), listOf(senderId))
            }
            is GroupWire.Packet.MemberListVisibility -> {
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft) return
                val local = groupDao.getMember(group.id, me) ?: return
                if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned)) return
                val actor = groupDao.getMember(group.id, senderId)
                if (!GroupAuthority.canChangeInfo(
                        group.ownerId, senderId, actor?.role, actor?.permissions ?: 0L,
                        effectiveMemberMask(group), actor?.isBanned == true,
                    )) return
                groupDao.setMemberListVisible(group.id, packet.visible)
            }

            is GroupWire.Packet.QuietHoursRequest -> {
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft || group.ownerId != me) return
                val local = groupDao.getMember(group.id, me) ?: return
                if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned)) return
                val member = groupDao.getMember(group.id, senderId) ?: return
                if (!GroupAuthority.isActiveParticipant(group.ownerId, senderId, member.role, member.isBanned)) return
                delivery.deliver(group.id, GroupWire.buildQuietHours(group.id, group.quietHours), listOf(senderId))
            }

            is GroupWire.Packet.QuietHours -> {
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft) return
                val local = groupDao.getMember(packet.groupId, me) ?: return
                if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned)) return
                val sender = groupDao.getMember(packet.groupId, senderId)
                if (!GroupAuthority.canChangeInfo(
                        group.ownerId, senderId, sender?.role, sender?.permissions ?: 0L,
                        effectiveMemberMask(group), sender?.isBanned == true,
                    )) return
                groupDao.setQuietHours(packet.groupId, packet.schedule)
            }

            is GroupWire.Packet.SlowMode -> handleSlowMode(senderId, packet)
            is GroupWire.Packet.SosSettings -> handleSosSettings(senderId, packet)
            is GroupWire.Packet.SosText -> handleSosText(senderId, packet)

            is GroupWire.Packet.OwnerClaim -> handleOwnerClaim(senderId, packet)

            is GroupWire.Packet.Directory -> handleDirectory(packet, senderId)

            is GroupWire.Packet.Nick -> handleNick(packet, senderId)

            is GroupWire.Packet.WhoIs -> {
                // У собеседника вместо нашего имени набор букв и цифр.
                // Отвечаем адресно и сразу, не дожидаясь роевой рассылки.
                sendMyIdentityTo(senderId)
                Log.i(TAG, "whois answered to=$senderId")
            }

            is GroupWire.Packet.Avatar -> handleAvatar(packet, senderId)
            is GroupWire.Packet.Birthday -> applyAuthenticatedBirthday(packet, senderId, myId(), onPeerBirthday)
            is GroupWire.Packet.EmojiStatus -> handleEmojiStatus(packet, senderId)

            is GroupWire.Packet.Capabilities -> {
                // Только о себе: чужое объявление от третьего лица - подделка
                // или пересылка, ни то ни другое в рейтинг не идёт.
                if (packet.nodeId != senderId || senderId == me) return
                runCatching { onPeerCapabilities(senderId, packet.offeredBytes) }
                    .onFailure { Log.w(TAG, "capabilities apply failed: ${it.message}") }
                Log.i(TAG, "capabilities from=${senderId.takeLast(8)} offered=${packet.offeredBytes}")
            }

            is GroupWire.Packet.TopicsRequest -> {
                answerTopicsRequest(groupDao, infoResync, packet, senderId, me, ::effectiveMemberMask)
            }

            is GroupWire.Packet.Topics -> topicIngress.apply(me, senderId, packet)

            is GroupWire.Packet.Roster -> applyRoster(senderId, packet, me)

            is GroupWire.Packet.Typing -> {
                // Эфемерный индикатор не должен оживлять заблокированного или
                // вышедшего участника и не опирается на заявленный OWNER role.
                if (senderId == me) return
                val group = groupDao.getGroupById(packet.groupId) ?: return
                if (group.isLeft) return
                val local = groupDao.getMember(packet.groupId, me) ?: return
                if (!GroupAuthority.isActiveParticipant(group.ownerId, me, local.role, local.isBanned)) return
                val sender = groupDao.getMember(packet.groupId, senderId)
                if (!GroupAuthority.isActiveParticipant(
                        group.ownerId, senderId, sender?.role, sender?.isBanned == true,
                    )) return
                com.vladimir.messenger.data.typing.TypingPeer.groupTyping(
                    packet.groupId,
                    packet.topicId,
                    senderId,
                    packet.typing,
                )
            }
        }
    }

    // ── Закрепы ───────────────────────────────────────────────────────────────

    // ── р249: архив и «без звука» ──────────────────────────────────────────

    /**
     * Убрать группу или канал в архив (или вернуть). История и состав целы:
     * архив - это только про место разговора в списке. Решение личное, поэтому
     * участникам оно не рассылается, а уезжает только на второе устройство
     * этой же личности.
     */
    suspend fun setGroupArchived(groupId: String, archived: Boolean) {
        if (groupDao.getGroupById(groupId) == null) return
        groupDao.setArchived(groupId, archived)
        com.vladimir.messenger.data.mirror.MirrorHub.publishChatFlags(
            kind = com.vladimir.messenger.data.repository.ChatRepository.CHAT_FLAG_GROUP,
            itemId = groupId,
            archived = archived,
            mutedUntilMs = mutedUntilMsOf(groupId),
        )
    }

    /** Отключить уведомления группы или канала до указанного срока. */
    suspend fun setGroupMutedUntil(groupId: String, requestedUntilMs: Long) {
        val group = groupDao.getGroupById(groupId) ?: return
        val until = when {
            requestedUntilMs == com.vladimir.messenger.data.repository.ChatRepository.MUTED_FOREVER_MS ->
                com.vladimir.messenger.data.repository.ChatRepository.MUTED_FOREVER_MS
            requestedUntilMs > System.currentTimeMillis() -> requestedUntilMs
            else -> 0L
        }
        groupDao.setMutedUntil(groupId, until)
        com.vladimir.messenger.data.mirror.MirrorHub.publishChatFlags(
            kind = com.vladimir.messenger.data.repository.ChatRepository.CHAT_FLAG_GROUP,
            itemId = groupId,
            archived = group.archived,
            mutedUntilMs = until,
        )
    }

    /** Совместимый переключатель для старых мест вызова: выключить навсегда. */
    suspend fun setGroupMuted(groupId: String, muted: Boolean) =
        setGroupMutedUntil(
            groupId,
            if (muted) com.vladimir.messenger.data.repository.ChatRepository.MUTED_FOREVER_MS else 0L,
        )

    /** Уведомления группы выключены прямо сейчас (срок в базе ещё не истёк). */
    suspend fun isGroupMuted(groupId: String): Boolean =
        runCatching { groupDao.countMuted(groupId, System.currentTimeMillis()) > 0 }
            .getOrDefault(false)

    /** Текущий срок «без звука» (для кадра зеркала). */
    private suspend fun mutedUntilMsOf(groupId: String): Long =
        runCatching {
            val group = groupDao.getGroupById(groupId)
            if (group != null && group.mutedUntilMs > System.currentTimeMillis()) group.mutedUntilMs else 0L
        }.getOrDefault(0L)

    /**
     * р249: архив/звук изменились на партнёрском устройстве - привести свою
     * базу к тому же виду. Идентификатор группы один на всех устройствах,
     * поэтому ключ кадра - сам этот идентификатор.
     */
    suspend fun applyMirrorChatFlags(groupId: String, archived: Boolean, mutedUntilMs: Long) {
        if (groupDao.getGroupById(groupId) == null) return
        groupDao.setArchived(groupId, archived)
        groupDao.setMutedUntil(groupId, mutedUntilMs)
        Log.i(TAG, "mirror group flags: $groupId архив=$archived звук до $mutedUntilMs")
    }

    /**
     * Закрепить или открепить сообщение. Право есть только у владельца и у
     * администратора, которому явно выдали PIN_MESSAGES.
     */
    suspend fun setPinned(
        groupId: String,
        messageId: String,
        pinned: Boolean,
    ): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, member.role, member.isBanned)) {
            return Result.failure(SecurityException("Вы заблокированы в этой группе"))
        }
        if (!GroupAuthority.canPinMessages(group.ownerId, me, member.role, member.permissions, member.isBanned)) {
            return Result.failure(SecurityException("Закреплять сообщения могут только администраторы с таким правом"))
        }
        val message = messageDao.getMessageById(messageId)
            ?: return Result.failure(IllegalStateException("Сообщение не найдено"))
        if (message.chatId != groupId) {
            return Result.failure(IllegalArgumentException("Сообщение из другой группы"))
        }
        val topicId = message.topicId.orEmpty()
        if (pinned && group.isChannel &&
            messageDao.firstTextMessageIdInTopic(groupId, topicId) == messageId
        ) {
            return Result.failure(
                IllegalStateException("Закрепите публикацию в ленте канала; в обсуждении закрепляются комментарии"),
            )
        }
        val result = messageDao.updatePinnedWithinTopicLimit(
            chatId = groupId,
            topicId = topicId,
            messageId = messageId,
            pinned = pinned,
            atMs = if (pinned) clock() else null,
            by = if (pinned) me else null,
        )
        when (result) {
            MessagePinMutation.LIMIT_REACHED ->
                return Result.failure(IllegalStateException(MessagePinPolicy.LIMIT_REACHED_MESSAGE))
            MessagePinMutation.SCOPE_CONFLICT ->
                return Result.failure(IllegalStateException(MessagePinPolicy.SCOPE_CONFLICT_MESSAGE))
            MessagePinMutation.NOT_FOUND ->
                return Result.failure(IllegalStateException("Сообщение уже недоступно в этой теме"))
            MessagePinMutation.UNCHANGED -> return Result.success(Unit)
            MessagePinMutation.UPDATED -> Unit
        }
        broadcast(groupId, GroupWire.buildPin(groupId, topicId, messageId, pinned), excludeSelf = true)
        return Result.success(Unit)
    }

    /**
     * Раунд 144: непрочитанные темы ДО сброса - лента прыгает на первое
     * непрочитанное сообщение при входе (вызывается из VM до markRead).
     */
    suspend fun peekTopicUnread(topicId: String): Int =
        groupDao.getTopicById(topicId)?.unreadCount ?: 0

    /**
     * Тема прочитана.
     *
     * Счётчик непрочитанных только рос: markTopicRead и markGroupRead в DAO
     * были, но их никто не вызывал, поэтому цифры на группе висели даже после
     * чтения. Теперь экран ленты вызывает этот метод при каждом обновлении -
     * и при входе в тему, и когда новое сообщение приходит на открытом экране.
     */
    suspend fun markRead(groupId: String, topicId: String?) {
        if (groupId.isBlank()) return
        // ВАЖНО: писать в базу только когда есть что менять.
        //
        // Экран темы вызывает этот метод на каждом обновлении ленты, а лента
        // темы и список тем живут в одной таблице group_topics. Без этой
        // проверки получался замкнутый круг: сброс непрочитанных писал в
        // таблицу, поток тем перезапускал ленту, лента снова звала сброс - и
        // так без конца, пока приложение не зависало.
        val hadTopicUnread = if (!topicId.isNullOrBlank()) notificationReads.topic(groupId, topicId) ?: false else false
        val group = groupDao.getGroupById(groupId) ?: return
        val unread = groupDao.sumTopicUnread(groupId)
        val hadGroupUnread = group.unreadCount != unread
        if (hadGroupUnread) {
            groupDao.setGroupUnread(groupId, unread)
        }
        // р228: второе устройство той же личности снимает непрочитанное
        // вместе с нами - бейджи не расходятся. Кадр шлём ТОЛЬКО когда было
        // что снимать: экран темы зовёт этот метод на каждом обновлении
        // ленты, и безусловная отправка превратилась бы в поток кадров.
        if (hadTopicUnread || hadGroupUnread) {
            com.vladimir.messenger.data.mirror.MirrorHub.publishReadSync(
                peerId = "", groupId = groupId, topicId = topicId.orEmpty(),
            )
        }
    }

    /** Закреплённые сообщения конкретной темы (а не всей группы). */
    fun observePinned(groupId: String, topicId: String): Flow<List<MessageEntity>> =
        messageDao.observePinnedMessages(groupId, topicId)

    /** Лента сообщений конкретной темы. */
    fun observeTopicMessages(groupId: String, topicId: String): Flow<List<MessageEntity>> =
        messageDao.observeTopicMessages(groupId, topicId)

    // ── Заявки на вступление: правила живут в GroupJoinRequests ──────────────

    fun observeJoinRequests(groupId: String): Flow<List<JoinRequestSummary>> =
        joinRequests.observeJoinRequests(groupId)

    /** Шаг 1 для частного вступления: заявка уходит администраторам группы. */
    suspend fun sendJoinRequest(groupId: String, note: String): Result<Unit> =
        joinRequests.sendJoinRequest(groupId, note)

    suspend fun decideJoinRequest(
        groupId: String,
        nodeId: String,
        approve: Boolean,
    ): Result<Unit> = joinRequests.decideJoinRequest(groupId, nodeId, approve)

    // ── Ссылки-приглашения и QR ───────────────────────────────────────────────

    fun observeInvites(groupId: String): Flow<List<InviteSummary>> =
        groupDao.observeInvites(groupId).transform { list ->
            val group = groupDao.getGroupById(groupId)
            val plain = list.map { toInviteSummary(it, group?.ownerId, group?.isChannel == true, group?.title) }
            // Список - сразу, с основными ссылками; короткие ссылки для
            // пересылки - вторым заходом: за ними нужен сервис, и без сети
            // экран не должен ждать таймаута.
            emit(plain)
            val shortened = plain.map { it.copy(shareLink = shareLinkFor(it.link)) }
            if (shortened != plain) emit(shortened)
        }.flowOn(Dispatchers.IO)

    /**
     * Ссылка-приглашение. Кроме slug несёт id группы и адрес владельца — иначе
     * вступающий телефон не знает, у кого её запрашивать.
     */
    private fun toInviteSummary(
        i: GroupInviteEntity,
        ownerId: String? = null,
        isChannel: Boolean = false,
        title: String? = null,
    ) = InviteSummary(
        slug = i.slug,
        groupId = i.groupId,
        link = GroupInviteLinks.build(
            slug = i.slug,
            groupId = i.groupId,
            ownerId = ownerId,
            isChannel = isChannel,
            requestApproval = i.requestApproval,
            title = title,
        ),
        createdAtMs = i.createdAtMs,
        expiresAtMs = i.expiresAtMs,
        maxUses = i.maxUses,
        useCount = i.useCount,
        revoked = i.revoked,
        requestApproval = i.requestApproval,
    )

    suspend fun createInvite(
        groupId: String,
        expiresAtMs: Long? = null,
        maxUses: Int = 0,
        requestApproval: Boolean? = null,
    ): Result<InviteSummary> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        val mask = effectiveMemberMask(group)
        if (!GroupAuthority.canInvite(group.ownerId, me, member.role, member.permissions, mask, member.isBanned)) {
            return Result.failure(SecurityException("Нет права приглашать участников"))
        }
        val slug = GroupInviteLinks.newSlug()
        val entity = GroupInviteEntity(
            slug = slug,
            groupId = groupId,
            createdBy = me,
            createdAtMs = clock(),
            expiresAtMs = expiresAtMs,
            maxUses = maxUses.coerceAtLeast(0),
            // По умолчанию частная группа требует одобрения даже по ссылке.
            requestApproval = requestApproval ?: !group.isPublic,
        )
        groupDao.insertInvite(entity)
        return Result.success(toInviteSummary(entity, group.ownerId, group.isChannel, group.title))
    }

    suspend fun revokeInvite(groupId: String, slug: String): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        // Управление ссылками - только текущий владелец или администратор с
        // правом приглашать. Маска OWNER не заменяет ownerId.
        if (!GroupAuthority.canManageInvites(group.ownerId, me, member.role, member.permissions, member.isBanned)) {
            return Result.failure(SecurityException("Ссылками управляют только администраторы"))
        }
        groupDao.revokeInvite(slug)
        return Result.success(Unit)
    }

    /**
     * Убрать ссылку из списка совсем. Отзыв только помечает её недействующей,
     * а владельцу нужно ещё и очистить список от мертвых строк.
     */
    suspend fun deleteInvite(groupId: String, slug: String): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.canManageInvites(group.ownerId, me, member.role, member.permissions, member.isBanned)) {
            return Result.failure(SecurityException("Ссылками управляют только администраторы"))
        }
        groupDao.deleteInvite(slug)
        return Result.success(Unit)
    }

    /**
     * Вступление по ссылке или QR — с ЛЮБОГО телефона.
     *
     * Пригласительная запись есть только в базе создателя группы, поэтому искать
     * её по slug на чужом телефоне бессмысленно: ссылка сама несёт id группы и
     * адрес владельца. Мы шлём владельцу заявку прямо по этим данным, а он уже
     * проверяет ссылку у себя и либо пускает сразу, либо показывает заявку в
     * админ-кабинете.
     *
     * Если приглашение всё-таки нашлось локально (владелец открыл собственную
     * ссылку на своём телефоне) — работаем по старому локальному пути.
     */
    suspend fun joinByLink(raw: String, note: String = ""): JoinOutcome {
        // Короткая ссылка /s/<код>: сначала спрашиваем сервис, куда она ведёт.
        val expanded = expandLink(raw)
            ?: return JoinOutcome.Failed(
                "Не удалось открыть короткую ссылку: нет связи с сервисом APU. Попробуйте позже."
            )
        val target = GroupInviteLinks.parseTarget(expanded)
            ?: return JoinOutcome.Failed("Это не ссылка-приглашение в группу")
        val me = myId() ?: return JoinOutcome.Failed("Идентичность узла ещё не готова")

        // Уже в группе — не шлём повторную заявку.
        val known = target.groupId?.let { groupDao.getGroupById(it) }
        if (known != null && !known.isLeft && groupDao.getMember(known.id, me) != null) {
            return JoinOutcome.Joined(known.id, known.title, known.isChannel)
        }

        // Своя ссылка на своём телефоне: приглашение лежит в локальной базе.
        if (groupDao.getInviteBySlug(target.slug) != null) return joinBySlug(target.slug, note)

        if (!target.isRoutable) {
            return JoinOutcome.Failed(
                "Ссылка старого образца: попросите владельца прислать её заново из раздела «Сообщества»"
            )
        }
        val groupId = target.groupId.orEmpty()
        val ownerId = target.ownerId.orEmpty()
        if (ownerId == me) return JoinOutcome.Failed("Это ваша группа")

        // Заявка лежит в очереди телефона: если владелец офлайн, помпа донесёт её позже.
        sendJoinRequestDurable(
            groupId = groupId,
            displayName = myDisplayName(),
            note = note.trim().take(MAX_NOTE_CHARS),
            slug = target.slug,
            recipients = listOf(ownerId),
            isChannel = target.isChannel,
            knownTitle = target.title.orEmpty(),
        )
        Log.i(TAG, "join request queued for owner group=$groupId")
        // Признаки берём из ссылки: своей базы с приглашением здесь нет, а
        // писать «заявка отправлена», когда владелец принимает сразу, - врать.
        return JoinOutcome.RequestSent(
            groupId = groupId,
            title = target.title.orEmpty(),
            isChannel = target.isChannel,
            needsApproval = target.needsApproval,
        )
    }

    /**
     * Вступление по slug, когда приглашение лежит в ЛОКАЛЬНОЙ базе — то есть на
     * телефоне владельца группы. С чужого телефона сюда попадать не должно:
     * там работает [joinByLink].
     */
    suspend fun joinBySlug(slug: String, note: String = ""): JoinOutcome {
        val me = myId() ?: return JoinOutcome.Failed("Идентичность узла ещё не готова")
        val invite = groupDao.getInviteBySlug(slug)
            ?: return JoinOutcome.Failed("Приглашение не найдено на этом телефоне")
        if (invite.revoked) return JoinOutcome.Failed("Приглашение отозвано")
        val expired = invite.expiresAtMs != null && invite.expiresAtMs <= clock()
        if (expired) return JoinOutcome.Failed("Приглашение истекло")
        if (invite.maxUses > 0 && invite.useCount >= invite.maxUses) {
            return JoinOutcome.Failed("Лимит вступлений по этой ссылке исчерпан")
        }
        val group = groupDao.getGroupById(invite.groupId)
            ?: return JoinOutcome.Failed("Группа не найдена")
        if (groupDao.getMember(group.id, me) != null) {
            return JoinOutcome.Joined(group.id, group.title, group.isChannel)
        }

        return if (invite.requestApproval) {
            groupDao.insertJoinRequest(
                GroupJoinRequestEntity(
                    groupId = group.id,
                    nodeId = me,
                    displayName = myDisplayName(),
                    note = note.trim().take(MAX_NOTE_CHARS),
                    requestedAtMs = clock(),
                )
            )
            sendJoinRequest(group.id, note)
            JoinOutcome.RequestSent(
                groupId = group.id,
                title = group.title,
                isChannel = group.isChannel,
                needsApproval = true,
            )
        } else {
            groupDao.insertMember(
                GroupMemberEntity(
                    groupId = group.id,
                    nodeId = me,
                    displayName = myDisplayName(),
                    role = GroupRole.MEMBER,
                    joinedAtMs = clock(),
                )
            )
            groupDao.registerInviteUse(slug)
            groupDao.refreshMemberCount(group.id)
            JoinOutcome.Joined(group.id, group.title, group.isChannel)
        }
    }

    // ── Участники: поиск, роли, права, баны ───────────────────────────────────

    fun observeMembers(groupId: String, includeBanned: Boolean = false): Flow<List<MemberSummary>> =
        (if (includeBanned) groupDao.observeModerationMembers(groupId) else groupDao.observeMembers(groupId))
            .map { list -> list.map { toMemberSummary(it) } }.flowOn(Dispatchers.IO)

    private suspend fun toMemberSummary(m: GroupMemberEntity) = MemberSummary(
        nodeId = m.nodeId,
        displayName = m.displayName,
        role = m.role,
        joinedAtMs = m.joinedAtMs,
        permissions = m.permissions,
        customTitle = m.customTitle,
        isBanned = m.isBanned,
        isMe = m.nodeId == myId(),
    )

    /** Поиск участников по имени или идентификатору узла. */
    suspend fun searchMembers(groupId: String, query: String, includeBanned: Boolean = false): List<MemberSummary> {
        val q = query.trim()
        val rows = when {
            q.isEmpty() && includeBanned -> groupDao.getModerationMembers(groupId)
            q.isEmpty() -> groupDao.getMembers(groupId)
            includeBanned -> groupDao.searchModerationMembers(groupId, q)
            else -> groupDao.searchMembers(groupId, q)
        }
        return rows.map { toMemberSummary(it) }
    }

    suspend fun setAdminRole(groupId: String, nodeId: String, admin: Boolean): Result<Unit> =
        changeAdmin(groupId, nodeId, promote = admin)

    suspend fun setAdminPermissions(groupId: String, nodeId: String, mask: Long): Result<Unit> =
        changeAdmin(groupId, nodeId, permissions = mask)

    suspend fun toggleAdminFlag(groupId: String, nodeId: String, flag: Long, enabled: Boolean): Result<Unit> =
        changeAdmin(groupId, nodeId, flag = flag, enabled = enabled)

    private suspend fun changeAdmin(groupId: String, nodeId: String, promote: Boolean? = null,
                                    permissions: Long? = null, flag: Long? = null, enabled: Boolean = false): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        if (!groupDao.editAdmin(groupId, me, nodeId, promote, permissions, flag, enabled)) {
            return Result.failure(SecurityException("Недостаточно прав или роль участника изменилась"))
        }
        publishRoster(groupId, adminsChanged = true, changedId = nodeId)
        return Result.success(Unit)
    }

    /** Разрешения для участников — общая политика группы. */
    suspend fun setMemberPermissions(groupId: String, mask: Long): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        val actor = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        // Смена разрешений участников — это изменение информации о группе,
        // поэтому требуется право CHANGE_INFO (владелец определяется по ownerId).
        if (!GroupAuthority.canChangeInfo(
                group.ownerId, me, actor.role, actor.permissions, 0L, actor.isBanned,
            )) {
            return Result.failure(SecurityException("Нет права менять разрешения группы"))
        }
        // Только точечный UPDATE. Перезапись строки группы (INSERT OR REPLACE)
        // удаляет её, а внешний ключ с ON DELETE CASCADE стирает участников,
        // темы, ссылки и заявки - именно так группа «теряла» темы и владельца.
        if (!groupDao.changeGroupMemberPermissions(groupId, me, mask)) {
            return Result.failure(SecurityException("Нет права менять разрешения группы"))
        }
        return Result.success(Unit)
    }

    suspend fun setMemberBlocked(groupId: String, nodeId: String, banned: Boolean): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val version = groupDao.changeBlockWithVersion(groupId, me, nodeId, banned, clock())
            ?: return Result.failure(SecurityException("Нет права менять блокировку участника"))
        runCatching { publishRoster(groupId) }
            .onFailure { e -> Log.w(TAG, "group roster publish failed after block change group=$groupId: ${e.message}") }
        val packets = GroupBlockMutationPublisher.packets(groupId, nodeId, banned, version)
        GroupBlockMutationPublisher.publish(groupId, nodeId, packets,
            broadcast = { id, envelope -> broadcast(id, envelope, excludeSelf = true) },
            deliver = { id, envelope, target -> delivery.deliver(id, envelope, listOf(target)) },
            reportFailure = { message -> Log.w(TAG, "$message group=$groupId node=$nodeId") })
        return Result.success(Unit)
    }

    /**
     * Индивидуально ограничить права конкретного участника в группе/канале
     * (раздел «Ограничить права пользователя» в окне модерации).
     */
    suspend fun restrictMemberPermissions(
        groupId: String,
        nodeId: String,
        allowedMask: Long,
    ): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val packed = GroupPermissions.packIndividualMemberMask(allowedMask)
        if (!groupDao.changeRestriction(groupId, me, nodeId, packed)) {
            return Result.failure(SecurityException("Нет права ограничивать участника"))
        }
        val envelope = GroupWire.buildMemberRestrict(groupId, nodeId, packed)
        runCatching {
            broadcast(groupId, envelope, excludeSelf = true)
            delivery.deliver(groupId, envelope, listOf(nodeId))
        }.onFailure { e ->
            Log.w(TAG, "restrict notice not delivered to $nodeId: ${e.message}")
        }
        return Result.success(Unit)
    }

    // ── Владение: передача и наследование ─────────────────────────────────────

    /** Что экрану группы видно про владение: кто владеет сейчас и могу ли я забрать права. */
    data class OwnershipState(
        val ownerId: String,
        /** Владелец - я сам: мне доступна передача прав, но не захват. */
        val iAmOwner: Boolean,
        /** Владелец устранился от группы: молчал дольше срока. */
        val ownerMissing: Boolean,
        /** Сколько владелец молчит (мс); null - этот телефон его ни разу не видел. */
        val silenceMs: Long?,
        /** Сколько молчания нужно моей роли, чтобы забрать права (мс); null - мне нельзя. */
        val requiredSilenceMs: Long?,
        /** Могу ли я прямо сейчас стать владельцем. */
        val canClaim: Boolean,
        /** В группе нет ни одного администратора - наследовать могут участники. */
        val noAdmins: Boolean,
    )

    /**
     * Картина владения для экрана администрирования. Молчание владельца
     * берётся из рейтинга узлов этого телефона: если я его ни разу не видел,
     * захват запрещён - незнакомый владелец не «удалившийся».
     */
    suspend fun ownershipState(groupId: String): OwnershipState {
        val group = groupDao.getGroupById(groupId) ?: return OwnershipState(
            ownerId = "", iAmOwner = false, ownerMissing = false,
            silenceMs = null, requiredSilenceMs = null, canClaim = false, noAdmins = false,
        )
        val me = myId().orEmpty()
        val mine = groupDao.getMember(groupId, me)
        val members = groupDao.getMembers(groupId)
        val adminsExist = members.any {
            it.nodeId != group.ownerId && it.role == GroupRole.ADMIN && !it.isBanned
        }
        val myRole = GroupOwnership.activeCandidateRole(
            groupOwnerId = group.ownerId,
            candidateId = me,
            storedRole = mine?.role,
            isBanned = mine?.isBanned != false,
        )
        val required = myRole?.let { GroupOwnership.requiredSilenceMs(it, adminsExist) }
        val lastSeen = if (group.ownerId.isBlank() || group.ownerId == me) {
            null
        } else {
            runCatching { peerLastSeenMs(group.ownerId) }.getOrNull()
        }
        val now = clock()
        val silence = lastSeen?.takeIf { it > 0L }?.let { (now - it).coerceAtLeast(0L) }
        val missing = myRole?.let { GroupOwnership.canTakeOver(it, adminsExist, lastSeen, now) } == true
        val canClaim = missing && mine != null && !group.isLeft
        return OwnershipState(
            ownerId = group.ownerId,
            iAmOwner = group.ownerId == me,
            ownerMissing = missing,
            silenceMs = silence,
            requiredSilenceMs = required,
            canClaim = canClaim,
            noAdmins = !adminsExist,
        )
    }

    /**
     * Добровольная передача владения администратору. Делает только владелец;
     * наследник - действующий администратор этой группы. У всех участников
     * после пакета `own` новый владелец и роли: наследник - OWNER, бывший
     * владелец - ADMIN со всеми правами.
     */
    suspend fun transferOwnership(groupId: String, newOwnerId: String): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft || group.ownerId != me) {
            return Result.failure(SecurityException("Передать владение может только действующий владелец"))
        }
        if (groupDao.getMember(groupId, me)?.isBanned == true) {
            return Result.failure(SecurityException("Заблокированный владелец не может передать права"))
        }
        if (newOwnerId == me) {
            return Result.failure(IllegalArgumentException("Вы уже владелец"))
        }
        val successor = groupDao.getMember(groupId, newOwnerId)
            ?: return Result.failure(IllegalStateException("Участник не найден"))
        val successorRole = GroupOwnership.activeCandidateRole(
            groupOwnerId = group.ownerId,
            candidateId = newOwnerId,
            storedRole = successor.role,
            isBanned = successor.isBanned,
        )
        if (successorRole != GroupRole.ADMIN) {
            return Result.failure(IllegalArgumentException("Передать владение можно только действующему администратору"))
        }
        val at = clock()
        if (!groupDao.commitOwnership(groupId, me, newOwnerId, true, null, at)) {
            return Result.failure(SecurityException("Передача отменена: состав или владелец изменился"))
        }
        val envelope = GroupWire.buildOwnerClaim(
            groupId = groupId,
            newOwnerId = newOwnerId,
            previousOwnerId = me,
            atMs = at,
            voluntary = true,
        )
        broadcast(groupId, envelope, excludeSelf = true)
        publishRoster(groupId, adminsChanged = true)
        return Result.success(Unit)
    }

    /**
     * Захват владения у пропавшего владельца. Доступен администратору после
     * [GroupOwnership.ADMIN_SILENCE_MS] молчания владельца, а если
     * администраторов нет - любому участнику после
     * [GroupOwnership.MEMBER_SILENCE_MS]. Получатели верят заявке по своим
     * собственным часам молчания, поэтому каждый проверяет меня так же, как
     * я проверял бы себя.
     */
    suspend fun claimOwnership(groupId: String): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        if (group.ownerId == me) {
            return Result.failure(IllegalArgumentException("Вы уже владелец"))
        }
        val mine = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (mine.isBanned) {
            return Result.failure(SecurityException("Участник ограничен"))
        }
        val candidateRole = GroupOwnership.activeCandidateRole(
            groupOwnerId = group.ownerId,
            candidateId = me,
            storedRole = mine.role,
            isBanned = mine.isBanned,
        ) ?: return Result.failure(SecurityException("Текущая роль не даёт права забрать владение"))
        val members = groupDao.getMembers(groupId)
        val adminsExist = members.any {
            it.nodeId != group.ownerId && it.role == GroupRole.ADMIN && !it.isBanned
        }
        val required = GroupOwnership.requiredSilenceMs(candidateRole, adminsExist)
            ?: return Result.failure(SecurityException("Забрать владение могут администраторы, а без них - участники"))
        val lastSeen = ownerLastSeen(group.ownerId)
        val at = clock()
        if (!groupDao.commitOwnership(groupId, group.ownerId, me, false, lastSeen, at)) {
            val days = required / DAY_MS
            return Result.failure(IllegalStateException("Не подтверждено отсутствие владельца более $days дней или изменился состав"))
        }
        val envelope = GroupWire.buildOwnerClaim(
            groupId = groupId,
            newOwnerId = me,
            previousOwnerId = group.ownerId,
            atMs = at,
            voluntary = false,
        )
        broadcast(groupId, envelope, excludeSelf = true)
        publishRoster(groupId, adminsChanged = true)
        return Result.success(Unit)
    }

    private suspend fun handleOwnerClaim(senderId: String, packet: GroupWire.Packet.OwnerClaim) {
        handleGroupOwnerClaim(
            groupDao = groupDao,
            senderId = senderId,
            packet = packet,
            myId = { myId() },
            ownerLastSeen = ::ownerLastSeen,
            clock = clock,
            relayClaim = { groupId, envelope ->
                broadcast(groupId, envelope, excludeSelf = true)
                Unit
            },
            publishRoster = { groupId -> publishRoster(groupId, adminsChanged = true) },
        )
    }

    private suspend fun ownerLastSeen(nodeId: String): Long? =
        if (nodeId.isBlank()) null else runCatching { peerLastSeenMs(nodeId) }.getOrNull()

    // ── Публичная / частная группа ────────────────────────────────────────────

    suspend fun setPublic(groupId: String, isPublic: Boolean): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.canChangeInfo(
                group.ownerId, me, member.role, member.permissions, effectiveMemberMask(group), member.isBanned,
            )) {
            return Result.failure(SecurityException("Нет права менять тип группы"))
        }
        groupDao.updateGroupVisibility(groupId, isPublic)
        return Result.success(Unit)
    }

    /**
     * Раунд 153: перевести группу «без тем» в группу с темами (владелец:
     * «нужно в настройках переводить»). Включаем флаг; если тем ещё нет -
     * создаём General и объявляем участникам, как обычное создание темы.
     * Если General уже материализован (плоский режим, см. ensureFlatTopic) -
     * он и становится общей темой, старые сообщения остаются на месте.
     */
    suspend fun enableTopics(groupId: String): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.canChangeInfo(
                group.ownerId, me, member.role, member.permissions, effectiveMemberMask(group), member.isBanned,
            )) {
            return Result.failure(SecurityException("Нет права менять настройки группы"))
        }
        if (group.topicsEnabled) return Result.success(Unit)
        groupDao.setTopicsEnabled(groupId)
        val existing = groupDao.getGeneralTopic(groupId) ?: groupDao.getTopics(groupId).firstOrNull()
        if (existing == null) {
            val topicId = idFactory()
            groupDao.insertTopic(
                GroupTopicEntity(
                    id = topicId,
                    groupId = groupId,
                    name = GENERAL_TOPIC_NAME,
                    ownerId = me,
                    ownerName = member.displayName,
                    createdAtMs = clock(),
                    isGeneral = true,
                )
            )
            broadcast(
                groupId,
                GroupWire.buildTopicCreated(groupId, topicId, GENERAL_TOPIC_NAME, ""),
                excludeSelf = true,
            )
        }
        return Result.success(Unit)
    }

    

    suspend fun updateProfile(groupId: String, title: String, about: String): Result<Unit> {
        val clean = title.trim()
        if (clean.isEmpty()) return Result.failure(IllegalArgumentException("Пустое название"))
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.canChangeInfo(
                group.ownerId, me, member.role, member.permissions, effectiveMemberMask(group), member.isBanned,
            )) {
            return Result.failure(SecurityException("Нет права менять информацию о группе"))
        }
        val cleanAbout = about.trim().take(MAX_ABOUT_CHARS)
        val cleanTitle = clean.take(MAX_TITLE_CHARS)
        groupDao.updateGroupProfile(groupId, cleanTitle, cleanAbout)
        broadcastGroupProfileUpdate(group, cleanTitle, cleanAbout) { id, envelope, excludeSelf ->
            broadcast(id, envelope, excludeSelf)
        }
        return Result.success(Unit)
    }

    /** Снять счётчик непрочитанного - пункт меню в пузыре группы. */
    suspend fun markGroupRead(groupId: String) {
        notificationReads.group(groupId)
        // р228: снять непрочитанное и на партнёрском устройстве личности.
        com.vladimir.messenger.data.mirror.MirrorHub.publishReadSync(peerId = "", groupId = groupId)
    }

    /**
     * Ссылка-приглашение в группу и её название для кнопки «Поделиться»:
     * короткая веб-ссылка `/s/<код>` (без сервиса - длинная веб-ссылка). В
     * чужих мессенджерах кликабельны только http(s); идентификаторы группы и
     * владельца короткая ссылка не показывает.
     */
    suspend fun inviteLinkFor(groupId: String): Pair<String, String>? {
        val me = myId() ?: return null
        val group = groupDao.getGroupById(groupId) ?: return null
        if (group.isLeft) return null
        val member = groupDao.getMember(groupId, me) ?: return null
        if (!GroupAuthority.canInvite(
                group.ownerId, me, member.role, member.permissions,
                effectiveMemberMask(group), member.isBanned,
            )) return null
        val slug = group.inviteSlug
        if (slug.isBlank()) return null
        return group.title to shareLinkFor(
            GroupInviteLinks.build(
                slug = slug,
                groupId = group.id,
                ownerId = group.ownerId,
                isChannel = group.isChannel,
                // Частная группа принимает по заявке: вступающий телефон должен
                // честно написать «заявка отправлена».
                requestApproval = !group.isPublic,
                title = group.title,
            )
        )
    }

    /**
     * Ссылки для «Поделиться» сразу несколькими группами или каналами:
     * название и короткая ссылка на каждую. Группы без приглашения пропускаются.
     */
    suspend fun inviteLinksFor(groupIds: Collection<String>): List<Pair<String, String>> =
        groupIds.mapNotNull { id -> runCatching { inviteLinkFor(id) }.getOrNull() }

    /**
     * Раунд 218: то же, что [inviteLinksFor], но с признаком «канал» - от
     * него зависит кнопка карточки в чате: «Вступить» или «Подписаться».
     */
    suspend fun inviteRefsFor(groupIds: Collection<String>): List<GroupInviteRef> =
        groupIds.mapNotNull { id ->
            runCatching {
                val pair = inviteLinkFor(id)
                val isChannel = pair?.let { groupDao.getGroupById(id)?.isChannel } ?: false
                pair?.let { GroupInviteRef(title = it.first, link = it.second, isChannel = isChannel) }
            }.getOrNull()
        }

    /**
     * Ссылка для QR при личной встрече: вход БЕЗ одобрения.
     *
     * Когда люди стоят рядом и показывают друг другу телефоны, подтверждать
     * нечего - они уже видят, кого пускают. Поэтому создаётся отдельное
     * приглашение с выключенным одобрением, а обычная ссылка «поделиться»
     * остаётся строгой: её могут переслать кому угодно.
     */
    suspend fun qrInviteLinkFor(groupId: String): Pair<String, String>? {
        val group = groupDao.getGroupById(groupId) ?: return null
        val invite = createInvite(groupId, requestApproval = false).getOrNull() ?: return null
        return group.title to invite.link
    }

    /**
     * Ссылка на конкретный пост канала.
     *
     * Это обычное приглашение в канал плюс тема поста: получатель подпишется
     * и попадёт сразу на нужную запись, а не в начало ленты. Ссылку понимает
     * и сам APU, и любой чужой мессенджер - переход вернёт человека в APU.
     */
    suspend fun postLinkFor(channelId: String, topicId: String): String? {
        val channel = groupDao.getGroupById(channelId) ?: return null
        // Одно бессрочное приглашение «вход сразу» на канал, а не новое на
        // каждый репост: иначе список ссылок в админке рос с каждым нажатием,
        // а короткий код у одного и того же поста менялся от репоста к репосту.
        val invite = openInviteFor(channelId) ?: return null
        // Веб-адрес, а не p2pmessenger://: чужие мессенджеры подсвечивают
        // только http(s), поэтому пересланная ссылка была мёртвым текстом.
        // Короткий вид прячет канал, владельца и запись за кодом; если сервис
        // недоступен - длинная веб-ссылка, как раньше.
        return shareLinkFor(
            GroupInviteLinks.build(
                slug = invite.slug,
                groupId = channelId,
                ownerId = channel.ownerId,
                isChannel = channel.isChannel,
                postTopicId = topicId,
                title = channel.title,
            )
        )
    }

    /**
     * Действующее бессрочное приглашение без одобрения и без лимита - для
     * ссылок на посты. Если такого ещё нет, создаётся одно и переиспользуется.
     */
    /**
     * Раунд 213: короткая ссылка-приглашение для «Пригласить по QR коду»
     * в шапке группы/канала. Берём бессрочное открытое приглашение (то же,
     * что у «поделиться постом») и прячем его за кодом /s/<код>: такой QR
     * открывается любым сканером, а без APU показывает страницу сервиса
     * «Группа/Канал в APU» с кнопкой установки. Null - пригласить нельзя
     * (нет группы или нет бессрочной ссылки).
     */
    suspend fun inviteQrLink(groupId: String): String? {
        val group = groupDao.getGroupById(groupId) ?: return null
        val invite = openInviteFor(groupId) ?: return null
        return shareLinkFor(
            GroupInviteLinks.build(
                slug = invite.slug,
                groupId = groupId,
                ownerId = group.ownerId,
                isChannel = group.isChannel,
                title = group.title,
            )
        )
    }

    private suspend fun openInviteFor(groupId: String): InviteSummary? {
        val group = groupDao.getGroupById(groupId) ?: return null
        val existing = groupDao.getInvites(groupId).firstOrNull {
            !it.revoked && !it.requestApproval && it.maxUses <= 0 && it.expiresAtMs == null
        }
        if (existing != null) return toInviteSummary(existing, group.ownerId, group.isChannel, group.title)
        return createInvite(groupId, requestApproval = false).getOrNull()
    }

    /**
     * Ссылка для пересылки наружу: короткая `https://<хост>/s/<код>`, а если
     * сервис коротких ссылок недоступен - длинная веб-ссылка `/i?slug=…`.
     * На входе любая форма приглашения (обычно p2pmessenger://group?…).
     * Не приглашение - возвращается как есть.
     */
    suspend fun shareLinkFor(link: String): String {
        // За кодом прячем основную форму p2pmessenger://group?…: у сервиса код -
        // отпечаток строки, и одно приглашение в разной записи должно давать
        // один и тот же код. Кэш и пауза после отказа - в LinkShortener.
        val deepLink = GroupInviteLinks.toDeepLink(link) ?: return link
        val code = runCatching { shortenLink(deepLink) }.getOrNull()
        if (code != null && ShortLinks.isValidCode(code)) return ShortLinks.build(code)
        return GroupInviteLinks.toWebLink(deepLink) ?: link
    }

    /**
     * Разворачивает короткую ссылку в полную через сервис. Обычная (длинная)
     * ссылка возвращается как есть. Null - короткая ссылка, но сервис не
     * ответил или код неизвестен; в цель, которую сервис вернул, верим только
     * если она из тех форм, что строит само приложение.
     */
    suspend fun expandLink(raw: String): String? {
        val code = ShortLinks.codeOf(raw) ?: return raw
        val target = runCatching { expandShortLink(code) }.getOrNull() ?: return null
        return target.takeIf { ShortLinks.isAllowedTarget(it) }
    }

    suspend fun leaveGroup(groupId: String): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы уже вышли из этой группы"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.isActiveParticipant(group.ownerId, me, member.role, member.isBanned)) {
            return Result.failure(SecurityException("Вы ограничены в этой группе"))
        }
        if (group.ownerId == me) {
            return Result.failure(IllegalArgumentException("Владелец не может выйти из группы без передачи прав"))
        }
        GroupMembershipTransitions.sendMemberLeft(groupId, me) { envelope ->
            broadcast(groupId, envelope, excludeSelf = true)
        }
        // Выход убирает строку из главного списка, поэтому освобождаем и
        // закреплённое место на всех зеркалах этой личности.
        com.vladimir.messenger.data.mirror.MirrorHub.publishInboxPin(
            kind = "group",
            itemId = groupId,
            pinned = false,
            pinnedAtMs = 0L,
        )
        groupDao.deleteMember(groupId, me)
        groupDao.markLeft(groupId)
        backgroundScope.launch {
            runCatching { onGroupGone(groupId) }.onFailure { Log.w(TAG, "group files cleanup failed: ${it.message}") }
        }
        return Result.success(Unit)
    }

    // ── Статистика для администраторов ────────────────────────────────────────

    /**
     * Удалить группу безвозвратно. Право только у владельца: это не выход из
     * группы, а уничтожение переписки у всех участников. Остальным уходит
     * пакет GroupDeleted, и они стирают свою копию.
     */
    suspend fun deleteGroup(groupId: String): Result<Unit> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft || group.ownerId != me || groupDao.getMember(groupId, me)?.isBanned == true) {
            return Result.failure(SecurityException("Удалить группу может только действующий владелец"))
        }
        // Рассылаем ДО зачистки: список получателей берётся из участников группы.
        broadcast(groupId, GroupWire.buildGroupDeleted(groupId), excludeSelf = true)
        deleteGroupLocally(groupId)
        return Result.success(Unit)
    }

    /** Локальная зачистка: сообщения группы, затем сама группа (дочерние строки — каскадом). */
    private suspend fun deleteGroupLocally(groupId: String) {
        messageDao.deleteGroupMessages(groupId)
        manifestDao?.deleteForGroup(groupId)
        // р250: опросы и голоса - вместе с группой.
        polls.deleteForGroup(groupId)
        groupDao.deleteGroup(groupId)
        backgroundScope.launch {
            runCatching { onGroupGone(groupId) }.onFailure { Log.w(TAG, "group files cleanup failed: ${it.message}") }
        }
    }

    suspend fun stats(groupId: String, days: Int = 7): Result<GroupStats> {
        val me = myId() ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.isActiveOwnerOrAdmin(group.ownerId, me, member.role, member.isBanned)) {
            return Result.failure(SecurityException("Статистика доступна только владельцу или активным администраторам"))
        }
        val keys = GroupStatsCalculator.dayKeys(clock(), days.coerceIn(1, 366))
        val dailyRows = groupDao.getGroupStatsInRange(groupId, keys.first(), keys.last())
        val members = groupDao.getMembers(groupId)
        val topics = groupDao.getTopics(groupId)
        val posts = if (group.isChannel) {
            groupDao.getChannelPostStats(groupId).map { row ->
                ChannelPostStat(row.topicId, row.publishedAtMs, row.authorId, row.commentCount, row.viewCount)
            }
        } else {
            emptyList()
        }
        return Result.success(
            GroupStats(
                groupId = groupId,
                memberCount = members.count { !it.isBanned },
                adminCount = members.count { !it.isBanned &&
                    (it.nodeId == group.ownerId || it.role == GroupRole.ADMIN) },
                topicCount = topics.size,
                pendingRequests = groupDao.countPendingRequests(groupId),
                totalMessages = groupDao.totalTopicMessages(groupId),
                last7Days = GroupStatsCalculator.completeDays(
                    keys,
                    dailyRows.map { GroupStatDay(it.dayKey, it.messageCount, it.senderCount) },
                ),
                perTopic = topics.associate { it.id to it.messageCount },
                activeSenders7Days = GroupStatsCalculator.uniqueSenders(dailyRows.map { it.sendersCsv }),
                channelPosts = posts,
                publicationsLast7Days = if (group.isChannel) {
                    GroupStatsCalculator.publicationDays(keys, posts)
                } else {
                    emptyList()
                },
            )
        )
    }

    /** Суточный срез: сообщения и число разных отправителей. */
    private suspend fun registerStats(groupId: String, topicId: String, senderId: String, now: Long) {
        val key = dayKey(now)
        bumpStat(groupId, topicId, key, senderId)
        bumpStat(groupId, "", key, senderId)
    }

    private suspend fun bumpStat(groupId: String, topicId: String, key: String, senderId: String) {
        val existing = groupDao.getStat(groupId, topicId, key)
        val senders = LinkedHashSet<String>()
        if (existing != null) {
            existing.sendersCsv.split(',').filter { it.isNotBlank() }.forEach { senders.add(it) }
        }
        senders.add(senderId)
        groupDao.insertStat(
            GroupMessageStatEntity(
                groupId = groupId,
                topicId = topicId,
                dayKey = key,
                messageCount = (existing?.messageCount ?: 0) + 1,
                senderCount = senders.size,
                sendersCsv = senders.joinToString(","),
            )
        )
    }

    // ── Служебное ─────────────────────────────────────────────────────────────

    /**
     * Маска прав участников. Ноль означает «не задано» (например, группа
     * создана до появления поля) — тогда применяется набор по умолчанию,
     * иначе участники потеряли бы возможность писать.
     */
    private fun effectiveMemberMask(group: GroupEntity): Long =
        if (group.memberPermissions == 0L) GroupPermissions.Member.DEFAULT else group.memberPermissions

    /**
     * Принять человека в группу и прислать ему всё, без чего группа у него не
     * появится: карточку группы, состав и решение. Вызывается и при вступлении
     * по ссылке без одобрения, и при ручном одобрении заявки.
     */
    private suspend fun admitMember(
        group: GroupEntity,
        nodeId: String,
        displayName: String,
        slug: String,
    ) {
        groupDao.insertMember(
            GroupMemberEntity(
                groupId = group.id,
                nodeId = nodeId,
                displayName = displayName,
                role = GroupRole.MEMBER,
                joinedAtMs = clock(),
            )
        )
        if (slug.isNotBlank()) groupDao.registerInviteUse(slug)
        groupDao.refreshMemberCount(group.id)
        infoResync.sendGroupInfo(group, nodeId)
        delivery.deliver(group.id, GroupWire.buildMemberListVisibility(group.id, group.memberListVisible), listOf(nodeId))
        sendWallpaper(group, nodeId)
        delivery.deliver(group.id, GroupWire.buildQuietHours(group.id, group.quietHours), listOf(nodeId))
        infoResync.sendTopics(group.id, nodeId)
        publishRoster(group.id, newcomer = nodeId)
        // Ключи подписи - новичку канала и большой группы (этап 5): в ответ он
        // предъявит свой, и я буду знать, что он умеет рой.
        if (group.isChannel || groupSwarm(group)) sendPostKeys(group, nodeId)
        delivery.deliver(
            group.id,
            GroupWire.buildJoinDecision(group.id, nodeId, true),
            listOf(nodeId),
        )
        Log.i(TAG, "member admitted group=${group.id} node=$nodeId")
        // Новому подписчику канала - последние посты целиком, а не только
        // названия: иначе лента у него пуста, пока кто-нибудь не напишет.
        // На большом канале (есть кому раздавать) владелец шлёт только
        // манифесты: куски новичок тянет полосами у соседей из `peers`, а
        // владелец не тратит по 600 КБ на каждого вступившего. Старый телефон
        // манифестов не поймёт - но и вступить в большой канал он может, так
        // что ему по-прежнему шлём посты целиком.
        if (group.isChannel) {
            backgroundScope.launch {
                // Небольшая пауза: карточка канала, темы и решение о приёме
                // должны улечься у получателя раньше постов - пост для ещё
                // не известного канала он отбрасывает.
                kotlinx.coroutines.delay(1_500L)
                val big = groupDao.countMembers(group.id) > FIRST_WAVE
                // Свой ключ новичок присылает в ответ на мой `pkeys`; на большом
                // канале ждём его ещё несколько секунд - иначе шлём куски зря.
                var swarmCapable = signerDao?.get(nodeId, nodeId) != null
                var waited = 0
                while (big && !swarmCapable && waited < KEY_WAIT_POLLS) {
                    kotlinx.coroutines.delay(KEY_WAIT_POLL_MS)
                    waited++
                    swarmCapable = signerDao?.get(nodeId, nodeId) != null
                }
                runCatching {
                    if (swarmCapable && big) {
                        sendManifests(group, nodeId, BACKFILL_POSTS)
                    } else {
                        backfillPosts(group, nodeId, BACKFILL_POSTS, emptySet())
                    }
                }.onFailure { Log.w(TAG, "posts push failed: ${it.message}") }
            }
        }
    }

    /** Манифесты последних [limit] постов - новичку большого канала (куски он возьмёт у соседей). */
    private suspend fun sendManifests(group: GroupEntity, nodeId: String, limit: Int) {
        val dao = manifestDao ?: return
        val topics = groupDao.getTopics(group.id).sortedByDescending { it.createdAtMs }.take(limit)
        var sent = 0
        for (topic in topics) {
            val manifest = dao.getByTopic(topic.id)?.let(::toManifest) ?: continue
            if (sent > 0) kotlinx.coroutines.delay(BACKFILL_PACKET_GAP_MS)
            delivery.deliver(group.id, GroupWire.buildPostManifest(manifest), listOf(nodeId))
            sent++
        }
        Log.i(TAG, "manifests sent group=${group.id} to=$nodeId count=$sent")
    }

    /**
     * Попросить у владельца или администратора актуальный состав.
     *
     * Экран чата вызывает метод при открытии, поэтому телефон, который был
     * офлайн во время вступления, самовосстанавливает roster. Окно частоты и
     * сам пакет — в [GroupInfoResync.requestRoster].
     */
    suspend fun requestRoster(groupId: String) = infoResync.requestRoster(groupId)

    /** Запросить свежие имя/описание у владельца, если рассылка обновления была пропущена. */
    suspend fun requestGroupInfo(groupId: String) = infoResync.requestGroupInfo(groupId)

    /**
     * Попросить у владельца список тем (вступивший позже не застал пакеты
     * `TopicCreated` и видит пустой список). Окно частоты — в
     * [GroupInfoResync.requestTopics].
     */
    suspend fun requestTopics(groupId: String) = infoResync.requestTopics(groupId)

    /**
     * Открытие группы: адресная просьба о недостающем (для любого участника) и
     * тихий проход досылки (для владельца и администраторов, не чаще раза в
     * [GroupInfoResync.Limits.autoPassGapMs]). Оба шага дешёвые: если всё на
     * месте и срок не истёк, сеть не трогается вовсе.
     */
    suspend fun onGroupOpened(groupId: String) {
        runCatching { infoResync.repairIfIncomplete(groupId) }
            .onFailure { Log.w(TAG, "info repair skipped group=$groupId: ${it.message}") }
        autoResyncMembers(groupId)
    }

    /**
     * Тихая досылка карточки, тем и состава очередной порции участников.
     * Кнопкой это делать не обязательно: проходы идут сами при открытии
     * группы и по расписанию (см. `GroupInfoResyncWorker`).
     */
    suspend fun autoResyncMembers(groupId: String): Int = infoResync.autoPass(groupId)

    /** Фоновый проход по всем группам, где я владелец или администратор. */
    suspend fun autoResyncAllGroups(): Int = infoResync.autoPassAll()

    /** Когда последний раз уходила досылка (авто или по кнопке); 0 — ещё не было. */
    fun lastResyncAtMs(groupId: String): Long = infoResync.lastPassAt(groupId)

    /**
     * Самолечение после аварии с перезаписью группы.
     *
     * Если у владельца нет своей строки участника (её стёр каскад по внешнему
     * ключу, когда строка группы перезаписывалась через INSERT OR REPLACE),
     * возвращаем её: без этой строки владелец не может ни писать, ни управлять
     * группой - везде «вы не участник группы». Сами темы такая авария не
     * возвращает, но группа снова становится управляемой.
     */
    suspend fun repairOwnerMemberships(): Int {
        val me = myId() ?: return 0
        var repaired = 0
        groupDao.getGroups().forEach { group ->
            if (group.ownerId != me) return@forEach
            if (groupDao.getMember(group.id, me) != null) return@forEach
            groupDao.insertMember(
                GroupMemberEntity(
                    groupId = group.id,
                    nodeId = me,
                    displayName = myDisplayName(),
                    role = GroupRole.OWNER,
                    joinedAtMs = clock(),
                )
            )
            groupDao.clearLeft(group.id)
            groupDao.refreshMemberCount(group.id)
            repaired++
            Log.i(TAG, "owner membership repaired group=${group.id}")
        }
        return repaired
    }

    /**
     * Разослать участникам карточку группы, темы и состав заново — «сейчас»,
     * не дожидаясь тихого прохода. Нужно для тех, кто вступил до появления
     * этих пакетов: темы и состав они не получили и видят пустую группу.
     * Повторная отправка безопасна: приёмник добавляет только отсутствующие
     * строки. Сама досылка живёт в [GroupInfoResync] — там же её бюджет и
     * отметки о проходах.
     */
    suspend fun resyncMembers(groupId: String): Result<Int> = infoResync.resyncAll(groupId)

    /** Узел в сети — дослать недоставленную правку. */
    suspend fun onPeerOnline(nodeId: String) =
        GroupEditResend.onPeerOnline(nodeId) { g, e, p -> delivery.deliver(g, e, p) }

    /** Приём входящей правки — отдельный файл (этот god-файл с потолком). */
    private val incomingEdit: GroupEditIncoming by lazy {
        GroupEditIncoming(
            groupDao, messageDao,
            { message, content -> applyEdit(message, content) },
            { gid, tid -> requestGroupMessages(gid, tid) },
            MAX_MESSAGE_CHARS,
        )
    }

    private suspend fun broadcast(
        groupId: String,
        envelope: String,
        excludeSelf: Boolean,
        wakeOnUnreachable: Boolean = false,
    ): DeliveryReport {
        val me = myId().orEmpty()
        val recipients = activeGroupFanoutRecipients(groupDao, groupId, me, excludeSelf)
            ?: return DeliveryReport(attempted = 0, accepted = 0, notAccepted = emptyList())
        // р229: тень не рассылает (защита от петли) и отдаёт исходящий конверт активному устройству.
        if (com.vladimir.messenger.data.mirror.MirrorHub.isApplyingFrame() &&
            !com.vladimir.messenger.data.mirror.MirrorHub.isActiveDevice()
        ) return DeliveryReport(attempted = 0, accepted = 0, notAccepted = emptyList())
        if (com.vladimir.messenger.data.mirror.MirrorHub.deliverGroupEnvelope(groupId, envelope)) {
            Log.i(TAG, "group envelope via mirror (тень): " + envelope.take(16))
            return DeliveryReport(attempted = 1, accepted = 1, notAccepted = emptyList())
        }
        // р229: синхронизируем собственный конверт со вторым устройством личности.
        com.vladimir.messenger.data.mirror.MirrorHub.publishEnvelope(me, groupId, "", envelope)
        return delivery.deliver(groupId, envelope, recipients, wakeOnUnreachable = wakeOnUnreachable)
    }

    /** р229: разослать групповой конверт, пришедший с партнёрского устройства личности. */
    suspend fun fanoutEnvelope(groupId: String, envelope: String): DeliveryReport =
        broadcast(groupId, envelope, excludeSelf = true, wakeOnUnreachable = GroupPushWakePolicy.shouldWakeForEnvelope(envelope))

    internal suspend fun noteIncomingCorrespondent(senderId: String, packet: GroupWire.Packet) =
        GroupPushWake.onSharedIncoming(appContext, groupDao, myId().orEmpty(), senderId, packet)

    /**
     * Запоминает автора сообщения, чтобы в ленте было имя, а не обрывок
     * идентификатора.
     *
     * Список участников приходит только при изменении состава, и пропустивший
     * его телефон имени не знает. Если имя приехало вместе с сообщением -
     * заводим или дополняем строку участника. Если имени нет - просим группу
     * прислать состав (по одному разу на незнакомый узел, чтобы не спамить).
     */
    private suspend fun rememberSender(
        groupId: String,
        senderId: String,
        senderName: String,
        now: Long,
    ) {
        if (senderId.isBlank()) return
        val known = groupDao.getMember(groupId, senderId)
        if (known == null) {
            if (senderName.isNotBlank()) {
                groupDao.insertMember(
                    GroupMemberEntity(
                        groupId = groupId,
                        nodeId = senderId,
                        displayName = senderName,
                        role = GroupRole.MEMBER,
                        joinedAtMs = now,
                    ),
                )
                groupDao.bumpMemberCount(groupId)
            } else if (rosterAsked.add(groupId + '|' + senderId)) {
                // Отвечают только владелец и администраторы - им и шлём, а не
                // всем: на большом канале «всем» - это тысячи пакетов. Если
                // локальная таблица неполна, requestRoster всё равно знает
                // ownerId из карточки и не теряет единственный адрес ответа.
                requestRoster(groupId)
            }
            return
        }
        if (known.displayName.isBlank() && senderName.isNotBlank()) {
            groupDao.insertMember(known.copy(displayName = senderName))
        }
    }

    private fun queuePendingRoster(senderId: String, packet: GroupWire.Packet.Roster) {
        synchronized(pendingRosters) {
            val queue = pendingRosters.getOrPut(packet.groupId) { mutableListOf() }
            // Keep the newest copy from one sender; a burst of duplicate
            // packets must not grow without bound while the group card waits.
            queue.removeAll { it.senderId == senderId }
            queue.add(PendingRoster(senderId, packet))
            if (queue.size > MAX_PENDING_ROSTERS) {
                queue.subList(0, queue.size - MAX_PENDING_ROSTERS).clear()
            }
        }
    }

    private suspend fun drainPendingRosters(groupId: String, me: String) {
        val queued = synchronized(pendingRosters) {
            pendingRosters.remove(groupId)?.toList().orEmpty()
        }
        for (pending in queued) applyRoster(pending.senderId, pending.packet, me)
    }

    private suspend fun relayRoster(
        groupId: String,
        senderId: String,
        me: String,
        entries: List<GroupWire.RosterEntry>,
        memberCount: Int,
    ) {
        val targets = activeGroupFanoutRecipients(groupDao, groupId, me, excludeLocal = true)
            ?.filter { it != senderId }.orEmpty()
        if (targets.isEmpty()) return
        val envelope = GroupWire.buildRoster(groupId, entries, memberCount)
        runCatching { delivery.deliver(groupId, envelope, targets) }
            .onFailure { Log.w(TAG, "roster relay failed group=$groupId: ${it.message}") }
    }

    /**
     * Apply roster as a monotonic union. A partial/repeated packet never
     * deletes rows already present; a blank name also cannot erase a known
     * name. The expected count is retained as a lower bound, so UI and the
     * next repair request know that two local rows are not the whole group.
     */
    private suspend fun applyRoster(
        senderId: String,
        packet: GroupWire.Packet.Roster,
        me: String,
    ) {
        val group = groupDao.getGroupById(packet.groupId)
        if (group == null) {
            queuePendingRoster(senderId, packet)
            return
        }
        if (group.isLeft) return
        val localMember = groupDao.getMember(packet.groupId, me)
        if (localMember == null) {
            queuePendingRoster(senderId, packet)
            return
        }
        if (!GroupAuthority.isActiveParticipant(
                group.ownerId, me, localMember.role, localMember.isBanned,
            ) || !isRosterSourceAllowed(groupDao, packet.groupId, group, senderId)
        ) {
            Log.w(TAG, "roster ignored from unknown source group=${packet.groupId} sender=$senderId")
            return
        }

        val changed = groupDao.mergeAuthorizedRoster(packet.groupId, senderId, packet.entries, clock())
        // Ролевые маски не пересылаем: их принимает только авторитетный отправитель.
        if (packet.entries.firstOrNull()?.adminMask == null) {
            val mergedEntries = groupDao.getMembers(packet.groupId).map {
                GroupWire.RosterEntry(it.nodeId, it.displayName, it.role)
            }
            val expectedCount = maxOf(packet.memberCount, group.memberCount, mergedEntries.size)
            if (packet.memberCount > 0) groupDao.updateMemberCount(packet.groupId, expectedCount)
            groupDao.bumpMemberCount(packet.groupId)

            // A newly received row is useful to peers that missed the original
            // admission fanout. Relay the merged snapshot, not only the one-entry
            // packet, so convergence proceeds through the existing group graph.
            if (changed) {
                relayRoster(
                    groupId = packet.groupId,
                    senderId = senderId,
                    me = me,
                    entries = mergedEntries,
                    memberCount = expectedCount,
                )
            }

            val localCount = groupDao.countMembers(packet.groupId)
            if (expectedCount > localCount) {
                backgroundScope.launch {
                    runCatching { requestRoster(packet.groupId) }
                        .onFailure { Log.w(TAG, "roster repair request failed: ${it.message}") }
                }
            }
        }

        // Состав обновился: манифесты, ждавшие автора-администратора,
        // можно проверить ещё раз.
        val ready = pendingManifests.take { (_, m) -> m.groupId == packet.groupId }
        for ((from, manifest) in ready) handleManifest(from, manifest)
    }

    /**
     * После изменения состава рассылаем актуальный список участников.
     *
     * На большом канале (больше [ROSTER_LIMIT] участников) полный список в
     * пакет не помещается и рассылать его всем при каждом вступлении -
     * O(N²) трафика. Вместо него [newcomer] получает `peers`: число
     * подписчиков и выборку соседей, у кого спрашивать посты; остальным
     * ничего не шлём (имена они узнают из конвертов сообщений и по `who`).
     * Смена ролей и исключения на большом канале идут отдельными пакетами
     * (роль в конверте `roster` ограниченного размера - только админы).
     */
    private suspend fun publishRoster(groupId: String, newcomer: String? = null, adminsChanged: Boolean = false, changedId: String? = null) {
        // A ban is carried by its authenticated `kick` event, not by a roster
        // row that would accidentally re-admit the blocked member elsewhere.
        val group = groupDao.getGroupById(groupId) ?: return
        val members = groupDao.getMembers(groupId).filterNot { it.isBanned }
        val me = myId()
        publishGroupAuthorityRoster(
            groupId = groupId,
            members = members,
            owner = group.ownerId == me,
            currentNodeId = me,
            newcomer = newcomer,
            adminsChanged = adminsChanged,
            changedId = changedId,
            broadcast = { id, envelope ->
                broadcast(id, envelope, excludeSelf = true)
                Unit
            },
            deliver = { id, envelope, recipient -> delivery.deliver(id, envelope, listOf(recipient)) },
        )
        if (members.size <= ROSTER_LIMIT) {
            val entries = members.map { GroupWire.RosterEntry(it.nodeId, it.displayName, it.role) }
            val envelope = GroupWire.buildRoster(groupId, entries, memberCount = members.size)
            val knownRecipients = members.map { it.nodeId }.filter { it != myId().orEmpty() }.toSet()
            broadcast(groupId, envelope, excludeSelf = true)
            // The requester/newcomer may be absent from the sender's partial
            // local table. A direct copy makes admission and repair reliable;
            // existing members still receive the broadcast above.
            if (!newcomer.isNullOrBlank() && newcomer != myId() && newcomer !in knownRecipients) {
                runCatching { delivery.deliver(groupId, envelope, listOf(newcomer)) }
                    .onFailure { Log.w(TAG, "direct roster delivery failed group=$groupId to=$newcomer: ${it.message}") }
            }
            return
        }
        // Список администраторов (с именами и ролями) - короткий; по нему
        // подписчики принимают манифесты постов администраторов и знают,
        // кого спрашивать о составе.
        val adminMembers = members.filter {
            it.nodeId == group.ownerId || it.role == GroupRole.ADMIN || it.nodeId == changedId
        }
        val adminRoster = GroupWire.buildRoster(
            groupId,
            adminMembers.map { GroupWire.RosterEntry(it.nodeId, it.displayName, it.role) },
            memberCount = members.size,
        )
        if (newcomer == null) {
            // Смена состава без новичка: рассылать нечего, кроме смены ролей -
            // и только её (исключение одного из тысяч - не повод для N пакетов).
            if (adminsChanged) broadcast(groupId, adminRoster, excludeSelf = true)
            return
        }
        // Владелец и администраторы - всегда, остальное место - случайные
        // подписчики: у них новичок будет спрашивать посты. Этап 3: сначала
        // те, кто умеет рой (владелец знает их ключи - каждый новичок
        // предъявляет свой), потом остальные: сосед со старой версией на
        // просьбу о кусках не ответит.
        val admins = adminMembers.map { it.nodeId }.toHashSet()
        val capable = signerDao?.allSelfAttestedIds()?.toHashSet().orEmpty()
        val plain = members.asSequence().map { it.nodeId }
            .filter { it != me && it !in admins && it != newcomer }.toList()
        val others = plain.filter { it in capable }.shuffled() + plain.filter { it !in capable }.shuffled()
        val sample = (admins.toList() + others).filter { it != newcomer }.take(PEERS_SAMPLE)
        delivery.deliver(groupId, adminRoster, listOf(newcomer))
        delivery.deliver(groupId, GroupWire.buildPeers(groupId, members.size, sample), listOf(newcomer))
        // Соседям из выборки - строка о новичке (обычный короткий `roster` из
        // одной записи): иначе на закрытом канале они не признают его
        // участником и не отдадут ему куски. Администраторы всегда в выборке,
        // так что их список участников остаётся полным.
        val newcomerRow = members.firstOrNull { it.nodeId == newcomer }
        if (newcomerRow != null) {
            delivery.deliver(
                groupId,
                GroupWire.buildRoster(
                    groupId,
                    listOf(GroupWire.RosterEntry(newcomerRow.nodeId, newcomerRow.displayName, newcomerRow.role)),
                    memberCount = members.size,
                ),
                sample,
            )
        }
        Log.i(TAG, "peers sent group=$groupId members=${members.size} sample=${sample.size} to=$newcomer")
    }

    /** Превью для списков: без служебных строк фотографий и визитки файла. */
    private fun preview(text: String): String {
        // Раунд 155: служебные строки - человеческими подписями ещё на записи.
        val text = ChatPreviews.human(text) ?: return ""
        val clean = InlineImage.stripImage(text)
        val shown = if (clean.isBlank() && (InlineImage.hasImage(text) || InlineImage.photoCount(text) > 0)) {
            "Фото"
        } else {
            clean
        }
        return shown.replace('\n', ' ').take(PREVIEW_CHARS)
    }

    private fun dayKey(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC).toLocalDate().toString()

        /**
     * Раунд 153: у группы «без тем» строк тем в базе нет - писать некуда
     * (resolveTopic возвращал null -> «Тема не найдена»), и лента не
     * запускалась. Материализуем General с ДЕТЕРМИНИРОВАННЫМ id: каждый
     * участник одинаково создаёт строку у себя, рассылка не нужна и
     * расхождений между телефонами не бывает.
     */
    fun flatGeneralTopicId(groupId: String): String = groupId + ":general"

    /** Id общей темы группы без тем, создав её при необходимости. */
    suspend fun ensureFlatTopic(groupId: String): String? {
        val group = groupDao.getGroupById(groupId) ?: return null
        if (group.topicsEnabled) return null
        groupDao.getGeneralTopic(groupId)?.let { return it.id }
        groupDao.getTopics(groupId).firstOrNull()?.let { return it.id }
        val me = myId() ?: return null
        val member = groupDao.getMember(groupId, me)
        groupDao.insertTopic(
            GroupTopicEntity(
                id = flatGeneralTopicId(groupId),
                groupId = groupId,
                name = GENERAL_TOPIC_NAME,
                ownerId = me,
                ownerName = member?.displayName.orEmpty(),
                createdAtMs = clock(),
                isGeneral = true,
            )
        )
        return flatGeneralTopicId(groupId)
    }

companion object {
        /** Раунд 137: как часто очередь пытается донести «удалить у всех». */
        const val DELETION_RETRY_MS = 10L * 60 * 1000

        // Повтор, срок и ретрансляция заявок - в GroupJoinRequests.

        /** Раунд 137: сколько хранить недоставленную команду (потом сгорает). */
        const val DELETION_TTL_MS = 7L * 24 * 60 * 60 * 1000

        /** Раунд 137: один телефон ретранслирует удаление не чаще раза в час. */
        const val DELETION_RELAY_INTERVAL_MS = 60L * 60 * 1000

        /** Раунд 137: скольким соседям ретранслируем (эпидемия без шторма). */
        const val DELETION_RELAY_FANOUT = 3

        /** Ключ группового аватара в роевом реестре avatars. */
        const val GENERAL_TOPIC_NAME = "General"
        const val MAX_TITLE_CHARS = 128
        const val MAX_ABOUT_CHARS = 512
        const val MAX_TOPIC_CHARS = 128
        /**
         * Потолок текста поста или сообщения в группе.
         *
         * Фото вкладывается прямо в текст (InlineImage) и занимает до 7000
         * символов, поэтому прежние 4096 отвергали ЛЮБУЮ картинку - даже
         * самую маленькую: пост с фото не отправлялся вообще.
         *
         * 11000 подобрано под конверт APUGRP1: он вмещает 16 КБ, а текст
         * внутри ещё раз кодируется base64 и вырастает на треть
         * (11000 -> ~14700 плюс служебные поля). Запас оставлен намеренно.
         */
        const val MAX_MESSAGE_CHARS = 11000
        const val MAX_NOTE_CHARS = 256
        /** Сколько последних постов канала досылается вступившему позже. */
        const val BACKFILL_POSTS = 20
        /**
         * Потолок пакетов одной досылки: 20 постов по 6 фото по 3 куска - это
         * 380 пакетов, а очередь исходящих у ядра рассчитана на 256 (с
         * запасом под остальной трафик). Свежие посты идут первыми, текст
         * поста - раньше его фото, поэтому урезаются только фото самых
         * старых постов.
         */
        const val MAX_BACKFILL_PACKETS = 150
        /** Окно, в котором повторная досылка тому же узлу не дублирует уже отправленное. */
        private const val BACKFILL_REPEAT_MS = 8_000L
        /** Подписчик просит старые посты не чаще раза в полминуты на канал. */
        private const val POSTS_REQUEST_GAP_MS = 30_000L
        /** Пауза между пакетами досылки. */
        private const val BACKFILL_PACKET_GAP_MS = 40L
        /** Рой: кроме владельца, просьбу о постах получают ещё столько соседей. */
        const val SWARM_REQUEST_PEERS = 3
        /** Рой: соседей выбирают случайно из стольких лучших по ярусу. */
        const val SWARM_REQUEST_POOL = 10
        /** Рой: сколько чужих просьб в минуту обслуживает участник-сид. */
        private const val SEED_REPLIES_PER_MINUTE = 6
        /** Рой: буфер кусков без манифеста - записей и срок жизни. */
        private const val PENDING_PIECES = 100
        private const val PENDING_MANIFESTS = 40
        /** Сколько ожидающих roster-пакетов держим до прихода карточки группы. */
        private const val MAX_PENDING_ROSTERS = 8
        /** р250: буфер цитат, приехавших раньше своего сообщения. */
        private const val PENDING_REPLIES = 40
        private const val PENDING_TTL_MS = 60_000L
        /** Метка в списке «уже слали»: манифест поста, а не сообщение. */
        private const val MANIFEST_SENT_PREFIX = "pman:"
        /** Рой, этап 2: первая волна автора - столько лучших из умеющих рой получают пост целиком. */
        const val FIRST_WAVE = 20
        /** Рой, этап 2: собравший пост раздаёт манифест стольким соседям. */
        const val RELAY_FANOUT = 10
        /** Рой, этап 4: кроме сборщиков и читателей ветки, комментарий уходит стольким соседям. */
        const val COMMENT_NEIGHBOURS = 5
        // Числа самого пути комментариев (читатели ветки, ответы, описи) - в GroupComments.
        /** Рой, этап 2: раунды `pwant` и пауза между ними; первая пауза короче. */
        private const val FETCH_ROUNDS = 3
        private const val FETCH_ROUND_MS = 10_000L
        private const val FETCH_FIRST_DELAY_MS = 2_000L
        /** Рой, этап 2: сколько постов тянем полосами одновременно. */
        private const val FETCH_PARALLEL = 3
        /** Рой, этап 2: меньше стольких полос не делим даже при одном известном сиде (второй - сосед наугад). */
        private const val MIN_STRIPES = 2
        /** Рой, этап 2: по скольким темам помним сидов. */
        private const val MAX_TRACKED_TOPICS = 200

        /**
         * Среди скольких свежих манифестов темы группы искать хозяина куска
         * фото (у куска фото нет id головы) и из скольких выбирать досылку
         * соседу по `mreq` (этап 5).
         */
        private const val GROUP_PART_LOOKUP = 40
        private const val MAX_BACKFILL_MANIFESTS = 60
        /** Запас к «новее моего последнего» в просьбе `mreq`: соседи могли получить сообщение раньше меня. */
        private const val POSTS_REQUEST_SLACK_MS = 10_000L
        /** Рой, этап 2: свежий пост от автора ждём до 18 × 5 с (веер автора небыстрый), прежде чем просить куски у соседей. */
        private const val AUTHOR_WAIT_POLLS = 18
        private const val AUTHOR_WAIT_POLL_MS = 5_000L
        /** Рой, этап 2: предел отдачи по `pwant` - кусков в минуту и полос одновременно. */
        private const val PIECES_PER_MINUTE = 60
        private const val SERVE_PARALLEL = 3
        /** Пост моложе этого, пришедший от сида, - новый (непрочитанный), а не досылка старого. */
        private const val FRESH_POST_MS = 15L * 60 * 1000
        /** Рой, этап 2: с такого числа участников владелец шлёт новичку `peers` вместо полного списка. */
        const val ROSTER_LIMIT = 100
        /** Телефон, пропустивший событие вступления, повторно просит состав не чаще этого. */
        /** Рой, этап 2: сколько соседей владелец даёт новичку в `peers`. */
        const val PEERS_SAMPLE = 30
        /** Рой, этап 2: на большом канале владельца спрашивают о недостающем лишь в одном случае из стольких. */
        private const val OWNER_ASK_ONE_IN = 4
        /** Рой, этап 2: сколько ждём ключ новичка (4 × 1.5 с), прежде чем слать ему куски по-старому. */
        private const val KEY_WAIT_POLLS = 4
        private const val KEY_WAIT_POLL_MS = 1_500L
        /** Заголовок поста канала - первая строка текста, не длиннее этого. */
        const val POST_TITLE_CHARS = 40
        private const val PREVIEW_CHARS = 80
        /** Дальность эпидемии каталога: владелец -> контакты -> их контакты. */
        private const val MAX_DIR_HOPS = 2
        private const val DAY_MS = 24L * 60 * 60 * 1000
        /**
         * Не чаще раза в 6 часов повторяем фоновые рассылки каталога, @имени и
         * аватара. Это справочные данные: они не меняются по несколько раз в
         * день, а трафик на слабой сети экономят заметно.
         */
        private const val GOSSIP_MIN_INTERVAL_MS = 6L * 60 * 60 * 1000
        /**
         * Не чаще раза в 10 минут повторяем адресный запрос «представься» к
         * одному и тому же узлу. Имя нужно один раз: как только оно пришло,
         * запрос больше не отправляется вовсе.
         */
        private const val WHOIS_MIN_INTERVAL_MS = 10L * 60 * 1000
        private const val TAG = "GroupRepository"
    }
}
