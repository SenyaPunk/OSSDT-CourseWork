// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.senyapunk.devsyncmessenger.BuildConfig
import ru.senyapunk.devsyncmessenger.domain.model.*
import ru.senyapunk.devsyncmessenger.presentation.*
import ru.senyapunk.devsyncmessenger.ui.components.*
import ru.senyapunk.devsyncmessenger.ui.screens.*
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

@Composable
internal fun WorkspaceHost(
    model: WorkspaceViewModel,
    messenger: MessengerViewModel?,
    channels: List<Channel>,
    baseUrl: String = BuildConfig.API_BASE_URL,
) {
    val state by model.state.collectAsStateWithLifecycle()
    val screen = state.screen ?: return
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    SaveDocumentAction(state.document, model::consumeDocument, model::notify)
    BackHandler { model.back() }
    val openMessage: (Message) -> Unit = { message ->
        if (!state.mutating) {
            if (screen == WorkspaceScreen.SEARCH) {
                focus.clearFocus()
                keyboard?.hide()
            }
            messenger?.openResult(message)
            model.close()
        }
    }
    val openChannel: (Channel) -> Unit = { channel ->
        if (!state.mutating) {
            messenger?.openChannel(channel)
            model.close()
        }
    }
    LaunchedEffect(state.pendingChannel, state.mutating) {
        if (!state.mutating)
            state.pendingChannel?.let { channel ->
                openChannel(channel)
                model.consumeChannel()
            }
    }
    key(screen) {
        Column(
            Modifier.fillMaxSize().background(Palette.Background).safeDrawingPadding().imePadding()
        ) {
            if (screen != WorkspaceScreen.WELCOME) {
                WorkspaceHeader(
                    screen.title,
                    back =
                        if (screen == WorkspaceScreen.VERIFY_EMAIL && state.accountMode) null
                        else model::back,
                    action = if (screen == WorkspaceScreen.PROFILE) "Edit" else null,
                    onAction = { model.open(WorkspaceScreen.EDIT_PROFILE) },
                )
            }
            if (state.loading || state.mutating)
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Cyan)
            state.error?.let { error ->
                Text(
                    error,
                    color = Palette.Muted,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                if (
                    screen !in
                        listOf(
                            WorkspaceScreen.CREATE_CHANNEL,
                            WorkspaceScreen.GITHUB_CONNECT,
                            WorkspaceScreen.GITHUB_WORKSPACE,
                        )
                )
                    TextButton(onClick = model::reload) { Text("Reload", color = Palette.Cyan) }
            }
            val body = Modifier.weight(1f)
            when (screen) {
                WorkspaceScreen.SEARCH -> SearchScreen(state, model, openMessage, body)
                WorkspaceScreen.INTEGRATIONS ->
                    IntegrationsScreen(state, channels, model, baseUrl, body)
                WorkspaceScreen.CHATS -> ChatsScreen(state, channels, model, openChannel, body)
                WorkspaceScreen.NOTIFICATIONS ->
                    NotificationsScreen(state, model, openMessage, body)
                WorkspaceScreen.MEMBERS -> MembersScreen(state, model, body)
                WorkspaceScreen.CREATE_CHANNEL -> CreateChannelScreen(state, model, body)
                WorkspaceScreen.GITHUB_CONNECT -> GitHubConnectScreen(state, model, body)
                WorkspaceScreen.GITHUB_WORKSPACE -> GitHubWorkspaceScreen(state, model, body)
                WorkspaceScreen.PROFILE,
                WorkspaceScreen.EDIT_PROFILE,
                WorkspaceScreen.SETTINGS,
                WorkspaceScreen.WORKSPACE_PICKER -> AccountScreen(screen, state, model, body)
                else -> AuthScreen(screen, state, model, body)
            }
        }
    }
    state.notice?.let { text ->
        AlertDialog(
            onDismissRequest = model::dismissNotice,
            containerColor = Palette.Card,
            title = { Text("DevSync", color = Palette.Text) },
            text = { Text(text, color = Palette.Text) },
            confirmButton = { TextButton(onClick = model::dismissNotice) { Text("OK") } },
        )
    }
    state.invite?.let { invite ->
        val context = LocalContext.current
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        var copied by remember(invite.code) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = model::dismissInvite,
            containerColor = Palette.Card,
            title = { Text("Invite code") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BodyText("Share this one-time code with a teammate. It expires in 24 hours.")
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(
                            invite.code,
                            color = Palette.Cyan,
                            fontSize = if (invite.code.length > 12) 14.sp else 28.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Row {
                        TextButton(
                            onClick = {
                                clipboard?.setPrimaryClip(
                                    ClipData.newPlainText("DevSync invite", invite.code)
                                )
                                copied = clipboard != null
                            }
                        ) {
                            Text(if (copied) "Copied" else "Copy code")
                        }
                        TextButton(
                            onClick = {
                                val send =
                                    Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_TEXT, invite.code)
                                    }
                                context.startActivity(
                                    Intent.createChooser(send, "Share invite code")
                                )
                            }
                        ) {
                            Text("Share")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = model::dismissInvite) { Text("Done") } },
        )
    }
}
