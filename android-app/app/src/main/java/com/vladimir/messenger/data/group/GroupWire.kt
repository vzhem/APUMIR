package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.textcolor.TextColorWire
import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Проводной конверт групповых событий.
 *
 * Группы живут поверх существующего транспорта 1:1, поэтому каждое групповое
 * событие — это обычный текст с префиксом APUGRP1. Префикс не пересекается с
 * APULAN1 / APULANHS1 (файлы и LAN-сигналинг) и разбирается тем же приёмником,
 * что и остальной трафик.
 *
 * Все поля, где возможен разделитель `|` или перевод строки, кодируются
 * base64url без дополнения, поэтому формат однозначен.
 *
 * Разбор строгий: любое отклонение даёт null, пакет молча отбрасывается.
 */
object GroupWire {

    const val PREFIX = "APUGRP1"

    /** Ограничение на длину конверта, чтобы один пакет не занимал всю очередь. */
    const val MAX_ENVELOPE_BYTES = 16 * 1024

    /** Ключей в одном `pkeys`: владелец + до 15 администраторов. */
    const val MAX_POST_KEYS = 16

    /** Больше стольких сидов один пост полосами не тянут. */
    const val MAX_STRIPES = 4

    /** Адресов соседей в одном `peers`: 30 × ~64 байта укладываются в ~4 КБ открытого текста. */
    const val MAX_PEERS = 30

    const val KIND_MESSAGE = "msg"
    const val KIND_JOIN_REQUEST = "req"
    const val KIND_JOIN_DECISION = "reqd"
    /** Карточка группы владельца абоненту, подавшему заявку: название, число участников, дата. */
    const val KIND_JOIN_INFO = "jinfo"
    /** Абонент спрашивает владельца или админа напрямую: «решена ли моя заявка». */
    const val KIND_JOIN_STATUS = "jsq"
    const val KIND_PIN = "pin"
    const val KIND_ROSTER = "roster"
    const val KIND_GROUP_DELETED = "grpdel"
    const val KIND_GROUP_INFO = "info"
    const val KIND_TOPICS = "topics"
    const val KIND_TOPICS_REQUEST = "treq"
    /** Запрос списка участников для восстановления локальных имён. */
    const val KIND_ROSTER_REQUEST = "rreq"
    const val KIND_GROUP_INFO_REQUEST = "ireq"
    const val KIND_KICK = "kick"
    /** Участник добровольно вышел; помогает членским спискам сходиться у администраторов. */
    const val KIND_MEMBER_LEFT = "left"
    const val KIND_DIRECTORY = "dir"
    const val KIND_NICK = "nick"
    /**
     * р249: «печатает…» в группе и в теме канала.
     *
     * Мимолётный сигнал, как и в личке: в базу не идёт, живёт в памяти и сам
     * гаснет. Конверт групповой (APUGRP1), поэтому старые версии приложения
     * молча пропустят неизвестный вид, а не покажут его текстом в чате - это
     * и есть причина не расширять личный `APUTYP1`.
     */
    const val KIND_TYPING = "typ"
    /**
     * «Представься»: адресный запрос имени и аватара.
     *
     * Нужен, когда собеседник показан набором букв и цифр. Ждать роевую
     * рассылку @имени можно часами - она уходит раз в несколько часов, а
     * запрос решает вопрос за один круг.
     */
    const val KIND_WHOIS = "who"
    /** Аватар участника: маленький JPEG в base64. */
    const val KIND_AVAT = "avat"
    /**
     * День рождения владельца узла: `bday|узел|день|месяц|метка`.
     *
     * Едет только видимая дата и только своим контактам — роевой эпидемии у неё
     * нет: чужая дата не должна уходить дальше, чем человек разрешил. Нулевые
     * день и месяц означают отзыв («дату скрыл»): друзьям велено убрать запись,
     * иначе старая дата осталась бы у них навсегда. Год рождения по сети не
     * едет вообще.
     */
    const val KIND_BIRTHDAY = "bday"
    /**
     * Эмодзи-статус владельца узла: `emst|узел|эмодзи-b64|метка|прыжки`.
     * Общеизвестный признак человека, как @имя и аватар: едет контактам и
     * пересылается дальше с ограничением прыжков. Пустой значок — отзыв.
     */
    const val KIND_EMOJI_STATUS = "emst"
    /**
     * Возможности узла как сервера: `cap|nodeId|offeredBytes|atMs`.
     * Сейчас одно поле - сколько места под пересылку узел отдаёт (ползунок
     * «Место под пересылку»). Только от самого узла своим контактам, без
     * эпидемии: самооценка не должна разъезжаться по сети. Старые телефоны
     * молча отбрасывают.
     */
    const val KIND_CAPABILITIES = "cap"
    /**
     * Правка сообщения (поста канала). Принимается от автора сообщения и от
     * владельца группы; остальные пакеты правки отбрасываются.
     */
    const val KIND_EDIT = "edit"
    /**
     * «Удалить сообщение у всех» (раунд 135): `msdel|groupId|msgId`. Права
     * те же, что у правки: автор, владелец или администратор.
     */
    const val KIND_MESSAGE_DELETE = "msdel"
    const val DELETE_ALL_MARKER = "all:*"
    const val DELETE_BY_AUTHOR_PREFIX = "author:"
    const val DELETE_TOPIC_PREFIX = "topic:"
    /** Индивидуальные ограничения прав участника: `mrest|groupId|nodeId|mask`. */
    const val KIND_MEMBER_RESTRICT = "mrest"
    /**
     * «Пришлите последние посты»: вступивший позже просит владельца канала
     * прислать тексты и фотографии последних постов, а не только список тем.
     */
    const val KIND_POSTS_REQUEST = "preq"
    /**
     * Манифест поста (рой, этап 1): текст и куски фото с хэшами, подпись
     * автора. Позволяет принимать пост от любого участника, а не только от
     * владельца. Старые телефоны вид не знают и молча отбрасывают.
     */
    const val KIND_POST_MANIFEST = "pman"
    /**
     * Ключи подписи постов: `pkeys|groupId|nodeId:b64(pubkey),…`. Узел шлёт
     * свой ключ сам, владелец канала - свой и ключи администраторов.
     */
    const val KIND_POST_KEYS = "pkeys"
    /**
     * Просьба прислать ключи подписи: `pkreq|groupId[|b64(nodeId)]`. В канале
     * отвечают владелец и администраторы. В группе (рой, этап 5) четвёртое
     * поле называет, чей ключ нужен: сам этот узел отвечает своим ключом,
     * владелец и администраторы - своими и его, если он им предъявлялся.
     * Прошлые версии четырёхполевую просьбу отбрасывают (они и не отвечают
     * за группы).
     */
    const val KIND_POST_KEYS_REQUEST = "pkreq"
    /**
     * «Хочу куски» (рой, этап 2): `pwant|groupId|b64(topicId)|k|m|b64(id),…`.
     * «Из m сидов тебе досталась полоса k: пришли куски поста с номером
     * ≡ k (mod m), кроме перечисленных». Номер 0 - текст поста, дальше -
     * куски фото в порядке манифеста.
     */
    const val KIND_PIECE_WANT = "pwant"
    /**
     * «Хочу куски» сообщения (рой, этап 5):
     * `mwant|groupId|b64(topicId)|b64(messageId)|k|m|b64(id),…` - то же, что
     * `pwant`, но пост назван своим id, а не темой: в теме обычной группы
     * сообщений много, и у каждого свой манифест. Прошлые версии вид не
     * знают и молча отбрасывают - они и манифестов групп не хранят.
     */
    const val KIND_MESSAGE_WANT = "mwant"
    /**
     * Просьба дослать сообщения темы группы (рой, этап 5):
     * `mreq|groupId|b64(topicId)|afterMs|limit|k|m` - «из m соседей тебе
     * досталась полоса k: пришли не больше `limit` сообщений темы новее
     * `afterMs`, чьё время ≡ k (mod m)». Полоса считается от времени
     * сообщения, поэтому соседи делят работу, не сговариваясь. Отвечает
     * любой участник, у которого сообщение собрано: манифест `pman`, затем
     * текст и куски конвертами `msg` с автором и временем (как досылка постов
     * канала). Так вернувшийся из офлайна и новичок добирают пропущенное.
     */
    const val KIND_MANIFESTS_REQUEST = "mreq"
    /**
     * «Пришли мне файл» (рой, этап 9): `fwant|groupId|sha256|b64(messageId)|b64url(binding)`.
     * Файл, приложенный к сообщению группы, по группе не рассылается - в
     * сообщении едет только визитка (`APUFILE1:`, см. util.GroupFileMarker).
     * Кому файл нужен, тот просит его у автора или у любого участника, уже
     * получившего файл; в ответ идёт обычная зашифрованная передача
     * (`apu-file1`) лично просителю. Последнее поле - подписанный ключ
     * обмена просителя: участники группы могли никогда не обмениваться
     * файлами, а без закреплённого ключа получателя конверт с ключом файла
     * не запечатать. Прошлые версии вид не знают и молча отбрасывают.
     */
    const val KIND_FILE_WANT = "fwant"
    /**
     * «Файл у меня» (рой, этап 9): `fhave|groupId|sha256|b64(messageId)` -
     * участник, получивший файл целиком, говорит нескольким соседям, что у
     * него теперь можно просить. Так раздача расходится от автора по
     * группе, как куски поста по сидам.
     */
    const val KIND_FILE_HAVE = "fhave"
    /**
     * «Файла у меня нет» (рой, этап 11): `fnone|groupId|sha256` - ответ сида
     * на `fwant`, когда копии больше нет (истекла, автор убрал, участник
     * вышел). Проситель сразу спрашивает следующего, а не ждёт полминуты
     * тишины. Прошлые версии вид не знают и молча отбрасывают - тогда
     * работает прежнее ожидание.
     */
    const val KIND_FILE_NONE = "fnone"
    /**
     * «Я раздаю обновление» (рой APK, `docs/UPDATE_SEEDING.md`):
     * `upk|версия|sha256|байт|atMs`. Шлёт сид всем известным узлам, как `cap`:
     * только от самого узла, без эпидемии. Версия — числовая (11.70.29):
     * телефоны с такой же или новой версией объявление игнорируют, так что
     * файл расходится «всем, у кого ниже версия». Старые телефоны вид не
     * знают и молча отбрасывают.
     */
    const val KIND_UPDATE_PACK = "upk"
    /**
     * «Пришли мне обновление» (рой APK): `upwant|версия|sha256|b64(привязка)`.
     * [привязка] — подписанный ключ обмена просителя (как у `fwant`), чтобы
     * сид закрепил его и запечатал конверт с ключом файла.
     */
    const val KIND_UPDATE_WANT = "upwant"
    /**
     * «У меня нет этой версии» (рой APK): ответ на `upwant`, проси у другого
     * сида. Старые телефоны вид не знают и молча отбрасывают.
     */
    const val KIND_UPDATE_NONE = "upnone"
    /**
     * «У тебя есть что-нибудь новее, чем моя версия?» (рой APK):
     * `upask|моя_версия`. Шлёт телефон по кнопке «Проверить новую версию»
     * известным узлам; сид, у которого версия новее, отвечает одним `upk`
     * именно этому узлу (не всем). Старые телефоны вид не знают и молча
     * отбрасывают — ответ им просто не придёт.
     */
    const val KIND_UPDATE_ASK = "upask"
    /**
     * «Я раздаю пакет функций» (раздача пакетов роем, docs/FEATURE_PACKS.md):
     * `fpk|пакет|abi|sha256|байт|atMs`. Как `upk`: только от самого узла,
     * без эпидемии. У кого пакет скачан — тот и раздаёт; у кого нет —
     * спрашивает `fpask`/`fpwant`. Старые телефоны вид не знают и молча
     * отбрасывают.
     */
    const val KIND_FEATURE_PACK = "fpk"
    /** «Пришли мне пакет функций»: `fpwant|пакет|abi|sha256|b64(привязка)`. */
    const val KIND_FEATURE_PACK_WANT = "fpwant"
    /** «У меня нет этого пакета»: ответ на `fpwant`, проси у другого. */
    const val KIND_FEATURE_PACK_NONE = "fpnone"
    /** «У тебя есть пакет?» соседу лично: `fpask|пакет|abi`. */
    const val KIND_FEATURE_PACK_ASK = "fpask"
    /**
     * «Я раздаю ПАТЧ обновления» (рой APK, раунд 133):
     * `uppk|от_версии|до_версии|sha256_патча|байт|sha256_apk|atMs`.
     * Патч — та же разница, что качается с официального сайта (формат
     * APUBSP1): телефон с версией «от_версии» берёт только его (в разы
     * меньше целого APK) и собирает новый APK у себя; собранный обязан
     * сойтись с [sha256_apk]. Старые телефоны вид не знают и молча
     * отбрасывают.
     */
    const val KIND_UPDATE_PATCH_PACK = "uppk"
    /**
     * «Пришли мне патч обновления» (рой APK):
     * `uppwant|от_версии|до_версии|sha256_патча|b64(привязка)`. Привязка —
     * как у `upwant`: подписанный ключ обмена просителя для конверта сида.
     * Отказ — тем же `upnone` (версия = «до_версии», sha = патча).
     */
    const val KIND_UPDATE_PATCH_WANT = "uppwant"

    /** Ключ обмена в `fwant`: как у HELLO файловой передачи. */
    const val MAX_FILE_WANT_BINDING_BYTES = 512

    /**
     * Метка «понимаю групповые манифесты» в `fwant` (K2, v11.70.25):
     * приписывается к идентификатору сообщения (`<id>#g1`), а не отдельным
     * полем - телефон до v11.70.25 разбирает `fwant` только из шести полей и
     * седьмое отбросил бы вместе с просьбой; хвост же он молча переносит в
     * метку своей исходящей передачи, где он ничему не мешает. Сид новой
     * версии по метке отдаёт общий манифест (`grp_`, полосы от нескольких
     * сидов), без метки - прежнюю передачу лично просителю.
     */
    const val FILE_WANT_GROUP_MARK = "#g1"

    /** Идентификатор сообщения в `fwant`/`fhave`: UUID - 36 знаков, с запасом. */
    const val MAX_FILE_MESSAGE_ID_CHARS = 64
    /** Версия в пакетах роя APK: `9999.9999.9999.9999` — предел поля. */
    const val MAX_UPDATE_VERSION_CHARS = 23

