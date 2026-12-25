package org.quiettv.launcher.channels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelLinkTest {
    private val source = "org.example.tv"
    private val head = "intent://watch/42#Intent;scheme=sample;"

    @Test fun ordinaryUrisPreserveEncodingWithoutAddingAnActivity() {
        for (raw in listOf(
            "https://example.org/watch?id=123+a%2Fb#section",
            "sample://watch/123", "sample:/watch/123", "vnd.example:abc",
        )) {
            val parsed = requireNotNull(ChannelLink.parse(source, raw))
            assertEquals(raw, parsed.data)
            assertTrue(parsed.activity.isEmpty())
        }
    }

    @Test fun serializedIntentsKeepOnlyDataAndAnOwnedComponent() {
        val raw = head + "package=org.example.tv;component=org.example.tv%2F.Preview;" +
            "launchFlags=0x10000000;category=android.intent.category.BROWSABLE;" +
            "S.browser_fallback_url=https%3A%2F%2Fexample.org;B.test=true;end"
        val parsed = requireNotNull(ChannelLink.parse(source, raw))
        assertEquals("sample://watch/42", parsed.data)
        assertEquals("org.example.tv.Preview", parsed.activity)
        val ordinary = "https://example.org/watch#Intent;action=android.intent.action.VIEW;" +
            "component=org.example.tv/org.example.tv.Watch;end"
        val view = requireNotNull(ChannelLink.parse(source, ordinary))
        assertEquals("https://example.org/watch", view.data)
        assertEquals("org.example.tv.Watch", view.activity)
    }

    @Test fun rejectUnownedTargetsAndUnsafeIntentFields() {
        for (field in listOf(
            "package=org.example.other", "component=org.example.other/.Preview",
            "component=org.example.tv/%2FPreview", "component=org.example.tv/.",
            "package=org.example.tv;package=org.example.tv", "action=android.intent.action.SEND",
            "action=android.intent.action.VIEW;action=android.intent.action.VIEW",
            "SEL;action=android.intent.action.VIEW", "scheme=https", "type=video/mp4",
            "package=%ZZ", "category=ok;unknown=test",
        )) assertNull(field, ChannelLink.parse(source, head + field + ";end"))
    }

    @Test fun allUriGrantsAreRejectedEvenWithOtherFlags() {
        for (flags in listOf("0x1", "2", "0x40", "128", "0x10000003", "0x100000000", "-1", "bogus")) {
            assertNull(flags, ChannelLink.parse(source, head + "launchFlags=" + flags + ";end"))
        }
    }

    @Test fun rejectLocalResourcesAndBrokenOrNestedLinks() {
        for (raw in listOf(
            "file:///test", "CONTENT://example/item/123", "javascript:alert(1)", "data:text/plain,test",
            "android.resource://org.example.tv/1", "android-app://org.example.tv", "smbqt://id/movie",
            "http://example.org/watch", "https://user:pass@example.org", "https:/missing-host", "https://bad:70000/",
            "sample:file:///test", "sample://user%40host/movie", "sample://info/%0A", "sample://info/%5c",
            "intent://watch/42", "intent://watch/42#Intent;end", "intent://test#Intent;scheme=file;end",
            "#Intent;component=org.example.tv/.Preview;end", head + "package=org.example.tv;",
            "sample://watch\n", "sample://watch\\test", "sample://bad%xx", "relative/path", "",
        )) assertNull(raw, ChannelLink.parse(source, raw))
        assertNull(ChannelLink.parse(source, "sample://watch/" + "x".repeat(16_384)))
        assertNull(ChannelLink.parse("untrusted/package", "sample://watch/1"))
    }
}
