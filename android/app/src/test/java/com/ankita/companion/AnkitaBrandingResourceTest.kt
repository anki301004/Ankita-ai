package com.ankita.companion

import com.ankita.companion.ui.AnkitaDestination
import com.ankita.companion.ui.AnkitaNavigationState
import com.ankita.companion.ui.AnkitaOrbState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Verifies Phase B2 original ANKITA AI branding & launcher icon restoration
 * without altering package identity, default navigation, or safety behavior.
 */
class AnkitaBrandingResourceTest {

    private fun appMainDir(): File {
        val candidates = listOf(
            File("src/main"),
            File("app/src/main"),
            File("android-companion/app/src/main")
        )
        return candidates.firstOrNull { File(it, "AndroidManifest.xml").isFile }
            ?: error("Could not locate android-companion/app/src/main from ${File(".").absolutePath}")
    }

    private fun readPngDimensions(file: File): Pair<Int, Int> {
        val bytes = file.readBytes()
        val sig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertTrue("Invalid PNG signature: ${file.path}", bytes.size >= 24 && bytes.sliceArray(0..7).contentEquals(sig))
        val buf = ByteBuffer.wrap(bytes, 16, 8).order(ByteOrder.BIG_ENDIAN)
        return Pair(buf.int, buf.int)
    }

    @Test
    fun manifestUsesRestoredAnkitaLauncherIconsAndNeverCompassPlaceholder() {
        val manifest = File(appMainDir(), "AndroidManifest.xml").readText()
        assertTrue(manifest.contains("""android:icon="@mipmap/ic_launcher""""))
        assertTrue(manifest.contains("""android:roundIcon="@mipmap/ic_launcher_round""""))
        assertFalse(manifest.contains("ic_menu_compass"))
        assertTrue(manifest.contains("""android:label="@string/app_name""""))
    }

    @Test
    fun adaptiveIconXmlsReferenceBackgroundForegroundAndMonochromeLayers() {
        val res = File(appMainDir(), "res")
        for (name in listOf("ic_launcher.xml", "ic_launcher_round.xml")) {
            val xml = File(res, "mipmap-anydpi-v26/$name")
            assertTrue("Missing $name", xml.isFile)
            val content = xml.readText()
            assertTrue(content.contains("<adaptive-icon"))
            assertTrue(content.contains("""@drawable/ic_launcher_background"""))
            assertTrue(content.contains("""@drawable/ic_launcher_foreground"""))
            assertTrue(content.contains("""@drawable/ic_launcher_monochrome"""))
        }
        assertTrue(File(res, "drawable/ic_launcher_monochrome.xml").isFile)
    }

    @Test
    fun adaptiveAndEmblemDrawablesHaveExpectedDimensions() {
        val nodpi = File(appMainDir(), "res/drawable-nodpi")
        assertEquals(Pair(432, 432), readPngDimensions(File(nodpi, "ic_launcher_background.png")))
        assertEquals(Pair(432, 432), readPngDimensions(File(nodpi, "ic_launcher_foreground.png")))
        assertEquals(Pair(256, 256), readPngDimensions(File(nodpi, "ankita_logo_mark.png")))
    }

    @Test
    fun legacyLauncherIconsExistAcrossAllDensitiesWithExactSizes() {
        val res = File(appMainDir(), "res")
        val expected = listOf(
            "mdpi" to 48,
            "hdpi" to 72,
            "xhdpi" to 96,
            "xxhdpi" to 144,
            "xxxhdpi" to 192
        )
        for ((density, px) in expected) {
            assertEquals(Pair(px, px), readPngDimensions(File(res, "mipmap-$density/ic_launcher.png")))
            assertEquals(Pair(px, px), readPngDimensions(File(res, "mipmap-$density/ic_launcher_round.png")))
        }
    }

    @Test
    fun brandStringsColorsAndDefaultNavigationRemainIntact() {
        val res = File(appMainDir(), "res")
        val strings = File(res, "values/strings.xml").readText()
        val colors = File(res, "values/colors.xml").readText()
        assertTrue(strings.contains("""<string name="app_name">ANKITA AI</string>"""))
        assertTrue(colors.contains("#0F5C6E"))
        assertTrue(colors.contains("#22D3EE"))
        assertTrue(colors.contains("#05070D"))
        assertEquals(AnkitaDestination.HOME, AnkitaNavigationState().selectedDestination)
        assertEquals(
            setOf(AnkitaOrbState.IDLE, AnkitaOrbState.ACTIVE, AnkitaOrbState.PAUSED, AnkitaOrbState.STOPPED),
            AnkitaOrbState.entries.toSet()
        )
    }
}
