package org.quiettv.launcher.iptv

import java.util.UUID
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test

/** Only local metadata and synthetic profiles. No network client, probes or logo resolver. */
class IptvPresetTest {
    private val customId = "00000000-0000-4000-8000-0123456789ab"

    private fun saved(preset: IptvPreset, id: String = preset.newId()) =
        IptvSnapshot(id, "Тест", preset.url, intervalHours = 24, hideUnavailable = false)

    @Test fun noImplicitSubscriptionsOrAdoptionOfExistingUserLinks() {
        val sources = IptvPreset.entries
        assertEquals(5, sources.size)
        assertEquals(sources.size, sources.map { it.url }.distinct().size)
        for (preset in sources) {
            assertTrue(preset.publisher.isNotBlank())
            val policy = requireNotNull(IptvPolicy.start(preset.url))
            assertNull(policy.allowedOrigin)
            assertFalse(policy.httpAllowed)
            assertNull(preset.activeId(emptySequence()))
            val personal = saved(preset, customId)
            assertNull(IptvPreset.find(personal))
            assertNull(preset.activeId(sequenceOf(personal)))
        }
    }

    @Test fun onlyAnExplicitSubscriptionIsReusedAndDisablingLeavesPersonalLinksIntact() {
        for (preset in IptvPreset.entries) {
            val personal = saved(preset, customId)
            val added = saved(preset)
            val active = mutableListOf(personal, added)
            assertEquals(added.id, preset.activeId(active.asSequence()))
            assertEquals(preset, IptvPreset.find(added))
            assertEquals(added.id, UUID.fromString(added.id).toString())
            assertFalse(added.hideUnavailable)
            for (other in IptvPreset.entries - preset) {
                assertNull(other.activeId(active.asSequence()))
                assertNull(IptvPreset.find(added.copy(url = other.url)))
            }
            val remove = preset.activeId(active.asSequence())
            active.removeAll { it.id == remove }
            assertNull(preset.activeId(active.asSequence()))
            assertEquals(listOf(personal), active)
            assertNotEquals(added.id, preset.newId())
        }
    }

    @Test fun renamingAndSchedulingKeepOwnershipButReplacingAnAddressDoesNot() {
        val preset = IptvPreset.EDUCATION
        val initial = saved(preset)
        val edited = initial.copy(label = "Нова назва", intervalHours = 0, hideUnavailable = true)
        assertEquals(preset, IptvPreset.find(edited))
        val replacement = edited.copy(url = "https://tv.example.org/manual")
        assertNull(IptvPreset.find(replacement))
        assertNull(IptvPreset.find(edited.copy(url = edited.url + "?token=demo")))
        assertNull(preset.activeId(sequenceOf(replacement)))
        val reenabled = saved(preset)
        assertNotEquals(replacement.id, reenabled.id)
        assertEquals(reenabled.id, preset.activeId(sequenceOf(replacement, reenabled)))
    }

    @Test fun ordinaryStoredProfileRetainsTheChoiceWithoutExtraPropertiesOrCachedStreams() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        for (preset in IptvPreset.entries) {
            val settings = saved(preset).copy(intervalHours = 72, hideUnavailable = true)
            val stored = IptvRecord.open(settings.id, IptvRecord.seal(settings, key), key)
            assertEquals(settings, stored)
            val migrated = IptvSnapshot(stored.id, stored.label, stored.url, stored.intervalHours, stored.hideUnavailable)
            assertEquals(preset, IptvPreset.find(migrated))
            assertEquals(72, migrated.intervalHours)
            assertTrue(migrated.hideUnavailable)
            assertTrue(migrated.channels.isEmpty())
        }
    }
}
