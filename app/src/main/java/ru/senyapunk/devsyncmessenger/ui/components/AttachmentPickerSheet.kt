// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ru.senyapunk.devsyncmessenger.R
import ru.senyapunk.devsyncmessenger.ui.theme.Palette

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AttachmentPickerSheet(dismiss: () -> Unit, photos: () -> Unit, files: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Palette.Card,
        contentColor = Palette.Text,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Add attachment", fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            AttachmentSource(R.drawable.photo_icon, "Photos", "Choose a photo", photos)
            AttachmentSource(R.drawable.attach_icon, "Files", "Browse documents", files)
        }
    }
}

@Composable
private fun AttachmentSource(
    @DrawableRes icon: Int,
    label: String,
    detail: String,
    open: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(role = Role.Button, onClick = open)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).background(Palette.Panel, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), null, Modifier.size(22.dp), tint = Palette.Cyan)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = Palette.Text, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(detail, color = Palette.Muted, fontSize = 12.sp)
        }
    }
}
