package com.vladimir.messenger.ui.screens.groups

import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vladimir.messenger.data.group.GroupAuthorStat
import com.vladimir.messenger.data.group.GroupStatDay
import com.vladimir.messenger.data.group.GroupStats
import com.vladimir.messenger.data.group.StatsPeriod
import com.vladimir.messenger.data.group.TopicSummary
import com.vladimir.messenger.ui.components.ApuBubble
import com.vladimir.messenger.ui.components.ApuBubbleMutedColor
import com.vladimir.messenger.ui.components.ApuBubbleTextColor
import com.vladimir.messenger.ui.components.ApuGoldInk
import com.vladimir.messenger.ui.components.ApuPremiumButton
import com.vladimir.messenger.ui.components.ApuPremiumIconTile
import com.vladimir.messenger.ui.components.ApuPremiumSpinner
import com.vladimir.messenger.ui.components.ApuSettingsSectionTitle
import com.vladimir.messenger.ui.components.DiagnosticsActionStyle
import com.vladimir.messenger.ui.components.apuGoldBrush
import com.vladimir.messenger.ui.components.apuPremiumGloss
import com.vladimir.messenger.ui.components.apuPremiumLift
import com.vladimir.messenger.ui.components.TopicIconCatalog
import com.vladimir.messenger.ui.components.TopicIconView
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val StatisticsGold = Color(0xFFE4B45A)
private val StatisticsGoldDark = Color(0xFF9A7123)
private val StatisticsLocale = Locale.forLanguageTag("ru")
private val StatisticsDateFormat = DateTimeFormatter.ofPattern("d MMMM", StatisticsLocale)
private val StatisticsShortDateFormat = DateTimeFormatter.ofPattern("d MMM", StatisticsLocale)
private val StatisticsMonthFormat = DateTimeFormatter.ofPattern("LLL yyyy", StatisticsLocale)

