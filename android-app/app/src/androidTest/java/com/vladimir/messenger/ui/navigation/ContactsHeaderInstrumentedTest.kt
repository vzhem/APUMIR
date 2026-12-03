package com.vladimir.messenger.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.screens.contacts.ContactSortOrder
import com.vladimir.messenger.ui.screens.contacts.ContactsHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ContactsHeaderInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)

    @Test fun headerActionsAreAccessibleAndWorkOnBothWallpapers() {
        val dark = mutableStateOf(false)
        val order = mutableStateOf(ContactSortOrder.LAST_ACTIVITY)
        var back = 0
        var invite = 0
        var add = 0
        compose.setContent {
            MaterialTheme(colorScheme = if (dark.value) darkColorScheme() else lightColorScheme()) {
                Box(Modifier.fillMaxWidth().background(if (dark.value) Color.Black else Color.White)) {
                    ContactsHeader(order.value, { back++ }, { order.value = it }, { invite++ }, { add++ })
                }
            }
        }
        for (night in listOf(false, true)) {
            compose.runOnIdle { dark.value = night }
            val title = compose.onNodeWithText(text(R.string.contacts_title)).assertIsDisplayed()
            val sortDescription = context.getString(R.string.contacts_sort_desc, text(order.value.titleRes))
            val descriptions = listOf(text(R.string.action_back), sortDescription,
                text(R.string.contacts_invite_friend), text(R.string.chat_add_contact))
            val buttons = descriptions.map { compose.onNodeWithContentDescription(it) }
            buttons.forEach { it.assertIsDisplayed().assertHasClickAction()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp) }
            assertTrue(title.fetchSemanticsNode().boundsInRoot.right <= buttons[1].fetchSemanticsNode().boundsInRoot.left)
        }
        compose.onNodeWithContentDescription(text(R.string.action_back)).performClick()
        compose.onNodeWithContentDescription(text(R.string.contacts_invite_friend)).performClick()
        compose.onNodeWithContentDescription(text(R.string.chat_add_contact)).performClick()
        compose.onNodeWithContentDescription(context.getString(R.string.contacts_sort_desc, text(order.value.titleRes))).performClick()
        compose.onNodeWithText(text(ContactSortOrder.ALPHABETICAL.titleRes)).performClick()
        compose.runOnIdle {
            assertEquals(1, back); assertEquals(1, invite); assertEquals(1, add)
            assertEquals(ContactSortOrder.ALPHABETICAL, order.value)
        }
    }
    @Test fun vipFilterCanBeToggledIndependentlyOfSort() {
        val order = mutableStateOf(ContactSortOrder.LAST_ACTIVITY)
        val vip = mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                ContactsHeader(order.value, {}, { order.value = it }, {}, {},
                    vipOnly = vip.value, onVipFilterChange = { vip.value = it })
            }
        }
        fun open() = compose.onNodeWithContentDescription(
            context.getString(R.string.contacts_sort_desc, text(order.value.titleRes))).performClick()
        open()
        compose.onNodeWithText(text(R.string.contacts_vip_only)).assertIsOff().performClick()
        compose.runOnIdle { assertTrue(vip.value); assertEquals(ContactSortOrder.LAST_ACTIVITY, order.value) }
        open()
        compose.onNodeWithText(text(R.string.contacts_vip_only)).assertIsOn().performClick()
        compose.runOnIdle { assertTrue(!vip.value) }
    }

}
