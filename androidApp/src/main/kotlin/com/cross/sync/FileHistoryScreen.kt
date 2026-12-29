package com.cross.sync

import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.cross.sync.client.FileTransferMode
import com.cross.sync.syncing.data.repository.AndroidIncomingFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date

@Composable
internal fun FileHistoryScreen(transfer: FileTransferViewModel, onBack: () -> Unit) {
    val context = LocalContext.current
    var mode by rememberSaveable { mutableStateOf(FileTransferMode.Send) }
    val incoming by AndroidIncomingFiles.state.collectAsState()
    val received by produceState(emptyList<File>(), incoming.revision) {
        value = withContext(Dispatchers.IO) {
            File(context.filesDir, "received-files").listFiles().orEmpty()
                .filter { it.isFile }
                .sortedByDescending { it.lastModified() }
        }
    }
    val dateFormat = android.text.format.DateFormat.getMediumDateFormat(context)
    val sentRows = transfer.sentFiles.map { file ->
        TransferFileRow(
            id = file.id,
            name = file.name,
            detail = Formatter.formatFileSize(context, file.size) + " · " + dateFormat.format(Date(file.time)),
        )
    }
    val receivedRows = received.map { file ->
        TransferFileRow(
            id = file.path,
            name = file.name,
            detail = Formatter.formatFileSize(context, file.length()),
            onOpen = { context.openReceivedFile(file) },
        )
    }
    FileHistoryContent(mode, { mode = it }, onBack, sentRows, receivedRows)
}
