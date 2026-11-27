package com.vladimir.messenger.ui.screens.feedback

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vladimir.messenger.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FeedbackScreenInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun screenShowsRecipientAndEnablesDraftAfterComment() {
        compose.setContent { FeedbackScreen(onBackClick = {}) }
        compose.onNodeWithText(context.getString(R.string.feedback_to, "1985vzhem@gmail.com"))
            .assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.feedback_add_shots)).performScrollTo().assertIsDisplayed()
        val send = compose.onNodeWithText(context.getString(R.string.feedback_send))
        send.performScrollTo().assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput("Feedback")
        send.performScrollTo().assertIsEnabled()
    }
}
