// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import ru.senyapunk.devsyncmessenger.domain.Integration
import ru.senyapunk.devsyncmessenger.domain.model.Channel
import ru.senyapunk.devsyncmessenger.presentation.WorkspaceState
import ru.senyapunk.devsyncmessenger.presentation.WorkspaceViewModel
import ru.senyapunk.devsyncmessenger.ui.components.*
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

private val providerNames =
    mapOf("github" to "GitHub", "gitlab" to "GitLab", "generic" to "Generic")

private fun Integration.providerName() = providerNames.getValue(provider)

private fun Integration.webhookUrl(baseUrl: String) =
    baseUrl.trimEnd('/') + (webhookPath ?: "/webhooks/$id")

private fun formattedDeliveryTime(value: Instant) =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
        .withZone(ZoneId.systemDefault())
        .format(value)

private fun isLocalEndpoint(baseUrl: String): Boolean {
    val url = URI(baseUrl)
    val host = url.host.orEmpty()
    val octets = host.split('.').mapNotNull(String::toIntOrNull)
    return url.scheme != "https" ||
        host == "localhost" ||
        host.endsWith(".local") ||
        octets.size == 4 &&
            (octets[0] in listOf(10, 127) ||
                octets[0] == 192 && octets[1] == 168 ||
                octets[0] == 172 && octets[1] in 16..31)
}

@Composable
internal fun IntegrationsScreen(
    state: WorkspaceState,
    channels: List<Channel>,
    model: WorkspaceViewModel,
    baseUrl: String,
    modifier: Modifier,
) {
    val projectChannels = channels.filterNot(Channel::direct)
    val local = remember(baseUrl) { isLocalEndpoint(baseUrl) }
    var adding by rememberSaveable(state.scopeKey) { mutableStateOf(false) }
    var selectedId by rememberSaveable(state.scopeKey) { mutableStateOf<String?>(null) }
    var pendingAction by rememberSaveable(state.scopeKey) { mutableStateOf<String?>(null) }
    val selected = state.integrations.firstOrNull { it.id == selectedId }

    PageBody(modifier) {
        Spacer(Modifier.height(12.dp))
        BodyText("Send Git and CI/CD events into your channels.")
        if (local) {
            Spacer(Modifier.height(12.dp))
            BodyText(
                "This server is on your local network. Use Send test here. Cloud GitHub and GitLab need a public HTTPS URL."
            )
        }
        if (state.canManageIntegrations) {
            Spacer(Modifier.height(16.dp))
            PrimaryButton(
                "+    Add webhook",
                { adding = true },
                enabled = projectChannels.isNotEmpty() && !state.mutating,
            )
            if (projectChannels.isEmpty() && !state.loading) {
                Spacer(Modifier.height(8.dp))
                BodyText("Create a shared channel before adding a webhook.")
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "WEBHOOKS",
                color = Palette.Muted,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
            )
            TextButton(onClick = { model.reload() }, enabled = !state.mutating && !state.loading) {
                Text("Refresh", color = Palette.Cyan)
            }
        }
        state.integrationTestNotice?.let {
            BodyText(it)
            Spacer(Modifier.height(10.dp))
        }
        if (state.integrations.isEmpty() && !state.loading && state.error == null) {
            BodyText("No webhooks in this workspace.")
        }
        state.integrations.forEach { item ->
            val channel = projectChannels.firstOrNull { it.id == item.channelId }?.name
            IntegrationCard(item, channel) { selectedId = item.id }
        }
    }
    if (adding) {
        AddWebhookDialog(
            state,
            projectChannels,
            close = { adding = false },
            submit = model::addIntegration,
        )
    }
    if (selected != null && pendingAction == null && state.newIntegration == null) {
        WebhookDetails(
            selected,
            selected.webhookUrl(baseUrl),
            state.canManageIntegrations,
            state.mutating,
            onClose = { selectedId = null },
            onTest = {
                selectedId = null
                model.testIntegration(selected.id)
            },
            onAction = { pendingAction = it },
        )
    }
    if (selected != null && pendingAction != null) {
        val removing = pendingAction == "remove"
        AlertDialog(
            onDismissRequest = { pendingAction = null },
            containerColor = Palette.Panel,
            title = {
                Text(
                    if (removing) "Remove webhook?" else "Rotate webhook secret?",
                    color = Palette.Text,
                )
            },
            text = {
                BodyText(
                    if (removing)
                        "New deliveries to this URL will be rejected. Messages already posted remain in the channel."
                    else
                        "The old secret stops working immediately. Replace it in your provider settings after rotation."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingAction = null
                        selectedId = null
                        if (removing) model.removeIntegration(selected.id)
                        else model.rotateIntegration(selected.id)
                    },
                    enabled = !state.mutating,
                ) {
                    Text(if (removing) "Remove" else "Rotate secret")
                }
            },
            dismissButton = { TextButton(onClick = { pendingAction = null }) { Text("Cancel") } },
        )
    }
    state.newIntegration?.let {
        WebhookCredentials(it, it.webhookUrl(baseUrl), model::dismissIntegrationSecret)
    }
}