    /** Сообщений в одном ответе на `mreq` - столько же, сколько постов досылается новичку канала. */
    const val MAX_MANIFESTS_REQUEST = 20
    /**
     * Выборка соседей (рой, этап 2): `peers|groupId|count|nodeId,…`.
     * На большом канале полный список участников в пакет не помещается;
     * владелец даёт новичку `count` (число подписчиков для карточки) и до
     * [MAX_PEERS] адресов, у кого спрашивать посты. Имена узлы узнают по
     * `who` и из конвертов сообщений.
     */
    const val KIND_PEERS = "peers"
    /**
     * Просьба прислать счётчики постов (рой, этап 3): `pcreq|groupId|b64(topicId),…`.
     * На большом канале просмотры и реакции стекаются к владельцу и
     * администраторам, а не ко всем подписчикам; открывая канал, читатель
     * спрашивает сводные числа у одного из них.
     */
    const val KIND_COUNTERS_REQUEST = "pcreq"
    /**
     * Сводные счётчики постов от владельца или администратора:
     * `pcnt|groupId|cells`, где cell = `b64(topicId),b64(messageId),views,
     * b64(emoji)=n+b64(emoji)=n`, а cells разделены `;`.
     */
    const val KIND_COUNTERS = "pcnt"
    /**
     * Просьба прислать комментарии поста (рой, этап 4):
     * `creq|groupId|b64(topicId)|limit|beforeMs|afterMs|have|want`. На большом
     * канале комментарий уходит не всем подписчикам, а владельцу и
     * администраторам («сборщикам») и небольшой выборке соседей; читатель,
     * открыв комментарии, просит у сборщика: ровно `want` (после сверки
     * описи), иначе последние `limit` старше `beforeMs` («показать ещё»),
     * иначе новее `afterMs` (всё, что появилось с прошлого раза), - кроме
     * `have`. `have` и `want` - начала идентификаторов сообщений
     * ([COMMENT_ID_CHARS] знаков) через запятую. Ответ - опись `cids` и
     * обычные конверты `msg` с автором и временем, как при досылке постов.
     */
    const val KIND_COMMENTS_REQUEST = "creq"
    /**
     * Опись комментариев темы у сборщика: `cids|groupId|b64(topicId)|count|p,p,…`
     * - сколько всего и начала идентификаторов самых свежих (до
     * [MAX_COMMENT_IDS], от новых к старым). По ней читатель точно знает,
     * чего у него нет, и просит недостающее по `want`.
     */
    const val KIND_COMMENT_IDS = "cids"
    /**
     * Число комментариев по темам: `cinf|groupId|b64(topicId)=n,…`. Идёт
     * вдогонку сводке счётчиков (`pcnt`): по нему лента показывает настоящее
     * «Комментарии (N)», а не число дошедших до этого телефона.
     */
    const val KIND_COMMENT_COUNTS = "cinf"

    /**
     * Смена владельца группы или канала: `own|groupId|b64(новый)|b64(прежний)|время|режим`.
     *
     * Два режима. `give` - добровольная передача: шлёт сам владелец, получатели
     * верят, только если прежний владелец в пакете совпадает с их владельцем.
     * `take` - наследование после пропажи владельца: шлёт администратор
     * (или участник, если администраторов нет), получатели верят, только если
     * их владелец молчит дольше срока. Старые телефоны вид не знают и молча
     * отбрасывают - остаются с прежним владельцем, как раньше.
     */
    const val KIND_OWNER = "own"

    /**
     * р250: ответ на сообщение группы или темы - `mrep|groupId|msgId|to|author|text`.
     *
     * Отдельный вид, а не десятое поле в `msg`: конверт сообщения из 5-9 частей
     * понимают все прежние телефоны, а любой новый вид они МОЛЧА ПРОПУСКАЮТ.
     * Так ответ показывается цитатой там, где приложение новое, и просто
     * текстом там, где старое - сообщение не теряется ни у кого.
     */
    const val KIND_REPLY = "mrep"

    /**
     * р250: опрос - `poll|groupId|topicId|pollId|msgId|question|anon|multi|opt,…`.
     *
     * Опрос едет своим конвертом и приклеивается к уже ушедшему сообщению
     * (посту) по его идентификатору: текст сообщения остаётся текстом, и
     * старые телефоны показывают вопрос как обычное сообщение.
     */
    const val KIND_POLL = "poll"

    /** р250: голос в опросе - `pvot|groupId|pollId|voterId|voterName|0,2,…`. */
    const val KIND_POLL_VOTE = "pvot"

    /** р250: опрос закрыт - `pcls|groupId|pollId`. */
    const val KIND_POLL_CLOSE = "pcls"

    /**
     * р250: медленный режим группы - `slow|groupId|seconds`.
     *
     * Отдельный вид по той же причине, что и ответ: конверт `info` из 9-10
     * частей разбирают прежние версии, и добавлять в него поле нельзя - иначе
     * обновление информации о группе перестало бы доходить до старых телефонов.
     */
    const val KIND_SLOW_MODE = "slow"

    /**
     * Настройки красной кнопки SOS: `soscfg|groupId|enabled|count|pressRole`.
     *
     * Отдельный вид по той же причине, что и медленный режим: старые
     * телефоны молча отбрасывают неизвестный вид, а кнопку у себя просто
     * не покажут (и тревожные сообщения увидят обычными - текст сигнала
     * несёт свой смысл и без раскраски).
     */
    const val KIND_SOS_SETTINGS = "soscfg"

    /**
     * Свой текст тревожного сообщения: `sostxt|groupId|b64(text)`.
     *
     * Отдельный вид, а не четвёртое поле в `soscfg`: конверт настроек из
     * шести частей старые телефоны разбирают, а из семи - отбросили бы
     * целиком, и вместе с текстом потеряли бы видимость кнопки, число
     * сообщений и кто вправе нажимать. Пустой текст - «вернуть как было»:
     * у получателя снова действует текст по умолчанию.
     */
    const val KIND_SOS_TEXT = "sostxt"

    /** Режим пакета [KIND_OWNER]: добровольная передача от нынешнего владельца. */
    const val OWNER_MODE_GIVE = "give"

    /** Режим пакета [KIND_OWNER]: наследование прав после пропавшего владельца. */
    const val OWNER_MODE_TAKE = "take"

    /** Комментариев в одном ответе сборщика (и в первом окне «последние»). */
    const val MAX_COMMENT_BACKFILL = 20

    /** Идентификаторов в `have` и `want` просьбы о комментариях: 20 × 9 байт. */
    const val MAX_COMMENT_HAVE = 20

    /** Идентификаторов в описи `cids`: 100 × 9 байт - меньше килобайта; глубже - по «показать ещё». */
    const val MAX_COMMENT_IDS = 100

    /** Столько первых знаков идентификатора (UUID) хватает, чтобы различать комментарии одной темы. */
    const val COMMENT_ID_CHARS = 8

    /** Тем в одной просьбе о счётчиках - столько же, сколько постов досылается новичку. */
    const val MAX_COUNTER_TOPICS = 20

    /** Постов в одном пакете счётчиков: с реакциями это около 3 КБ - проходит через брокер. */
    const val MAX_COUNTER_CELLS = 10

    /** Значков реакций на пост в сводке: самые частые. */
    const val MAX_COUNTER_EMOJI = 8

    /**
     * р250: варианты ответа - одной строкой для базы (черновик опроса и итоги
     * лежат в `group_polls.optionsCsv`). Кодировка та же, что в конверте:
     * внутри варианта может быть что угодно, кроме разделителя после кодирования.
     */
    fun encodeOptions(options: List<String>): String =
        options.take(MAX_POLL_OPTIONS).joinToString(",") { encode(it) }

    /** р250: разбор колонки с вариантами (обратно к [encodeOptions]). */
    fun decodeOptions(csv: String): List<String> =
        if (csv.isBlank()) emptyList() else csv.split(',').mapNotNull { cell -> decode(cell)?.takeIf { it.isNotBlank() } }

    // ── р250: опросы ────────────────────────────────────────────────────────

    /** Вариантов в одном опросе: 10 × 100 знаков укладываются в конверт вместе с вопросом. */
    const val MAX_POLL_OPTIONS = 10

    /** Меньше двух вариантов опрос не имеет смысла. */
    const val MIN_POLL_OPTIONS = 2

    /** Знаков в одном варианте ответа. */
    const val MAX_POLL_OPTION_CHARS = 100

    /** Знаков в вопросе опроса. */
    const val MAX_POLL_QUESTION_CHARS = 255

    /** Знаков из исходного сообщения, которые показываются как цитата в ответе. */
    const val REPLY_PREVIEW_CHARS = 120

    /**
     * р250: варианты медленного режима, секунды. Первое значение (0) -
     * «выключен»; остальные совпадают с привычными настройками мессенджеров.
     */
    val SLOW_MODE_CHOICES: List<Int> = listOf(0, 10, 30, 60, 300, 900)

    /** Больше этого ждать между сообщениями бессмысленно: режим станет наказанием. */
    const val SLOW_MODE_MAX_SECONDS = 3600

    const val DECISION_APPROVED = "APPROVED"
    const val DECISION_REJECTED = "REJECTED"

    sealed class Packet {
        data class Message(
            val groupId: String,
            val topicId: String,
            val text: String,
            /**
             * Идентификатор сообщения у ОТПРАВИТЕЛЯ.
             *
             * Без него у каждого получателя сообщение ложилось под своим
             * транспортным id, и пакет Pin (в нём id отправителя) не находил
             * строку: закреп видела только тот, кто закреплял. Теперь id один
             * на всю группу. У старых конвертов поля нет - оно пустое.
             */
            val messageId: String = "",
            /**
             * Имя отправителя на его собственном телефоне.
             *
             * Список участников рассылается только при изменении состава, и
             * телефон, который в тот момент был не в сети, имени так и не
             * узнаёт. Поэтому имя ездит вместе с сообщением: получил
             * сообщение - сразу знаешь, кто написал.
             */
            val senderName: String = "",
            /**
             * Настоящий автор, если сообщение пересылает не он.
             *
             * Владелец канала досылает опоздавшему подписчику старые посты от
             * своего имени, но написать их мог администратор. Пустое поле -
             * автор и есть отправитель (все конверты старого образца).
             */
            val authorId: String = "",
            /**
             * Исходное время сообщения при досылке старых постов; 0 у живых
             * сообщений. Без него пост недельной давности показывался бы
             * опоздавшему как написанный только что.
             */
            val sentAtMs: Long = 0L,
            /** Palette id for the message body; empty keeps the bubble theme. */
            val textColor: String = "",
            /** Palette id for the sender display name. */
            val senderNameColor: String = "",
        ) : Packet()

        /** Правка текста сообщения: новый текст ложится под тот же id. */
        data class Edit(
            val groupId: String,
            val topicId: String,
            val messageId: String,
            val text: String,
        ) : Packet()

        /**
         * Команда удаления [messageId]. [deleterId] сохранён для wire-совместимости;
         * это неподписанная подсказка и не является доказательством полномочий.
         * Получатель авторизует только аутентифицированного транспортного отправителя.
         */
        data class MessageDelete(
            val groupId: String,
            val messageId: String,
            val deleterId: String = "",
        ) : Packet()

        /** Индивидуальное ограничение прав участника [nodeId] в группе [groupId]. */
        data class MemberRestrict(
            val groupId: String,
            val nodeId: String,
            val permissionsMask: Long,
        ) : Packet()

        /**
         * р250: сообщение [messageId] - ответ на [replyToId].
         *
         * Автор и текст цитаты едут в конверте: исходное сообщение могло быть
         * удалено или не дойти, а цитата должна показываться везде одинаково,
         * без пересчёта по локальной базе.
         */
        data class Reply(
            val groupId: String,
            val messageId: String,
            val replyToId: String,
            val replyAuthor: String = "",
            val replyText: String = "",
        ) : Packet()

        /**
         * р250: опрос, приклеенный к сообщению [messageId] темы [topicId].
         *
         * Повторная доставка того же опроса (ретрансляция, досылка новичку) не
         * сбрасывает итоги: получатель записывает опрос, только если его ещё нет.
         */
        data class Poll(
            val groupId: String,
            val topicId: String,
            val pollId: String,
            val messageId: String,
            val question: String,
            val options: List<String>,
            val anonymous: Boolean = false,
            val multiChoice: Boolean = false,
        ) : Packet()

        /**
         * р250: голос участника [voterId] в опросе [pollId].
         *
         * Пустой [choices] - голос отозван. Повторное голосование заменяет
         * прежний выбор: передумал - голос переезжает, а не удваивается.
         */
        data class PollVote(
            val groupId: String,
            val pollId: String,
            val voterId: String,
            val voterName: String = "",
            val choices: List<Int> = emptyList(),
        ) : Packet()

        /** р250: опрос [pollId] закрыт - голосовать нельзя, итоги видны. */
        data class PollClose(val groupId: String, val pollId: String) : Packet()

        /**
         * р250: медленный режим группы - участник ждёт [seconds] секунд между
         * своими сообщениями; 0 - режим выключен.
         */
        data class Wallpaper(val groupId: String, val revision: String, val index: Int, val total: Int, val data: String) : Packet()
        data class WallpaperRequest(val groupId: String) : Packet()
        data class MemberListVisibility(val groupId: String, val visible: Boolean) : Packet()
        data class MemberListVisibilityRequest(val groupId: String) : Packet()

        data class QuietHoursRequest(val groupId: String) : Packet()

        data class QuietHours(val groupId: String, val schedule: String) : Packet()

        data class SlowMode(val groupId: String, val seconds: Int) : Packet()

        /**
         * Настройки кнопки SOS: показывать ли кнопку, сколько тревожных
         * сообщений уходит за одно нажатие ([count], 3..5) и кто вправе
         * нажимать ([pressRole] - GroupSos.PRESS_*).
         */
        data class SosSettings(
            val groupId: String,
            val enabled: Boolean,
            val count: Int,
            val pressRole: String,
        ) : Packet()

        /** Свой текст тревоги из настроек группы; пусто - текст по умолчанию. */
        data class SosText(val groupId: String, val text: String) : Packet()

        /**
         * Просьба прислать последние [limit] постов канала целиком.
         *
         * [have] - темы, чьи посты у просящего уже есть: владелец их не шлёт,
         * иначе каждый запуск приложения гонял бы по сети одни и те же фото.
         */
        data class PostsRequest(
            val groupId: String,
            val limit: Int,
            val have: List<String> = emptyList(),
        ) : Packet()

