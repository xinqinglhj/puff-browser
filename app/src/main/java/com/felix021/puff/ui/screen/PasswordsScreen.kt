package com.felix021.puff.ui.screen

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.felix021.puff.R
import com.felix021.puff.ui.BrowserController
import com.felix021.puff.ui.Screen

/** 已保存密码：按站点列出账号，可查看密码（Toast 显示）与删除 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun PasswordsScreen(controller: BrowserController) {
    val hosts = remember { controller.container.passwords.hosts() }
    var refresh by remember { mutableStateOf(0) }
    val entries = remember(refresh) {
        hosts.map { host -> host to controller.container.passwords.get(host) }
            .filter { it.second != null }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.passwords_title)) },
                navigationIcon = {
                    IconButton(onClick = { controller.screen.value = Screen.Browser }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                    }
                },
            )
        },
    ) { pad ->
        if (entries.isEmpty()) {
            Column(
                Modifier.fillMaxSize().padding(pad),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(stringResource(R.string.passwords_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(pad)) {
                items(entries, key = { it.first }) { (host, cred) ->
                    ListItem(
                        headlineContent = {
                            Text(host, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = {
                            Text(
                                stringResource(R.string.password_account, cred?.username.orEmpty().ifBlank { "—" }),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingContent = {
                            androidx.compose.foundation.layout.Row {
                                IconButton(onClick = {
                                    val p = controller.container.passwords.get(host)?.password ?: return@IconButton
                                    Toast.makeText(controller.activity, p, Toast.LENGTH_LONG).show()
                                }) {
                                    Icon(Icons.Filled.Visibility, contentDescription = stringResource(R.string.password_show))
                                }
                                IconButton(onClick = {
                                    controller.container.passwords.remove(host)
                                    refresh++
                                }) {
                                    Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.delete))
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}
