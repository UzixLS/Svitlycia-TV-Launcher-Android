package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.prefs.*

class AppFeedChoicesTest {
    @Test fun optingIntoOneChannelDoesNotEnableAnyOtherChannelOrAlterLayouts() {
        val a = "channel:app:row:21"
        val b = "channel:app:row:22"
        val defaults = Preferences()
        assertTrue(defaults.channels.isEmpty())
        val layout = defaults.sections.withView(a, SectionView.LIST)
        val user = defaults.copy(sections = layout).toggleChannel(a)
        assertEquals(setOf(a), user.channels)
        val changed = user.toggleChannel(b).toggleChannel(a)
        assertEquals(setOf(b), changed.channels)
        assertEquals(SectionView.LIST, changed.sections.view(a, false))
        assertEquals(layout, changed.toggleChannel(a).sections)
        assertTrue(changed.toggleChannel(b).channels.isEmpty())
    }
}
