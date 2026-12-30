package com.vladimir.messenger.ui.navigation

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vladimir.messenger.R
import com.vladimir.messenger.data.update.ApkSeeder
import com.vladimir.messenger.data.update.ApkUpdate
import com.vladimir.messenger.ui.components.ApuSettingsDialog
import com.vladimir.messenger.ui.components.ApuTextAction
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.launch

/**
 * Второе объявление обновления (задача 69) — как в современных мессенджерах:
 * объявление пришло, человек нажал «Скачать», файл скачался — и здесь же, в
 * приложении, появляется окно «можно обновить» с кнопкой «Обновить».
 *
 * Живёт над NavHost (как PetCompanionOverlay), чтобы виден был на любом
 * экране, а не только в «Настройках → Обновления». Кнопка «Позже» прячет
 * окно до следующей версии; отметка хранится локально. Установку ведём тем
 * же путём, что карточка в обновлениях (ApkSeeder.installReady), включая
 * увод на разрешение «неизвестные приложения», если его ещё нет.
 */
@Composable
internal fun UpdateReadyPrompt() {
    val context = LocalContext.current
    val seeder = remember(context) {
        runCatching {
            EntryPointAccessors.fromApplication(
                context.applicationContext,
                com.vladimir.messenger.MainActivityEntryPoint::class.java,
            ).apkSeeder()
        }.getOrNull()
    } ?: return
    val ready by seeder.ready.collectAsStateWithLifecycle()
    val current = remember(context) {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
            .getOrNull().orEmpty()
    }
    var dismissed by remember(context) {
        mutableStateOf(
            context.getSharedPreferences("apu_update_prompt", Context.MODE_PRIVATE)
                .getString("dismissed_version", "").orEmpty(),
        )
    }
    val scope = rememberCoroutineScope()
    var installing by remember { mutableStateOf(false) }
    val target = ready?.takeIf {
        ApkUpdate.normalize(it.version) != ApkUpdate.normalize(current) &&
            ApkUpdate.normalize(it.version) != ApkUpdate.normalize(dismissed)
    } ?: return

    fun dismissLater() {
        context.getSharedPreferences("apu_update_prompt", Context.MODE_PRIVATE)
            .edit().putString("dismissed_version", target.version).apply()
        dismissed = target.version
    }

    ApuSettingsDialog(
        onDismissRequest = { dismissLater() },
        title = { Text(stringResource(R.string.upd_ready_title)) },
        text = {
            Text(stringResource(R.string.upd_ready_body_tpl, target.version))
        },
        confirmButton = {
            ApuTextAction(
                label = stringResource(R.string.upd_ready_install),
                onClick = {
                    if (installing) return@ApuTextAction
                    installing = true
                    if (seeder.installPermissionMissing()) {
                        runCatching {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    Uri.parse("package:" + context.packageName),
                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            )
                        }
                        Toast.makeText(context, ApkSeeder.INSTALL_PERMISSION_HINT, Toast.LENGTH_SHORT).show()
                        installing = false
                    } else {
                        scope.launch {
                            val result = runCatching { seeder.installReady() }
                                .getOrElse { context.getString(R.string.st_install_failed, it.message) }
                            if (result.isNotBlank()) {
                                Toast.makeText(context, result, Toast.LENGTH_SHORT).show()
                            }
                            installing = false
                        }
                    }
                },
            )
        },
        dismissButton = {
            ApuTextAction(label = stringResource(R.string.upd_later), onClick = { dismissLater() })
        },
    )
}