/** Общий дашборд групп и каналов. Источник цифр — существующие локальные счётчики. */
@Composable
internal fun GroupStatisticsTab(
    stats: GroupStats?,
    topics: List<TopicSummary>,
    isChannel: Boolean,
    isRefreshing: Boolean,
    period: StatsPeriod,
    onPeriodChange: (StatsPeriod) -> Unit,
    onRefresh: () -> Unit,
) {
    if (stats == null) {
        Box(Modifier.fillMaxSize().padding(12.dp), contentAlignment = Alignment.Center) {
            ApuBubble {
                if (isRefreshing) ApuPremiumSpinner(Modifier.size(24.dp))
                Text(if (isRefreshing) stringResource(R.string.stat_loading) else stringResource(R.string.stat_failed))
                if (!isRefreshing) ApuPremiumButton(label = stringResource(R.string.stat_retry), onClick = onRefresh, style = DiagnosticsActionStyle.PRIMARY)
            }
        }
        return
    }
    val totalViews = stats.channelPosts.sumOf { it.viewCount.toLong() }
    val totalComments = stats.channelPosts.sumOf { it.commentCount.toLong() }
    // Плитка «Сообщения/Публикации» следует выбранному периоду; «всё время»
    // остаётся видимым строкой под графиком.
    val periodMessages = stats.periodDays.sumOf { it.messageCount.toLong() }
    val periodShown = when (period) {
        StatsPeriod.WEEK -> stringResource(R.string.stat_period_week)
        StatsPeriod.MONTH -> stringResource(R.string.stat_period_month)
        StatsPeriod.ALL -> stringResource(R.string.stat_period_all)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            ApuBubble {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ApuPremiumIconTile(
                        icon = if (isChannel) Icons.Filled.Article else Icons.Filled.Forum,
                        size = 44.dp,
                        corner = 14.dp,
                    )
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (isChannel) stringResource(R.string.stat_title_channel) else stringResource(R.string.stat_title_group),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = ApuBubbleTextColor,
                        )
                        Text(periodShown, style = MaterialTheme.typography.bodySmall, color = ApuBubbleMutedColor)
                    }
                    StatisticsRefreshButton(isRefreshing = isRefreshing, onRefresh = onRefresh)
                }
            }
        }
        item { StatisticsPeriodRow(period = period, onPeriodChange = onPeriodChange) }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatisticsMetric(
                    Icons.Filled.People,
                    stats.memberCount,
                    if (isChannel) stringResource(R.string.stat_subscribers) else stringResource(R.string.stat_members),
                    Modifier.weight(1f),
                )
                StatisticsMetric(
                    if (isChannel) Icons.Filled.Article else Icons.Filled.Chat,
                    when {
                        isChannel && period == StatsPeriod.ALL -> stats.channelPosts.size
                        isChannel -> periodMessages
                        period == StatsPeriod.ALL -> stats.totalMessages
                        else -> periodMessages
                    },
                    if (isChannel) stringResource(R.string.stat_posts) else stringResource(R.string.stat_messages),
                    Modifier.weight(1f),
                )
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatisticsMetric(
                    if (isChannel) Icons.Filled.Visibility else Icons.Filled.Forum,
                    if (isChannel) totalViews else stats.topicCount,
                    if (isChannel) stringResource(R.string.stat_post_views) else stringResource(R.string.groups_topics),
                    Modifier.weight(1f),
                )
                StatisticsMetric(
                    if (isChannel) Icons.Filled.Chat else Icons.Filled.People,
                    if (isChannel) totalComments else stats.activeSenders,
                    if (isChannel) stringResource(R.string.stat_comments) else stringResource(R.string.stat_active_authors),
                    Modifier.weight(1f),
                )
            }
        }
        item {
            StatisticsActivity(
                stats = stats,
                isChannel = isChannel,
            )
        }
        if (isChannel) {
            item {
                ApuBubble {
                    StatisticsHeading(stringResource(R.string.stat_engagement))
                    if (stats.channelPosts.isEmpty()) {
                        StatisticsHint(stringResource(R.string.stat_first_post))
                    } else {
                        StatisticsSummary(stringResource(R.string.stat_avg_views), decimal(totalViews.toDouble() / stats.channelPosts.size))
                        StatisticsSummary(stringResource(R.string.stat_avg_comments), decimal(totalComments.toDouble() / stats.channelPosts.size))
                        StatisticsHint(stringResource(R.string.stat_views_note))
                    }
                }
            }
        } else {
            item { StatisticsAuthors(stats) }
        }
        item { StatisticsRanking(stats, topics, isChannel) }
        item {
            ApuBubble {
                StatisticsHeading(stringResource(R.string.menu_manage))
                StatisticsSummary(stringResource(R.string.stat_admins), count(stats.adminCount))
                StatisticsSummary(stringResource(R.string.stat_requests), count(stats.pendingRequests))
                if (!isChannel) {
                    // Пустые темы — по данным тем за всё время, а не показанного
                    // периода: «пустая» означает «здесь ещё не писали».
                    val emptyTopics = topics.filter { it.messageCount == 0 }
                    var expanded by rememberSaveable(stats.groupId) { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth().clickable(
                            enabled = emptyTopics.isNotEmpty(),
                            role = Role.Button,
                            onClick = { expanded = !expanded },
                        ),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.stat_empty_topics),
                            modifier = Modifier.weight(1.2f),
                            style = MaterialTheme.typography.bodyMedium,
                            color = ApuBubbleMutedColor,
                        )
                        Text(
                            count(emptyTopics.size) + if (emptyTopics.isNotEmpty()) (if (expanded) " ▲" else " ▼") else "",
                            modifier = Modifier.weight(0.8f),
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.End,
                        )
                    }
                    if (expanded && emptyTopics.isNotEmpty()) {
                        val unknownTopic = stringResource(R.string.stat_no_topic)
                        StatisticsHint(emptyTopics.joinToString(" · ") { it.name.ifBlank { unknownTopic } })
                    }
                }
            }
        }
        item {
            ApuBubble {
                StatisticsHint(stringResource(R.string.stat_summary_note))
            }
        }
    }
}

