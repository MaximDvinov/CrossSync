package com.cross.sync.syncing.data.repository

import android.content.Context
import com.cross.sync.syncing.network.FileTransferProtocol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

/** Private staging survives a reconnect. Only verified files are exposed to the user. */
class AndroidIncomingFiles(context: Context) {
    data class Transfer(val name: String, val size: Long, val received: Long) {
        val progress: Float get() = if (size == 0L) 1f else received.toFloat() / size
    }

    data class State(val transfers: Map<String, Transfer> = emptyMap(), val revision: Long = 0)

    companion object {
        const val ACTION_OPEN_RECEIVED = "com.cross.sync.OPEN_RECEIVED_FILES"
        private val mutableState = MutableStateFlow(State())
        val state = mutableState.asStateFlow()
    }

    fun clearProgress() {
        mutableState.update { it.copy(transfers = emptyMap()) }
        progressNotification.clear()
    }

    private val context = context.applicationContext
    private val progressNotification = FileProgressNotification(context, receiving = true)
    private val staging = File(context.filesDir, "file-staging")
    val destination = File(context.filesDir, "received-files")

    @Synchronized
    fun receive(frame: String): String {
        val message = JSONObject(frame)
        val id = message.optString("id")
        fun reply(kind: String, offset: Long? = null, error: String? = null): String =
            JSONObject().put("kind", kind).put("id", id).apply {
                if (offset != null) put("offset", offset)
                if (error != null) put("error", error)
            }.toString()
        return try {
            require(UUID.fromString(id).toString().equals(id, ignoreCase = true))
            check(staging.mkdirs() || staging.isDirectory)
            check(destination.mkdirs() || destination.isDirectory)
            val part = File(staging, "$id.part")
            val meta = File(staging, "$id.json")
            when (message.getString("kind")) {
                "offer" -> {
                    pruneExpiredPartials()
                    val name = message.getString("name")
                    val size = message.getLong("size")
                    val digest = message.getString("sha256").lowercase()
                    require(name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\\' !in name && '\u0000' !in name)
                    require(size >= 0 && digest.length == 64 && digest.all { it in "0123456789abcdef" })
                    val saved = JSONObject().put("name", name).put("size", size).put("sha256", digest)
                    if (meta.exists()) {
                        val previous = JSONObject(meta.readText())
                        require(previous.getString("name") == name && previous.getLong("size") == size && previous.getString("sha256") == digest)
                    } else {
                        require(!part.exists())
                    }
                    require(part.length() <= size)
                    check(staging.usableSpace >= size - part.length()) { "Not enough storage space" }
                    if (!meta.exists()) {
                        check(part.createNewFile())
                        try { meta.writeText(saved.toString()) } catch (error: Exception) { part.delete(); throw error }
                    }
                    val received = part.length()
                    mutableState.update { it.copy(transfers = it.transfers + (id to Transfer(name, size, received))) }
                    progressNotification.update(name, if (size == 0L) 1f else received.toFloat() / size)
                    reply("ack", received)
                }
                "chunk" -> {
                    val saved = JSONObject(meta.readText())
                    val offset = message.getLong("offset")
                    val encoded = message.getString("chunk")
                    require(encoded.length <= ((FileTransferProtocol.MAX_CHUNK_BYTES + 2) / 3) * 4)
                    val chunk = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
                    require(chunk.size <= FileTransferProtocol.MAX_CHUNK_BYTES && part.exists() && offset == part.length())
                    require(offset <= saved.getLong("size") && chunk.size <= saved.getLong("size") - offset)
                    java.io.RandomAccessFile(part, "rw").use { it.seek(offset); it.write(chunk) }
                    val received = offset + chunk.size
                    val transfer = Transfer(saved.getString("name"), saved.getLong("size"), received)
                    mutableState.update { it.copy(transfers = it.transfers + (id to transfer)) }
                    progressNotification.update(transfer.name, transfer.progress)
                    reply("ack", received)
                }
                "finish" -> {
                    val saved = JSONObject(meta.readText())
                    require(part.exists() && part.length() == saved.getLong("size"))
                    val digest = MessageDigest.getInstance("SHA-256")
                    part.inputStream().use { input ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            digest.update(buffer, 0, count)
                        }
                    }
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (actual != saved.getString("sha256")) {
                        part.delete(); meta.delete()
                        error("File integrity check failed")
                    }
                    val name = saved.getString("name")
                    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
                    val stem = name.substring(0, dot)
                    val extension = name.substring(dot)
                    var target = File(destination, name)
                    var suffix = 2
                    while (target.exists()) target = File(destination, "$stem (${suffix++})$extension")
                    check(part.renameTo(target)) { "Could not save the file" }
                    meta.delete()
                    mutableState.update { it.copy(transfers = it.transfers - id, revision = it.revision + 1) }
                    progressNotification.clear()
                    notifyReceived(target.name)
                    reply("ack", target.length())
                }
                "cancel" -> {
                    progressNotification.clear()
                    check(!part.exists() || part.delete())
                    check(!meta.exists() || meta.delete())
                    mutableState.update { it.copy(transfers = it.transfers - id) }
                    reply("ack", 0)
                }
                else -> error("Unknown file transfer operation")
            }
        } catch (error: Exception) {
            progressNotification.clear()
            mutableState.update { it.copy(transfers = it.transfers - id) }
            reply("error", error = error.message ?: "Could not receive the file")
        }
    }

    private fun notifyReceived(name: String) {
        runCatching {
            val manager = context.getSystemService(android.app.NotificationManager::class.java)
            val channel = "received-files"
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(android.app.NotificationChannel(
                    channel, "Received Files", android.app.NotificationManager.IMPORTANCE_DEFAULT,
                ))
            }
            val intent = android.content.Intent().setClassName(context, "com.cross.sync.AppActivity")
                .setAction(ACTION_OPEN_RECEIVED)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            val action = android.app.PendingIntent.getActivity(
                context, 8156, intent, android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = if (android.os.Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(context, channel)
                else @Suppress("DEPRECATION") android.app.Notification.Builder(context)
            manager.notify(8156, builder.setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("File Received").setContentText(name).setContentIntent(action).setAutoCancel(true).build())
        }
    }

    private fun pruneExpiredPartials() {
        val cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
        staging.listFiles().orEmpty().filter { it.extension == "json" }.forEach { metadata ->
            runCatching { UUID.fromString(metadata.nameWithoutExtension) }.getOrNull() ?: return@forEach
            val partial = File(staging, "${metadata.nameWithoutExtension}.part")
            if (maxOf(metadata.lastModified(), partial.lastModified()) < cutoff) {
                partial.delete()
                metadata.delete()
            }
        }
    }
}