        /**
         * Манифест поста: см. [com.vladimir.messenger.data.swarm.PostManifest].
         * Подпись здесь НЕ проверена - это делает приёмник.
         */
        data class PostManifest(
            val manifest: com.vladimir.messenger.data.swarm.PostManifest,
        ) : Packet()

        /** Ключи подписи постов: пары «узел → открытый ключ Ed25519 (32 байта)». */
        data class PostKeys(
            val groupId: String,
            val keys: List<Pair<String, ByteArray>>,
        ) : Packet()

        /** Просьба о ключах подписи; [nodeId] - чей ключ нужен (пусто - владельца и администраторов). */
        data class PostKeysRequest(val groupId: String, val nodeId: String = "") : Packet()

        /**
         * Просьба дослать сообщения темы группы новее [afterMs], не больше
         * [limit], полоса [stripe] из [stripes] по времени сообщения.
         */
        data class ManifestsRequest(
            val groupId: String,
            val topicId: String,
            val afterMs: Long,
            val limit: Int,
            val stripe: Int = 0,
            val stripes: Int = 1,
        ) : Packet()

        /** Выборка соседей от владельца: [memberCount] подписчиков всего, [nodeIds] - у кого спрашивать. */
        data class Peers(
            val groupId: String,
            val memberCount: Int,
            val nodeIds: List<String>,
        ) : Packet()

        /** Просьба прислать сводные счётчики перечисленных постов (тем). */
        data class CountersRequest(
            val groupId: String,
            val topicIds: List<String>,
        ) : Packet()

        /** Сводные счётчики постов от владельца или администратора. */
        data class Counters(
            val groupId: String,
            val cells: List<PostCounters>,
        ) : Packet()

        /**
         * Просьба прислать комментарии поста (темы [topicId]): ровно [want]
         * (начала идентификаторов); иначе последние [limit] штук старше
         * [beforeMs] (если он задан); иначе новее [afterMs] - кроме [have].
         */
        data class CommentsRequest(
            val groupId: String,
            val topicId: String,
            val limit: Int,
            val beforeMs: Long = 0L,
            val afterMs: Long = 0L,
            val have: List<String> = emptyList(),
            val want: List<String> = emptyList(),
        ) : Packet()

        /** Опись комментариев темы у сборщика: всего [count], начала идентификаторов свежих - [ids]. */
        data class CommentIds(
            val groupId: String,
            val topicId: String,
            val count: Int,
            val ids: List<String>,
        ) : Packet()

        /** Сколько комментариев у сборщика в каждой из тем: «тема → число». */
        data class CommentCounts(
            val groupId: String,
            val counts: List<Pair<String, Int>>,
        ) : Packet()

        /**
         * Просьба прислать полосу кусков поста темы [topicId]; [have] - что
         * уже есть. [messageId] задан у сообщения группы (`mwant`): там пост
         * ищут по нему, а не по теме; у поста канала (`pwant`) он пустой.
         */
        data class PieceWant(
            val groupId: String,
            val topicId: String,
            val stripe: Int,
            val stripes: Int,
            val have: List<String> = emptyList(),
            val messageId: String = "",
        ) : Packet()

        data class TopicCreated(
            val groupId: String,
            val topicId: String,
            val name: String,
            /** Значок темы (эмодзи). Старые конверты приходили без него. */
            val iconEmoji: String = "",
        ) : Packet()

        /** Раунд 260: переименование/смена значка существующей темы. */
        data class TopicUpdated(
            val groupId: String,
            val topicId: String,
            val name: String,
            val iconEmoji: String,
        ) : Packet()

        /** Задача 73: тема удалена автором с правом управления темами. */
        data class TopicDeleted(
            val groupId: String,
            val topicId: String,
        ) : Packet()

        data class JoinRequest(
            val groupId: String,
            val displayName: String,
            val note: String,
            /**
             * Slug ссылки, по которой пришёл человек. По нему владелец находит
             * пригласительную запись и решает, пускать сразу или ждать одобрения.
             * У заявок старого образца slug пустой.
             */
            val slug: String = "",
            /** Когда абонент подал заявку (его часы). 0 - заявка старого образца. */
            val requestedAtMs: Long = 0L,
        ) : Packet()

        data class JoinDecision(
            val groupId: String,
            val nodeId: String,
            val approved: Boolean, val requestedAtMs: Long = 0L,
        ) : Packet()

        /** Запрос статуса заявки: [requesterId] спрашивает, решена ли его заявка. */
        data class JoinStatusQuery(val groupId: String, val requesterId: String, val requestedAtMs: Long = 0L) : Packet()

        /** Карточка группы для абонента, который подал заявку. */
        data class JoinInfo(
            val groupId: String,
            val requesterId: String,
            val title: String,
            val memberCount: Int,
            val isChannel: Boolean,
            val ownerName: String,
            val createdAtMs: Long,
        ) : Packet()

        data class Pin(
            val groupId: String,
            val topicId: String,
            val messageId: String,
            val pinned: Boolean,
        ) : Packet()

        /**
         * Владелец удалил группу: получатели стирают свою копию.
         * Принимаем только от ownerId группы (проверка в приёмнике).
         */
        data class GroupDeleted(val groupId: String) : Packet()

        /**
         * Список участников: строки "nodeId,displayName,role" через ';'.
         *
         * Старые конверты не содержат [memberCount] и разбираются как 0.
         * Новые конверты передают ожидаемое число участников даже когда
         * пакет является частичным: получатель может понять, что состав ещё
         * не сошёлся, и запросить полный снимок у владельца/администратора.
         */
        data class Roster(
            val groupId: String,
            val entries: List<RosterEntry>,
            val memberCount: Int = 0,
        ) : Packet()

        /**
         * Карточка группы: её шлёт владелец человеку, которого только что
         * принял. Без неё у нового участника нет ни названия, ни владельца —
         * создать локальную строку группы не из чего, и вступление «проходит»,
         * но группа не появляется в списке.
         *
         * Принимаем только от `ownerId` (проверка в приёмнике).
         */
        /**
         * Список тем группы. Шлётся новому участнику вместе с карточкой группы:
         * темы создаются пакетом TopicCreated в момент создания, и тот, кто
         * вступил позже, без такого списка видит пустой чат без тем.
         */
        data class Topics(
            val groupId: String,
            val entries: List<TopicEntry>,
        ) : Packet()

        /**
         * Участник просит прислать список тем. Нужно вступившим позже: темы
         * создаются пакетом TopicCreated, и опоздавший их не застал.
         */
        data class TopicsRequest(val groupId: String) : Packet()

        data class RosterRequest(val groupId: String) : Packet()

        data class GroupInfoRequest(val groupId: String) : Packet()

        /** «Представься»: [requesterId] просит прислать ему имя и аватар. */
        data class WhoIs(val requesterId: String) : Packet()

        /**
         * Участника исключили или ограничили. Активные участники фиксируют
         * бан в своих копиях; адресат получает тот же пакет и помечает группу
         * покинутой, чтобы она исчезла из его списка.
         */
        data class Kick(val groupId: String, val nodeId: String) : Packet()

        data class BlockMutation(val groupId: String, val nodeId: String, val banned: Boolean, val eventAtMs: Long) : Packet()

        /** Добровольный выход участника; получатель сверяет nodeId с отправителем. */
        data class MemberLeft(val groupId: String, val nodeId: String) : Packet()

        /**
         * Запись сетевого каталога: владелец публично делится группой/каналом,
         * контакты сохраняют и пересылают дальше (hops ограничивает дальность).
         * Старые сборки видят неизвестный вид «dir» и молча пропускают.
         */
        data class Directory(
            val groupId: String,
            val title: String,
            val about: String,
            val ownerId: String,
            val slug: String,
            val isChannel: Boolean,
            val needsApproval: Boolean,
            val hops: Int,
        ) : Packet()

        /**
         * Регистрация @имени: владелец объявляет имя и время регистрации,
         * контакты сохраняют и пересылают дальше. При споре прав тот, у кого
         * время раньше. Имя хранится без собаки.
         */
        data class Nick(
            val ownerId: String,
            val name: String,
            val registeredAtMs: Long,
            val hops: Int,
            /** Palette id for the owner's display name; absent in old packets. */
            val nameColor: String = "",
        ) : Packet()

        /**
         * Просьба прислать файл [sha256], приложенный к сообщению [messageId]
         * группы (рой, этап 9). [binding] - подписанный ключ обмена
         * просителя (пусто у пакета без ключа: тогда сид полагается на уже
         * закреплённый).
         */
        data class FileWant(
            val groupId: String,
            val sha256: String,
            val messageId: String,
            val binding: ByteArray = ByteArray(0),
            /** Проситель принимает групповой манифест (K2): можно слать общие куски. */
            val groupCapable: Boolean = false,
        ) : Packet()

        /** Отправитель получил файл [sha256] сообщения [messageId] целиком и готов раздавать. */
        data class FileHave(
            val groupId: String,
            val sha256: String,
            val messageId: String,
        ) : Packet()

        /** У отправителя файла [sha256] нет (ответ на просьбу): просить надо у другого. */
        data class FileNone(
            val groupId: String,
            val sha256: String,
        ) : Packet()

        /**
         * Отправитель раздаёт обновление APU версии [version]
         * (рой APK, `docs/UPDATE_SEEDING.md`): файл с [sha256] размером
         * [sizeBytes]. Объявление несёт сам сид, повторять его дальше
         * не нужно (как у `cap`).
         */
        data class UpdatePack(
            val version: String,
            val sha256: String,
            val sizeBytes: Long,
            val atMs: Long,
        ) : Packet()

        /**
         * Просьба о обновлении версии [version] ([sha256]). [binding] —
         * подписанный ключ обмена просителя (пусто, если ещё нет: сид
         * ответит отказом, проситель повторит, когда HELLO дойдёт).
         */
        data class UpdateWant(
            val version: String,
            val sha256: String,
            val binding: ByteArray = ByteArray(0),
        ) : Packet()

        /** У отправителя версии обновления [version] нет (ответ на [UpdateWant]). */
        data class UpdateNone(
            val version: String,
            val sha256: String,
        ) : Packet()

        /**
         * «У тебя есть обновление новее моей версии [version]?» (рой APK):
         * запрос кнопки «Проверить новую версию». Сид отвечает одним
         * [UpdatePack], если его версия новее.
         */
        data class UpdateAsk(
            val version: String,
        ) : Packet()

        /**
         * Отправитель раздаёт пакет функций [packId] под [abi]
         * (раздача пакетов роем): файл с [sha256] размером [sizeBytes].
         */
        data class FeaturePackHave(
            val packId: String,
            val abi: String,
            val sha256: String,
            val sizeBytes: Long,
            val atMs: Long,
        ) : Packet()

        /** Просьба о пакете [packId] под [abi] ([sha256]); [binding] — как у [UpdateWant]. */
        data class FeaturePackWant(
            val packId: String,
            val abi: String,
            val sha256: String,
            val binding: ByteArray = ByteArray(0),
        ) : Packet()

        /** У отправителя пакета [packId] под [abi] нет (ответ на [FeaturePackWant]). */
        data class FeaturePackNone(
            val packId: String,
            val abi: String,
            val sha256: String,
        ) : Packet()

        /** «У тебя есть пакет [packId] под [abi]?» — вопрос одному соседу. */
        data class FeaturePackAsk(
            val packId: String,
            val abi: String,
        ) : Packet()

        /**
         * Отправитель раздаёт ДИФФ-ПАТЧ обновления (рой APK, раунд 133):
         * от версии [fromVersion] до [toVersion], файл патча [patchSha256]
         * размером [sizeBytes]; собранный из патча APK обязан сойтись с
         * [apkSha256] (это sha256 релиза). Сам патч идёт файловой машиной
         * (кусочки в `apkseed`), как и целый APK.
         */
        data class UpdatePatchPack(
            val fromVersion: String,
            val toVersion: String,
            val patchSha256: String,
            val sizeBytes: Long,
            val apkSha256: String,
            val atMs: Long,
        ) : Packet()

        /**
         * Просьба о патче от [fromVersion] до [toVersion] ([patchSha256]).
         * [binding] — подписанный ключ обмена просителя (как у [UpdateWant]).
         */
        data class UpdatePatchWant(
            val fromVersion: String,
            val toVersion: String,
            val patchSha256: String,
            val binding: ByteArray = ByteArray(0),
        ) : Packet()

        /**
         * Возможности узла: сколько места под пересылку он отдаёт (байт).
         * Принимается только от [nodeId] = отправитель (проверка в приёмнике).
         */
        data class Capabilities(
            val nodeId: String,
            val offeredBytes: Long,
            val atMs: Long,
        ) : Packet()

        /**
         * Аватар: JPEG 96x96 в base64, присланный владельцем. Свежесть по
         * updatedAtMs: старые пакеты не затирают новые.
         */
        data class Avatar(
            val ownerId: String,
            val dataB64: String,
            val updatedAtMs: Long,
            val hops: Int,
        ) : Packet()

        /**
         * День рождения, объявленный владельцем. [day] и [month] нулевые — отзыв:
         * человек скрыл дату, запись у получателя убирается. Года здесь нет:
         * друзьям для поздравления он не нужен, а возраст — личное дело.
         */
        data class Birthday(
            val ownerId: String,
            val day: Int,
            val month: Int,
            val updatedAtMs: Long,
        ) : Packet()

        /** Эмодзи-статус владельца: один значок у профиля; пустой — отзыва нет статуса. */
        data class EmojiStatus(
            val ownerId: String,
            val emoji: String,
            val updatedAtMs: Long,
            val hops: Int,
        ) : Packet()

        data class GroupInfo(
            val groupId: String,
            val title: String,
            val about: String,
            val ownerId: String,
            val inviteSlug: String,
            val isPublic: Boolean,
            val topicsEnabled: Boolean,
            /** Канал, а не группа. У старых конвертов поля нет - это группа. */
            val isChannel: Boolean = false,
        ) : Packet()

        /**
         * Смена владельца группы или канала.
         *
         * [voluntary] = true - «give»: нынешний владелец сам передаёт права
         * (пакет шлёт он сам). [voluntary] = false - «take»: администратор
         * (или участник без администраторов) забирает права владельца,
         * который пропал. Получатель решает, верить ли, по своей копии
         * состава и по молчанию своего владельца (GroupOwnership).
         */
        data class OwnerClaim(
            val groupId: String,
            val newOwnerId: String,
            val previousOwnerId: String,
            val atMs: Long,
            val voluntary: Boolean,
        ) : Packet()