/** Переключатель периода: неделя / месяц / вся история. */
@Composable
private fun StatisticsPeriodRow(period: StatsPeriod, onPeriodChange: (StatsPeriod) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StatisticsPeriodChip(
            label = stringResource(R.string.stat_chip_7d),
            selected = period == StatsPeriod.WEEK,
            onClick = { onPeriodChange(StatsPeriod.WEEK) },
            modifier = Modifier.weight(1f),
        )
        StatisticsPeriodChip(
            label = stringResource(R.string.stat_chip_30d),
            selected = period == StatsPeriod.MONTH,
            onClick = { onPeriodChange(StatsPeriod.MONTH) },
            modifier = Modifier.weight(1f),
        )
        StatisticsPeriodChip(
            label = stringResource(R.string.stat_period_all),
            selected = period == StatsPeriod.ALL,
            onClick = { onPeriodChange(StatsPeriod.ALL) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StatisticsPeriodChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .height(40.dp)
            .clip(shape)
            .background(
                if (selected) {
                    apuGoldBrush()
                } else {
                    Brush.linearGradient(listOf(Color.White.copy(alpha = 0.78f), Color.White.copy(alpha = 0.78f)))
                }
            )
            .then(if (selected) Modifier else Modifier.border(1.dp, StatisticsGold.copy(alpha = 0.35f), shape))
            .clickable(enabled = !selected, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) ApuGoldInk else StatisticsGoldDark,
            maxLines = 1,
        )
    }
}

@Composable
private fun StatisticsMetric(icon: ImageVector, value: Number, label: String, modifier: Modifier) {
    ApuBubble(modifier = modifier, premium = 6.dp) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            ApuPremiumIconTile(icon = icon, size = 42.dp, corner = 14.dp, lift = 4.dp)
            Spacer(Modifier.height(10.dp))
            val formatted = count(value)
            Text(
                formatted,
                fontSize = if (formatted.length > 10) 22.sp else 30.sp,
                fontWeight = FontWeight.Bold,
                color = ApuBubbleTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(label, fontSize = 12.sp, minLines = 2, maxLines = 2, textAlign = TextAlign.Center, color = ApuBubbleMutedColor)
        }
    }
}

