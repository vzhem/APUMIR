package com.vladimir.messenger.data.group

import com.vladimir.messenger.data.local.dao.GroupDao
import com.vladimir.messenger.data.local.entity.GroupMemberEntity
import com.vladimir.messenger.data.local.entity.GroupMessageStatEntity
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Сборка статистики группы для владельца/администраторов и запись суточных
 * срезов при каждом сообщении.
 *
 * Вынесено из `GroupRepository` (god-файл жёстко на потолке) 2026-12-23 по
 * просьбе владельца расширить статистику: выбор периода 7/30 дней/«всё время»,
 * тренд к прошлому равному окну, «кто пишет», помесячный график истории.
 * Репозиторий делегирует сюда; чистые расчёты — в [GroupStatsCalculator].
 */
internal class GroupStatsEngine(
    private val groupDao: GroupDao,
    private val myNodeId: () -> String?,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    /** Статистика доступна только владельцу или активным администраторам. */
    suspend fun statsFor(groupId: String, period: StatsPeriod): Result<GroupStats> {
        val me = myNodeId()?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("Идентичность узла ещё не готова"))
        val group = groupDao.getGroupById(groupId)
            ?: return Result.failure(IllegalStateException("Группа не найдена"))
        if (group.isLeft) return Result.failure(IllegalStateException("Вы не состоите в этой группе"))
        val member = groupDao.getMember(groupId, me)
            ?: return Result.failure(IllegalStateException("Вы не участник этой группы"))
        if (!GroupAuthority.isActiveOwnerOrAdmin(group.ownerId, me, member.role, member.isBanned)) {
            return Result.failure(SecurityException("Статистика доступна только владельцу или активным администраторам"))
        }

        val nowMs = clock()
        val members = groupDao.getMembers(groupId)
        val topics = groupDao.getTopics(groupId)
        val posts = if (group.isChannel) {
            groupDao.getChannelPostStats(groupId).map { row ->
                ChannelPostStat(row.topicId, row.publishedAtMs, row.authorId, row.commentCount, row.viewCount)
            }
        } else {
            emptyList()
        }

        // Столбики графика и суммы периода. Для окон — дни; «всё время» — месяцы.
        val periodRows: List<GroupStatDay>
        val periodBars: List<GroupStatDay>
        val previousPeriodMessages: Int
        val perTopic: Map<String, Int>
        val topAuthors: List<GroupAuthorStat>
        when (period) {
            StatsPeriod.ALL -> {
                val allRows = groupDao
                    .getGroupStatsInRange(groupId, ALL_TIME_FROM, ALL_TIME_TO)
                    .map { it.toStatDay() }
                periodRows = allRows
                periodBars = if (group.isChannel) {
                    GroupStatsCalculator.publicationMonths(posts)
                } else {
                    GroupStatsCalculator.aggregateMonths(allRows)
                }
                previousPeriodMessages = 0
                perTopic = topics.associate { it.id to it.messageCount }
                topAuthors = authors(groupId, 0L, nowMs, members)
            }

            else -> {
                val days = if (period == StatsPeriod.WEEK) 7 else 30
                val keys = GroupStatsCalculator.dayKeys(nowMs, days)
                val rows = groupDao.getGroupStatsInRange(groupId, keys.first(), keys.last())
                periodRows = rows.map { it.toStatDay() }
                periodBars = if (group.isChannel) {
                    GroupStatsCalculator.publicationDays(keys, posts)
                } else {
                    GroupStatsCalculator.completeDays(keys, periodRows)
                }
                val prevKeys = GroupStatsCalculator.dayKeys(nowMs - days * DAY_MS, days)
                // Тренд в тех же единицах, что график: для канала — публикации,
                // для группы — сообщения.
                previousPeriodMessages = if (group.isChannel) {
                    val prev = prevKeys.toSet()
                    posts.count { GroupStatsCalculator.dayKey(it.publishedAtMs) in prev }
                } else {
                    groupDao
                        .getGroupStatsInRange(groupId, prevKeys.first(), prevKeys.last())
                        .sumOf { it.messageCount }
                }
                val topicSums = HashMap<String, Int>()
                groupDao.getTopicStatsInRange(groupId, keys.first(), keys.last()).forEach {
                    topicSums[it.topicId] = (topicSums[it.topicId] ?: 0) + it.messageCount
                }
                perTopic = topics.associate { it.id to (topicSums[it.id] ?: 0) }
                topAuthors = authors(
                    groupId,
                    dayStartMs(keys.first()),
                    dayStartMs(keys.last()) + DAY_MS - 1,
                    members,
                )
            }
        }

        return Result.success(
            GroupStats(
                groupId = groupId,
                memberCount = members.count { !it.isBanned },
                adminCount = members.count {
                    !it.isBanned && (it.nodeId == group.ownerId || it.role == GroupRole.ADMIN)
                },
                topicCount = topics.size,
                pendingRequests = groupDao.countPendingRequests(groupId),
                totalMessages = groupDao.totalTopicMessages(groupId),
                periodDays = periodBars,
                perTopic = perTopic,
                activeSenders = GroupStatsCalculator.uniqueSenders(periodRows.map { it.sendersCsv }),
                channelPosts = posts,
                publications = if (group.isChannel) periodBars else emptyList(),
                period = period,
                previousPeriodMessages = previousPeriodMessages,
                topAuthors = topAuthors,
            )
        )
    }

    /** Суточный срез: сообщения и число разных отправителей. */
    suspend fun record(groupId: String, topicId: String, senderId: String, now: Long) {
        val key = dayKey(now)
        bump(groupId, topicId, key, senderId)
        bump(groupId, "", key, senderId)
    }

    private suspend fun bump(groupId: String, topicId: String, key: String, senderId: String) {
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

    private suspend fun authors(
        groupId: String,
        fromMs: Long,
        toMs: Long,
        members: List<GroupMemberEntity>,
    ): List<GroupAuthorStat> {
        val names = members.associate { it.nodeId to it.displayName }
        return groupDao.getSenderStatsInRange(groupId, fromMs, toMs).map { row ->
            // Имя уже разрешено; пустое имя UI подпишет общим словом, узлы
            // в статистику не попадают (приватность отчёта).
            GroupAuthorStat(names[row.senderId].orEmpty(), row.messageCount)
        }
    }

    private fun GroupMessageStatEntity.toStatDay(): GroupStatDay =
        GroupStatDay(dayKey, messageCount, senderCount, sendersCsv)

    private fun dayKey(epochMs: Long): String =
        java.time.Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC).toLocalDate().toString()

    private fun dayStartMs(key: String): Long =
        LocalDate.parse(key).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    private companion object {
        const val DAY_MS = 86_400_000L
        const val ALL_TIME_FROM = "0000-01-01"
        const val ALL_TIME_TO = "9999-12-31"
    }
}
