// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.senyapunk.devsyncmessenger.data.AttachmentImages
import ru.senyapunk.devsyncmessenger.domain.normalizeInviteCode
import ru.senyapunk.devsyncmessenger.presentation.*
import ru.senyapunk.devsyncmessenger.ui.components.*
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

@Composable
internal fun AccountScreen(
    screen: WorkspaceScreen,
    state: WorkspaceState,
    model: WorkspaceViewModel,
    modifier: Modifier,
) {
    when (screen) {
        WorkspaceScreen.PROFILE -> ProfileScreen(state, model, modifier)
        WorkspaceScreen.EDIT_PROFILE -> EditProfileScreen(state, model, modifier)
        WorkspaceScreen.SETTINGS -> SettingsScreen(state, model, modifier)
        WorkspaceScreen.WORKSPACE_PICKER -> WorkspacePickerScreen(state, model, modifier)
        else -> Unit
    }
}

@Composable
private fun ProfileScreen(state: WorkspaceState, model: WorkspaceViewModel, modifier: Modifier) {
    PageBody(modifier) {
        ProfileAvatar(state.preferences.name, state.account?.user?.avatar)
        Text(
            state.preferences.name,
            color = Palette.Text,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        BodyText("@${state.preferences.handle}", horizontalArr = Arrangement.Center)
        Text(
            "● ${state.preferences.status}",
            color = Palette.Green,
            fontSize = 12.sp,
            modifier =
                Modifier.align(Alignment.CenterHorizontally).padding(top = 7.dp, bottom = 28.dp),
        )
        InfoCard(
            state.account?.workspace?.name ?: "DevSync Engineering",
            state.account?.workspace?.role ?: "Workspace",
            "◇",
        ) {
            model.open(WorkspaceScreen.WORKSPACE_PICKER)
        }
        SectionLabel("ACCOUNT")
        InfoCard("Personal information", "Photo, name, handle and status", "♙") {
            model.open(WorkspaceScreen.EDIT_PROFILE)
        }
        InfoCard("Password & security", "Sessions and recovery", "✓", Palette.Green) {
            model.open(WorkspaceScreen.SETTINGS)
        }
        SectionLabel("APP")
        InfoCard("Notifications", "Mentions, releases and alerts", "♧") {
            model.open(WorkspaceScreen.NOTIFICATIONS)
        }
        InfoCard("Settings", "Appearance and device preferences", "⚙") {
            model.open(WorkspaceScreen.SETTINGS)
        }
        Spacer(Modifier.height(16.dp))
        TextButton(onClick = model::signOut) {
            Text("Sign out", color = androidx.compose.ui.graphics.Color(0xFFFF5964))
        }
    }
}

@Composable
private fun EditProfileScreen(
    state: WorkspaceState,
    model: WorkspaceViewModel,
    modifier: Modifier,
) {
    var name by rememberSaveable { mutableStateOf(state.preferences.name) }
    var handle by rememberSaveable { mutableStateOf("@${state.preferences.handle}") }
    var status by rememberSaveable { mutableStateOf(state.preferences.status) }
    var statusMenu by remember { mutableStateOf(false) }
    val account = state.account
    val avatar = account?.user?.avatar
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var preparingPhoto by remember { mutableStateOf(false) }
    val photoPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null)
                scope.launch {
                    preparingPhoto = true
                    try {
                        val bytes =
                            withContext(Dispatchers.IO) {
                                AttachmentImages.prepareAvatar(resolver, uri)
                            }
                        model.changeAvatar(bytes)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        model.notify("Unable to open this photo. Choose another image.")
                    } finally {
                        preparingPhoto = false
                    }
                }
        }
    val busy = state.mutating || preparingPhoto
    PageBody(modifier) {
        ProfileAvatar(name, avatar)
        if (account != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                TextButton(
                    onClick = {
                        photoPicker.launch(
                            PickVisualMediaRequest(
                                ActivityResultContracts.PickVisualMedia.ImageOnly
                            )
                        )
                    },
                    enabled = !busy,
                ) {
                    Text(if (preparingPhoto) "Preparing photo…" else "Change photo")
                }
                if (avatar?.revision != null) {
                    TextButton(onClick = { model.changeAvatar(null) }, enabled = !busy) {
                        Text(if (avatar.githubUrl != null) "Use GitHub photo" else "Remove photo")
                    }
                }
            }
        }
        DesignField("Full name", name, { name = it }, maxLength = 80)
        DesignField("Handle", handle, { handle = it }, maxLength = 31)
        Spacer(Modifier.height(18.dp))
        BodyText("Status")
        Box {
            InfoCard(status, "Availability", "✓", Palette.Green) { statusMenu = true }
            DropdownMenu(expanded = statusMenu, onDismissRequest = { statusMenu = false }) {
                listOf("Online", "Away", "Do not disturb").forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option) },
                        onClick = {
                            status = option
                            statusMenu = false
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        InfoCard("Time zone", ZoneId.systemDefault().id, "☼")
        Spacer(Modifier.height(55.dp))
        PrimaryButton(
            "Save changes",
            { model.saveProfile(name, handle, status) },
            cyan = true,
            enabled = !busy,
        )
        Spacer(Modifier.height(12.dp))
        BodyText("Your account profile is saved by the server and used when posting new messages.")
    }
}

