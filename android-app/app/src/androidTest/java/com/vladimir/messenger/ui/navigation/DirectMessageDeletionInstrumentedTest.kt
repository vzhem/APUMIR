package com.vladimir.messenger.ui.navigation

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.screens.chat.DirectMessageDeletionActions
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DirectMessageDeletionInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun incomingCanOnlyBeDeletedLocally() {
        var local = 0
        var all = 0
        compose.setContent { Column { DirectMessageDeletionActions(false, { local++ }, { all++ }) } }
        compose.onNodeWithText(context.getString(R.string.chat_delete_for_me)).assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.chat_delete_for_all)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, local); assertEquals(0, all) }
    }

    @Test fun outgoingStillOffersBothDeletionChoices() {
        var local = 0
        var all = 0
        compose.setContent { Column { DirectMessageDeletionActions(true, { local++ }, { all++ }) } }
        compose.onNodeWithText(context.getString(R.string.chat_delete_for_me)).assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.chat_delete_for_all)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, local); assertEquals(1, all) }
    }
}
