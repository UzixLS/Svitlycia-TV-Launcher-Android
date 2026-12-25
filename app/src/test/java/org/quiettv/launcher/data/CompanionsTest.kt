package org.quiettv.launcher.data

import org.junit.Assert.*
import org.junit.Test

class CompanionsTest {
    private fun movie(name: String, ms: Long = 3_600_000L) = Entry(name, name, Kind.VIDEO, durationMs = ms)
    private fun audio(name: String, ms: Long = 3_600_000L) = Entry(name, name, Kind.AUDIO, durationMs = ms)
    private fun text(name: String) = Entry(name, name, Kind.OTHER)

    @Test fun exactLongestPrefixAndLanguageSuffix() {
        val a = movie("Film.mkv")
        val b = movie("Film 2.avi")
        val track = audio("FILM 2.rus.ac3")
        val matches = Companions.attach(listOf(a,b,track), listOf(text("Film 2.[CC].srt")))
        assertEquals(setOf(b.id), matches.keys)
        assertEquals(listOf(track), matches[b.id]?.externalAudio)
        assertEquals(1, matches[b.id]?.externalText?.size)
        assertEquals(Kind.AUDIO, track.kind)
    }

    @Test fun noMusicGuessingOrCrossFolderMatches() {
        val one = movie("a/Film.avi")
        val matches = Companions.attach(
            listOf(one, audio("a/music.mp3"), audio("a/Film.ac3", 15_000), audio("b/Film.ac3")),
            listOf(text("other/Film.vtt"), text("a/sub/other.ass")),
        )
        assertTrue(matches.isEmpty())
    }

    @Test fun oneLargeMovieCanUseMatchingCinemaAudioWithDifferentName() {
        val one = movie("Show.avi")
        val match = audio("Director commentary.mka", 3_613_000)
        val candidates = listOf(one,match,audio("Another.ac3",3_648_000))
        assertEquals(listOf(match),Companions.attach(candidates,emptyList())[one.id]?.externalAudio)
        assertTrue(Companions.attach(candidates + movie("B.mkv"), emptyList()).isEmpty())
    }

    @Test fun offsetsAreExplicitAndSigned() {
        val one = movie("Film.mkv")
        val matches = Companions.attach(
            listOf(one,audio("Film.delay -100 ms.aac"),audio("Film.2024.ac3")),
            listOf(text("titles/en/Film.+350ms.srt"), text("titles/deep/en/Film.ass")),
        )
        assertEquals(setOf(-100L,0L),matches.getValue(one.id).externalAudio.map { it.offsetMs }.toSet())
        assertEquals(350L,matches.getValue(one.id).externalText.single().offsetMs)
    }

    @Test fun normalizeReleaseSeparatorsWithoutConfusingEpisodes() {
        val movies = listOf(movie("Show 01_S01E01.mkv"), movie("Show 01 S01E02.mkv"))
        val captions = listOf(text("Show.01.S01E02.en.srt"), text("Show_01.S01E020.uk.srt"))
        val matched = Companions.attach(movies, captions)
        assertEquals(listOf(captions.first()), matched[movies.last().id]?.externalText)
        assertEquals(1, matched.size)
    }

    @Test fun ambiguousAndPartialSeriesNamesAreExcluded() {
        val videos = listOf(movie("Ep1.mkv"),movie("Ep1.avi"),movie("Ep2.mp4"))
        assertTrue(Companions.attach(videos,listOf(text("Ep1.srt"),text("Ep21.srt"))).isEmpty())
        assertTrue(Companions.isText("abc.SRT"))
        assertFalse(Companions.isText("abc.srt.exe"))
    }
}
