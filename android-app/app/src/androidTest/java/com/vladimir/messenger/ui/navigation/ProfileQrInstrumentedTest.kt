package com.vladimir.messenger.ui.navigation

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.screens.settings.ProfileQrDialog
import com.vladimir.messenger.util.ApuLink
import com.vladimir.messenger.util.InviteLinkParser
import com.vladimir.messenger.util.OfficialSite
import com.vladimir.messenger.util.ProfileQrLink
import com.vladimir.messenger.util.QrCodeGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProfileQrInstrumentedTest {
    @get:Rule val compose = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun profileQrIsCameraReadableAndRestoresContact() {
        val id = "pk_" + "12".repeat(16)
        val invite = ApuLink.build(id, "test_user")!!
        val link = ProfileQrLink.fromInvite(invite)!!
        val bitmap = QrCodeGenerator.generateQrCode(link)!!
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val decoded = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(bitmap.width, bitmap.height, pixels)))).text
        assertTrue(decoded.startsWith("https://"))
        assertEquals(id, InviteLinkParser.parse(OfficialSite.contactFromQr(decoded))?.nodeId)
        assertEquals("test_user", InviteLinkParser.parse(OfficialSite.contactFromQr(decoded))?.username)
        compose.setContent { MaterialTheme { ProfileQrDialog(invite) {} } }
        compose.onNodeWithContentDescription(context.getString(R.string.settings_qr_desc)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.profile_qr_install_hint)).assertIsDisplayed()
    }

    @Test fun unavailableIdentityDoesNotShowMisleadingQr() {
        compose.setContent { MaterialTheme { ProfileQrDialog("") {} } }
        compose.onNodeWithText(context.getString(R.string.profile_qr_unavailable)).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.settings_qr_desc)).assertDoesNotExist()
    }
}
