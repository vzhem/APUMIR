package com.vladimir.messenger.ui.navigation

import androidx.compose.foundation.layout.Column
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
}
