package org.quiettv.launcher.backup

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.prefs.*

class ProfileMappingTest {
    private val source = "channel:org.example.tv:row:4"
    private val channel = "channel:org.example.tv:provider:clips"
    private val disk = "usb:ab12-cd34"
    private val other = "channel:org.example.other:row:4"
    private val present = "org.example.tv/org.example.tv.MainActivity"
    private val missing = "org.example.app/org.example.app.Start"

    private fun sample() = BackupData(Preferences(
        favorites = listOf(missing, present),
        shortcuts = mapOf(131 to missing),
        channels = setOf(source, channel),
        hiddenVolumes = setOf(disk),
        sections = SectionSettings(
            listOf(disk, source, FAVORITES_SECTION, channel),
            mapOf(source to SectionView.COMPACT, disk to SectionView.LIST),
            setOf(source, channel),
            limits = mapOf(source to 4, FAVORITES_SECTION to 7),
        ),
    ), channelNames = mapOf(source to "TV"))

    @Test fun neverTrustProviderRowNumberFromAnotherDevice() {
        val mapped = mapProfile(sample(), mapOf(source to "Different", other to "TV"),
            setOf(present), setOf(disk), 2)
        assertEquals(setOf(channel), mapped.preferences.channels)
        assertEquals(setOf(channel), mapped.preferences.sections.thumbnails)
        assertFalse(source in mapped.preferences.sections.order)
        assertEquals(mapOf(FAVORITES_SECTION to 7), mapped.preferences.sections.limits)
        assertEquals(2, mapped.summary.missingChannels)
        assertEquals(1, mapped.summary.missingApps)
        assertEquals(0, mapped.summary.missingDrives)
        assertEquals(2, mapped.summary.missingPermissions)
        assertEquals(listOf(missing, present), mapped.preferences.favorites)
    }

    @Test fun uniqueTitleOfSamePublisherCanMoveAcrossRows() {
        val destination = "channel:org.example.tv:row:29"
        val mapped = mapProfile(sample(), mapOf(destination to "TV", other to "TV", channel to "Clips"),
            setOf(present, missing), emptySet(), 0)
        assertEquals(setOf(destination, channel), mapped.preferences.channels)
        assertEquals(0, mapped.summary.missingChannels)
        assertEquals(1, mapped.summary.missingDrives)
        assertEquals(0, mapped.summary.missingApps)
        assertEquals(listOf(disk, destination, FAVORITES_SECTION, channel), mapped.preferences.sections.order)
        assertEquals(SectionView.COMPACT, mapped.preferences.sections.views[destination])
        assertEquals(setOf(destination, channel), mapped.preferences.sections.thumbnails)
        assertEquals(setOf(disk), mapped.preferences.hiddenVolumes)
    }

    @Test fun neverGuessBetweenTwoRowsOrAssignAnArbitraryDrive() {
        val names = mapOf(source to "TV", "channel:org.example.tv:row:5" to "TV")
        val mapped = mapProfile(sample(), names, emptySet(), setOf("usb:ef12-3456"), 0)
        assertEquals(setOf(channel), mapped.preferences.channels)
        assertEquals(setOf(disk), mapped.preferences.hiddenVolumes)
        assertEquals(1, mapped.summary.missingDrives)
        assertEquals(2, mapped.summary.missingApps)
    }
}
