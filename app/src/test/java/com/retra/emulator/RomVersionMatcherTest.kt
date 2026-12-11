package com.retra.emulator

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RomVersionMatcherTest {
    private fun candidate(id: String, vararg names: String, header: String? = "GBA:BPRE01", archived: Boolean = false, updatedAt: Long = 0L) =
        RomVersionMatcher.Candidate(id, names.toList(), header, archived, updatedAt)

    @Test
    fun baseNameDropsVersionsTagsAndExtensions() {
        val expected = "pokemon radical red"
        listOf(
            "Pokemon Radical Red v4.1.gba",
            "Pokemon_Radical_Red_v3.02.gba",
            "Pokémon Radical Red (v4.1).zip",
            "Pokemon Radical Red 4.1 [Hotfix 2].gba",
            "Pokemon Radical Red Version 3.0 (USA).bps",
            "Pokemon Radical Red - Beta 3.ups",
            "Pokemon Radical Red 2024-05-01.gba",
            "Pokemon Radical Red.gba"
        ).forEach { assertEquals(it, expected, RomVersionMatcher.baseName(it)) }
    }

    @Test
    fun baseNameKeepsWhatTellsGamesApart() {
        assertEquals("pokemon unbound", RomVersionMatcher.baseName("Pokemon Unbound v2.1.1.1.gba"))
        assertEquals("pokemon gaia", RomVersionMatcher.baseName("Pokemon Gaia v3.2.gba"))
        // Bare numbers are sequels, not versions.
        assertEquals("pokemon mystery dungeon 2", RomVersionMatcher.baseName("Pokemon Mystery Dungeon 2.nds"))
        // Release-sounding words that are part of real titles stay.
        assertEquals("final fantasy tactics advance", RomVersionMatcher.baseName("Final Fantasy Tactics Advance (USA).gba"))
        assertEquals("build a bear workshop", RomVersionMatcher.baseName("Build-a-Bear Workshop (U).gba"))
        // A translation in brackets is a different game.
        assertEquals("pokemon unbound espanol", RomVersionMatcher.baseName("Pokemon Unbound (Español) v2.1.gba"))
    }

    @Test
    fun versionsParseAndCompare() {
        assertEquals(listOf(4, 1), RomVersionMatcher.version("Pokemon Radical Red v4.1.gba"))
        assertEquals(listOf(2, 1, 1, 1), RomVersionMatcher.version("Pokemon Unbound 2.1.1.1.gba"))
        assertEquals(listOf(3), RomVersionMatcher.version("Gaia Version 3.gba"))
        assertNull(RomVersionMatcher.version("Pokemon Radical Red.gba"))
        assertNull(RomVersionMatcher.version("Hack 2024-05-01.gba"))
        assertTrue(RomVersionMatcher.compareVersions(listOf(4, 1), listOf(4, 0, 9)) > 0)
        assertEquals(0, RomVersionMatcher.compareVersions(listOf(4, 1), listOf(4, 1, 0)))
        assertTrue(RomVersionMatcher.compareVersions(listOf(3, 2), listOf(3, 10)) < 0)
    }

    @Test
    fun newerVersionReplacesOlderOne() {
        val match = RomVersionMatcher.findOlderVersion(
            listOf("Pokemon Radical Red v4.1.gba"),
            "GBA:BPRE01",
            listOf(
                candidate("unbound", "Pokemon Unbound v2.1.gba"),
                candidate("rr", "Pokemon Radical Red v4.0.gba", "Pokemon Radical Red v4.0")
            )
        )
        assertEquals("rr", match?.id)
    }

    @Test
    fun differentHacksOfOneBaseGameStaySeparate() {
        assertNull(
            RomVersionMatcher.findOlderVersion(
                listOf("Pokemon Unbound v2.1.gba"), "GBA:BPRE01",
                listOf(candidate("rr", "Pokemon Radical Red v4.0.gba"))
            )
        )
    }

    @Test
    fun differentHeadersStaySeparate() {
        assertNull(
            RomVersionMatcher.findOlderVersion(
                listOf("Pokemon Radical Red v4.1.gba"), "GBA:BPEE01",
                listOf(candidate("rr", "Pokemon Radical Red v4.0.gba"))
            )
        )
        // An unreadable old file (or a patch) falls back to the name alone.
        assertEquals(
            "rr",
            RomVersionMatcher.findOlderVersion(
                listOf("Pokemon Radical Red v4.1.bps"), null,
                listOf(candidate("rr", "Pokemon Radical Red v4.0.bps", header = null))
            )?.id
        )
    }

    @Test
    fun olderVersionNeverDowngrades() {
        assertNull(
            RomVersionMatcher.findOlderVersion(
                listOf("Pokemon Radical Red v3.0.gba"), "GBA:BPRE01",
                listOf(candidate("rr", "Pokemon Radical Red v4.0.gba"))
            )
        )
    }

    @Test
    fun prefersTheLibraryCopyPlayedLast() {
        val match = RomVersionMatcher.findOlderVersion(
            listOf("Pokemon Radical Red v4.1.gba"), "GBA:BPRE01",
            listOf(
                candidate("archived", "Pokemon Radical Red v4.0.gba", archived = true, updatedAt = 99),
                candidate("old", "Pokemon Radical Red v3.0.gba", updatedAt = 1),
                candidate("recent", "Pokemon Radical Red v3.5.gba", updatedAt = 50)
            )
        )
        assertEquals("recent", match?.id)
    }

    @Test
    fun headerIdsReadGameAndMakerCodes() {
        val gba = ByteArray(0xC0).also { "BPRE01".toByteArray().copyInto(it, 0xAC) }
        assertEquals("GBA:BPRE01", RomVersionMatcher.headerId(gba, "GBA"))
        val nds = ByteArray(0x200).also { "IPKE01".toByteArray().copyInto(it, 0x0C) }
        assertEquals("NDS:IPKE01", RomVersionMatcher.headerId(nds, "NDS"))
        assertNull(RomVersionMatcher.headerId(ByteArray(0xC0), "GBA"))
        assertNull(RomVersionMatcher.headerId(gba, "PATCH"))
    }

    @Test
    fun automaticTitlesFollowTheNewVersion() {
        val files = listOf("Pokemon Radical Red v4.0.gba")
        assertTrue(RomVersionMatcher.isAutomaticTitle("Pokemon Radical Red v4.0", files))
        assertFalse(RomVersionMatcher.isAutomaticTitle("My RR run", files))
    }
}