        /**
         * р249: участник набирает текст в группе (или в теме канала).
         *
         * @param topicId тема, в которой печатают; пусто - общий чат группы.
         */
        data class Typing(
            val groupId: String,
            val topicId: String,
            val typing: Boolean,
        ) : Packet()
    }

    data class RosterEntry(val nodeId: String, val displayName: String, val role: String, val adminMask: Long? = null)

    /**
     * Сводка одного поста: сколько разных читателей его открыли и сколько
     * реакций каждого значка стоит на сообщении-посте [messageId].
     */
    data class PostCounters(
        val topicId: String,
        val messageId: String,
        val views: Int,
        val reactions: List<Pair<String, Int>>,
        /** Сколько раз пост переслали (репосты); старые сборки поля не знают. */
        val forwards: Int = 0,
    )

    data class TopicEntry(val topicId: String, val name: String, val iconEmoji: String = "",
        val minRank: Int = 1, val accessMode: Int = 1)

    fun isGroupPacket(text: String?): Boolean =
        text != null && text.length <= MAX_ENVELOPE_BYTES && text.startsWith("$PREFIX|")

    // ── Сборка ────────────────────────────────────────────────────────────────

    fun buildMessage(
        groupId: String,
        topicId: String,
        text: String,
        messageId: String = "",
        senderName: String = "",
        authorId: String = "",
        sentAtMs: Long = 0L,
        textColor: String = "",
        senderNameColor: String = "",
    ): String {
        // Цвета живут внутри уже существующего поля текста. Поэтому старый
        // телефон принимает обычный 5/6/7/9-полевой пакет и доставляет его,
        // а новый клиент распаковывает цвет до записи в Room. Это важнее, чем
        // добавлять 10-е/11-е поля, которые старые версии просто отбросили бы.
        val wireText = TextColorWire.wrap(text, textColor, senderNameColor)
        val base = "$PREFIX|$KIND_MESSAGE|$groupId|$topicId|${encode(wireText)}"
        // Поля добавляются по порядку и только если есть что добавить:
        // конверт из 5 частей понимают даже телефоны с прошлой версией.
        val relayed = authorId.isNotBlank() || sentAtMs > 0L
        if (messageId.isBlank() && senderName.isBlank() && !relayed) return base
        val withId = "$base|${encode(messageId)}"
        if (senderName.isBlank() && !relayed) return withId
        val withName = "$withId|${encode(senderName)}"
        return if (!relayed) {
            withName
        } else {
            "$withName|${encode(authorId)}|${sentAtMs.coerceAtLeast(0L)}"
        }
    }

    /** Правка сообщения: тот же id, новый текст. */
    fun buildEdit(groupId: String, topicId: String, messageId: String, text: String): String =
        "$PREFIX|$KIND_EDIT|$groupId|$topicId|${encode(messageId)}|${encode(text)}"

    /**
     * «Удалить сообщение у всех»: группа, идентификатор и совместимое поле
     * [deleterId]. Получатели не используют это поле как proof: права
     * проверяются по аутентифицированному отправителю текущего hop. Старые
     * четырёхпольные пакеты (раунд 135) также остаются допустимыми.
     */
    fun buildMessageDelete(groupId: String, messageId: String, deleterId: String): String {
        require(groupId.isNotBlank()) { "bad group id" }
        require(messageId.isNotBlank()) { "bad message id" }
        require(deleterId.isNotBlank()) { "bad deleter id" }
        return "$PREFIX|$KIND_MESSAGE_DELETE|$groupId|${encode(messageId)}|${encode(deleterId)}"
    }

    /** «Пришлите последние limit постов, кроме этих» - владельцу канала. */
    fun buildPostsRequest(groupId: String, limit: Int, have: List<String> = emptyList()): String {
        val base = "$PREFIX|$KIND_POSTS_REQUEST|$groupId|$limit"
        if (have.isEmpty()) return base
        return base + "|" + have.joinToString(",") { encode(it) }
    }

    /**
     * Манифест поста: `pman|groupId|topicId|b64(messageId)|b64(authorId)|sentAtMs|rev|
     * hex(sha256 текста)|части|b64(pubkey)|b64(sig)`; части - `id:sha16b64,…`
     * (id сообщений - UUID без запятых и двоеточий).
     */
    fun buildPostManifest(m: com.vladimir.messenger.data.swarm.PostManifest): String {
        require(m.isSigned) { "manifest is not signed" }
        val pm = com.vladimir.messenger.data.swarm.PostManifest
        return "$PREFIX|$KIND_POST_MANIFEST|${m.groupId}|${m.topicId}|${encode(m.messageId)}|" +
            "${encode(m.authorId)}|${m.sentAtMs}|${m.revision}|${pm.hex(m.textSha)}|${m.partsWire()}|" +
            "${pm.b64(m.signerPublicKey)}|${pm.b64(m.signature)}"
    }

    /** «Пришлите ключи подписи»; с [nodeId] - ключ именно этого узла (группа, этап 5). */
    fun buildPostKeysRequest(groupId: String, nodeId: String = ""): String =
        if (nodeId.isBlank()) {
            "$PREFIX|$KIND_POST_KEYS_REQUEST|$groupId"
        } else {
            "$PREFIX|$KIND_POST_KEYS_REQUEST|$groupId|${encode(nodeId)}"
        }

    /** «Дошлите сообщения темы новее [afterMs]», полоса [stripe] из [stripes], - соседям по группе (этап 5). */
    fun buildManifestsRequest(
        groupId: String,
        topicId: String,
        afterMs: Long,
        limit: Int,
        stripe: Int = 0,
        stripes: Int = 1,
    ): String {
        require(stripes in 1..MAX_STRIPES && stripe in 0 until stripes) { "bad stripe $stripe/$stripes" }
        return "$PREFIX|$KIND_MANIFESTS_REQUEST|$groupId|${encode(topicId)}|${afterMs.coerceAtLeast(0L)}|" +
            "${limit.coerceIn(1, MAX_MANIFESTS_REQUEST)}|$stripe|$stripes"
    }

    /** Выборка соседей: не больше [MAX_PEERS] адресов, без разделителей внутри. */
    fun buildPeers(groupId: String, memberCount: Int, nodeIds: List<String>): String {
        val cells = nodeIds.asSequence()
            .filter { it.isNotBlank() && ',' !in it && '|' !in it }
            .distinct()
            .take(MAX_PEERS)
            .joinToString(",")
        return "$PREFIX|$KIND_PEERS|$groupId|${memberCount.coerceAtLeast(0)}|$cells"
    }

    /**
     * Полоса [stripe] из [stripes] над упорядоченным списком кусков поста
     * ([ordered]: номер 0 - текст, дальше куски фото в порядке манифеста):
     * куски с номером ≡ stripe (mod stripes), которых нет в [have]. Одна
     * формула у просящего и у сида - полосы не пересекаются и вместе дают
     * весь пост.
     */
    fun stripe(ordered: List<String>, stripe: Int, stripes: Int, have: Set<String>): List<String> =
        ordered.filterIndexed { index, id -> index % stripes == stripe && id !in have }

    /**
     * «Хочу куски»: полоса [stripe] из [stripes], без перечисленных в [have].
     * С [messageId] - просьба о сообщении группы (`mwant`), без него - о
     * посте темы канала (`pwant`, его понимают и прошлые версии).
     */
    fun buildPieceWant(
        groupId: String,
        topicId: String,
        stripe: Int,
        stripes: Int,
        have: List<String>,
        messageId: String = "",
    ): String {
        require(stripes in 1..MAX_STRIPES && stripe in 0 until stripes) { "bad stripe $stripe/$stripes" }
        val haveCells = have.joinToString(",") { encode(it) }
        if (messageId.isBlank()) {
            return "$PREFIX|$KIND_PIECE_WANT|$groupId|${encode(topicId)}|$stripe|$stripes|$haveCells"
        }
        return "$PREFIX|$KIND_MESSAGE_WANT|$groupId|${encode(topicId)}|${encode(messageId)}|$stripe|$stripes|$haveCells"
    }

    /**
     * «Пришли мне файл» (этап 9). [binding] - мой подписанный ключ обмена
     * (`FileExchangeKeyStore.publicBinding`), чтобы сид мог закрепить его и
     * запечатать конверт с ключом файла; пустой - если ключа ещё нет.
     */
    fun buildFileWant(
        groupId: String,
        sha256: String,
        messageId: String,
        binding: ByteArray,
        groupCapable: Boolean = false,
    ): String {
        require(isSha256(sha256)) { "bad file sha256" }
        require(binding.size <= MAX_FILE_WANT_BINDING_BYTES) { "binding too long" }
        require(!messageId.endsWith(FILE_WANT_GROUP_MARK)) { "message id collides with group mark" }
        val bindingCell = if (binding.isEmpty()) "" else Base64.getUrlEncoder().withoutPadding().encodeToString(binding)
        val idCell = if (groupCapable) messageId + FILE_WANT_GROUP_MARK else messageId
        return "$PREFIX|$KIND_FILE_WANT|$groupId|$sha256|${encode(idCell)}|$bindingCell"
    }

    /** «Файл у меня» (этап 9): можно просить. */
    fun buildFileHave(groupId: String, sha256: String, messageId: String): String {
        require(isSha256(sha256)) { "bad file sha256" }
        return "$PREFIX|$KIND_FILE_HAVE|$groupId|$sha256|${encode(messageId)}"
    }

    /** «Файла у меня нет» (этап 11): ответ на просьбу, спрашивайте другого. */
    fun buildFileNone(groupId: String, sha256: String): String {
        require(isSha256(sha256)) { "bad file sha256" }
        return "$PREFIX|$KIND_FILE_NONE|$groupId|$sha256"
    }

    /** «Я раздаю обновление» (рой APK): версия, файл и его размер. */
    fun buildUpdatePack(version: String, sha256: String, sizeBytes: Long, atMs: Long): String {
        require(isUpdateVersion(version)) { "bad update version" }
        require(isSha256(sha256)) { "bad file sha256" }
        require(sizeBytes in 0L..MAX_UPDATE_SIZE_BYTES) { "bad update size" }
        return "$PREFIX|$KIND_UPDATE_PACK|$version|$sha256|${sizeBytes.coerceAtLeast(0L)}|${atMs.coerceAtLeast(0L)}"
    }

    /** «Пришли мне обновление» (рой APK): версия, файл, моя привязка. */
    fun buildUpdateWant(version: String, sha256: String, binding: ByteArray): String {
        require(isUpdateVersion(version)) { "bad update version" }
        require(isSha256(sha256)) { "bad file sha256" }
        require(binding.size <= MAX_FILE_WANT_BINDING_BYTES) { "binding too long" }
        val bindingCell = if (binding.isEmpty()) "" else Base64.getUrlEncoder().withoutPadding().encodeToString(binding)
        return "$PREFIX|$KIND_UPDATE_WANT|$version|$sha256|$bindingCell"
    }

    /** «У меня нет этой версии» (рой APK): ответ на просьбу, спрашивайте другого. */
    fun buildUpdateNone(version: String, sha256: String): String {
        require(isUpdateVersion(version)) { "bad update version" }
        require(isSha256(sha256)) { "bad file sha256" }
        return "$PREFIX|$KIND_UPDATE_NONE|$version|$sha256"
    }