@Composable
private fun IntegrationCard(item: Integration, channel: String?, onDetails: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .padding(bottom = 12.dp)
            .background(Palette.Card, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlugIcon(Palette.Cyan)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(item.name, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            BodyText(item.providerName() + if (channel != null) " · # $channel" else "")
            Text(
                when {
                    item.state != "active" -> "Secret required"
                    item.lastReceivedAt != null ->
                        "Received " + formattedDeliveryTime(item.lastReceivedAt)
                    else -> "Awaiting provider delivery"
                },
                color = if (item.lastReceivedAt == null) Palette.Muted else Palette.Cyan,
                fontSize = 11.sp,
            )
            item.lastTestAt?.let {
                Text(
                    "Local test " + formattedDeliveryTime(it),
                    color = Palette.Muted,
                    fontSize = 11.sp,
                )
            }
        }
        IconButton(onClick = onDetails) {
            Icon(Icons.Default.MoreVert, "Manage ${item.name}", tint = Palette.Muted)
        }
    }
}

@Composable
private fun AddWebhookDialog(
    state: WorkspaceState,
    channels: List<Channel>,
    close: () -> Unit,
    submit: (String, String, String) -> Unit,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var provider by rememberSaveable { mutableStateOf("github") }
    var channelId by rememberSaveable { mutableStateOf(channels.singleOrNull()?.id.orEmpty()) }
    var submitted by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(state.mutating, state.error, submitted) {
        if (submitted && !state.mutating) {
            if (state.error == null) close()
            submitted = false
        }
    }
    AlertDialog(
        onDismissRequest = { if (!state.mutating) close() },
        containerColor = Palette.Panel,
        title = { Text("Add webhook", color = Palette.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                DesignField(
                    "Name",
                    name,
                    { name = it },
                    "Build notifications",
                    maxLength = 80,
                    enabled = !state.mutating,
                )
                ChoiceRow(providerNames.values.toList(), providerNames.getValue(provider)) { label
                    ->
                    if (!state.mutating)
                        provider = providerNames.entries.first { it.value == label }.key
                }
                BodyText("Destination channel")
                channels.forEach { channel ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(
                            selected = channelId == channel.id,
                            onClick = { channelId = channel.id },
                            enabled = !state.mutating,
                        )
                        TextButton(
                            onClick = { channelId = channel.id },
                            enabled = !state.mutating,
                        ) {
                            Text("# ${channel.name}", color = Palette.Cyan)
                        }
                    }
                }
                state.error?.let { BodyText(it) }
            }
        },
        confirmButton = {
            TextButton(
                enabled =
                    name.isNotBlank() && channels.any { it.id == channelId } && !state.mutating,
                onClick = {
                    submit(name.trim(), channelId, provider)
                    submitted = true
                },
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = close, enabled = !state.mutating) { Text("Cancel") }
        },
    )
}

@Composable
private fun WebhookDetails(
    item: Integration,
    url: String,
    canManage: Boolean,
    busy: Boolean,
    onClose: () -> Unit,
    onTest: () -> Unit,
    onAction: (String) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Palette.Panel,
        title = { Text(item.name, color = Palette.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                WebhookSetup(item.provider, url)
                if (canManage) {
                    if (item.state == "active") {
                        BodyText(
                            "Send test posts a sample message in the channel. It checks this server and channel."
                        )
                        TextButton(onClick = onTest, enabled = !busy) { Text("Send test") }
                    }
                    TextButton(onClick = { onAction("rotate") }, enabled = !busy) {
                        Text(if (item.state == "active") "Rotate secret" else "Generate secret")
                    }
                    TextButton(onClick = { onAction("remove") }, enabled = !busy) {
                        Text("Remove webhook")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
    )
}

@Composable
private fun WebhookCredentials(item: Integration, url: String, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = Palette.Panel,
        title = { Text("Webhook credentials", color = Palette.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                BodyText(
                    "Copy the credential for your provider. To get another one later, rotate the secret."
                )
                item.secret?.let {
                    val label =
                        if (item.provider == "gitlab") "GitLab secret token" else "webhook secret"
                    CopyValue(label, it, sensitive = true)
                }
                item.signingToken?.let {
                    CopyValue("GitLab API signing token", it, sensitive = true)
                }
                WebhookSetup(item.provider, url)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
    )
}

@Composable
private fun WebhookSetup(provider: String, url: String) {
    BodyText(url)
    CopyValue("webhook URL", url)
    BodyText(
        when (provider) {
            "github" ->
                "Repository Settings → Webhooks → Add webhook. Paste the URL and secret, select application/json, then choose Pushes or Workflow runs. Check Recent Deliveries after sending an event."
            "gitlab" ->
                "Project Settings → Webhooks. Paste the URL and Secret token, then choose Push, Pipeline or Job events. Use Test in GitLab. For signed requests on GitLab 19+, set the DevSync signing token as signing_token through the project webhooks API."
            else ->
                "POST UTF-8 JSON with text and an optional status field (passed or failed). Send a unique X-Delivery-Id and X-Hub-Signature-256 with sha256= followed by the hex HMAC-SHA256 of the raw JSON using the webhook secret."
        }
    )
}

@Composable
private fun CopyValue(label: String, value: String, sensitive: Boolean = false) {
    val context = LocalContext.current
    TextButton(
        onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText(label, value)
            if (sensitive) {
                clip.description.extras =
                    PersistableBundle().apply {
                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                    }
            }
            clipboard.setPrimaryClip(clip)
            Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
        }
    ) {
        Text("Copy $label")
    }
}
