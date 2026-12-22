// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import ru.senyapunk.devsyncmessenger.BuildConfig
import ru.senyapunk.devsyncmessenger.domain.model.Channel
import ru.senyapunk.devsyncmessenger.domain.model.Message
import ru.senyapunk.devsyncmessenger.presentation.Connection
import ru.senyapunk.devsyncmessenger.presentation.MessengerViewModel
import ru.senyapunk.devsyncmessenger.presentation.Screen
import ru.senyapunk.devsyncmessenger.presentation.WorkspaceScreen
import ru.senyapunk.devsyncmessenger.presentation.WorkspaceViewModel
import ru.senyapunk.devsyncmessenger.ui.components.AttachmentPickerSheet
import ru.senyapunk.devsyncmessenger.ui.components.BottomBar
import ru.senyapunk.devsyncmessenger.ui.components.Header
import ru.senyapunk.devsyncmessenger.ui.components.MainSection
import ru.senyapunk.devsyncmessenger.ui.components.SaveDocumentAction
import ru.senyapunk.devsyncmessenger.ui.components.rememberAttachmentPickers
import ru.senyapunk.devsyncmessenger.ui.components.rememberSectionMotion
import ru.senyapunk.devsyncmessenger.ui.components.swipeSections
import ru.senyapunk.devsyncmessenger.ui.screens.ChannelsScreen
import ru.senyapunk.devsyncmessenger.ui.screens.ConversationScreen
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DevSyncApp(
    viewModel: MessengerViewModel,
    workspace: WorkspaceViewModel? = null,
    baseUrl: String = BuildConfig.API_BASE_URL,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val workspaceState = workspace?.state?.collectAsStateWithLifecycle()?.value
    val isAdmin = workspaceState?.isAdmin == true
    var channelToDelete by
        remember(workspaceState?.scopeKey, isAdmin) { mutableStateOf<Channel?>(null) }
    var messageToDelete by
        remember(workspaceState?.scopeKey, isAdmin) { mutableStateOf<Message?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, lifecycle, workspaceState?.account, workspaceState?.screen) {
        if (
            workspaceState?.accountMode == true &&
                workspaceState.account != null &&
                workspaceState.screen == null
        ) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.observeUpdates() }
        }
    }
    LaunchedEffect(state.screen, workspaceState?.screen, workspaceState?.scopeKey) {
        if (state.screen == Screen.CHANNELS && workspaceState?.screen == null) {
            workspace?.refreshMembership()
        }
    }
    val memberChannel = workspaceState?.channelMembers?.channelId
    LaunchedEffect(state.screen, state.conversation.channelId, memberChannel) {
        if (
            memberChannel != null &&
                (state.screen != Screen.CHAT || memberChannel != state.conversation.channelId)
        ) {
            workspace?.closeChannelMembers()
        }
    }
    val savedFiles = remember { SnackbarHostState() }
    SaveDocumentAction(
        state.document,
        viewModel::consumeDocument,
        viewModel::notify,
        quickSave = true,
        onSaved = { savedFiles.showSnackbar(it) },
    )
    val section =
        when (workspaceState?.screen) {
            WorkspaceScreen.CHATS -> MainSection.CHATS
            WorkspaceScreen.SEARCH -> MainSection.SEARCH
            WorkspaceScreen.INTEGRATIONS -> MainSection.INTEGRATIONS
            null ->
                when (state.screen) {
                    Screen.CHANNELS -> MainSection.CHANNELS
                    Screen.CHAT -> MainSection.CONVERSATION
                    Screen.THREAD -> MainSection.THREADS
                }
            else -> null
        }
    val configuration = LocalConfiguration.current
    val hardwareKeyboard =
        configuration.keyboard == Configuration.KEYBOARD_QWERTY &&
            configuration.hardKeyboardHidden == Configuration.HARDKEYBOARDHIDDEN_NO
    var inputFocused by remember(section, state.conversation.key) { mutableStateOf(false) }
    val imeVisible = WindowInsets.isImeVisible
    val typing =
        workspaceState?.screen == null &&
            state.screen != Screen.CHANNELS &&
            (imeVisible || hardwareKeyboard && inputFocused)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val pickers = rememberAttachmentPickers(viewModel::attach, viewModel::notify)
    var attachmentMenu by remember(section, state.conversation.key) { mutableStateOf(false) }
    val mainChatScroll = key(state.conversation.channelId) { rememberLazyListState() }
    val canNavigate = workspaceState?.mutating != true && !state.sending && !state.moderating
    val canSwipe =
        workspace != null &&
            canNavigate &&
            memberChannel == null &&
            !imeVisible &&
            !typing &&
            !attachmentMenu &&
            !pickers.preparing
    val hasChat = state.lastOpenedChannel != null
    val hasThreads = state.screen == Screen.THREAD || state.messages.any { it.replies > 0 }
    val openChannel =
        state.conversation.channelId.takeIf {
            workspaceState?.screen == null && state.screen == Screen.CHAT
        }
    val motion = rememberSectionMotion(section, openChannel)
    fun navigateSection(destination: MainSection) {
        if (!canNavigate || destination == section) return
        if (section == MainSection.SEARCH) {
            focus.clearFocus()
            keyboard?.hide()
        }
        when (destination) {
            MainSection.CHANNELS -> {
                viewModel.showChannels()
                workspace?.close()
            }
            MainSection.CHATS -> workspace?.open(WorkspaceScreen.CHATS)
            MainSection.CONVERSATION -> {
                if (viewModel.resumeLastChat()) workspace?.close()
            }
            MainSection.SEARCH -> workspace?.open(WorkspaceScreen.SEARCH)
            MainSection.THREADS -> {
                if (state.screen != Screen.THREAD) viewModel.showThreads()
                workspace?.close()
            }
            MainSection.INTEGRATIONS -> workspace?.open(WorkspaceScreen.INTEGRATIONS)
        }
    }
    Column(
        Modifier.fillMaxSize().background(Palette.Background).safeDrawingPadding().imePadding()
    ) {
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            Box(
                Modifier.fillMaxSize()
                    .swipeSections(
                        section.takeIf { canSwipe },
                        hasChat,
                        hasThreads,
                        motion,
                        ::navigateSection,
                    )
            ) screenContent@{
                if (workspace != null && workspaceState?.screen != null) {
                    WorkspaceHost(workspace, viewModel, state.channels, baseUrl = baseUrl)
                    return@screenContent
                }
                BackHandler(state.screen != Screen.CHANNELS) { viewModel.back() }
                key(state.screen, state.conversation.key) {
                    if (attachmentMenu) {
                        AttachmentPickerSheet(
                            dismiss = { attachmentMenu = false },
                            photos = {
                                attachmentMenu = false
                                pickers.photos()
                            },
                            files = {
                                attachmentMenu = false
                                pickers.files()
                            },
                        )
                    }
                    Column(Modifier.fillMaxSize().background(Palette.Background)) {
                        Header(
                            screen = state.screen,
                            online = state.connection == Connection.ONLINE,
                            channels = viewModel::showChannels,
                            back = viewModel::back,
                            search = {
                                if (!state.sending) workspace?.open(WorkspaceScreen.SEARCH)
                            },
                            profile = {
                                if (!state.sending) workspace?.open(WorkspaceScreen.PROFILE)
                            },
                            profileInitial =
                                workspaceState
                                    ?.account
                                    ?.user
                                    ?.name
                                    ?.trim()
                                    ?.firstOrNull()
                                    ?.uppercase() ?: "A",
                            profilePhoto = workspaceState?.account?.user?.avatar,
                        )
                        if (state.loading || state.moderating)
                            LinearProgressIndicator(
                                Modifier.fillMaxWidth().height(2.dp),
                                color = Palette.Cyan,
                            )
                        if (!state.loading && state.connection != Connection.ONLINE) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(enabled = !state.sending) { viewModel.refresh() }
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    if (state.connection == Connection.DEMO)
                                        "Demo · server unavailable"
                                    else "Offline · last loaded history",
                                    color = Palette.Muted,
                                    fontSize = 10.sp,
                                )
                                Text("Reconnect", color = Palette.Cyan, fontSize = 10.sp)
                            }
                        }
                        when (state.screen) {
                            Screen.CHANNELS ->
                                ChannelsScreen(
                                    Modifier.weight(1f),
                                    state.channels,
                                    viewModel::openChannel,
                                    workspace = {
                                        workspace?.open(WorkspaceScreen.WORKSPACE_PICKER)
                                    },
                                    chats = { workspace?.open(WorkspaceScreen.CHATS) },
                                    members = { workspace?.openMembers() },
                                    create =
                                        if (workspaceState?.isAdmin == true) {
                                            { workspace?.open(WorkspaceScreen.CREATE_CHANNEL) }
                                        } else null,
                                    workspaceName =
                                        workspaceState?.account?.workspace?.name
                                            ?: "DevSync Engineering",
                                    setPinned = if (isAdmin) viewModel::setChannelPinned else null,
                                    delete = if (isAdmin) ({ channelToDelete = it }) else null,
                                    moderationEnabled = !state.moderating && !state.sending,
                                )
                            Screen.CHAT,
                            Screen.THREAD ->
                                ConversationScreen(
                                    state = state,
                                    modifier = Modifier.weight(1f),
                                    onThread = viewModel::openThread,
                                    onDraftChange = viewModel::updateDraft,
                                    onInputFocus = { inputFocused = it },
                                    onToggleCode = viewModel::toggleCode,
                                    onAttach = {
                                        if (!state.sending && !pickers.preparing) {
                                            focus.clearFocus()
                                            attachmentMenu = true
                                        }
                                    },
                                    preparingAttachment = pickers.preparing,
                                    typing = typing,
                                    channelScroll = mainChatScroll,
                                    onSend = viewModel::send,
                                    compact = workspaceState?.preferences?.compact ?: false,
                                    onDownload = viewModel::download,
                                    loadPreview = viewModel::loadAttachmentPreview,
                                    onRemoveAttachment = viewModel::removeAttachment,
                                    onRetry = viewModel::retryPending,
                                    onDiscard = viewModel::discardPending,
                                    workspaceRole = workspaceState?.account?.workspace?.role,
                                    channelMembers = workspaceState?.channelMembers,
                                    onDismissMembers = { workspace?.closeChannelMembers() },
                                    onMemberRoleChange = { id, role ->
                                        workspace?.setRole(id, role)
                                    },
                                    membersBusy = workspaceState?.mutating == true,
                                    currentUserId = workspaceState?.account?.user?.id,
                                    onDeleteMessage =
                                        if (isAdmin) ({ messageToDelete = it }) else null,
                                    onMembers =
                                        if (workspaceState?.account?.user?.verified == true) {
                                            { channelId ->
                                                if (!state.sending)
                                                    workspace?.openChannelMembers(channelId)
                                            }
                                        } else null,
                                )
                        }
                        SnackbarHost(savedFiles)
                    }
                }
            }
        }
        if (section != null) {
            val selectedTab =
                when (section) {
                    MainSection.SEARCH -> "Search"
                    MainSection.THREADS -> "Threads"
                    MainSection.INTEGRATIONS -> "Integrations"
                    else -> "Channels"
                }
            AnimatedVisibility(
                visible = !typing,
                enter =
                    expandVertically(tween(190), expandFrom = Alignment.Bottom) +
                        fadeIn(tween(155)),
                exit =
                    shrinkVertically(tween(130), shrinkTowards = Alignment.Bottom) +
                        fadeOut(tween(95)),
            ) {
                BottomBar(selectedTab) { item ->
                    when (item) {
                        "Channels" -> navigateSection(MainSection.CHANNELS)
                        "Threads" -> navigateSection(MainSection.THREADS)
                        "Search" -> navigateSection(MainSection.SEARCH)
                        "Integrations" -> navigateSection(MainSection.INTEGRATIONS)
                    }
                }
            }
        }
    }
    if (workspaceState?.screen == null) {
        channelToDelete?.let { channel ->
            DeleteConfirmation(
                title = "Delete #${channel.name}?",
                details = "This permanently removes the channel, its messages, threads and files.",
                dismiss = { channelToDelete = null },
            ) {
                viewModel.deleteChannel(channel)
            }
        }
        messageToDelete?.let { message ->
            DeleteConfirmation(
                title = "Delete message?",
                details =
                    if (message.parentId == null)
                        "This permanently removes the message and any replies."
                    else "This permanently removes the reply.",
                dismiss = { messageToDelete = null },
            ) {
                viewModel.deleteMessage(message)
            }
        }
        state.notice?.let { notice ->
            AlertDialog(
                onDismissRequest = viewModel::dismissNotice,
                containerColor = Palette.Card,
                title = { Text("DevSync") },
                text = { Text(notice) },
                confirmButton = { TextButton(onClick = viewModel::dismissNotice) { Text("OK") } },
            )
        }
    }
}

@Composable
private fun DeleteConfirmation(
    title: String,
    details: String,
    dismiss: () -> Unit,
    confirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = dismiss,
        containerColor = Palette.Card,
        title = { Text(title) },
        text = { Text(details) },
        confirmButton = {
            TextButton(
                onClick = {
                    dismiss()
                    confirm()
                }
            ) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}