@Composable
private fun StatisticsActivity(stats: GroupStats, isChannel: Boolean) {
    val days = stats.periodDays
    val perMonth = stats.period == StatsPeriod.ALL
    ApuBubble {
        StatisticsHeading(
            when {
                isChannel && perMonth -> stringResource(R.string.stat_posts_months)
                isChannel && stats.period == StatsPeriod.MONTH -> stringResource(R.string.stat_posts_30d)
                isChannel -> stringResource(R.string.stat_posts_7d)
                perMonth -> stringResource(R.string.stat_msgs_months)
                stats.period == StatsPeriod.MONTH -> stringResource(R.string.stat_msgs_30d)
                else -> stringResource(R.string.stat_msgs_7d)
            }
        )
        if (days.isEmpty()) {
            StatisticsHint(stringResource(R.string.stat_no_data))
            return@ApuBubble
        }
        StatisticsHint("${barTitle(days.first().dayKey)} — ${barTitle(days.last().dayKey)} · UTC")
        var selectedKey by rememberSaveable(stats.groupId, isChannel, stats.period) { mutableStateOf(days.last().dayKey) }
        val selected = days.firstOrNull { it.dayKey == selectedKey } ?: days.last()
        val max = days.maxOf { it.messageCount }.coerceAtLeast(1)
        // Плотный график (30 дней, месяцы): подписи только у выбранного и
        // каждого пятого столбика — иначе они сливаются в кашу.
        val dense = days.size > 10
        Row(
            Modifier.fillMaxWidth().height(150.dp),
            horizontalArrangement = Arrangement.spacedBy(if (dense) 1.dp else 4.dp),
        ) {
            days.forEachIndexed { index, day ->
                val chosen = day.dayKey == selected.dayKey
                val fraction by animateFloatAsState(
                    targetValue = day.messageCount.toFloat() / max,
                    animationSpec = tween(if (com.vladimir.messenger.ui.motion.animationPreferences().transitions) 350 else 0),
                    label = "dailyStatisticsBar",
                )
                val dayDesc = stringResource(
                    R.string.stat_day_desc,
                    barTitle(day.dayKey),
                    stringResource(if (isChannel) R.string.stat_unit_posts else R.string.stat_unit_messages),
                    day.messageCount.toString(),
                    day.senderCount.toString(),
                )
                Column(
                    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(if (dense) 8.dp else 14.dp))
                        .background(
                            if (chosen) Brush.verticalGradient(listOf(StatisticsGold.copy(alpha = 0.22f), StatisticsGold.copy(alpha = 0.06f)))
                            else Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent)),
                        )
                        .clickable(role = Role.Button, onClick = { selectedKey = day.dayKey })
                        .semantics {
                            contentDescription = dayDesc
                        }
                        .padding(horizontal = 2.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (!dense || chosen) {
                                Text(
                                    count(day.messageCount),
                                    fontSize = if (dense) 9.sp else 11.sp,
                                    fontWeight = if (chosen) FontWeight.Bold else FontWeight.Normal,
                                    maxLines = 1,
                                    color = if (chosen) ApuGoldInk else ApuBubbleMutedColor,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            if (day.messageCount > 0) {
                                val barHeight = (96.dp * fraction).coerceAtLeast(6.dp)
                                Box(
                                    Modifier.fillMaxWidth(if (dense) 0.86f else 0.62f).height(barHeight).clip(RoundedCornerShape(8.dp))
                                        .background(Brush.verticalGradient(listOf(StatisticsGold, StatisticsGoldDark))),
                                )
                            } else {
                                // Пустой день — точка, а не пустой столбик без смысла.
                                Box(
                                    Modifier.size(6.dp).clip(CircleShape)
                                        .background(ApuBubbleMutedColor.copy(alpha = 0.35f)),
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    if (!dense || chosen || index % 5 == 0) {
                        Text(
                            if (day.dayKey.length == 7) monthShort(day.dayKey) else shortDay(day.dayKey),
                            fontSize = if (dense) 8.sp else 10.sp,
                            maxLines = 1,
                            fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (chosen) ApuGoldInk else ApuBubbleMutedColor,
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(Brush.linearGradient(listOf(Color(0xFFFFF8E6), Color(0xFFF5E6BC))))
                .border(1.dp, StatisticsGold.copy(alpha = 0.45f), RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(barTitle(selected.dayKey), fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
            Column(horizontalAlignment = Alignment.End) {
                Text(if (isChannel) stringResource(R.string.stat_posts_count, count(selected.messageCount)) else stringResource(R.string.stat_messages_count, count(selected.messageCount)), fontSize = 13.sp)
                Text(stringResource(R.string.stat_authors_count, count(selected.senderCount)), fontSize = 12.sp, color = ApuBubbleMutedColor)
            }
        }
        val total = days.sumOf { it.messageCount.toLong() }
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatisticsSmallMetric(stringResource(R.string.stat_total), count(total), Modifier.weight(1f))
            StatisticsSmallMetric(
                stringResource(if (perMonth) R.string.stat_per_month else R.string.stat_per_day),
                decimal(total.toDouble() / days.size),
                Modifier.weight(1f),
            )
            StatisticsSmallMetric(
                stringResource(if (perMonth) R.string.stat_active_months else R.string.stat_active_days),
                "${days.count { it.messageCount > 0 }}/${days.size}",
                Modifier.weight(1f),
            )
        }
        if (total > 0) {
            val peak = days.maxByOrNull { it.messageCount }!!
            StatisticsSummary(stringResource(if (perMonth) R.string.stat_busiest_month else R.string.stat_busiest), "${barTitle(peak.dayKey)} · ${count(peak.messageCount)}")
        } else {
            StatisticsHint(if (isChannel) stringResource(R.string.stat_no_posts_days) else stringResource(R.string.stat_no_msgs_days))
        }
        // Тренд к прошлому равному окну — только для окон, не для истории.
        if (stats.period != StatsPeriod.ALL) {
            val trend = GroupStatsTrend(stats)
            if (trend != null) {
                Text(
                    trend,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = StatisticsGoldDark,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        // «Всё время» всегда на виду: период не должен прятать итог истории.
        StatisticsHint(
            stringResource(
                R.string.stat_all_time_total,
                count(if (isChannel) stats.channelPosts.size else stats.totalMessages),
            )
        )
        StatisticsHint(stringResource(R.string.stat_tap_bar))
    }
}

/** Строка тренда периода к прошлому равному окну; null — сравнивать нечего. */
@Composable
private fun GroupStatsTrend(stats: GroupStats): String? {
    val current = stats.periodDays.sumOf { it.messageCount.toLong() }
    val previous = stats.previousPeriodMessages.toLong()
    val prevLabel = stringResource(
        when (stats.period) {
            StatsPeriod.MONTH -> R.string.stat_prev_month
            else -> R.string.stat_prev_week
        }
    )
    val change = com.vladimir.messenger.data.group.GroupStatsCalculator.trendPercent(current, previous)
    return when {
        change == null -> if (current > 0 && previous == 0L) stringResource(R.string.stat_trend_from_zero) else null
        change == 0 -> stringResource(R.string.stat_trend_same, prevLabel)
        change > 0 -> stringResource(R.string.stat_trend_up, change, prevLabel)
        else -> stringResource(R.string.stat_trend_down, -change, prevLabel)
    }
}

/** Кто пишет в группе: топ авторов периода; узлы не показываем, только имена. */
@Composable
private fun StatisticsAuthors(stats: GroupStats) {
    val authors = stats.topAuthors
    var expanded by rememberSaveable(stats.groupId, stats.period) { mutableStateOf(false) }
    ApuBubble {
        StatisticsHeading(stringResource(R.string.stat_top_authors))
        if (authors.isEmpty()) {
            StatisticsHint(stringResource(R.string.stat_no_messages))
            return@ApuBubble
        }
        val total = authors.sumOf { it.messageCount.toLong() }
        val max = authors.maxOf { it.messageCount }.coerceAtLeast(1)
        authors.take(if (expanded) authors.size else 5).forEachIndexed { i, author ->
            StatisticsRankRow(
                rank = i + 1,
                title = author.displayName.ifBlank { stringResource(R.string.stat_author_unknown) },
                details = if (total > 0) stringResource(R.string.stat_share_of_messages, decimal(author.messageCount * 100.0 / total)) else "",
                value = count(author.messageCount),
                fraction = author.messageCount.toFloat() / max,
                icon = null,
            )
        }
        if (authors.size > 5) {
            ApuPremiumButton(
                label = if (expanded) stringResource(R.string.stat_collapse) else stringResource(R.string.stat_all_authors, count(authors.size)),
                onClick = { expanded = !expanded },
                style = DiagnosticsActionStyle.GLASS,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            )
        }
    }
}

@Composable
private fun StatisticsRanking(stats: GroupStats, topics: List<TopicSummary>, isChannel: Boolean) {
    val byId = topics.associateBy { it.id }
    var expanded by rememberSaveable(stats.groupId, isChannel, stats.period) { mutableStateOf(false) }
    ApuBubble {
        StatisticsHeading(if (isChannel) stringResource(R.string.stat_top_posts) else stringResource(R.string.stat_topic_activity))
        if (isChannel) {
            val sorted = stats.channelPosts.sortedWith(compareByDescending<com.vladimir.messenger.data.group.ChannelPostStat> { it.viewCount }
                .thenByDescending { it.commentCount }.thenByDescending { it.publishedAtMs })
            if (sorted.isEmpty()) StatisticsHint(stringResource(R.string.stat_no_posts))
            val max = sorted.maxOfOrNull { it.viewCount }?.coerceAtLeast(1) ?: 1
            sorted.take(if (expanded) sorted.size else 5).forEachIndexed { i, post ->
                StatisticsRankRow(
                    rank = i + 1,
                    title = byId[post.topicId]?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.stat_post),
                    details = stringResource(R.string.stat_post_details, count(post.viewCount), count(post.commentCount)),
                    value = count(post.viewCount),
                    fraction = post.viewCount.toFloat() / max,
                    icon = null,
                )
            }
            if (sorted.size > 5) {
                ApuPremiumButton(
                    label = if (expanded) stringResource(R.string.stat_collapse) else stringResource(R.string.stat_all_posts, count(sorted.size)),
                    onClick = { expanded = !expanded },
                    style = DiagnosticsActionStyle.GLASS,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                )
            }
        } else {
            val sorted = stats.perTopic.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }
                .thenBy { byId[it.key]?.name.orEmpty() })
            if (sorted.isEmpty()) StatisticsHint(stringResource(R.string.stat_no_topics))
            val total = sorted.sumOf { it.value.toLong() }
            sorted.take(if (expanded) sorted.size else 5).forEachIndexed { i, entry ->
                val topic = byId[entry.key]
                val share = if (total > 0) entry.value.toFloat() / total else 0f
                val details = buildString {
                    if (entry.value > 0) {
                        append(stringResource(R.string.stat_share_of_messages, decimal(share * 100.0)))
                    } else {
                        append(stringResource(R.string.stat_no_messages))
                    }
                    // Последняя активность темы — за всё время, а не за период.
                    topic?.lastMessageAtMs?.let { ts ->
                        append(" · ")
                        append(stringResource(R.string.stat_last_activity, lastActivityLabel(ts)))
                    }
                }
                StatisticsRankRow(
                    rank = i + 1,
                    title = topic?.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.stat_no_topic),
                    details = details,
                    value = count(entry.value),
                    fraction = share,
                    icon = topic?.iconEmoji?.ifBlank { TopicIconCatalog.DEFAULT } ?: TopicIconCatalog.DEFAULT,
                )
            }
            if (sorted.size > 5) {
                ApuPremiumButton(
                    label = if (expanded) stringResource(R.string.stat_collapse) else stringResource(R.string.stat_all_topics, count(sorted.size)),
                    onClick = { expanded = !expanded },
                    style = DiagnosticsActionStyle.GLASS,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                )
            }
        }
    }
}

@Composable
private fun StatisticsRankRow(rank: Int, title: String, details: String, value: String, fraction: Float, icon: String?) {
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Первые три места — золотыми медалями, остальные — тихие кружки.
            val medal = rank <= 3 && icon == null
            Box(
                Modifier.size(36.dp).clip(CircleShape)
                    .then(if (medal) Modifier.background(apuGoldBrush()) else Modifier.background(StatisticsGold.copy(alpha = 0.12f))),
                contentAlignment = Alignment.Center,
            ) {
                if (icon == null) Text(rank.toString(), color = if (medal) ApuGoldInk else StatisticsGoldDark, fontWeight = FontWeight.Bold)
                else TopicIconView(icon, 25.dp)
            }
            Column(Modifier.weight(1f)) {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                Text(details, style = MaterialTheme.typography.bodySmall, color = ApuBubbleMutedColor)
            }
            Text(value, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(StatisticsGold.copy(alpha = 0.16f))) {
            // Нулю соответствует пустая полоса: не рисуем фиктивную активность.
            if (fraction > 0f) {
                Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight()
                    .background(Brush.horizontalGradient(listOf(StatisticsGold, StatisticsGoldDark))))
            }
        }
    }
}

@Composable
private fun StatisticsSmallMetric(label: String, value: String, modifier: Modifier) {
    val tile = RoundedCornerShape(16.dp)
    Column(
        modifier
            .clip(tile)
            .background(Color.White.copy(alpha = 0.78f))
            .border(1.dp, StatisticsGold.copy(alpha = 0.28f), tile)
            .padding(vertical = 10.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = ApuBubbleTextColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, fontSize = 11.sp, color = ApuBubbleMutedColor, textAlign = TextAlign.Center, maxLines = 2)
    }
}

@Composable
private fun StatisticsSummary(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1.2f), style = MaterialTheme.typography.bodyMedium, color = ApuBubbleMutedColor)
        Text(value, modifier = Modifier.weight(0.8f), fontWeight = FontWeight.Medium, textAlign = TextAlign.End)
    }
}

@Composable
private fun StatisticsHeading(text: String) {
    ApuSettingsSectionTitle(title = text)
}

/** Кнопка обновления: золотой глянцевый круг; во время загрузки — спиннер. */
@Composable
private fun StatisticsRefreshButton(isRefreshing: Boolean, onRefresh: () -> Unit) {
    val circle = CircleShape
    val label = stringResource(R.string.stat_refresh)
    Box(
        Modifier
            .size(44.dp)
            .apuPremiumLift(5.dp, circle, StatisticsGold.copy(alpha = 0.45f))
            .clip(circle)
            .background(apuGoldBrush())
            .apuPremiumGloss(circle, intensity = 0.9f, topFraction = 0.6f)
            .clickable(enabled = !isRefreshing, role = Role.Button, onClick = onRefresh)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        if (isRefreshing) {
            ApuPremiumSpinner(Modifier.size(20.dp), color = ApuGoldInk, strokeWidth = 2.dp)
        } else {
            Icon(Icons.Filled.Refresh, contentDescription = null, tint = ApuGoldInk, modifier = Modifier.size(22.dp))
        }
    }
}

@Composable
private fun StatisticsHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = ApuBubbleMutedColor)
}

