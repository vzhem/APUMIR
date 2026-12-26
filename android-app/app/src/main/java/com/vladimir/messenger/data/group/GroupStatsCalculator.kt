package com.vladimir.messenger.data.group

import java.time.Instant
import java.time.ZoneOffset

/** Расчёты статистики без Android/Room: тот же UTC, что у group_message_stats. */
object GroupStatsCalculator {
    fun dayKey(epochMs: Long): String =
        Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC).toLocalDate().toString()

    /** Ровно N календарных дней до сегодня включительно, от старых к новым. */
    fun dayKeys(nowMs: Long, days: Int = 7): List<String> {
        require(days in 1..366)
        val today = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate()
        return (days - 1 downTo 0).map { today.minusDays(it.toLong()).toString() }
    }

    /** Отсутствие строки означает нулевую активность, а не отсутствие дня. */
    fun completeDays(keys: List<String>, recorded: List<GroupStatDay>): List<GroupStatDay> {
        val byDay = recorded.associateBy { it.dayKey }
        return keys.map { key -> byDay[key] ?: GroupStatDay(key, 0, 0) }
    }

    /** Один и тот же автор, писавший в разные дни, считается только один раз. */
    fun uniqueSenders(sendersCsv: List<String>): Int = sendersCsv.asSequence()
        .flatMap { it.split(',').asSequence() }
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .count()

    /** Даты самих постов, а не даты доставки на этот телефон или комментариев. */
    fun publicationDays(keys: List<String>, posts: List<ChannelPostStat>): List<GroupStatDay> {
        val recorded = posts.groupBy { dayKey(it.publishedAtMs) }.map { (key, dailyPosts) ->
            GroupStatDay(
                dayKey = key,
                messageCount = dailyPosts.size,
                senderCount = dailyPosts.map { it.authorId }.filter { it.isNotBlank() }.distinct().size,
            )
        }
        return completeDays(keys, recorded)
    }

    /** Тренд к прошлому равному окну в процентах; null — сравнивать нечего. */
    fun trendPercent(current: Long, previous: Long): Int? {
        if (previous <= 0L) return null
        return (((current - previous) * 100.0) / previous).toInt()
    }

    /**
     * Помесячные столбики для «всё время»: суммы сообщений и уникальные авторы
     * месяца (автор, писавший в разные дни месяца, считается один раз).
     */
    fun aggregateMonths(days: List<GroupStatDay>): List<GroupStatDay> =
        days.groupBy { it.dayKey.take(7) }
            .toSortedMap()
            .map { (month, rows) ->
                GroupStatDay(
                    dayKey = month,
                    messageCount = rows.sumOf { it.messageCount },
                    senderCount = uniqueSenders(rows.map { it.sendersCsv }),
                )
            }

    /** Помесячные публикации канала для графика «всё время». */
    fun publicationMonths(posts: List<ChannelPostStat>): List<GroupStatDay> =
        posts.groupBy { dayKey(it.publishedAtMs).take(7) }
            .toSortedMap()
            .map { (month, monthPosts) ->
                GroupStatDay(
                    dayKey = month,
                    messageCount = monthPosts.size,
                    senderCount = monthPosts.map { it.authorId }.filter { it.isNotBlank() }.distinct().size,
                )
            }
}
