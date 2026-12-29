package com.cross.sync

import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import com.cross.sync.client.FileTransferMode
import com.cross.sync.syncing.data.repository.AndroidIncomingFiles
import com.cross.sync.syncing.domain.entity.ClientConnectState
import java.io.File

@Composable
internal fun FileTransferScreen(
    mode: FileTransferMode,
    onModeSelected: (FileTransferMode) -> Unit,
    onClose: () -> Unit,
    onHistory: () -> Unit,
    transfer: FileTransferViewModel,
    connection: ClientConnectState,
) {
    val context = LocalContext.current
    val incoming by AndroidIncomingFiles.state.collectAsState()
    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
        onResult = transfer::addFiles,
    )
    val sendingRows = transfer.items.drop(transfer.index).mapIndexed { relativePosition, item ->
        val position = relativePosition + transfer.index
        val size = Formatter.formatFileSize(context, item.size)
        TransferFileRow(
            id = item.id,
            name = item.name,
            detail = if (position < transfer.index) "Sent · $size" else size,
            progress = transfer.progress.takeIf { position == transfer.index },
        )
    }
    val receivedRows = incoming.transfers.map { (id, file) ->
        TransferFileRow(
            id = id,
            name = file.name,
            detail = "Receiving · ${Formatter.formatFileSize(context, file.size)}",
            progress = file.progress,
        )
    }
    val deviceStatus = when (connection) {
        ClientConnectState.Connected -> "Connected"
        ClientConnectState.Connecting -> "Connecting…"
        else -> "Offline"
    }
    FileTransferContent(
        mode = mode,
        onModeSelected = onModeSelected,
        onClose = onClose,
        deviceStatus = deviceStatus,
        connected = connection == ClientConnectState.Connected,
        status = transfer.status,
        sending = sendingRows,
        received = receivedRows,
        onChoose = { picker.launch(arrayOf("*/*")) },
        chooseEnabled = !transfer.busy,
        sendLabel = transfer.sendLabel.takeUnless { transfer.busy },
        onSend = transfer::startSending,
        onCancel = transfer::cancelTransfer,
        canCancel = transfer.busy || transfer.sendLabel != null,
        onHistory = onHistory,
    )
}

internal fun Context.openReceivedFile(file: File) {
    val uri = FileProvider.getUriForFile(this, "${packageName}.received-files", file)
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
        ?: "application/octet-stream"
    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { startActivity(view) }.onFailure {
        val share = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(share, "Open File"))
    }
}
