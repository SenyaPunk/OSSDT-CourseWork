// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger.ui.components

import android.app.Activity
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.senyapunk.devsyncmessenger.data.AttachmentImages
import ru.senyapunk.devsyncmessenger.data.attachmentMimeType
import ru.senyapunk.devsyncmessenger.domain.DownloadDocument
import ru.senyapunk.devsyncmessenger.domain.model.PendingAttachment

@Composable
internal fun rememberAttachmentPickers(
    attach: (PendingAttachment) -> Unit,
    error: (String) -> Unit,
): AttachmentPickers {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var preparing by remember { mutableStateOf(false) }
    val read: (Uri?) -> Unit = { uri ->
        if (uri != null && !preparing) {
            preparing = true
            scope.launch {
                try {
                    val file =
                        withContext(Dispatchers.IO) {
                            AttachmentImages.readAttachment(resolver, uri)
                        }
                    attach(file)
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (failure: IOException) {
                    error(failure.message ?: "Unable to read the attachment.")
                } catch (_: Exception) {
                    error("Unable to read the attachment. Choose a different file.")
                } finally {
                    preparing = false
                }
            }
        }
    }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia(), read)
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), read)
    return AttachmentPickers(
        photos = {
            photo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        },
        files = { file.launch(arrayOf("*/*")) },
        preparing = preparing,
    )
}

internal data class AttachmentPickers(
    val photos: () -> Unit,
    val files: () -> Unit,
    val preparing: Boolean,
)

@Composable
internal fun SaveDocumentAction(
    document: DownloadDocument?,
    consume: () -> Unit,
    error: (String) -> Unit,
    quickSave: Boolean = false,
    onSaved: suspend (String) -> Unit = {},
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<DownloadDocument?>(null) }
    val save =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result
            ->
            val uri = result.data?.data
            val data = pending
            pending = null
            if (result.resultCode == Activity.RESULT_OK && uri != null && data != null)
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) { writeDocument(resolver, uri, data) }
                        onSaved("File saved")
                    } catch (canceled: CancellationException) {
                        throw canceled
                    } catch (_: Exception) {
                        error("Unable to save the document to the selected location.")
                    }
                }
        }
    LaunchedEffect(document) {
        if (document != null) {
            consume()
            scope.launch {
                val mime = attachmentMimeType(document.name)
                if (quickSave && Build.VERSION.SDK_INT >= 29) {
                    val location =
                        try {
                            withContext(Dispatchers.IO) { saveToDevice(resolver, document, mime) }
                        } catch (canceled: CancellationException) {
                            throw canceled
                        } catch (_: Exception) {
                            null
                        }
                    if (location != null) {
                        onSaved("Saved to ${location.folder}/DevSync")
                        return@launch
                    }
                }
                if (pending != null) {
                    error("Finish saving the current file before saving another.")
                    return@launch
                }
                pending = document
                try {
                    save.launch(
                        Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType(mime)
                            .putExtra(Intent.EXTRA_TITLE, document.name)
                    )
                } catch (_: android.content.ActivityNotFoundException) {
                    pending = null
                    error("No file picker is available to save this attachment.")
                }
            }
        }
    }
}

private fun writeDocument(resolver: ContentResolver, uri: Uri, document: DownloadDocument) {
    val stream = resolver.openOutputStream(uri, "w") ?: throw IOException("No destination")
    stream.use { it.write(document.bytes) }
}

internal data class SavedDocument(val uri: Uri, val folder: String)

@androidx.annotation.RequiresApi(29)
internal fun saveToDevice(
    resolver: ContentResolver,
    document: DownloadDocument,
    mime: String,
): SavedDocument {
    val photo = mime.startsWith("image/")
    val folder = if (photo) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS
    val collection =
        if (photo) MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        else MediaStore.Downloads.EXTERNAL_CONTENT_URI
    val values =
        ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, document.name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$folder/DevSync")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
    val uri = resolver.insert(collection, values) ?: throw IOException("No destination")
    try {
        writeDocument(resolver, uri, document)
        values.clear()
        values.put(MediaStore.MediaColumns.IS_PENDING, 0)
        if (resolver.update(uri, values, null, null) != 1)
            throw IOException("Unable to publish file")
    } catch (failure: Exception) {
        try {
            resolver.delete(uri, null, null)
        } catch (cleanup: Exception) {
            failure.addSuppressed(cleanup)
        }
        throw failure
    }
    return SavedDocument(uri, if (photo) "Pictures" else "Downloads")
}
