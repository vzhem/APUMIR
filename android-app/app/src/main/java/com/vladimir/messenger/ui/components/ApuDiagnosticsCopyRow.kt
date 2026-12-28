package com.vladimir.messenger.ui.components

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.vladimir.messenger.R
import com.vladimir.messenger.data.diagnostics.DiagnosticsReport

/**
 * Быстрое копирование частей диа-отчёта (задача 47, жалоба владельца:
 * выделять текст в консоли неудобно — бегунок прокрутки сбивает выделение).
 * Три кнопки копируют не весь отчёт, а только ошибки logcat (E/F), раздел
 * «[журнал]» или раздел «[лог процесса]» — то, что обычно нужно прислать
 * разработчику. Полное копирование осталось на главной кнопке «Копировать».
 */
@Composable
fun ApuDiagnosticsCopyRow(report: String) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val copiedText = stringResource(R.string.settings_logs_copied)
    val emptyText = stringResource(R.string.diag_variant_empty)

    fun copyVariant(text: String) {
        if (text.isBlank()) {
            Toast.makeText(context, emptyText, Toast.LENGTH_SHORT).show()
        } else {
            clipboard.setText(AnnotatedString(text))
            Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
        }
    }

    // Столбиком на всю ширину: втроём в ряд подписи «Только …» обрезались (v652, жалоба владельца).
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ApuPremiumChip(
            label = stringResource(R.string.diag_copy_errors),
            selected = false,
            modifier = Modifier.fillMaxWidth(),
            onClick = { copyVariant(diagReportErrors(report)) },
        )
        ApuPremiumChip(
            label = stringResource(R.string.diag_copy_journal),
            selected = false,
            modifier = Modifier.fillMaxWidth(),
            onClick = { copyVariant(diagReportSection(report, DiagnosticsReport.SECTION_JOURNAL)) },
        )
        ApuPremiumChip(
            label = stringResource(R.string.diag_copy_logcat),
            selected = false,
            modifier = Modifier.fillMaxWidth(),
            onClick = { copyVariant(diagReportSection(report, DiagnosticsReport.SECTION_LOGCAT)) },
        )
    }
}

/** Раздел отчёта по заголовку вида «[журнал] …» — до следующего заголовка раздела. */
internal fun diagReportSection(report: String, header: String): String {
    val start = report.indexOf(header)
    if (start < 0) return ""
    val end = report.indexOf("\n[", start + header.length)
    return report.substring(start, if (end < 0) report.length else end).trim()
}

private val DiagLogcatErrorLine = Regex("""^\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}\s+\d+\s+\d+\s+[EF]\s""")

/** Строки logcat уровней E/F из всего отчёта; пусто — ошибок в выборке нет. */
internal fun diagReportErrors(report: String): String =
    report.lineSequence()
        .filter { DiagLogcatErrorLine.containsMatchIn(it) }
        .joinToString("\n")