    /** Раздача пакетов роем: допустимый id пакета (`translate`, `voice-text`, …). */
    fun isFeaturePackId(value: String): Boolean =
        value.length in 1..32 && value.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }

    /** Раздача пакетов роем: допустимая архитектура пакета. */
    fun isFeaturePackAbi(value: String): Boolean =
        value == "arm64-v8a" || value == "armeabi-v7a" || value == "x86_64"

    /** «Я раздаю пакет функций»: пакет, архитектура, файл и его размер. */
    fun buildFeaturePackHave(packId: String, abi: String, sha256: String, sizeBytes: Long, atMs: Long): String {
        require(isFeaturePackId(packId)) { "bad feature pack id" }
        require(isFeaturePackAbi(abi)) { "bad feature pack abi" }
        require(isSha256(sha256)) { "bad file sha256" }
        require(sizeBytes in 0L..MAX_UPDATE_SIZE_BYTES) { "bad feature pack size" }
        return "$PREFIX|$KIND_FEATURE_PACK|$packId|$abi|$sha256|${sizeBytes.coerceAtLeast(0L)}|${atMs.coerceAtLeast(0L)}"
    }

    /** «Пришли мне пакет функций»: пакет, архитектура, файл, моя привязка. */
    fun buildFeaturePackWant(packId: String, abi: String, sha256: String, binding: ByteArray): String {
        require(isFeaturePackId(packId)) { "bad feature pack id" }
        require(isFeaturePackAbi(abi)) { "bad feature pack abi" }
        require(isSha256(sha256)) { "bad file sha256" }
        require(binding.size <= MAX_FILE_WANT_BINDING_BYTES) { "binding too long" }
        val bindingCell = if (binding.isEmpty()) "" else Base64.getUrlEncoder().withoutPadding().encodeToString(binding)
        return "$PREFIX|$KIND_FEATURE_PACK_WANT|$packId|$abi|$sha256|$bindingCell"
    }

    /** «У меня нет этого пакета»: ответ на просьбу, спрашивайте другого. */
    fun buildFeaturePackNone(packId: String, abi: String, sha256: String): String {
        require(isFeaturePackId(packId)) { "bad feature pack id" }
        require(isFeaturePackAbi(abi)) { "bad feature pack abi" }
        require(isSha256(sha256)) { "bad file sha256" }
        return "$PREFIX|$KIND_FEATURE_PACK_NONE|$packId|$abi|$sha256"
    }

    /** «У тебя есть этот пакет?» — вопрос одному соседу. */
    fun buildFeaturePackAsk(packId: String, abi: String): String {
        require(isFeaturePackId(packId)) { "bad feature pack id" }
        require(isFeaturePackAbi(abi)) { "bad feature pack abi" }
        return "$PREFIX|$KIND_FEATURE_PACK_ASK|$packId|$abi"
    }

    /** «Есть что-нибудь новее моей версии?» (рой APK): кнопка «Проверить». */
    fun buildUpdateAsk(myVersion: String): String {
        require(isUpdateVersion(myVersion)) { "bad update version" }
        return "$PREFIX|$KIND_UPDATE_ASK|$myVersion"
    }

    /** «Я раздаю патч обновления» (рой APK): от/до версии, патч, итоговый APK. */
    fun buildUpdatePatchPack(
        fromVersion: String,
        toVersion: String,
        patchSha256: String,
        sizeBytes: Long,
        apkSha256: String,
        atMs: Long,
    ): String {
        require(isUpdateVersion(fromVersion)) { "bad update from-version" }
        require(isUpdateVersion(toVersion)) { "bad update to-version" }
        require(isSha256(patchSha256)) { "bad patch sha256" }
        require(isSha256(apkSha256)) { "bad apk sha256" }
        require(sizeBytes in 0L..MAX_UPDATE_SIZE_BYTES) { "bad patch size" }
        return "$PREFIX|$KIND_UPDATE_PATCH_PACK|$fromVersion|$toVersion|$patchSha256|" +
            "${sizeBytes.coerceAtLeast(0L)}|$apkSha256|${atMs.coerceAtLeast(0L)}"
    }

    /** «Пришли мне патч обновления» (рой APK): от/до версии, патч, привязка. */
    fun buildUpdatePatchWant(
        fromVersion: String,
        toVersion: String,
        patchSha256: String,
        binding: ByteArray,
    ): String {
        require(isUpdateVersion(fromVersion)) { "bad update from-version" }
        require(isUpdateVersion(toVersion)) { "bad update to-version" }
        require(isSha256(patchSha256)) { "bad patch sha256" }
        require(binding.size <= MAX_FILE_WANT_BINDING_BYTES) { "binding too long" }
        val bindingCell = if (binding.isEmpty()) "" else Base64.getUrlEncoder().withoutPadding().encodeToString(binding)
        return "$PREFIX|$KIND_UPDATE_PATCH_WANT|$fromVersion|$toVersion|$patchSha256|$bindingCell"
    }

    /** Хэш файла в визитке и просьбах: ровно 64 шестнадцатеричных знака в нижнем регистре. */
    fun isSha256(value: String): Boolean =
        value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

    /** Размер APK для раздачи: не гигабайты - это приложение, а не образ. */
    const val MAX_UPDATE_SIZE_BYTES = 4L * 1024 * 1024 * 1024

    /**
     * Версия обновления в пакетах роя APK: 1–4 числовых компонента через
     * точку (`11.70.29`), не длиннее [MAX_UPDATE_VERSION_CHARS]. Строго
     * числовая: в ней ходят сравнения, а человек её в пакет не вводит.
     */
    fun isUpdateVersion(value: String): Boolean {
        if (value.isEmpty() || value.length > MAX_UPDATE_VERSION_CHARS) return false
        val parts = value.split('.')
        if (parts.size !in 1..4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 4 && part.all { it in '0'..'9' }
        }
    }

    /** «Пришлите счётчики этих постов» - владельцу или администратору канала. */
    fun buildCountersRequest(groupId: String, topicIds: List<String>): String =
        "$PREFIX|$KIND_COUNTERS_REQUEST|$groupId|" +
            topicIds.filter { it.isNotBlank() }.distinct().take(MAX_COUNTER_TOPICS).joinToString(",") { encode(it) }

    /** Сводные счётчики: не больше [MAX_COUNTER_CELLS] постов и [MAX_COUNTER_EMOJI] значков на пост. */
    fun buildCounters(groupId: String, cells: List<PostCounters>): String {
        val body = cells.take(MAX_COUNTER_CELLS).joinToString(";") { cell ->
            val reactions = cell.reactions.asSequence()
                .filter { (emoji, count) -> emoji.isNotBlank() && count > 0 }
                .sortedByDescending { it.second }
                .take(MAX_COUNTER_EMOJI)
                .joinToString("+") { (emoji, count) -> encode(emoji) + "=" + count }
            encode(cell.topicId) + "," + encode(cell.messageId) + "," + cell.views.coerceAtLeast(0) + "," + reactions +
                "," + cell.forwards.coerceAtLeast(0)
        }
        return "$PREFIX|$KIND_COUNTERS|$groupId|$body"
    }

    /** Начало идентификатора для `have`/`want`/`cids`: без разделителей конверта. */
    fun commentIdKey(messageId: String): String = messageId.take(COMMENT_ID_CHARS)

    private fun idKeys(ids: List<String>, limit: Int): String =
        ids.asSequence().map { commentIdKey(it) }
            .filter { it.isNotBlank() && ',' !in it && '|' !in it }
            .distinct().take(limit).joinToString(",")

    private fun parseIdKeys(cell: String, limit: Int): List<String>? {
        if (cell.isBlank()) return emptyList()
        val keys = cell.split(',').filter { it.isNotBlank() }
        if (keys.size > limit || keys.any { it.length > COMMENT_ID_CHARS || '|' in it }) return null
        return keys
    }

    /**
     * «Пришлите комментарии поста» - владельцу или администратору канала:
     * ровно [want] (если задан), иначе последние [limit] старше [beforeMs]
     * (если задан), иначе новее [afterMs] - кроме [have]. Списки режутся до
     * [MAX_COMMENT_HAVE] начал идентификаторов.
     */
    fun buildCommentsRequest(
        groupId: String,
        topicId: String,
        limit: Int,
        beforeMs: Long = 0L,
        afterMs: Long = 0L,
        have: List<String> = emptyList(),
        want: List<String> = emptyList(),
    ): String =
        "$PREFIX|$KIND_COMMENTS_REQUEST|$groupId|${encode(topicId)}|" +
            "${limit.coerceIn(1, MAX_COMMENT_BACKFILL)}|${beforeMs.coerceAtLeast(0L)}|${afterMs.coerceAtLeast(0L)}|" +
            idKeys(have, MAX_COMMENT_HAVE) + "|" + idKeys(want, MAX_COMMENT_HAVE)

    /** Опись комментариев темы: всего [count], начала идентификаторов [ids] (от новых к старым, до [MAX_COMMENT_IDS]). */
    fun buildCommentIds(groupId: String, topicId: String, count: Int, ids: List<String>): String =
        "$PREFIX|$KIND_COMMENT_IDS|$groupId|${encode(topicId)}|${count.coerceAtLeast(0)}|" + idKeys(ids, MAX_COMMENT_IDS)

    /** Число комментариев по темам: не больше [MAX_COUNTER_TOPICS] тем, отрицательные не шлём. */
    fun buildCommentCounts(groupId: String, counts: List<Pair<String, Int>>): String {
        val cells = counts.asSequence()
            .filter { (topicId, n) -> topicId.isNotBlank() && n >= 0 }
            .distinctBy { it.first }
            .take(MAX_COUNTER_TOPICS)
            .joinToString(",") { (topicId, n) -> encode(topicId) + "=" + n }
        return "$PREFIX|$KIND_COMMENT_COUNTS|$groupId|$cells"
    }

    /** Ключи подписи постов: не больше [MAX_POST_KEYS] пар, ключи ровно по 32 байта. */
    fun buildPostKeys(groupId: String, keys: List<Pair<String, ByteArray>>): String {
        val cells = keys.asSequence()
            .filter { (nodeId, key) ->
                nodeId.isNotBlank() && ':' !in nodeId && ',' !in nodeId && '|' !in nodeId &&
                    key.size == com.vladimir.messenger.data.swarm.Ed25519.PUBLIC_KEY_BYTES
            }
            .take(MAX_POST_KEYS)
            .joinToString(",") { (nodeId, key) ->
                nodeId + ":" + com.vladimir.messenger.data.swarm.PostManifest.b64(key)
            }
        return "$PREFIX|$KIND_POST_KEYS|$groupId|$cells"
    }

    /** «Представься» - адресный запрос имени и аватара. */
    fun buildWhoIs(requesterId: String): String = "$PREFIX|$KIND_WHOIS|$requesterId"

    /** «Пришлите состав группы» - лечит неизвестные имена у отправителя. */
    fun buildRosterRequest(groupId: String): String = "$PREFIX|$KIND_ROSTER_REQUEST|$groupId"

    fun buildGroupInfoRequest(groupId: String): String = "$PREFIX|$KIND_GROUP_INFO_REQUEST|$groupId"

    /** Роевая публикация публичной группы/канала в сетевой каталог. */
    fun buildDirectory(
        groupId: String,
        title: String,
        about: String,
        ownerId: String,
        slug: String,
        isChannel: Boolean,
        needsApproval: Boolean,
        hops: Int,
    ): String =
        "$PREFIX|$KIND_DIRECTORY|$groupId|${encode(title)}|${encode(about)}|$ownerId|" +
            "${encode(slug)}|${if (isChannel) 1 else 0}|${if (needsApproval) 1 else 0}|$hops"

    /** Роевая публикация @имени и его цвета. */
    fun buildNick(
        ownerId: String,
        name: String,
        registeredAtMs: Long,
        hops: Int,
        nameColor: String = "",
    ): String {
        val base = "$PREFIX|$KIND_NICK|$ownerId|${encode(name)}|$registeredAtMs|$hops"
        return if (nameColor.isBlank()) base else "$base|${encode(nameColor)}"
    }

    fun buildAvatar(ownerId: String, dataB64: String, updatedAtMs: Long, hops: Int): String =
        "$PREFIX|$KIND_AVAT|$ownerId|$dataB64|$updatedAtMs|$hops"

    /**
     * Объявление дня рождения: видимая дата или отзыв (`0|0`, когда человек
     * скрыл её). Шлётся только своим контактам, поэтому поля `hops` нет.
     */
    fun buildBirthday(ownerId: String, day: Int, month: Int, updatedAtMs: Long): String =
        "$PREFIX|$KIND_BIRTHDAY|$ownerId|$day|$month|$updatedAtMs"

    /** Объявление эмодзи-статуса: свой значок или пустой (отзыв). */
    fun buildEmojiStatus(ownerId: String, emoji: String, updatedAtMs: Long, hops: Int): String =
        "$PREFIX|$KIND_EMOJI_STATUS|$ownerId|${encode(emoji)}|$updatedAtMs|$hops"

    /** Возможности узла: объявленное место под пересылку. */
    fun buildCapabilities(nodeId: String, offeredBytes: Long, atMs: Long): String =
        "$PREFIX|$KIND_CAPABILITIES|$nodeId|${offeredBytes.coerceAtLeast(0L)}|${atMs.coerceAtLeast(0L)}"

    fun buildJoinRequest(
        groupId: String,
        displayName: String,
        note: String,
        slug: String = "",
        requestedAtMs: Long = 0L,
    ): String =
        "$PREFIX|$KIND_JOIN_REQUEST|$groupId|${encode(displayName)}|${encode(note)}|" +
            encode(slug) + (if (requestedAtMs > 0L) "|$requestedAtMs" else "")

    fun buildJoinStatusQuery(groupId: String, requesterId: String, requestedAtMs: Long = 0L): String =
        "$PREFIX|$KIND_JOIN_STATUS|$groupId|$requesterId" + JoinRequestReplayPolicy.suffix(requestedAtMs)

    fun buildJoinInfo(
        groupId: String,
        requesterId: String,
        title: String,
        memberCount: Int,
        isChannel: Boolean,
        ownerName: String,
        createdAtMs: Long,
    ): String =
        "$PREFIX|$KIND_JOIN_INFO|$groupId|$requesterId|${encode(title)}|$memberCount|" +
            (if (isChannel) "1" else "0") + "|${encode(ownerName)}|$createdAtMs"

    fun buildJoinDecision(groupId: String, nodeId: String, approved: Boolean, requestedAtMs: Long = 0L): String =
        "$PREFIX|$KIND_JOIN_DECISION|$groupId|$nodeId|" +
            (if (approved) DECISION_APPROVED else DECISION_REJECTED) + JoinRequestReplayPolicy.suffix(requestedAtMs)

    fun buildPin(groupId: String, topicId: String, messageId: String, pinned: Boolean): String =
        "$PREFIX|$KIND_PIN|$groupId|$topicId|$messageId|${if (pinned) 1 else 0}"

    fun buildGroupDeleted(groupId: String): String =
        "$PREFIX|$KIND_GROUP_DELETED|$groupId"

    /** р249: «печатаю / перестал» в группе или в теме канала. */
    fun buildTyping(groupId: String, topicId: String, typing: Boolean): String =
        "$PREFIX|$KIND_TYPING|$groupId|$topicId|${if (typing) 1 else 0}"

    /**
     * Смена владельца. Ровно 7 частей, чтобы все поля были обязательными:
     * без прежнего владельца получатель не смог бы отличить свежую передачу
     * от устаревшей.
     *
     * @param voluntary true - «give» (шлёт сам владелец), false - «take».
     */
    fun buildOwnerClaim(
        groupId: String,
        newOwnerId: String,
        previousOwnerId: String,
        atMs: Long,
        voluntary: Boolean,
    ): String {
        require(newOwnerId.isNotBlank()) { "blank new owner" }
        require(previousOwnerId.isNotBlank()) { "blank previous owner" }
        val mode = if (voluntary) OWNER_MODE_GIVE else OWNER_MODE_TAKE
        return "$PREFIX|$KIND_OWNER|$groupId|${encode(newOwnerId)}|" +
            "${encode(previousOwnerId)}|${atMs.coerceAtLeast(0L)}|$mode"
    }

    /**
     * Собрать снимок состава. [memberCount] нужен для частичных пакетов:
     * например, администраторы большого канала могут прислать только свои
     * строки, но получатель всё равно знает, сколько участников должно быть.
     * Ноль оставляет старый формат для совместимости со старыми тестовыми и
     * сетевыми конвертами.
     */
    fun buildRoster(
        groupId: String,
        entries: List<RosterEntry>,
        memberCount: Int = 0,
    ): String {
        require(memberCount >= 0) { "negative roster member count" }
        if (memberCount > 0) require(memberCount >= entries.size) { "roster count below entries" }
        val csv = entries.joinToString(";") {
            "${encode(it.nodeId)},${encode(it.displayName)},${it.role}"
        }
        val countCell = if (memberCount > 0) "|$memberCount" else ""
        return "$PREFIX|$KIND_ROSTER|$groupId|$csv$countCell"
    }

    /** Список тем: строки "topicId,name[,iconEmoji[,gate]]" через ';'. gate = minRank*10+accessMode (задача 84). */
    fun buildTopics(groupId: String, entries: List<TopicEntry>): String {
        val csv = entries.joinToString(";") {
            "${encode(it.topicId)},${encode(it.name)}" +
                (if (it.iconEmoji.isNotEmpty() || it.minRank != 1 || it.accessMode != 1) ",${encode(it.iconEmoji)}" else "") +
                (if (it.minRank != 1 || it.accessMode != 1) ",${it.minRank * 10 + it.accessMode}" else "")""
        }
        return "$PREFIX|$KIND_TOPICS|$groupId|$csv"
    }

    fun buildTopicsRequest(groupId: String): String = "$PREFIX|$KIND_TOPICS_REQUEST|$groupId"

    /** Authenticated block event for active group peers and the blocked target. */
    fun buildKick(groupId: String, nodeId: String): String = "$PREFIX|$KIND_KICK|$groupId|$nodeId"

    fun buildMemberLeft(groupId: String, nodeId: String): String =
        "$PREFIX|$KIND_MEMBER_LEFT|$groupId|${encode(nodeId)}"

    // ── р250: ответы на сообщения ───────────────────────────────────────────

    /**
     * Цитата ответа: своим конвертом, чтобы прежние версии приложения видели
     * просто сообщение, а не «битый» пакет (их разбор ждёт 5-9 полей в `msg`).
     */
    fun buildReply(
        groupId: String,
        messageId: String,
        replyToId: String,
        replyAuthor: String,
        replyText: String,
    ): String {
        require(groupId.isNotBlank()) { "bad group id" }
        require(messageId.isNotBlank()) { "bad message id" }
        require(replyToId.isNotBlank()) { "bad reply target" }
        return "$PREFIX|$KIND_REPLY|$groupId|${encode(messageId)}|${encode(replyToId)}|" +
            "${encode(replyAuthor)}|${encode(replyPreview(replyText))}"
    }

    /** Короткий текст цитаты: длинное сообщение не должно раздувать конверт. */
    fun replyPreview(text: String): String {
        val one = text.replace('\n', ' ').trim()
        return if (one.length <= REPLY_PREVIEW_CHARS) one else one.take(REPLY_PREVIEW_CHARS) + "…"
    }

    // ── р250: опросы ────────────────────────────────────────────────────────

    /**
     * Опрос, приклеенный к сообщению (посту). Варианты кодируются по одному и
     * разделяются запятой: внутри варианта может быть что угодно, вплоть до
     * перевода строки.
     */
    fun buildPoll(
        groupId: String,
        topicId: String,
        pollId: String,
        messageId: String,
        question: String,
        options: List<String>,
        anonymous: Boolean,
        multiChoice: Boolean,
    ): String {
        require(groupId.isNotBlank()) { "bad group id" }
        require(pollId.isNotBlank()) { "bad poll id" }
        require(question.isNotBlank()) { "bad question" }
        val variants = options.take(MAX_POLL_OPTIONS).joinToString(",") { encode(it) }
        return "$PREFIX|$KIND_POLL|$groupId|${encode(topicId)}|${encode(pollId)}|${encode(messageId)}|" +
            "${encode(question)}|${if (anonymous) 1 else 0}|${if (multiChoice) 1 else 0}|$variants"
    }

    /** Голос в опросе: номера выбранных вариантов через запятую; пусто - голос отозван. */
    fun buildPollVote(
        groupId: String,
        pollId: String,
        voterId: String,
        voterName: String,
        choices: List<Int>,
    ): String {
        require(groupId.isNotBlank()) { "bad group id" }
        require(pollId.isNotBlank()) { "bad poll id" }
        require(voterId.isNotBlank()) { "bad voter id" }
        val cells = choices.joinToString(",")
        return "$PREFIX|$KIND_POLL_VOTE|$groupId|${encode(pollId)}|${encode(voterId)}|" +
            "${encode(voterName)}|$cells"
    }

    /** Опрос закрыт: итоги остаются, голосовать нельзя. */
    fun buildPollClose(groupId: String, pollId: String): String {
        require(groupId.isNotBlank()) { "bad group id" }
        require(pollId.isNotBlank()) { "bad poll id" }
        return "$PREFIX|$KIND_POLL_CLOSE|$groupId|${encode(pollId)}"
    }

    // ── р250: медленный режим ───────────────────────────────────────────────

    /** Медленный режим группы: [seconds] секунд между сообщениями участника (0 - выключен). */
    fun buildWallpaper(groupId: String, revision: String, value: String): List<String> {
        require(GroupWallpaper.valid(value))
        require(Regex("[0-9]{13}-[0-9a-f]{32}").matches(revision))
        val parts = value.chunked(GroupWallpaper.CHUNK).ifEmpty { listOf("") }
        return parts.mapIndexed { index, data -> "$PREFIX|wallpaper|$groupId|$revision|$index|${parts.size}|$data" }
    }
    fun buildWallpaperRequest(groupId: String): String = "$PREFIX|wallpaper_get|$groupId"

    fun buildMemberListVisibility(groupId: String, visible: Boolean): String =
        "$PREFIX|member_list|$groupId|${if (visible) 1 else 0}"
    fun buildMemberListVisibilityRequest(groupId: String): String = "$PREFIX|member_list_get|$groupId"

    fun buildQuietHoursRequest(groupId: String): String = "$PREFIX|quiet_hours_get|$groupId"

    fun buildQuietHours(groupId: String, schedule: String): String {
        require(schedule.isEmpty() || GroupQuietSchedule.decode(schedule) != null)
        return "$PREFIX|quiet_hours|$groupId|${encode(schedule)}"
    }

    fun buildSlowMode(groupId: String, seconds: Int): String {
        require(groupId.isNotBlank()) { "bad group id" }
        val safe = seconds.coerceIn(0, SLOW_MODE_MAX_SECONDS)
        return "$PREFIX|$KIND_SLOW_MODE|$groupId|$safe"
    }

    /** Настройки кнопки SOS одним конвертом: видимость, число тревог, кто нажимает. */
    fun buildSosSettings(groupId: String, enabled: Boolean, count: Int, pressRole: String): String {
        require(groupId.isNotBlank()) { "bad group id" }
        val safeCount = GroupSos.clampCount(count)
        val safeRole = GroupSos.normalizePressRole(pressRole)
        return "$PREFIX|$KIND_SOS_SETTINGS|$groupId|${if (enabled) 1 else 0}|$safeCount|$safeRole"
    }

    /** Свой текст тревоги одним конвертом; пустой текст возвращает умолчание. */
    fun buildSosText(groupId: String, text: String): String {
        require(groupId.isNotBlank()) { "bad group id" }
        return "$PREFIX|$KIND_SOS_TEXT|$groupId|${encode(text.trim().take(GroupSos.MAX_TEXT_CHARS))}"
    }

    fun buildMemberRestrict(groupId: String, nodeId: String, permissionsMask: Long): String =
        "$PREFIX|$KIND_MEMBER_RESTRICT|$groupId|${encode(nodeId)}|$permissionsMask"

    /** Карточка группы для нового участника. Все текстовые поля — base64url. */
    fun buildGroupInfo(
        groupId: String,
        title: String,
        about: String,
        ownerId: String,
        inviteSlug: String,
        isPublic: Boolean,
        topicsEnabled: Boolean,
        isChannel: Boolean = false,
    ): String {
        val base = "$PREFIX|$KIND_GROUP_INFO|$groupId|" +
            encode(title) + "|" + encode(about) + "|" + encode(ownerId) + "|" +
            encode(inviteSlug) + "|" + (if (isPublic) 1 else 0) + "|" +
            (if (topicsEnabled) 1 else 0)
        // Десятое поле добавляем только для канала: обычный конверт группы
        // остаётся из 9 частей, и его понимают телефоны с прошлой версией.
        return if (isChannel) "$base|1" else base
    }

    // ── Разбор ────────────────────────────────────────────────────────────────

    fun parse(text: String?): Packet? {
        if (!isGroupPacket(text)) return null
        val parts = text!!.split('|')
        if (parts.size < 3 || parts[0] != PREFIX) return null
        val groupId = parts[2]
        if (groupId.isBlank()) return null

        return when (parts[1]) {
            KIND_MESSAGE -> if (parts.size in 5..11) {
                val body = decode(parts[4]) ?: return null
                // Конверты старого образца приходили без id и без имени.
                val senderMessageId = if (parts.size >= 6) decode(parts[5]).orEmpty() else ""
                val senderName = if (parts.size >= 7) decode(parts[6]).orEmpty() else ""
                val authorId = if (parts.size >= 8) decode(parts[7]).orEmpty() else ""
                val sentAtMs = if (parts.size >= 9) parts[8].toLongOrNull() ?: 0L else 0L
                val textColor = if (parts.size >= 10) decode(parts[9]).orEmpty() else ""
                val senderNameColor = if (parts.size >= 11) decode(parts[10]).orEmpty() else ""
                Packet.Message(
                    groupId,
                    parts[3],
                    body,
                    senderMessageId,
                    senderName,
                    authorId,
                    sentAtMs,
                    textColor,
                    senderNameColor,
                )
            } else {
                null
            }

            KIND_MESSAGE_DELETE -> if (parts.size == 4 || parts.size == 5) {
                val deletedId = decode(parts[3]) ?: return null
                val deleter = if (parts.size == 5) decode(parts[4]).orEmpty() else ""
                if (deletedId.isBlank() || parts[2].isBlank()) {
                    null
                } else {
                    Packet.MessageDelete(parts[2], deletedId, deleter)
                }
            } else {
                null
            }

            KIND_EDIT -> if (parts.size == 6) {
                val editedId = decode(parts[4]) ?: return null
                val body = decode(parts[5]) ?: return null
                if (editedId.isBlank()) null else Packet.Edit(groupId, parts[3], editedId, body)
            } else {
                null
            }

            KIND_POSTS_REQUEST -> if (parts.size == 4 || parts.size == 5) {
                val limit = parts[3].toIntOrNull() ?: return null
                if (limit <= 0) return null
                val have = if (parts.size == 5 && parts[4].isNotBlank()) {
                    parts[4].split(',').mapNotNull { cell -> decode(cell)?.takeIf { it.isNotBlank() } }
                } else {
                    emptyList()
                }
                Packet.PostsRequest(groupId, limit, have)
            } else {
                null
            }

            KIND_POST_MANIFEST -> if (parts.size == 12) {
                val pm = com.vladimir.messenger.data.swarm.PostManifest
                val topicId = parts[3]
                val messageId = decode(parts[4]) ?: return null
                val authorId = decode(parts[5]) ?: return null
                val sentAtMs = parts[6].toLongOrNull() ?: return null
                val revision = parts[7].toIntOrNull() ?: return null
                val textSha = pm.unhex(parts[8]) ?: return null
                val manifestParts = pm.parseParts(parts[9]) ?: return null
                val pubKey = pm.unb64(parts[10]) ?: return null
                val sig = pm.unb64(parts[11]) ?: return null
                if (topicId.isBlank() || messageId.isBlank() || authorId.isBlank() ||
                    sentAtMs <= 0L || revision < 0 || textSha.size != 32 ||
                    pubKey.size != com.vladimir.messenger.data.swarm.Ed25519.PUBLIC_KEY_BYTES ||
                    sig.size != com.vladimir.messenger.data.swarm.Ed25519.SIGNATURE_BYTES
                ) {
                    null
                } else {
                    Packet.PostManifest(
                        com.vladimir.messenger.data.swarm.PostManifest(
                            groupId = groupId,
                            topicId = topicId,
                            messageId = messageId,
                            authorId = authorId,
                            sentAtMs = sentAtMs,
                            textSha = textSha,
                            parts = manifestParts,
                            revision = revision,
                            signerPublicKey = pubKey,
                            signature = sig,
                        ),
                    )
                }
            } else {
                null
            }

            KIND_POST_KEYS_REQUEST -> when (parts.size) {
                3 -> Packet.PostKeysRequest(groupId)
                4 -> {
                    val nodeId = decode(parts[3])?.takeIf { it.isNotBlank() } ?: return null
                    Packet.PostKeysRequest(groupId, nodeId)
                }
                else -> null
            }

            KIND_MANIFESTS_REQUEST -> if (parts.size == 8) {
                val topicId = decode(parts[3])?.takeIf { it.isNotBlank() } ?: return null
                val afterMs = parts[4].toLongOrNull() ?: return null
                val limit = parts[5].toIntOrNull() ?: return null
                val stripe = parts[6].toIntOrNull() ?: return null
                val stripes = parts[7].toIntOrNull() ?: return null
                if (afterMs < 0L || limit !in 1..MAX_MANIFESTS_REQUEST ||
                    stripes !in 1..MAX_STRIPES || stripe !in 0 until stripes
                ) {
                    return null
                }
                Packet.ManifestsRequest(groupId, topicId, afterMs, limit, stripe, stripes)
            } else {
                null
            }

            KIND_PEERS -> if (parts.size == 5) {
                val count = parts[3].toIntOrNull() ?: return null
                if (count < 0) return null
                val ids = if (parts[4].isBlank()) {
                    emptyList()
                } else {
                    parts[4].split(',').filter { it.isNotBlank() }
                }
                if (ids.size > MAX_PEERS) return null
                Packet.Peers(groupId, count, ids)
            } else {
                null
            }

            KIND_COUNTERS_REQUEST -> if (parts.size == 4) {
                val ids = if (parts[3].isBlank()) {
                    emptyList()
                } else {
                    parts[3].split(',').mapNotNull { cell -> decode(cell)?.takeIf { it.isNotBlank() } }
                }
                if (ids.isEmpty() || ids.size > MAX_COUNTER_TOPICS) null else Packet.CountersRequest(groupId, ids)
            } else {
                null
            }

            KIND_COUNTERS -> if (parts.size == 4) {
                val cells = parseCounters(parts[3]) ?: return null
                Packet.Counters(groupId, cells)
            } else {
                null
            }

            KIND_COMMENTS_REQUEST -> if (parts.size == 9) {
                val topicId = decode(parts[3])?.takeIf { it.isNotBlank() } ?: return null
                val limit = parts[4].toIntOrNull() ?: return null
                val beforeMs = parts[5].toLongOrNull() ?: return null
                val afterMs = parts[6].toLongOrNull() ?: return null
                if (limit !in 1..MAX_COMMENT_BACKFILL || beforeMs < 0L || afterMs < 0L) return null
                val have = parseIdKeys(parts[7], MAX_COMMENT_HAVE) ?: return null
                val want = parseIdKeys(parts[8], MAX_COMMENT_HAVE) ?: return null
                Packet.CommentsRequest(groupId, topicId, limit, beforeMs, afterMs, have, want)
            } else {
                null
            }

            KIND_COMMENT_IDS -> if (parts.size == 6) {
                val topicId = decode(parts[3])?.takeIf { it.isNotBlank() } ?: return null
                val count = parts[4].toIntOrNull()?.takeIf { it >= 0 } ?: return null
                val ids = parseIdKeys(parts[5], MAX_COMMENT_IDS) ?: return null
                Packet.CommentIds(groupId, topicId, count, ids)
            } else {
                null
            }

            KIND_COMMENT_COUNTS -> if (parts.size == 4) {
                val counts = parseCommentCounts(parts[3]) ?: return null
                Packet.CommentCounts(groupId, counts)
            } else {
                null
            }

            KIND_PIECE_WANT -> if (parts.size == 7) {
                val topicId = decode(parts[3]) ?: return null
                val stripe = parts[4].toIntOrNull() ?: return null
                val stripes = parts[5].toIntOrNull() ?: return null
                val have = parseHave(parts[6])
                if (topicId.isBlank() || stripes !in 1..MAX_STRIPES || stripe !in 0 until stripes) {
                    null
                } else {
                    Packet.PieceWant(groupId, topicId, stripe, stripes, have)
                }
            } else {
                null
            }

            KIND_MESSAGE_WANT -> if (parts.size == 8) {
                val topicId = decode(parts[3]) ?: return null
                val messageId = decode(parts[4]) ?: return null
                val stripe = parts[5].toIntOrNull() ?: return null
                val stripes = parts[6].toIntOrNull() ?: return null
                val have = parseHave(parts[7])
                if (topicId.isBlank() || messageId.isBlank() || stripes !in 1..MAX_STRIPES || stripe !in 0 until stripes) {
                    null
                } else {
                    Packet.PieceWant(groupId, topicId, stripe, stripes, have, messageId)
                }
            } else {
                null
            }

            KIND_POST_KEYS -> if (parts.size == 4) {
                val cells = parts[3].split(',').filter { it.isNotBlank() }
                if (cells.size > MAX_POST_KEYS) return null
                val keys = ArrayList<Pair<String, ByteArray>>(cells.size)
                for (cell in cells) {
                    val colon = cell.indexOf(':')
                    if (colon <= 0) return null
                    val key = com.vladimir.messenger.data.swarm.PostManifest.unb64(cell.substring(colon + 1))
                        ?: return null
                    if (key.size != com.vladimir.messenger.data.swarm.Ed25519.PUBLIC_KEY_BYTES) return null
                    keys.add(cell.substring(0, colon) to key)
                }
                Packet.PostKeys(groupId, keys)
            } else {
                null
            }

            KIND_WHOIS -> if (parts.size == 3) {
                Packet.WhoIs(groupId)
            } else {
                null
            }

            KIND_ROSTER_REQUEST -> if (parts.size == 3) {
                Packet.RosterRequest(groupId)
            } else {
                null
            }

            KIND_GROUP_INFO_REQUEST -> if (parts.size == 3) Packet.GroupInfoRequest(groupId) else null

            KIND_TOPIC -> if (parts.size == 5 || parts.size == 6) {
                val name = decode(parts[4]) ?: return null
                // Конверты старого образца приходили без значка темы.
                val icon = if (parts.size == 6) decode(parts[5]).orEmpty() else ""
                if (name.isBlank()) {
                    null
                } else {
                    Packet.TopicCreated(groupId, parts[3], name, icon)
                }
            } else {
                null
            }

            // Раунд 260: правка темы (имя + значок).
            KIND_TOPIC_UPDATED -> if (parts.size == 6) {
                val name = decode(parts[4]) ?: return null
                val icon = decode(parts[5]).orEmpty()
                if (name.isBlank()) null else Packet.TopicUpdated(groupId, parts[3], name, icon)
            } else {
                null
            }

            // Задача 73: удаление темы.
            KIND_TOPIC_DELETED -> if (parts.size == 4) {
                Packet.TopicDeleted(groupId, parts[3])
            } else {
                null
            }

            KIND_JOIN_REQUEST -> if (parts.size in 5..7) {
                val name = decode(parts[3]) ?: return null
                val note = decode(parts[4]) ?: return null
                // Заявки старого образца приходили без slug — считаем его пустым.
                val slug = if (parts.size >= 6) decode(parts[5]).orEmpty() else ""
                val requestedAt = if (parts.size == 7) JoinRequestReplayPolicy.parse(parts[6]) ?: return null else 0L
                if (name.isBlank()) null else Packet.JoinRequest(groupId, name, note, slug, requestedAt)
            } else {
                null
            }

            KIND_JOIN_DECISION -> if (parts.size in 5..6 && parts[3].isNotBlank()) {
                val stamp = JoinRequestReplayPolicy.parse(parts.getOrNull(5)) ?: return null
                if (parts[4] !in setOf(DECISION_APPROVED, DECISION_REJECTED)) return null
                Packet.JoinDecision(groupId, parts[3], parts[4] == DECISION_APPROVED, stamp)
            } else null

            KIND_PIN -> if (parts.size == 6) {
                val flag = parts[5]
                if (flag == "1") {
                    Packet.Pin(groupId, parts[3], parts[4], true)
                } else if (flag == "0") {
                    Packet.Pin(groupId, parts[3], parts[4], false)
                } else {
                    null
                }
            } else {
                null
            }

            KIND_GROUP_DELETED -> if (parts.size == 3) {
                Packet.GroupDeleted(groupId)
            } else {
                null
            }

            // р249: «печатает…» - ровно 5 частей, флаг только 0 или 1.
            KIND_TYPING -> if (parts.size == 5 && (parts[4] == "0" || parts[4] == "1")) {
                Packet.Typing(groupId, parts[3], parts[4] == "1")
            } else {
                null
            }

            GroupAuthorityWire.KIND -> if (parts.size == 4) GroupAuthorityWire.parse(groupId, parts[3]) else null

            KIND_ROSTER -> if (parts.size == 4 || parts.size == 5) {
                val entries = parseRoster(parts[3]) ?: return null
                val memberCount = if (parts.size == 5) {
                    parts[4].toIntOrNull()?.takeIf { it > 0 && it >= entries.size } ?: return null
                } else {
                    0
                }
                Packet.Roster(groupId, entries, memberCount)
            } else {
                null
            }

            KIND_TOPICS_REQUEST -> if (parts.size == 3) {
                Packet.TopicsRequest(groupId)
            } else {
                null
            }

            KIND_KICK -> if (parts.size == 4) {
                val nodeId = parts[3]
                if (nodeId.isBlank()) null else Packet.Kick(groupId, nodeId)
            } else {
                null
            }

            GroupBlockMutationWire.KIND -> GroupBlockMutationWire.parse(groupId, parts)
            KIND_MEMBER_LEFT -> if (parts.size == 4) {
                val nodeId = decode(parts[3]).orEmpty()
                if (nodeId.isBlank()) null else Packet.MemberLeft(groupId, nodeId)
            } else {
                null
            }

            KIND_MEMBER_RESTRICT -> if (parts.size == 5) {
                val nodeId = decode(parts[3]).orEmpty()
                val mask = parts[4].toLongOrNull()
                if (nodeId.isBlank() || mask == null) null else Packet.MemberRestrict(groupId, nodeId, mask)
            } else {
                null
            }

            // ── р250: ответы, опросы и медленный режим ──
            // Все новые виды собраны так, что прежние версии их не знают и
            // молча отбрасывают: сообщение (без цитаты) и пост (без карточки
            // опроса) доходят до всех, а новые возможности - до обновившихся.
            KIND_REPLY -> if (parts.size == 7) {
                val messageId = decode(parts[3]) ?: return null
                val replyToId = decode(parts[4]) ?: return null
                val author = decode(parts[5]).orEmpty()
                val text = decode(parts[6]).orEmpty()
                if (messageId.isBlank() || replyToId.isBlank()) {
                    null
                } else {
                    Packet.Reply(groupId, messageId, replyToId, author, text)
                }
            } else {
                null
            }

            KIND_POLL -> if (parts.size == 10) {
                val topicId = decode(parts[3]) ?: return null
                val pollId = decode(parts[4]) ?: return null
                val messageId = decode(parts[5]).orEmpty()
                val question = decode(parts[6]) ?: return null
                val anon = parts[7]
                val multi = parts[8]
                if (pollId.isBlank() || question.isBlank() || question.length > MAX_POLL_QUESTION_CHARS ||
                    (anon != "0" && anon != "1") || (multi != "0" && multi != "1")
                ) {
                    null
                } else {
                    val options = if (parts[9].isBlank()) {
                        emptyList()
                    } else {
                        parts[9].split(',').mapNotNull { cell -> decode(cell) }
                    }
                    // Опрос без вариантов или с одним вариантом не имеет смысла.
                    val clean = options.map { it.trim() }.filter { it.isNotBlank() }
                    if (clean.size !in MIN_POLL_OPTIONS..MAX_POLL_OPTIONS ||
                        clean.any { it.length > MAX_POLL_OPTION_CHARS }
                    ) {
                        null
                    } else {
                        Packet.Poll(
                            groupId = groupId,
                            topicId = topicId,
                            pollId = pollId,
                            messageId = messageId,
                            question = question,
                            options = clean,
                            anonymous = anon == "1",
                            multiChoice = multi == "1",
                        )
                    }
                }
            } else {
                null
            }

            KIND_POLL_VOTE -> if (parts.size == 7) {
                val pollId = decode(parts[3]) ?: return null
                val voterId = decode(parts[4]) ?: return null
                val voterName = decode(parts[5]).orEmpty()
                if (pollId.isBlank() || voterId.isBlank()) {
                    null
                } else {
                    val choices = if (parts[6].isBlank()) {
                        emptyList()
                    } else {
                        parts[6].split(',').mapNotNull { it.trim().toIntOrNull() }
                            .filter { it >= 0 }
                            .take(MAX_POLL_OPTIONS)
                    }
                    Packet.PollVote(groupId, pollId, voterId, voterName, choices)
                }
            } else {
                null
            }

            KIND_POLL_CLOSE -> if (parts.size == 4) {
                val pollId = decode(parts[3]) ?: return null
                if (pollId.isBlank()) null else Packet.PollClose(groupId, pollId)
            } else {
                null
            }

            "wallpaper_get" -> if (parts.size == 3) Packet.WallpaperRequest(groupId) else null
            "wallpaper" -> if (parts.size == 7 && parts[6].length <= GroupWallpaper.CHUNK) {
                val index = parts[4].toIntOrNull() ?: return null
                val total = parts[5].toIntOrNull() ?: return null
                if (total !in 1..GroupWallpaper.MAX_PARTS || index !in 0 until total ||
                    !Regex("[0-9]{13}-[0-9a-f]{32}").matches(parts[3])) null
                else Packet.Wallpaper(groupId, parts[3], index, total, parts[6])
            } else null

            "member_list_get" -> if (parts.size == 3) Packet.MemberListVisibilityRequest(groupId) else null
            "member_list" -> if (parts.size == 4 && parts[3] in listOf("0", "1"))
                Packet.MemberListVisibility(groupId, parts[3] == "1") else null

            "quiet_hours_get" -> if (parts.size == 3) Packet.QuietHoursRequest(groupId) else null

            "quiet_hours" -> if (parts.size == 4) {
                val schedule = decode(parts[3]) ?: return null
                if (schedule.isEmpty() || GroupQuietSchedule.decode(schedule) != null) Packet.QuietHours(groupId, schedule) else null
            } else null

            KIND_SLOW_MODE -> if (parts.size == 4) {
                val seconds = parts[3].toIntOrNull()
                if (seconds == null || seconds < 0 || seconds > SLOW_MODE_MAX_SECONDS) {
                    null
                } else {
                    Packet.SlowMode(groupId, seconds)
                }
            } else {
                null
            }

            KIND_SOS_SETTINGS -> if (parts.size == 6) {
                val enabled = when (parts[3]) { "1" -> true; "0" -> false; else -> null }
                val count = parts[4].toIntOrNull()
                if (enabled == null || count == null ||
                    count < GroupSos.MIN_COUNT || count > GroupSos.MAX_COUNT ||
                    parts[5] !in GroupSos.PRESS_ROLES
                ) {
                    null
                } else {
                    Packet.SosSettings(groupId, enabled, count, parts[5])
                }
            } else {
                null
            }

            KIND_SOS_TEXT -> if (parts.size == 4) {
                val text = decode(parts[3])
                if (text == null || text.length > GroupSos.MAX_TEXT_CHARS) {
                    null
                } else {
                    Packet.SosText(groupId, text)
                }
            } else {
                null
            }

            KIND_TOPICS -> if (parts.size == 4) {
                val entries = parseTopics(parts[3]) ?: return null
                Packet.Topics(groupId, entries)
            } else {
                null
            }

            KIND_JOIN_STATUS -> if (parts.size in 4..5 && parts[3].isNotBlank()) {
                Packet.JoinStatusQuery(groupId, parts[3], JoinRequestReplayPolicy.parse(parts.getOrNull(4)) ?: return null)
            } else {
                null
            }

            KIND_JOIN_INFO -> if (parts.size == 9) {
                val requesterId = parts[3]
                val title = decode(parts[4]) ?: return null
                val count = parts[5].toIntOrNull() ?: return null
                val channel = when (parts[6]) { "1" -> true; "0" -> false; else -> return null }
                val ownerName = decode(parts[7]) ?: return null
                val created = parts[8].toLongOrNull() ?: return null
                if (requesterId.isBlank() || count < 0) null
                else Packet.JoinInfo(groupId, requesterId, title, count, channel, ownerName, created)
            } else {
                null
            }

            KIND_GROUP_INFO -> if (parts.size == 9 || parts.size == 10) {
                val title = decode(parts[3]) ?: return null
                val about = decode(parts[4]) ?: return null
                val ownerId = decode(parts[5]) ?: return null
                val slug = decode(parts[6]).orEmpty()
                val isPublic = parts[7]
                val topics = parts[8]
                val isChannel = parts.size == 10 && parts[9] == "1"
                if (ownerId.isBlank() || (isPublic != "0" && isPublic != "1") ||
                    (topics != "0" && topics != "1")
                ) {
                    null
                } else {
                    Packet.GroupInfo(
                        groupId = groupId,
                        title = title,
                        about = about,
                        ownerId = ownerId,
                        inviteSlug = slug,
                        isPublic = isPublic == "1",
                        topicsEnabled = topics == "1",
                        isChannel = isChannel,
                    )
                }
            } else {
                null
            }

            KIND_OWNER -> if (parts.size == 7) {
                val newOwnerId = decode(parts[3]).orEmpty()
                val previousOwnerId = decode(parts[4]).orEmpty()
                val atMs = parts[5].toLongOrNull() ?: 0L
                val mode = parts[6]
                if (newOwnerId.isBlank() || previousOwnerId.isBlank() ||
                    (mode != OWNER_MODE_GIVE && mode != OWNER_MODE_TAKE)
                ) {
                    null
                } else {
                    Packet.OwnerClaim(
                        groupId = groupId,
                        newOwnerId = newOwnerId,
                        previousOwnerId = previousOwnerId,
                        atMs = atMs,
                        voluntary = mode == OWNER_MODE_GIVE,
                    )
                }
            } else {
                null
            }

            KIND_DIRECTORY -> if (parts.size == 10) {
                val title = decode(parts[3]) ?: return null
                val about = decode(parts[4]).orEmpty()
                val ownerId = parts[5]
                val slug = decode(parts[6]).orEmpty()
                if (ownerId.isBlank() || slug.isBlank()) {
                    null
                } else {
                    Packet.Directory(
                        groupId = groupId,
                        title = title,
                        about = about,
                        ownerId = ownerId,
                        slug = slug,
                        isChannel = parts[7] == "1",
                        needsApproval = parts[8] == "1",
                        hops = parts[9].toIntOrNull() ?: 0,
                    )
                }
            } else {
                null
            }

            KIND_CAPABILITIES -> if (parts.size == 5) {
                val offered = parts[3].toLongOrNull() ?: return null
                val at = parts[4].toLongOrNull() ?: return null
                if (offered < 0L || at < 0L) return null
                Packet.Capabilities(nodeId = groupId, offeredBytes = offered, atMs = at)
            } else {
                null
            }

            KIND_FILE_WANT -> if (parts.size == 6) {
                val sha = parts[3]
                val rawId = decode(parts[4]) ?: return null
                val groupCapable = rawId.endsWith(FILE_WANT_GROUP_MARK)
                val messageId = rawId.removeSuffix(FILE_WANT_GROUP_MARK)
                if (!isSha256(sha) || messageId.isBlank() || messageId.length > MAX_FILE_MESSAGE_ID_CHARS) return null
                val binding = if (parts[5].isEmpty()) {
                    ByteArray(0)
                } else {
                    try {
                        Base64.getUrlDecoder().decode(parts[5])
                    } catch (_: IllegalArgumentException) {
                        return null
                    }
                }
                if (binding.size > MAX_FILE_WANT_BINDING_BYTES) return null
                Packet.FileWant(groupId, sha, messageId, binding, groupCapable)
            } else {
                null
            }

            KIND_FILE_HAVE -> if (parts.size == 5) {
                val sha = parts[3]
                val messageId = decode(parts[4]) ?: return null
                if (!isSha256(sha) || messageId.isBlank() || messageId.length > MAX_FILE_MESSAGE_ID_CHARS) return null
                Packet.FileHave(groupId, sha, messageId)
            } else {
                null
            }

            KIND_FILE_NONE -> if (parts.size == 4 && isSha256(parts[3])) {
                Packet.FileNone(groupId, parts[3])
            } else {
                null
            }

            // Рой APK (docs/UPDATE_SEEDING.md): «группа» в этих пакетах —
            // версия обновления, её и занимаем слотом parts[2].
            KIND_UPDATE_PACK -> if (parts.size == 6) {
                val version = parts[2]
                val size = parts[4].toLongOrNull() ?: return null
                val at = parts[5].toLongOrNull() ?: return null
                if (!isUpdateVersion(version) || !isSha256(parts[3]) ||
                    size !in 0L..MAX_UPDATE_SIZE_BYTES || at < 0
                ) {
                    return null
                }
                Packet.UpdatePack(version, parts[3], size, at)
            } else {
                null
            }

            KIND_UPDATE_WANT -> if (parts.size == 5) {
                if (!isUpdateVersion(parts[2]) || !isSha256(parts[3])) return null
                val binding = if (parts[4].isEmpty()) {
                    ByteArray(0)
                } else {
                    try {
                        Base64.getUrlDecoder().decode(parts[4])
                    } catch (_: IllegalArgumentException) {
                        return null
                    }
                }
                if (binding.size > MAX_FILE_WANT_BINDING_BYTES) return null
                Packet.UpdateWant(parts[2], parts[3], binding)
            } else {
                null
            }

            KIND_UPDATE_NONE -> if (parts.size == 4 && isUpdateVersion(parts[2]) && isSha256(parts[3])) {
                Packet.UpdateNone(parts[2], parts[3])
            } else {
                null
            }

            KIND_UPDATE_ASK -> if (parts.size == 3 && isUpdateVersion(parts[2])) {
                Packet.UpdateAsk(parts[2])
            } else {
                null
            }

            // Раздача пакетов функций роем (docs/FEATURE_PACKS.md): слот
            // «группы» занимает id пакета, дальше — архитектура и файл.
            KIND_FEATURE_PACK -> if (parts.size == 7) {
                val size = parts[5].toLongOrNull() ?: return null
                val at = parts[6].toLongOrNull() ?: return null
                if (!isFeaturePackId(parts[2]) || !isFeaturePackAbi(parts[3]) ||
                    !isSha256(parts[4]) || size !in 0L..MAX_UPDATE_SIZE_BYTES || at < 0
                ) {
                    return null
                }
                Packet.FeaturePackHave(parts[2], parts[3], parts[4], size, at)
            } else {
                null
            }

            KIND_FEATURE_PACK_WANT -> if (parts.size == 6) {
                if (!isFeaturePackId(parts[2]) || !isFeaturePackAbi(parts[3]) || !isSha256(parts[4])) return null
                val binding = if (parts[5].isEmpty()) {
                    ByteArray(0)
                } else {
                    try {
                        Base64.getUrlDecoder().decode(parts[5])
                    } catch (_: IllegalArgumentException) {
                        return null
                    }
                }
                if (binding.size > MAX_FILE_WANT_BINDING_BYTES) return null
                Packet.FeaturePackWant(parts[2], parts[3], parts[4], binding)
            } else {
                null
            }

            KIND_FEATURE_PACK_NONE -> if (parts.size == 5 && isFeaturePackId(parts[2]) &&
                isFeaturePackAbi(parts[3]) && isSha256(parts[4])
            ) {
                Packet.FeaturePackNone(parts[2], parts[3], parts[4])
            } else {
                null
            }

            KIND_FEATURE_PACK_ASK -> if (parts.size == 4 && isFeaturePackId(parts[2]) && isFeaturePackAbi(parts[3])) {
                Packet.FeaturePackAsk(parts[2], parts[3])
            } else {
                null
            }

            // Раунд 133: дифф-патч обновления в рое. Отказ — прежний
            // KIND_UPDATE_NONE с версией «до» и sha патча.
            KIND_UPDATE_PATCH_PACK -> if (parts.size == 8) {
                val from = parts[2]
                val to = parts[3]
                val size = parts[5].toLongOrNull() ?: return null
                val at = parts[7].toLongOrNull() ?: return null
                if (!isUpdateVersion(from) || !isUpdateVersion(to) ||
                    !isSha256(parts[4]) || !isSha256(parts[6]) ||
                    size !in 0L..MAX_UPDATE_SIZE_BYTES || at < 0
                ) {
                    return null
                }
                Packet.UpdatePatchPack(from, to, parts[4], size, parts[6], at)
            } else {
                null
            }

            KIND_UPDATE_PATCH_WANT -> if (parts.size == 6) {
                if (!isUpdateVersion(parts[2]) || !isUpdateVersion(parts[3]) || !isSha256(parts[4])) {
                    return null
                }
                val binding = if (parts[5].isEmpty()) {
                    ByteArray(0)
                } else {
                    try {
                        Base64.getUrlDecoder().decode(parts[5])
                    } catch (_: IllegalArgumentException) {
                        return null
                    }
                }
                if (binding.size > MAX_FILE_WANT_BINDING_BYTES) return null
                Packet.UpdatePatchWant(parts[2], parts[3], parts[4], binding)
            } else {
                null
            }

            KIND_NICK -> if (parts.size == 6 || parts.size == 7) {
                val ownerId = parts[2]
                val name = decode(parts[3])?.trim()?.trimStart('@').orEmpty()
                val at = parts[4].toLongOrNull() ?: return null
                val nameColor = if (parts.size == 7) decode(parts[6]).orEmpty() else ""
                if (ownerId.isBlank() || name.isBlank()) {
                    null
                } else {
                    Packet.Nick(
                        ownerId = ownerId,
                        name = name,
                        registeredAtMs = at,
                        hops = parts[5].toIntOrNull() ?: 0,
                        nameColor = nameColor,
                    )
                }
            } else {
                null
            }

            KIND_AVAT -> if (parts.size == 6) {
                val ownerId = parts[2]
                val dataB64 = parts[3].trim()
                val at = parts[4].toLongOrNull() ?: return null
                if (ownerId.isBlank() || dataB64.isBlank()) {
                    null
                } else {
                    Packet.Avatar(
                        ownerId = ownerId,
                        dataB64 = dataB64,
                        updatedAtMs = at,
                        hops = parts[5].toIntOrNull() ?: 0,
                    )
                }
            } else {
                null
            }

            KIND_EMOJI_STATUS -> if (parts.size == 6) {
                val ownerId = parts[2]
                val emoji = decode(parts[3]).orEmpty()
                val at = parts[4].toLongOrNull() ?: return null
                val hops = parts[5].toIntOrNull() ?: return null
                if (ownerId.isBlank() || at < 0L || hops < 0 || emoji.length > 16 ||
                    emoji.any { it.isISOControl() || it == '|' }
                ) {
                    null
                } else {
                    Packet.EmojiStatus(
                        ownerId = ownerId,
                        emoji = emoji,
                        updatedAtMs = at,
                        hops = hops,
                    )
                }
            } else {
                null
            }

            KIND_BIRTHDAY -> if (parts.size == 6) {
                val ownerId = parts[2]
                val day = parts[3].toIntOrNull() ?: return null
                val month = parts[4].toIntOrNull() ?: return null
                val at = parts[5].toLongOrNull() ?: return null
                val realDate = com.vladimir.messenger.data.profile.Birthday.isValid(day, month)
                val revoke = day == 0 && month == 0
                if (ownerId.isBlank() || at < 0L || (!realDate && !revoke)) {
                    null
                } else {
                    Packet.Birthday(
                        ownerId = ownerId,
                        day = day,
                        month = month,
                        updatedAtMs = at,
                    )
                }
            } else {
                null
            }

            else -> null
        }
    }

    private fun parseCounters(body: String): List<PostCounters>? {
        if (body.isBlank()) return emptyList()
        val out = ArrayList<PostCounters>()
        for (cell in body.split(';')) {
            if (cell.isBlank()) continue
            val fields = cell.split(',')
            // Пятое поле (репосты) добавили позже: сводки старых сборщиков без него.
            if (fields.size !in 4..5) return null
            val topicId = decode(fields[0])?.takeIf { it.isNotBlank() } ?: return null
            val messageId = decode(fields[1]) ?: return null
            val views = fields[2].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val forwards = if (fields.size == 5) {
                fields[4].toIntOrNull()?.takeIf { it >= 0 } ?: return null
            } else {
                0
            }
            val reactions = ArrayList<Pair<String, Int>>()
            if (fields[3].isNotBlank()) {
                for (entry in fields[3].split('+')) {
                    val eq = entry.indexOf('=')
                    if (eq <= 0) return null
                    val emoji = decode(entry.substring(0, eq))?.takeIf { it.isNotBlank() } ?: return null
                    val count = entry.substring(eq + 1).toIntOrNull()?.takeIf { it >= 0 } ?: return null
                    reactions.add(emoji to count)
                }
            }
            if (reactions.size > MAX_COUNTER_EMOJI) return null
            out.add(PostCounters(topicId, messageId, views, reactions, forwards))
        }
        if (out.size > MAX_COUNTER_CELLS) return null
        return out
    }

    /** `b64(topicId)=n,…` → пары; мусор - null. Пустое тело - пустой список. */
    private fun parseCommentCounts(body: String): List<Pair<String, Int>>? {
        if (body.isBlank()) return emptyList()
        val out = ArrayList<Pair<String, Int>>()
        for (cell in body.split(',')) {
            if (cell.isBlank()) continue
            val eq = cell.indexOf('=')
            if (eq <= 0) return null
            val topicId = decode(cell.substring(0, eq))?.takeIf { it.isNotBlank() } ?: return null
            val count = cell.substring(eq + 1).toIntOrNull()?.takeIf { it >= 0 } ?: return null
            out.add(topicId to count)
        }
        if (out.size > MAX_COUNTER_TOPICS) return null
        return out
    }

    private fun parseTopics(csv: String): List<TopicEntry>? {
        if (csv.isBlank()) return emptyList()
        val out = ArrayList<TopicEntry>()
        for (row in csv.split(';')) {
            if (row.isBlank()) continue
            val cells = row.split(',')
            // Строки старого образца - две ячейки, без значка темы.
            if (cells.size !in 2..4) return null
            val topicId = decode(cells[0]) ?: return null
            val name = decode(cells[1]) ?: return null
            if (topicId.isBlank()) return null
            val icon = if (cells.size >= 3) decode(cells[2]).orEmpty() else ""
            val gate = if (cells.size == 4) cells[3].toIntOrNull() ?: return null else 11
            val gateRank = gate / 10; val gateMode = gate % 10
            if (gateRank !in 1..5 || gateMode !in 0..2) return null
            out.add(TopicEntry(topicId, name, icon, gateRank, gateMode))
        }
        return out
    }

    /** Список «уже есть» из просьбы о кусках: b64(id) через запятую, пустые и битые ячейки пропускаются. */
    private fun parseHave(cell: String): List<String> =
        if (cell.isBlank()) {
            emptyList()
        } else {
            cell.split(',').mapNotNull { c -> decode(c)?.takeIf { it.isNotBlank() } }
        }

    private fun parseRoster(csv: String): List<RosterEntry>? {
        if (csv.isBlank()) return emptyList()
        val out = ArrayList<RosterEntry>()
        for (row in csv.split(';')) {
            if (row.isBlank()) continue
            val cells = row.split(',')
            if (cells.size != 3) return null
            val nodeId = decode(cells[0]) ?: return null
            val displayName = decode(cells[1]) ?: return null
            if (nodeId.isBlank()) return null
            out.add(RosterEntry(nodeId, displayName, GroupRole.normalize(cells[2])))
        }
        return out
    }

    internal fun encode(value: String): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.toByteArray(StandardCharsets.UTF_8))

    private fun decode(value: String): String? = try {
        String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        null
    }
}
