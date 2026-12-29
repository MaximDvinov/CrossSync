package com.cross.sync

import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.syncing.domain.entity.ClientConnectState
import com.cross.sync.syncing.domain.repository.ClipboardDeliveryRejectedException
import com.cross.sync.syncing.domain.repository.SyncRepository
import com.cross.sync.theme.AppTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.koin.core.context.GlobalContext
import java.util.UUID
import kotlin.time.Instant

class ManualClipboardSendActivity : ComponentActivity() {
    private var captureRequested = false
    private var captureStarted = false
    private var pendingSend by mutableStateOf<PendingClipboardSend?>(null)
    private var status by mutableStateOf("Waiting for the clipboard…")
    private var sendLabel by mutableStateOf<String?>(null)
    private var sending by mutableStateOf(false)
    private var privateRequired = false
    private val syncRepository: SyncRepository by lazy { GlobalContext.get().get<SyncRepository>() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingSend = savedInstanceState?.let { state ->
            val eventId = state.getString(STATE_EVENT_ID)
            val text = state.getString(STATE_TEXT)
            val dateTimeMillis = state.getLong(STATE_DATE_TIME_MILLIS, INVALID_DATE_TIME)
            if (eventId != null && text != null && dateTimeMillis != INVALID_DATE_TIME) {
                PendingClipboardSend(eventId, text, dateTimeMillis, false)
            } else {
                null
            }
        }
        if (pendingSend != null) {
            status = "The previous send was not confirmed. You can retry with the same clipboard content."
            sendLabel = "Retry"
        } else {
            captureRequested = intent.action == ACTION_SEND_CURRENT_CLIPBOARD
        }
        createContent()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isDestroyed && !isFinishing && captureRequested && !captureStarted) {
            captureClipboardAndSend()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingSend?.takeUnless { it.privateDelivery }?.let { pending ->
            outState.putString(STATE_EVENT_ID, pending.eventId)
            outState.putString(STATE_TEXT, pending.text)
            outState.putLong(STATE_DATE_TIME_MILLIS, pending.dateTimeMillis)
        }
        super.onSaveInstanceState(outState)
    }

    private fun createContent() {
        setCrossSyncContent {
            ActivityPage("Send Clipboard") {
                val pending = pendingSend
                ActivityCard {
                    ActivityMessage(status)
                    if (pending != null) {
                        val toggleEnabled = !sending && !privateRequired
                        Row(
                            modifier = Modifier.fillMaxWidth().toggleable(
                                value = pending.privateDelivery,
                                enabled = toggleEnabled,
                                role = Role.Checkbox,
                                onValueChange = { checked ->
                                    pendingSend = pendingSend?.copy(privateDelivery = checked)
                                },
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Checkbox(
                                checked = pending.privateDelivery,
                                onCheckedChange = null,
                                enabled = toggleEnabled,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = AppTheme.colors.primary,
                                    checkmarkColor = AppTheme.colors.onPrimary,
                                    uncheckedColor = AppTheme.colors.outline,
                                    disabledCheckedColor = AppTheme.colors.outline,
                                ),
                            )
                            ActivityMessage("Send without saving to history")
                        }
                    }
                }
                sendLabel?.let { label ->
                    ActivityButton(label, { sendPendingClipboard(reconnect = true) }, enabled = !sending)
                }
                ActivityButton(if (pending == null) "Close" else "Cancel", ::finish, primary = false)
            }
        }
    }

    private fun captureClipboardAndSend() {
        if (isDestroyed || isFinishing) return
        captureStarted = true
        captureRequested = false
        val clipboard = getSystemService(ClipboardManager::class.java)
        val clip = clipboard.primaryClip
        if (clip == null || clip.itemCount == 0) {
            showCaptureError("The clipboard is empty.")
            return
        }
        val description = clip.description
        if (!description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) &&
            !description.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)
        ) {
            showCaptureError("This clipboard content cannot be sent from Quick Settings.")
            return
        }
        val text = clip.getItemAt(0).text?.toString()?.takeIf(String::isNotBlank)
        if (text == null) {
            showCaptureError("No text is available on the clipboard.")
            return
        }

        privateRequired = description.extras?.getBoolean("android.content.extra.IS_SENSITIVE", false) == true
        pendingSend = PendingClipboardSend(
            UUID.randomUUID().toString(), text, System.currentTimeMillis(), privateRequired,
        )
        status = "Send the clipboard contents to your paired Mac."
        sendLabel = "Send"
    }

    private fun sendPendingClipboard(reconnect: Boolean) {
        if (isDestroyed || isFinishing || sending) return
        val pending = pendingSend ?: return
        sending = true
        sendLabel = "Sending…"
        status = "Sending to your paired Mac…"

        lifecycleScope.launch {
            try {
                val connection = (if (reconnect) syncRepository.reconnect() else syncRepository.connect()).getOrThrow()
                withTimeout(CONNECTION_TIMEOUT_MS) {
                    connection.first { it is ClientConnectState.Connected }
                }
                val copiedData = CopiedData.Text(
                    id = 0,
                    text = pending.text,
                    dateTime = Instant.fromEpochMilliseconds(pending.dateTimeMillis),
                    applicationId = null,
                )
                val result = (if (pending.privateDelivery) syncRepository.sendPrivateCopiedData(copiedData, pending.eventId)
                    else syncRepository.sendCopiedDataAwaitingAcknowledgement(copiedData, pending.eventId)).getOrThrow()
                if (isDestroyed || isFinishing) return@launch
                if (result) {
                    status = "Your Mac confirmed the clipboard update."
                    pendingSend = null
                    sendLabel = null
                } else {
                    status = "Sent without confirmation. Retrying may create a duplicate on your Mac."
                    sendLabel = "Retry"
                }
            } catch (timeout: TimeoutCancellationException) {
                if (!isDestroyed && !isFinishing) {
                    status = "Your Mac took too long to respond. You can retry with the same clipboard content."
                    sendLabel = "Retry"
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: ClipboardDeliveryRejectedException) {
                if (!isDestroyed && !isFinishing) {
                    status = "Your Mac could not update the clipboard. You can retry with the same content."
                    sendLabel = "Retry"
                }
            } catch (_: Exception) {
                if (!isDestroyed && !isFinishing) {
                    status = "Delivery was not confirmed. You can retry with the same clipboard content."
                    sendLabel = "Retry"
                }
            } finally {
                if (!isDestroyed && !isFinishing) {
                    sending = false
                }
            }
        }
    }

    private fun showCaptureError(message: String) {
        if (isDestroyed || isFinishing) return
        status = message
        sendLabel = null
    }

    private data class PendingClipboardSend(
        val eventId: String,
        val text: String,
        val dateTimeMillis: Long,
        val privateDelivery: Boolean,
    )

    companion object {
        const val ACTION_SEND_CURRENT_CLIPBOARD = "com.cross.sync.SEND_CURRENT_CLIPBOARD"
        private const val STATE_EVENT_ID = "manualClipboardSend.eventId"
        private const val STATE_TEXT = "manualClipboardSend.text"
        private const val STATE_DATE_TIME_MILLIS = "manualClipboardSend.dateTimeMillis"
        private const val CONNECTION_TIMEOUT_MS = 15_000L
        private const val INVALID_DATE_TIME = -1L
    }
}
