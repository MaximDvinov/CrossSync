package com.cross.sync.syncing.domain.usecases

import com.cross.sync.clipboard.domain.entity.ClipboardWriteOutcome
import com.cross.sync.clipboard.domain.entity.CopiedData
import com.cross.sync.clipboard.domain.repository.SystemClipboardRepository
import com.cross.sync.notifications.domain.entity.SyncedNotification
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class NotificationAuthorizationCodeCopierTest {
    private val now = 1_000_000L

    @Test
    fun copiesOnlyCodeAndSuppressesEchoBeforeUpdatingClipboard() = runBlocking {
        val clipboard = FakeClipboard()
        val copier = NotificationAuthorizationCodeCopier(clipboard)
        var suppressed: String? = null
        clipboard.beforeWrite = { assertEquals(null, suppressed) }
        copier.copyIfPresent(notification(body = "Код подтверждения: 012345"), now) {
            suppressed = it.text
        }
        assertEquals(listOf("012345"), clipboard.writes)
        assertEquals("012345", suppressed)
    }

    @Test
    fun duplicateUpdatesDoNotOverwriteLaterUserClipboardButNewCodesDo() = runBlocking {
        val clipboard = FakeClipboard()
        val copier = NotificationAuthorizationCodeCopier(clipboard)
        val message = notification()
        copier.copyIfPresent(message, now) {}
        copier.copyIfPresent(message.copy(updatedAt = now + 1, postedAt = now + 1), now + 1) {}
        copier.copyIfPresent(message.copy(body = "OTP: 654321"), now + 2) {}
        copier.copyIfPresent(message.copy(deviceId = "another-phone"), now + 3) {}
        assertEquals(listOf("123456", "654321", "123456"), clipboard.writes)
    }

    @Test
    fun skipsSnapshotsHiddenContentOldNotificationsAndSummaries() = runBlocking {
        val clipboard = FakeClipboard()
        val copier = NotificationAuthorizationCodeCopier(clipboard)
        val message = notification()
        listOf(
            message.copy(authorizationCode = ""),
            message.copy(hasPreview = false),
            message.copy(isActive = false),
            message.copy(isGroupSummary = true),
            message.copy(postedAt = now - 300_001),
            message.copy(postedAt = now + 60_001),
            message.copy(authorizationCode = "Code: 123456"),
        ).forEach { copier.copyIfPresent(it, now) {} }
        assertTrue(clipboard.writes.isEmpty())
    }

    @Test
    fun usesCurrentSourceCodeInsteadOfOldPreviewAndSupportsLegacySenders() = runBlocking {
        val clipboard = FakeClipboard()
        val copier = NotificationAuthorizationCodeCopier(clipboard)
        copier.copyIfPresent(notification().copy(authorizationCode = "654321"), now) {}
        copier.copyIfPresent(notification().copy(authorizationCode = ""), now) {}
        copier.copyIfPresent(notification().copy(notificationKey = "legacy"), now) {}
        assertEquals(listOf("654321", "123456"), clipboard.writes)
    }

    @Test
    fun clipboardFailureAllowsRetryAndCancellationPropagates() = runBlocking {
        val clipboard = FakeClipboard()
        val copier = NotificationAuthorizationCodeCopier(clipboard)
        clipboard.beforeWrite = { error("Clipboard unavailable") }
        copier.copyIfPresent(notification(), now) {}
        clipboard.beforeWrite = {}
        copier.copyIfPresent(notification(), now) {}
        assertEquals(listOf("123456"), clipboard.writes)
        clipboard.beforeWrite = { throw CancellationException() }
        assertFailsWith<CancellationException> {
            copier.copyIfPresent(notification().copy(notificationKey = "cancelled"), now) {}
        }
        Unit
    }

    @Test
    fun staleAuthorizationCodeDoesNotReplaceNewerManualClipboardWrite() = runBlocking {
        val clipboard = FakeClipboard().apply { revision = 7L }
        val copier = NotificationAuthorizationCodeCopier(clipboard)
        var suppressed = false
        clipboard.beforeConditionalWrite = {
            clipboard.revision = 8L
            clipboard.state.value = CopiedData.Text(id = 0, text = "manual", applicationId = "editor")
            clipboard.writes += "manual"
        }

        copier.copyIfPresent(notification(), now, 7L) { suppressed = true }

        assertEquals(listOf("manual"), clipboard.writes)
        assertEquals("manual", (clipboard.state.value as CopiedData.Text).text)
        assertTrue(!suppressed)
    }

    private fun notification(body: String = "OTP: 123456") = SyncedNotification(
        deviceId = "phone", notificationKey = "message", packageName = "any.push.app",
        appName = "Any app", title = "", body = body, postedAt = now, updatedAt = now,
    )

    private class FakeClipboard : SystemClipboardRepository {
        val writes = mutableListOf<String>()
        var beforeWrite: () -> Unit = {}
        var beforeConditionalWrite: () -> Unit = {}
        var revision: Long? = null
        val state = MutableStateFlow<CopiedData?>(null)
        override suspend fun setData(copiedData: CopiedData) {
            beforeWrite()
            writes += (copiedData as CopiedData.Text).text
            state.value = copiedData
        }
        override suspend fun clipboardRevision(): Long? = revision
        override suspend fun setDataIfRevision(copiedData: CopiedData, expectedRevision: Long): ClipboardWriteOutcome {
            beforeConditionalWrite()
            val current = revision ?: return ClipboardWriteOutcome.Failed("Revision unavailable")
            if (current != expectedRevision) return ClipboardWriteOutcome.RevisionChanged(current)
            beforeWrite()
            writes += (copiedData as CopiedData.Text).text
            state.value = copiedData
            revision = current + 1
            return ClipboardWriteOutcome.Written(revision)
        }
        override suspend fun getData(): CopiedData? = state.value
        override fun observeData(): StateFlow<CopiedData?> = state
        override fun initClipboardManager(): StateFlow<CopiedData?> = state
    }
}
