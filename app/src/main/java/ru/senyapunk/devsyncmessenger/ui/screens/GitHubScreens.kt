// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import ru.senyapunk.devsyncmessenger.domain.normalizeInviteCode
import ru.senyapunk.devsyncmessenger.presentation.WorkspaceState
import ru.senyapunk.devsyncmessenger.presentation.WorkspaceViewModel
import ru.senyapunk.devsyncmessenger.ui.components.BodyText
import ru.senyapunk.devsyncmessenger.ui.components.DesignField
import ru.senyapunk.devsyncmessenger.ui.components.PageBody
import ru.senyapunk.devsyncmessenger.ui.components.PrimaryButton
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

@Composable
internal fun GitHubConnectScreen(
    state: WorkspaceState,
    model: WorkspaceViewModel,
    modifier: Modifier,
) {
    val challenge = state.gitHubChallenge
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val clipboard = LocalContext.current.getSystemService(ClipboardManager::class.java)
    val openLink = rememberGitHubLink(model)
    var copied by remember(challenge) { mutableStateOf(false) }
    LaunchedEffect(challenge, state.error, state.mutating, lifecycle) {
        if (challenge != null && state.error == null && !state.mutating)
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { model.pollGitHub(challenge) }
    }
    PageBody(modifier) {
        Spacer(Modifier.height(12.dp))
        if (challenge == null) {
            if (state.mutating) BodyText("Requesting a sign-in code…")
            else PrimaryButton("Start again", model::startGitHub, cyan = true)
        } else {
            BodyText("Copy the code, enter it on GitHub, then return to DevSync.")
            Spacer(Modifier.height(20.dp))
            Column(
                Modifier.fillMaxWidth()
                    .background(Palette.Card, RoundedCornerShape(14.dp))
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    challenge.userCode,
                    color = Palette.Text,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 28.sp,
                    letterSpacing = 3.sp,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(
                    onClick = {
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("GitHub verification code", challenge.userCode)
                        )
                        copied = clipboard != null
                    }
                ) {
                    Text(if (copied) "Code copied" else "Copy code")
                }
            }
            Spacer(Modifier.height(16.dp))
            PrimaryButton("Open GitHub", { openLink(challenge.verificationUri) }, cyan = true)
            Spacer(Modifier.height(12.dp))
            if (state.error == null) BodyText("Waiting for GitHub to confirm sign-in…")
            else TextButton(onClick = model::resumeGitHubPolling) { Text("Check again") }
        }
    }
}

@Composable
internal fun GitHubWorkspaceScreen(
    state: WorkspaceState,
    model: WorkspaceViewModel,
    modifier: Modifier,
) {
    val authorization = state.gitHubAuthorization ?: return
    val repositories = state.gitHubRepositories.orEmpty()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var showInvite by rememberSaveable { mutableStateOf(false) }
    var invite by remember { mutableStateOf("") }
    val canCreate = !state.mutating && repositories.any { it.id == selected }
    val openLink = rememberGitHubLink(model)
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f).selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(top = 10.dp, bottom = 12.dp),
        ) {
            item {
                BodyText("Signed in to GitHub as @${authorization.login}")
                if (authorization.hasWorkspaces) {
                    TextButton(onClick = { model.completeGitHub() }, enabled = !state.mutating) {
                        Text("Open my workspaces")
                    }
                }
                TextButton(onClick = { showInvite = true }, enabled = !state.mutating) {
                    Text("Join with invite")
                }
                HorizontalDivider(
                    color = Palette.Card,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                Text(
                    "Choose a repository",
                    color = Palette.Text,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (state.gitHubRepositories == null && state.mutating)
                    BodyText("Loading repositories…")
                if (state.gitHubRepositories?.isEmpty() == true)
                    BodyText("Add DevSync to a repository on GitHub, then refresh this list.")
                if (repositories.size > 8)
                    DesignField(
                        "Filter repositories",
                        search,
                        { search = it },
                        "owner/repository",
                        maxLength = 160,
                    )
            }
            items(
                repositories.filter { it.fullName.contains(search.trim(), ignoreCase = true) },
                key = { it.id },
            ) { repository ->
                val active = selected == repository.id
                Row(
                    Modifier.fillMaxWidth()
                        .background(Palette.Card, RoundedCornerShape(14.dp))
                        .selectable(
                            active,
                            enabled = !state.mutating,
                            role = Role.RadioButton,
                            onClick = { selected = repository.id },
                        )
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(active, onClick = null, modifier = Modifier.padding(end = 12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            repository.fullName,
                            color = Palette.Text,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (repository.private)
                            Text("Private", color = Palette.Muted, fontSize = 12.sp)
                    }
                }
            }
            item {
                TextButton(
                    onClick = { openLink(authorization.installationUrl) },
                    enabled = !state.mutating,
                ) {
                    Text("Manage access on GitHub")
                }
                TextButton(onClick = model::refreshGitHubRepositories, enabled = !state.mutating) {
                    Text("Refresh repositories")
                }
                if (state.error != null)
                    TextButton(onClick = model::startGitHub, enabled = !state.mutating) {
                        Text("Restart GitHub sign-in")
                    }
            }
        }
        if (repositories.isNotEmpty()) {
            Box(Modifier.padding(bottom = 16.dp)) {
                PrimaryButton(
                    "Create workspace",
                    { model.completeGitHub(repositoryId = selected) },
                    cyan = true,
                    enabled = canCreate,
                )
            }
        }
    }
    if (showInvite) {
        fun dismiss() {
            showInvite = false
            invite = ""
        }
        AlertDialog(
            onDismissRequest = ::dismiss,
            containerColor = Palette.Card,
            title = { Text("Join with invite") },
            text = {
                DesignField(
                    "Invite code",
                    invite,
                    { invite = it },
                    placeholder = "ABCD-EFGH",
                    maxLength = 80,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        model.completeGitHub(inviteCode = invite)
                        dismiss()
                    },
                    enabled = normalizeInviteCode(invite) != null && !state.mutating,
                ) {
                    Text("Join workspace")
                }
            },
            dismissButton = { TextButton(onClick = ::dismiss) { Text("Cancel") } },
        )
    }
}

@Composable
private fun rememberGitHubLink(model: WorkspaceViewModel): (String) -> Unit {
    val handler = LocalUriHandler.current
    return { uri ->
        try {
            handler.openUri(uri)
        } catch (_: IllegalArgumentException) {
            model.notify("No browser could open GitHub on this device.")
        }
    }
}
