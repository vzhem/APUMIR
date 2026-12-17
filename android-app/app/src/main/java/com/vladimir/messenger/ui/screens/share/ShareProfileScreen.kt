package com.vladimir.messenger.ui.screens.share

import com.vladimir.messenger.ui.components.ApuBackButton

import com.vladimir.messenger.ui.components.ApuPremiumSpinner
import androidx.compose.ui.res.stringResource
import com.vladimir.messenger.R
import com.vladimir.messenger.ui.components.ApuSettingsCard
import com.vladimir.messenger.ui.components.ApuSettingsHeader

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.vladimir.messenger.ui.components.ProfileScreenBackground
import com.vladimir.messenger.ui.components.MyAvatar
import com.vladimir.messenger.util.QrCodeGenerator
import androidx.compose.foundation.Image
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.vladimir.messenger.ui.components.ApuBubbleAccentColor
import com.vladimir.messenger.ui.components.ApuPremiumContentButton
import com.vladimir.messenger.ui.components.DiagnosticsActionStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareProfileScreen(
    onBackClick: () -> Unit,
    viewModel: ShareProfileViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    val copyProfileLink: (String) -> Unit = { link ->
        clipboardManager.setText(AnnotatedString(link))
        copied = true
        android.widget.Toast.makeText(
            context,
            context.getString(R.string.toast_link_copied),
            android.widget.Toast.LENGTH_SHORT,
        ).show()
    }

    // Подложка на весь экран, в том числе под верхней панелью.
    Box(modifier = Modifier.fillMaxSize()) {
        ProfileScreenBackground()
        Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        topBar = {
            TopAppBar(
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = androidx.compose.ui.graphics.Color.Transparent,
                    // Прокрутка НЕ должна красить панель: под ней обои APU.
                    scrolledContainerColor = androidx.compose.ui.graphics.Color.Transparent,
                ),
                title = { ApuSettingsHeader(stringResource(R.string.settings_share_profile)) },
                navigationIcon = { ApuBackButton(onClick = onBackClick) }
            )
        }
    ) { padding ->
        if (uiState.isLoading) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                ApuPremiumSpinner()
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(8.dp))

            ApuSettingsCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
            // QR-код профиля сразу на экране: наводишь камеру друга — и контакт добавлен,
            // без передачи ссылок вручную.
            // В коде только https (OfficialSite): у друга без APU камера откроет
            // страницу со скачиванием, а не неоткрываемую схему apu://.
            val qrBitmap = remember(uiState.qrLink) {
                QrCodeGenerator.generateQrCode(uiState.qrLink.ifBlank { uiState.shareLink })
            }
            if (qrBitmap != null) {
                Image(
                    bitmap = qrBitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.settings_qr_desc),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .size(208.dp)
                        .background(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(16.dp),
                        )
                        .padding(8.dp),
                )
            }

            // Свой аватар: картинка из галереи либо инициалы.
            MyAvatar(displayName = uiState.displayName, modifier = Modifier.size(96.dp), size = 96, playVideo = true)

            Text(
                text = uiState.displayName,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )

            val myCallsign = remember(uiState.nodeId) {
                com.vladimir.messenger.util.ProfileCallsign.of(uiState.nodeId)
            }
            if (!myCallsign.isNullOrBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(ApuBubbleAccentColor.copy(alpha = 0.10f))
                        .clickable {
                            clipboardManager.setText(AnnotatedString(myCallsign))
                            android.widget.Toast.makeText(
                                context,
                                context.getString(R.string.dpb_callsign_copied, myCallsign),
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        }
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                ) {
                    Text(
                        text = stringResource(R.string.dpb_callsign_value_tpl, myCallsign),
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace),
                        fontWeight = FontWeight.Bold,
                        color = ApuBubbleAccentColor,
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = stringResource(R.string.action_copy),
                        tint = ApuBubbleAccentColor,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            Text(
                text = stringResource(R.string.sp_send_link_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

                }
            }

            Spacer(Modifier.height(16.dp))

            ApuSettingsCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        stringResource(R.string.sp_link_recommended),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SelectionContainer {
                        Text(
                            text = uiState.shareLink,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.primary,
                                textDecoration = TextDecoration.Underline,
                            ),
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { copyProfileLink(uiState.shareLink) },
                        )
                    }

                    Spacer(Modifier.height(8.dp))

                    Text(
                        if (uiState.alternativeLink.contains("/s/")) {
                            stringResource(R.string.sp_short_link)
                        } else {
                            stringResource(R.string.sp_extra_link)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SelectionContainer {
                        Text(
                            text = uiState.alternativeLink,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = MaterialTheme.colorScheme.primary,
                                textDecoration = TextDecoration.Underline,
                            ),
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { copyProfileLink(uiState.alternativeLink) },
                        )
                    }

                    Spacer(Modifier.height(8.dp))

                    Text(
                        stringResource(R.string.sp_not_installed),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    SelectionContainer {
                        Text(
                            text = uiState.installLink,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = MaterialTheme.colorScheme.primary,
                                textDecoration = TextDecoration.Underline,
                            ),
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { copyProfileLink(uiState.installLink) },
                        )
                    }

                    Text(
                        text = stringResource(R.string.sp_link_interaction_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ApuPremiumContentButton(
                    onClick = { copyProfileLink(uiState.shareLink) },
                    style = DiagnosticsActionStyle.PRIMARY,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (copied) stringResource(R.string.sp_copied_excl) else stringResource(R.string.share_copy_btn))
                }

                ApuPremiumContentButton(
                    onClick = {
                        val codePart = com.vladimir.messenger.util.ProfileCallsign.of(uiState.nodeId)
                            ?.let { "\n" + context.getString(R.string.dpb_callsign_value_tpl, it) + "\n" }
                            .orEmpty()
                        val shareText = """
                            Добавь меня в APU.$codePart

                            Если приложение уже установлено, открой ссылку:
                            ${uiState.shareLink}

                            Или эта ссылка:
                            ${uiState.alternativeLink}

                            Если APU не установлен, скачай APK здесь:
                            ${uiState.installLink}
                        """.trimIndent()
                        val sendIntent = Intent().apply {
                            action = Intent.ACTION_SEND
                            putExtra(Intent.EXTRA_TEXT, shareText)
                            type = "text/plain"
                        }
                        val shareIntent = Intent.createChooser(sendIntent, null)
                        context.startActivity(shareIntent)
                    },
                    style = DiagnosticsActionStyle.PRIMARY,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.Share, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.admin_share))
                }
            }

            ApuPremiumContentButton(
                onClick = { copyProfileLink(uiState.alternativeLink) },
                style = DiagnosticsActionStyle.QUIET,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (uiState.alternativeLink.contains("/s/")) stringResource(R.string.sp_copy_short)
                    else stringResource(R.string.sp_copy_tg)
                )
            }

            Spacer(Modifier.height(16.dp))

            Text(
                stringResource(R.string.sp_when_opened_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    }
}
