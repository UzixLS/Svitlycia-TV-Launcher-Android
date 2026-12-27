package org.quiettv.launcher.player

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.iptv.IptvChannel
import org.quiettv.launcher.iptv.IptvClient
import org.quiettv.launcher.iptv.LiveChannel

class PlaybackQueueTest {
    private fun files(kind: Kind) = List(4) { Entry("id-$it", "file $it", kind) }

    @Test fun ordinaryVideoStillExitsAndOrdinaryAudioStillAdvances() {
        val videos = files(Kind.VIDEO)
        val songs = files(Kind.AUDIO)
        for (direction in listOf(1, -1)) {
            assertNull(queueNeighbour(videos, 1, direction, playAll = false))
            assertEquals(1 + direction, queueNeighbour(songs, 1, direction, playAll = false))
        }
        assertNull(queueNeighbour(songs, songs.lastIndex, 1, playAll = false))
    }

    @Test fun explicitOrderStartsAtSelectedFileAndNeverWrapsEitherEnd() {
        for (kind in listOf(Kind.AUDIO, Kind.VIDEO)) {
            val files = files(kind)
            val played = generateSequence(1) { queueNeighbour(files, it, 1, playAll = true) }.take(5).toList()
            assertEquals(listOf(1, 2, 3), played)
            assertEquals(2, queueNeighbour(files, 3, -1, playAll = true))
            assertNull(queueNeighbour(files, 0, -1, playAll = true))
            assertNull(queueNeighbour(files, 3, 1, playAll = true))
            assertNull(queueNeighbour(files.take(1), 0, 1, playAll = true))
        }
    }

    @Test fun explicitOrderCannotMixInAnotherTypeOrAChannel() {
        val video = files(Kind.VIDEO).first()
        val audio = files(Kind.AUDIO).last()
        val live = video.copy(live = LiveChannel(
            IptvChannel("sample", "TV", "", null, "https://example.org", false), IptvClient(),
        ))
        for (other in listOf(audio, live, video.copy(kind = Kind.PHOTO), video.copy(kind = Kind.OTHER))) {
            val pair = listOf(video, other)
            assertNull(queueNeighbour(pair, 0, 1, playAll = true))
            assertNull(queueNeighbour(pair, 1, -1, playAll = true))
        }
        for (kind in listOf(Kind.FOLDER, Kind.PHOTO, Kind.OTHER)) {
            assertNull(queueNeighbour(files(kind), 0, 1, playAll = true))
        }
        assertNull(queueNeighbour(listOf(live, live), 0, 1, playAll = true))
    }

    @Test fun invalidInputNeverOpensAnotherFile() {
        val movies = files(Kind.VIDEO)
        for (direction in listOf(0, -2, 2, Int.MAX_VALUE)) {
            assertNull(queueNeighbour(movies, 1, direction, playAll = true))
        }
        for (index in listOf(-1, movies.size, Int.MAX_VALUE)) {
            assertNull(queueNeighbour(movies, index, 1, playAll = true))
        }
        assertNull(queueNeighbour(emptyList(), 0, 1, playAll = true))
    }

    @Test fun startNormallyThenProtectTheNextBookmarkUntilRealOutput() {
        var clears = 0
        val first = RestartGate(false) { clears++ }.forSequence(changed = false)
        assertFalse(first.requested)
        val next = first.forSequence(changed = true)
        assertTrue(next.requested)
        assertFalse(next.canWrite)
        next.ready()
        // A broken source followed by OK stays on this item, without importing an old offset.
        val retry = next.forSequence(changed = false)
        retry.preparing()
        assertTrue(retry.requested)
        retry.frame()
        assertFalse(retry.canWrite)
        assertEquals(0, clears)
        retry.ready()
        assertTrue(retry.canWrite)
        assertEquals(1, clears)
        // A later failure after real playback may resume the progress just saved.
        assertFalse(retry.forSequence(changed = false).requested)
    }

    @Test fun continuationStartsAtZeroAndDoesNotReusePreviousReadyOrFrame() {
        var clears = 0
        val batch = RestartGate(true) { clears++ }.forSequence(changed = false)
        assertTrue(batch.requested)
        batch.ready()
        batch.frame()
        assertEquals(1, clears)
        val next = batch.forSequence(changed = true)
        next.ready()
        assertFalse(next.canWrite)
        assertEquals(1, clears)
        next.frame()
        next.frame()
        assertEquals(2, clears)
    }
}
