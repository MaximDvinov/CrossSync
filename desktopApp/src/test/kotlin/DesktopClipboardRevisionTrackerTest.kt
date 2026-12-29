import com.cross.sync.clipboard.domain.entity.CopiedData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalTime::class)
class DesktopClipboardRevisionTrackerTest {
    private val sameText = CopiedData.Text(1L, "same", Clock.System.now(), null)

    @Test
    fun identicalManualValueAtNewRevisionGetsNewEventIdentity() {
        var nextId = 0
        val tracker = DesktopClipboardRevisionTracker { "local-${++nextId}" }

        assertEquals("local-1", tracker.initialObservation(sameText, 10L)?.eventId)
        assertNull(tracker.observe(sameText, 10L))

        val secondCopy = tracker.observe(sameText, 11L)
        assertEquals("local-2", secondCopy?.eventId)
        assertEquals(11L, secondCopy?.revision)
        assertEquals(sameText, secondCopy?.data)
    }

    @Test
    fun remoteWriteRevisionIsNotEmittedAgainByTheNextPoll() {
        val tracker = DesktopClipboardRevisionTracker { "local-event" }
        tracker.initialObservation(sameText, 20L)

        val remote = checkNotNull(tracker.recordWrite(
            data = sameText,
            revision = 21L,
            sourceDeviceId = "phone",
            eventId = "remote-event",
            shouldSync = false,
            isRemote = true,
        ))

        assertTrue(remote.isRemote)
        assertFalse(remote.shouldSync)
        assertEquals("remote-event", remote.eventId)
        assertNull(tracker.observe(sameText, 21L))
        assertEquals("local-event", tracker.observe(sameText, 22L)?.eventId)
    }

    @Test
    fun unavailableRevisionKeepsContentBasedDesktopBehavior() {
        val tracker = DesktopClipboardRevisionTracker { "unexpected-event" }
        assertNull(tracker.initialObservation(sameText, null)?.eventId)
        assertNull(tracker.observe(sameText, null))

        val changedText = CopiedData.Text(2L, "different", Clock.System.now(), null)
        val change = tracker.observe(changedText, null)
        assertNull(change?.eventId)
        assertEquals(changedText, change?.data)
    }
}
