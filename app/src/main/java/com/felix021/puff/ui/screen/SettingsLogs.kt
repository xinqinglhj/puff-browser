package com.felix021.puff.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.felix021.puff.R
import com.felix021.puff.ui.BrowserController
import com.felix021.puff.ui.component.SingleChoiceDialog
import com.felix021.puff.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val RETENTION_OPTIONS = listOf(1, 3, 7, 14, 30)

/** 日志页：保留天数设置 + 清空/复制 + 最近的运行日志（新的在上） */
@Composable
internal fun LogsSettingsPage(controller: BrowserController, onBack: () -> Unit) {
    val context = LocalContext.current
    val settings by controller.container.settings.settings.collectAsState()
    var showRetention by remember { mutableStateOf(false) }
    var logs by remember { mutableStateOf<List<String>>(emptyList()) }
    // 写入日志会递增 revision：页面停留期间也能看到新记录
    val revision by AppLog.revision.collectAsState()
    LaunchedEffect(revision) {
        logs = withContext(Dispatchers.IO) { AppLog.read(600) }
    }

    val scroll = rememberScrollState()
    SubPageScaffold(stringResource(R.string.entry_logs), onBack) { pad ->
        SettingsJumpTarget(scroll, SubPage.Logs)
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(scroll)
                .settingsList(),
        ) {
            SettingItem(
                title = stringResource(R.string.logs_retention),
                entryId = "logs.retention",
                value = pluralStringResource(R.plurals.logs_days, settings.logRetentionDays, settings.logRetentionDays),
            ) { showRetention = true }
            SettingItem(
                title = stringResource(R.string.logs_clear),
                entryId = "logs.clear",
                value = "",
            ) {
                AppLog.clear()
                Toast.makeText(context, context.getString(R.string.logs_cleared), Toast.LENGTH_SHORT).show()
            }

            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.logs_retention_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    enabled = logs.isNotEmpty(),
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("puff-log", logs.joinToString("\n")))
                        Toast.makeText(context, context.getString(R.string.logs_copied), Toast.LENGTH_SHORT).show()
                    },
                ) { Text(stringResource(R.string.logs_copy)) }
            }
            if (logs.isEmpty()) {
                Text(
                    stringResource(R.string.logs_empty),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                SelectionContainer {
                    Text(
                        logs.joinToString("\n"),
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }

    if (showRetention) {
        SingleChoiceDialog(
            title = stringResource(R.string.logs_retention),
            options = RETENTION_OPTIONS,
            selected = settings.logRetentionDays,
            label = { pluralStringResource(R.plurals.logs_days, it, it) },
            onDismiss = { showRetention = false },
            onSelect = { days ->
                controller.container.settings.update { it.copy(logRetentionDays = days) }
                // 改小保留天数立即生效，不必等下次启动
                AppLog.cleanup(days)
                showRetention = false
            },
        )
    }
}