private fun count(value: Number): String = NumberFormat.getIntegerInstance(StatisticsLocale).format(value)
private fun decimal(value: Double): String = String.format(StatisticsLocale, "%.1f", value)
private fun shortDay(key: String): String = runCatching { LocalDate.parse(key).format(DateTimeFormatter.ofPattern("dd.MM")) }.getOrDefault(key)
private fun longDay(key: String): String = runCatching { LocalDate.parse(key).format(StatisticsDateFormat) }.getOrDefault(key)
private fun monthShort(key: String): String = runCatching {
    java.time.YearMonth.parse(key).format(DateTimeFormatter.ofPattern("LLL", StatisticsLocale))
}.getOrDefault(key)

/** Заголовок столбика: дата дня или месяц для графика «всё время». */
private fun barTitle(key: String): String =
    if (key.length == 7) {
        runCatching { java.time.YearMonth.parse(key).format(StatisticsMonthFormat) }.getOrDefault(key)
    } else {
        longDay(key)
    }

/** «сегодня» / «вчера» / короткая дата — для строки «последнее: …» в теме. */
@Composable
private fun lastActivityLabel(ts: Long): String {
    val today = LocalDate.now(ZoneId.systemDefault())
    val date = Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()).toLocalDate()
    return when (date) {
        today -> stringResource(R.string.stat_today)
        today.minusDays(1) -> stringResource(R.string.stat_yesterday)
        else -> date.format(StatisticsShortDateFormat)
    }
}
