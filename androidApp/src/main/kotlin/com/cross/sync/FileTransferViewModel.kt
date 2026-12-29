package com.cross.sync

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.cross.sync.syncing.domain.repository.SyncRepository
import com.cross.sync.syncing.data.repository.FileProgressNotification
import com.cross.sync.syncing.network.ClipboardClient
import com.cross.sync.syncing.network.FileTransferProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.util.UUID

internal class FileTransferViewModel(
    context: Context,
    private val client: ClipboardClient,
    private val sync: SyncRepository,
) : ViewModel() {
    internal data class Item(val id: String, val name: String, val file: File, val digest: String, val size: Long)
    internal data class SentFile(val id: String, val name: String, val size: Long, val time: Long)

    private val context = context.applicationContext
    private val progressNotification = FileProgressNotification(context, receiving = false)
    private val historyPreferences = context.getSharedPreferences("file-transfer-history", Context.MODE_PRIVATE)
    val sentFiles = mutableStateListOf<SentFile>()

    init {
        runCatching {
            val saved = JSONArray(historyPreferences.getString("sent", "[]"))
            for (position in 0 until saved.length()) {
                val file = saved.getJSONObject(position)
                sentFiles.add(SentFile(file.getString("id"), file.getString("name"), file.getLong("size"), file.getLong("time")))
            }
        }
    }

    private fun recordSentFile(item: Item) {
        sentFiles.add(0, SentFile(item.id, item.name, item.size, System.currentTimeMillis()))
        val saved = JSONArray()
        sentFiles.forEach { file ->
            saved.put(JSONObject().put("id", file.id).put("name", file.name).put("size", file.size).put("time", file.time))
        }
        historyPreferences.edit().putString("sent", saved.toString()).apply()
    }
    private val pendingUris = mutableListOf<Uri>()
    private val stagedItems = mutableStateListOf<Item>()
    val items: List<Item> get() = stagedItems

    private var job: Job? = null
    private var current: Item? = null
    var index by mutableStateOf(0)
        private set
    var progress by mutableStateOf<Float?>(null)
        private set
    var preparing by mutableStateOf(false)
        private set
    var sending by mutableStateOf(false)
        private set
    private var closing by mutableStateOf(false)
    val busy: Boolean get() = preparing || sending || closing
    var status by mutableStateOf<String?>(null)
        private set
    var sendLabel by mutableStateOf<String?>(null)
        private set

    fun addFiles(uris: List<Uri>) {
        if (uris.isEmpty() || closing) return
        pendingUris.addAll(uris)
        preparePendingFiles()
    }

    private fun preparePendingFiles() {
        if (busy || pendingUris.isEmpty()) return
        if (index == items.size) {
            stagedItems.clear()
            index = 0
        }
        preparing = true
        status = "Preparing files…"
        job = viewModelScope.launch {
            try {
                while (pendingUris.isNotEmpty()) {
                    val batch = pendingUris.toList()
                    pendingUris.clear()
                    withContext(Dispatchers.IO) {
                        val staged = mutableListOf<Item>()
                        try {
                            for (uri in batch) {
                                coroutineContext.ensureActive()
                                staged += prepare(uri)
                            }
                            withContext(Dispatchers.Main) {
                                stagedItems.addAll(staged)
                                staged.clear()
                            }
                        } finally {
                            staged.forEach { it.file.delete() }
                        }
                    }
                }
                status = null
                sendLabel = if (current == null) "Send to Mac" else "Continue"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = error.message ?: "Could not read the file"
            } finally {
                preparing = false
                if (!closing) preparePendingFiles()
            }
        }
    }

    private suspend fun prepare(uri: Uri): Item {
        require(uri.scheme == "content") { "Unsupported file" }
        var name = "file"
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0)?.replace('/', '_')?.replace('\\', '_') ?: name
        }
        if (name.isBlank() || name == "." || name == "..") name = "file"
        val id = UUID.randomUUID().toString()
        val directory = File(context.cacheDir, "file-share").apply { mkdirs() }
        val file = File(directory, id)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = context.contentResolver.openInputStream(uri) ?: error("The file is unavailable")
            input.use {
                file.outputStream().use { output ->
                    val buffer = ByteArray(FileTransferProtocol.MAX_CHUNK_BYTES)
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val count = it.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        digest.update(buffer, 0, count)
                    }
                }
            }
            return Item(id, name, file, digest.digest().joinToString("") { "%02x".format(it) }, file.length())
        } catch (error: Exception) {
            file.delete()
            throw error
        }
    }

    private suspend fun request(item: Item, kind: String, fields: JSONObject.() -> Unit = {}): JSONObject {
        val frame = JSONObject().put("kind", kind).put("id", item.id).apply(fields)
        val response = JSONObject(client.fileExchange.request(frame.toString()))
        check(response.getString("id").equals(item.id, ignoreCase = true)) { "Unexpected response from your Mac" }
        check(response.getString("kind") == "ack") { response.optString("error", "Transfer declined") }
        return response
    }

    fun startSending() {
        if (busy || index >= items.size) return
        sending = true
        sendLabel = null
        status = "Connecting to your Mac…"
        job = viewModelScope.launch {
            try {
                sync.connect().getOrThrow()
                withTimeout(30_000) { client.fileExchange.isConnected.first { it } }
                while (index < items.size) {
                    val item = items[index]
                    current = item
                    val size = item.size
                    status = "Sending to your Mac…"
                    progress = 0f
                    var offset = request(item, "offer") {
                        put("name", item.name); put("size", size); put("sha256", item.digest)
                    }.getLong("offset")
                    check(offset in 0..size)
                    progress = if (size == 0L) 1f else offset.toFloat() / size
                    progressNotification.update(item.name, progress ?: 0f)
                    withContext(Dispatchers.IO) {
                        java.io.RandomAccessFile(item.file, "r").use { input ->
                            input.seek(offset)
                            val buffer = ByteArray(FileTransferProtocol.MAX_CHUNK_BYTES)
                            while (offset < size) {
                                val count = input.read(buffer, 0, minOf(buffer.size.toLong(), size - offset).toInt())
                                check(count > 0) { "The file is no longer available" }
                                val encoded = Base64.encodeToString(buffer, 0, count, Base64.NO_WRAP)
                                val next = request(item, "chunk") { put("offset", offset); put("chunk", encoded) }.getLong("offset")
                                check(next == offset + count) { "Invalid file offset" }
                                offset = next
                                withContext(Dispatchers.Main) {
                                    progress = offset.toFloat() / size
                                    progressNotification.update(item.name, progress ?: 0f)
                                }
                            }
                        }
                    }
                    request(item, "finish")
                    recordSentFile(item)
                    item.file.delete()
                    current = null
                    progress = null
                    index++
                }
                status = "Files sent: $index"
                sendLabel = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                status = "${error.message ?: "Connection lost"}. You can resume the transfer."
                sendLabel = "Continue"
            } finally {
                progressNotification.clear()
                sending = false
                if (!closing) preparePendingFiles()
            }
        }
    }

    fun cancelTransfer() {
        if (closing) return
        closing = true
        pendingUris.clear()
        val running = job
        viewModelScope.launch {
            try {
                running?.cancelAndJoin()
                current?.let { item ->
                    withContext(NonCancellable) {
                        runCatching { withTimeout(3_000) { request(item, "cancel") } }
                    }
                }
            } finally {
                stagedItems.forEach { it.file.delete() }
                stagedItems.clear()
                index = 0
                current = null
                progress = null
                sendLabel = null
                status = null
                closing = false
            }
        }
    }

    override fun onCleared() {
        stagedItems.forEach { it.file.delete() }
    }
}
