package com.bubbl.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverStoreTest {

    @Test fun fileNameUsesDeterministicSha1Hash() {
        val key = "content://com.android.externalstorage.documents/document/primary%3ABook.cbz"
        val name = CoverStore.fileNameFor(key)
        assertEquals(name, CoverStore.fileNameFor(key))
        assertTrue(name.endsWith(".jpg"))
        assertEquals(44, name.length)
        assertNotEquals(name, CoverStore.fileNameFor("$key#2"))
    }

    @Test fun sha1MatchesKnownDigest() {
        assertEquals(
            "a9993e364706816aba3e25717850c26c9cd0d89d.jpg",
            CoverStore.fileNameFor("abc")
        )
    }

    @Test fun computeInSampleSizePicksPowerOfTwo() {
        assertEquals(1, CoverStore.computeInSampleSize(240, 240))
        assertEquals(1, CoverStore.computeInSampleSize(180, 240))
        assertEquals(2, CoverStore.computeInSampleSize(480, 240))
        assertEquals(4, CoverStore.computeInSampleSize(1000, 240))
        assertEquals(8, CoverStore.computeInSampleSize(2000, 240))
        assertEquals(1, CoverStore.computeInSampleSize(0, 240))
    }

    @Test fun scaledHeightPreservesAspectRatio() {
        assertEquals(360, CoverStore.scaledHeight(1000, 1500, 240))
        assertEquals(1, CoverStore.scaledHeight(1000, 1, 240))
    }
}
