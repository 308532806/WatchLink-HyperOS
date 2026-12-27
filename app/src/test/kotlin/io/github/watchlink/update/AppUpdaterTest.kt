package io.github.watchlink.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {
    @Test
    fun zipMagicCheckAcceptsPkHeaderAndRejectsShortOrHtmlPayloads() {
        assertTrue(AppUpdater.hasZipMagic(byteArrayOf(0x50, 0x4B, 0x03, 0x04)))
        assertTrue(AppUpdater.hasZipMagic(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)))
        assertFalse(AppUpdater.hasZipMagic(byteArrayOf(0x50, 0x4B, 0x03)))
        assertFalse(AppUpdater.hasZipMagic("<htm".toByteArray()))
        assertFalse(AppUpdater.hasZipMagic(byteArrayOf()))
    }
}
