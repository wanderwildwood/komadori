package com.wanderwildwood.komadori

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportFactsTest {

    // ------------------------------------------------------------------ sizes

    @Test fun `a film under a megabyte is said in kilobytes, never as zero megabytes`() {
        // The film that was reported as "0.0 MB": 816x1088, a few frames.
        assertEquals("42 kB", ExportFacts.bytes(43_000))
        assertEquals("412 kB", ExportFacts.bytes(412L * 1024))
        assertEquals("1 kB", ExportFacts.bytes(1))
        assertEquals("1 kB", ExportFacts.bytes(1024))
        assertEquals("0 kB", ExportFacts.bytes(0))
        for (b in listOf(1L, 500L, 43_000L, 999_999L, (1L shl 20) - 1))
            assertFalse("$b", ExportFacts.bytes(b).contains("MB"))
    }

    @Test fun `just under a megabyte does not round up to a number megabytes would say better`() {
        assertEquals("1023 kB", ExportFacts.bytes((1L shl 20) - 1))
        assertEquals("1.0 MB", ExportFacts.bytes(1L shl 20))
    }

    @Test fun `megabytes to one place and gigabytes to two, with a point whatever the phone's language`() {
        assertEquals("3.4 MB", ExportFacts.bytes((3.4 * (1L shl 20)).toLong()))
        assertEquals("250.0 MB", ExportFacts.bytes(250L shl 20))
        assertEquals("1.50 GB", ExportFacts.bytes(3L shl 29))
        val was = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("3.4 MB", ExportFacts.bytes((3.4 * (1L shl 20)).toLong()))
            assertEquals("4.0s", ExportFacts.count(List(48) { 2 }, 24).seconds)
        } finally {
            java.util.Locale.setDefault(was)
        }
    }

    // ------------------------------------------------------------------ the count

    @Test fun `48 frames on twos at 24 is 96 with holds and four seconds`() {
        val c = ExportFacts.count(List(48) { 2 }, 24)
        assertEquals(48, c.frames)
        assertEquals(96, c.total)
        assertTrue(c.held)
        assertEquals("4.0s", c.seconds)
    }

    @Test fun `a film with no holds has one number to say`() {
        val c = ExportFacts.count(List(12) { 1 }, 12)
        assertEquals(12, c.total)
        assertFalse(c.held)
        assertEquals("1.0s", c.seconds)
    }

    @Test fun `the count agrees with the export's own`() {
        val holds = listOf(1, 4, 0, 2, -3, 12)
        val names = holds.indices.map { "frame_%04d.jpg".format(it + 1) }
        assertEquals(Export.totalFrames(names, holds), ExportFacts.count(holds, 24).total)
    }

    @Test fun `no frames, or no rate, is zero seconds rather than a crash`() {
        assertEquals("0.0s", ExportFacts.count(emptyList(), 24).seconds)
        assertEquals("0.0s", ExportFacts.count(listOf(1, 1), 0).seconds)
    }

    // ------------------------------------------------------------------ frame sizes

    private val main = Export.Size(4096, 3072)
    private val tele = Export.Size(4080, 3072)

    @Test fun `one lens is one size and nothing mixed`() {
        val s = ExportFacts.sizes(List(10) { main })
        assertEquals(main, s.common)
        assertFalse(s.mixed)
        assertEquals(0, s.unreadable)
    }

    @Test fun `two lenses are mixed, and the common size is the one both can supply`() {
        val s = ExportFacts.sizes(List(98) { main } + List(6) { tele })
        assertTrue(s.mixed)
        assertEquals(tele, s.common)
        assertEquals("98 x 4096x3072, 6 x 4080x3072", s.summary)
    }

    @Test fun `an auto-shoot run among stills is not mixed, the film keeps the stills' size and says how many are scaled`() {
        val run = Export.Size(1920, 1440)
        val s = ExportFacts.sizes(List(40) { main } + List(48) { run })
        assertEquals(main, s.common)
        assertFalse(s.mixed)
        assertEquals(48, s.scaled)
        assertEquals("48 x 1920x1440, 40 x 4096x3072", s.summary)
        // Two lenses and a run: still warned about, and the run still counted.
        val both = ExportFacts.sizes(List(98) { main } + List(6) { tele } + List(24) { run })
        assertTrue(both.mixed)
        assertEquals(tele, both.common)
        assertEquals(24, both.scaled)
        assertEquals(0, ExportFacts.sizes(List(10) { main }).scaled)
    }

    @Test fun `a frame that could not be read is counted, not passed over`() {
        val s = ExportFacts.sizes(listOf(main, null, main, null))
        assertEquals(2, s.unreadable)
        assertEquals(main, s.common)
        assertFalse(s.mixed)
        val none = ExportFacts.sizes(listOf(null, null))
        assertNull(none.common)
        assertEquals(2, none.unreadable)
    }

    // ------------------------------------------------------------------ where it went

    private val storage = "com.android.externalstorage.documents"
    private val downloads = "com.android.providers.downloads.documents"

    @Test fun `the phone's own storage gives the folder and the name`() {
        assertEquals(ExportFacts.Place(ExportFacts.Kind.PHONE, "Movies/puppet.mp4"),
            ExportFacts.savedWhere(storage, "primary:Movies/puppet.mp4", "puppet.mp4"))
        // At the top of the storage there is only the name.
        assertEquals(ExportFacts.Place(ExportFacts.Kind.PHONE, "puppet.mp4"),
            ExportFacts.savedWhere(storage, "primary:puppet.mp4", null))
    }

    @Test fun `a memory card is said to be a card`() {
        assertEquals(ExportFacts.Place(ExportFacts.Kind.CARD, "DCIM/puppet.mp4"),
            ExportFacts.savedWhere(storage, "1A2B-3C4D:DCIM/puppet.mp4", "puppet.mp4"))
    }

    @Test fun `Downloads has no folder to give, so the name stands`() {
        assertEquals(ExportFacts.Place(ExportFacts.Kind.DOWNLOADS, "puppet.mp4"),
            ExportFacts.savedWhere(downloads, "msf:1234", "puppet.mp4"))
        assertEquals(ExportFacts.Place(ExportFacts.Kind.DOWNLOADS, "puppet.mp4"),
            ExportFacts.savedWhere(downloads, "raw:/storage/emulated/0/Download/puppet.mp4", null))
        assertEquals(ExportFacts.Place(ExportFacts.Kind.DOWNLOADS, ""),
            ExportFacts.savedWhere(downloads, "msf:1234", null))
    }

    @Test fun `any other provider is named by the file alone`() {
        assertEquals(ExportFacts.Place(ExportFacts.Kind.ELSEWHERE, "puppet.mp4"),
            ExportFacts.savedWhere("org.example.cloud.documents", "abc/def", "puppet.mp4"))
        assertEquals(ExportFacts.Place(ExportFacts.Kind.ELSEWHERE, ""),
            ExportFacts.savedWhere(null, null, " "))
        // A storage address that is not shaped like one is not guessed at.
        assertEquals(ExportFacts.Place(ExportFacts.Kind.ELSEWHERE, "puppet.mp4"),
            ExportFacts.savedWhere(storage, "nonsense", "puppet.mp4"))
        assertEquals(ExportFacts.Place(ExportFacts.Kind.ELSEWHERE, "puppet.mp4"),
            ExportFacts.savedWhere(storage, "primary:", "puppet.mp4"))
    }

    // ------------------------------------------------------------------ the folder

    @Test fun `a film's folder is said from the top of the phone's storage`() {
        assertEquals("Android/data/com.wanderwildwood.komadori/files/projects/puppet",
            ExportFacts.shortPath(
                "/storage/emulated/0/Android/data/com.wanderwildwood.komadori/files/projects/puppet",
                "/storage/emulated/0"))
        assertEquals("Android/data/x/files/projects/puppet",
            ExportFacts.shortPath("/storage/emulated/0/Android/data/x/files/projects/puppet", "/storage/emulated/0/"))
    }

    @Test fun `a folder somewhere else is said whole`() {
        assertEquals("/data/user/0/x/files/projects/puppet",
            ExportFacts.shortPath("/data/user/0/x/files/projects/puppet", "/storage/emulated/0"))
        assertEquals("/storage/emulated/01/puppet",
            ExportFacts.shortPath("/storage/emulated/01/puppet", "/storage/emulated/0"))
        assertEquals("/a/b", ExportFacts.shortPath("/a/b", null))
        assertEquals("/a/b", ExportFacts.shortPath("/a/b", ""))
    }

    // ------------------------------------------------------------------ a document written over

    @Test fun `a cancelled export keeps an earlier film the animator chose to write over`() {
        assertFalse(ExportFacts.dropOnFailure(done = false, copyStarted = false, sizeAtPick = 5_000_000))
        // A provider that cannot say the size: kept, not guessed empty.
        assertFalse(ExportFacts.dropOnFailure(done = false, copyStarted = false, sizeAtPick = null))
    }

    @Test fun `a new empty document is removed after a failed export, and a finished one never`() {
        assertTrue(ExportFacts.dropOnFailure(done = false, copyStarted = false, sizeAtPick = 0))
        assertFalse(ExportFacts.dropOnFailure(done = true, copyStarted = true, sizeAtPick = 0))
        assertFalse(ExportFacts.dropOnFailure(done = true, copyStarted = true, sizeAtPick = 9))
    }

    @Test fun `a copy that broke off part way is removed, since the old film is no longer whole`() {
        assertTrue(ExportFacts.dropOnFailure(done = false, copyStarted = true, sizeAtPick = 5_000_000))
        assertTrue(ExportFacts.dropOnFailure(done = false, copyStarted = true, sizeAtPick = null))
    }

    // ------------------------------------------------------------------ scratch left by a killed export

    @Test fun `scratch of today's names and of 0_33_0's fixed names is swept, nothing else`() {
        val prefixes = listOf("export-", "mix-")
        assertTrue(ExportFacts.isScratch("export-123.mp4", prefixes))
        assertTrue(ExportFacts.isScratch("mix-456.pcm", prefixes))
        for (old in listOf("export.mp4", "export.gif", "mix.pcm", "mix.m4a"))
            assertTrue(old, ExportFacts.isScratch(old, prefixes))
        assertFalse(ExportFacts.isScratch("export.txt", prefixes))
        assertFalse(ExportFacts.isScratch("thumbs", prefixes))
        assertFalse(ExportFacts.isScratch("mix.wav", prefixes))
    }
}
