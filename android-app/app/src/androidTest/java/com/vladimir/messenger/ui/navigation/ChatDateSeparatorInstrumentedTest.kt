package com.vladimir.messenger.ui.navigation

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.ui.components.ChatDateEntry
import com.vladimir.messenger.ui.components.ChatFeedWithStickyDate
import kotlinx.coroutines.launch
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.content.Context
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ChatDateSeparator
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatDateSeparatorInstrumentedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun headersAppearOncePerDayIncludingTodayYesterdayAndOlderDates() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val now = Calendar.getInstance().apply { set(2026, Calendar.MARCH, 20, 12, 0, 0); set(Calendar.MILLISECOND, 0) }
        val yesterday = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }.timeInMillis
        val older = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -2) }.timeInMillis
        val olderLabel = SimpleDateFormat("d MMMM yyyy", androidx.core.os.ConfigurationCompat.getLocales(context.resources.configuration)[0] ?: Locale.getDefault()).format(Date(older))
        compose.setContent {
            Column {
                ChatDateSeparator(older, null, now.timeInMillis)
                ChatDateSeparator(yesterday, older, now.timeInMillis)
                ChatDateSeparator(now.timeInMillis, yesterday, now.timeInMillis)
                ChatDateSeparator(now.timeInMillis, now.timeInMillis, now.timeInMillis)
            }
        }
        compose.onNodeWithText(olderLabel).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.msg_yesterday)).assertIsDisplayed()
        compose.onAllNodesWithText(context.getString(R.string.msg_today)).assertCountEquals(1)
    }
    @Test fun dateStaysVisibleAsTheFeedScrollsAcrossDays() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val now = Calendar.getInstance().apply { set(2026, Calendar.MARCH, 20, 12, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        val yesterday = Calendar.getInstance().apply { timeInMillis = now; add(Calendar.DAY_OF_YEAR, -1) }.timeInMillis
        val entries = (0..5).map { ChatDateEntry("row-$it", if (it < 3) yesterday else now) }
        lateinit var scroll: (Int) -> Unit
        compose.setContent {
            val state = rememberLazyListState()
            val scope = rememberCoroutineScope()
            scroll = { index -> scope.launch { state.scrollToItem(index) } }
            ChatFeedWithStickyDate(Modifier.height(180.dp).fillMaxWidth(), state, entries, now) {
                LazyColumn(state = state, modifier = Modifier.fillMaxSize()) {
                    item(key = "more-comments") { Text("Load more") }
                    itemsIndexed(entries, key = { _, row -> row.key }) { index, row ->
                        Column {
                            ChatDateSeparator(row.timestamp, entries.getOrNull(index - 1)?.timestamp, now)
                            Text("Message $index", Modifier.height(100.dp))
                        }
                    }
                }
            }
        }
        compose.runOnIdle { scroll(2) }
        compose.onNodeWithText(context.getString(R.string.msg_yesterday)).assertIsDisplayed()
        compose.runOnIdle { scroll(5) }
        compose.onNodeWithText(context.getString(R.string.msg_today)).assertIsDisplayed()
        compose.runOnIdle { scroll(2) }
        compose.onNodeWithText(context.getString(R.string.msg_yesterday)).assertIsDisplayed()
    }
}