@Composable
private fun SettingsScreen(state: WorkspaceState, model: WorkspaceViewModel, modifier: Modifier) {
    PageBody(modifier) {
        SectionLabel("WORKSPACE")
        InfoCard(
            state.account?.workspace?.name ?: "DevSync Engineering",
            "Workspace and members",
            "◇",
        ) {
            model.open(WorkspaceScreen.WORKSPACE_PICKER)
        }
        SectionLabel("PREFERENCES")
        InfoCard("Appearance", "Dark theme", "☾") {
            model.notify(
                "The dark Penpot theme is fixed for this version. Device font scaling remains supported."
            )
        }
        InfoCard("Notifications", "History and display preferences", "♧") {
            model.open(WorkspaceScreen.NOTIFICATIONS)
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Compact mode",
                    color = Palette.Text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                BodyText("More messages per screen")
            }
            Switch(
                state.preferences.compact,
                model::setCompact,
                colors =
                    SwitchDefaults.colors(
                        checkedTrackColor = Palette.Cyan,
                        checkedThumbColor = Palette.Text,
                    ),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Show activity", color = Palette.Text)
                BodyText("Display the in-app notification feed")
            }
            Switch(
                state.preferences.notifications,
                model::setNotifications,
                colors =
                    SwitchDefaults.colors(
                        checkedTrackColor = Palette.Cyan,
                        checkedThumbColor = Palette.Text,
                    ),
            )
        }
        SectionLabel("SECURITY")
        InfoCard("Password & security", "Change password and recovery", "♙", Palette.Green) {
            model.open(WorkspaceScreen.RESET_PASSWORD)
        }
        SectionLabel("ACTIVE SESSIONS")
        state.sessions.forEach { session ->
            InfoCard(
                if (session.current) "This device" else "Signed-in device",
                java.time.Instant.ofEpochMilli(session.createdAt).toString(),
                "▯",
            ) {
                model.revokeSession(session.id)
            }
        }
        if (state.account?.user?.verified == false)
            LinkButton("Verify email") { model.open(WorkspaceScreen.VERIFY_EMAIL) }
        Spacer(Modifier.height(20.dp))
        LinkButton("Sign out of all devices") { model.signOutAll() }
        LinkButton("Sign out") { model.signOut() }
        LinkButton("Forget session on this device") { model.forgetLocalSession() }
        if (state.account?.workspace?.role == "admin") ExportForm(state, model)
    }
}

@Composable
private fun WorkspacePickerScreen(
    state: WorkspaceState,
    model: WorkspaceViewModel,
    modifier: Modifier,
) {
    var invite by rememberSaveable { mutableStateOf("") }
    var name by rememberSaveable { mutableStateOf("") }
    PageBody(modifier) {
        Spacer(Modifier.height(20.dp))
        BodyText("Select a team to open DevSync.")
        SectionLabel("YOUR WORKSPACES")
        state.account?.workspaces?.forEach { team ->
            val details = "${team.members} members · ${workspaceRoleLabel(team.role)}"
            val source = team.githubRepository?.let { " · GitHub" }.orEmpty()
            InfoCard(team.name, details + source, "◇") { model.selectWorkspace(team.id) }
        }
        SectionLabel("JOIN WITH INVITE")
        DesignField(
            "Invite code",
            invite,
            { invite = it },
            placeholder = "ABCD-EFGH",
            maxLength = 80,
        )
        Spacer(Modifier.height(16.dp))
        PrimaryButton(
            "Join workspace",
            { model.joinWorkspace(invite) },
            enabled = normalizeInviteCode(invite) != null && !state.mutating,
        )
        SectionLabel("CREATE WORKSPACE")
        DesignField("Workspace name", name, { name = it }, maxLength = 80)
        LinkButton("Create a new workspace") { model.createWorkspace(name) }
        if (state.account?.workspace?.role in listOf("admin", "lead"))
            LinkButton("Create invitation") { model.createInvite() }
        if (state.account != null) LinkButton("Workspace members") { model.openMembers() }
    }
}

@Composable
private fun ExportForm(state: WorkspaceState, model: WorkspaceViewModel) {
    var start by rememberSaveable {
        mutableStateOf(java.time.LocalDate.now().minusDays(30).toString())
    }
    var end by rememberSaveable { mutableStateOf(java.time.LocalDate.now().toString()) }
    var password by remember { mutableStateOf("") }
    var undated by rememberSaveable { mutableStateOf(false) }
    SectionLabel("ENCRYPTED HISTORY EXPORT")
    DesignField("From (YYYY-MM-DD)", start, { start = it }, maxLength = 10)
    DesignField("To (YYYY-MM-DD)", end, { end = it }, maxLength = 10)
    DesignField(
        "Export password (12–128 characters)",
        password,
        { password = it },
        password = true,
        maxLength = 128,
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(undated, { undated = it })
        BodyText("Include old messages without dates")
    }
    PrimaryButton(
        "Export encrypted history",
        { model.export(start, end, password, undated) },
        enabled = !state.mutating,
    )
    BodyText(
        "Includes accessible history and attachments. Save the password separately: it cannot be recovered."
    )
}
