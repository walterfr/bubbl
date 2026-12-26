package com.bubbl.reader

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NaturalOrderTest {
    @Test fun sortsPagesNumerically() {
        val input = listOf("p10.jpg", "p2.jpg", "p1.jpg", "p10a.jpg")
        val sorted = input.sortedWith(PageLoader.naturalOrder)
        assertEquals(listOf("p1.jpg", "p2.jpg", "p10.jpg", "p10a.jpg"), sorted)
    }

    @Test fun leadingZerosCompareByValue() {
        // 01 e 1 têm mesmo valor (empate); 2 vem depois; 10 por último
        assertEquals(0, PageLoader.compareNatural("01.jpg", "1.jpg"))
        assert(PageLoader.compareNatural("1.jpg", "2.jpg") < 0)
        assert(PageLoader.compareNatural("02.jpg", "10.jpg") < 0)
    }

    @Test fun deepFolderPathsCompare() {
        val a = "vol1/ch2/003.png"
        val b = "vol1/ch10/001.png"
        assert(PageLoader.compareNatural(a, b) < 0) // ch2 antes de ch10
    }

    @Test fun cacheManifestReusesExactOrderOnHit() {
        val dir = Files.createTempDirectory("bubbl_cache_test").toFile()
        try {
            // Simula extração ZIP onde índice do stream (00000_, 00001_) difere da ordem natural das entradas
            val f10 = File(dir, "00000_p10.jpg").apply { writeText("img10") }
            val f2 = File(dir, "00001_p2.jpg").apply { writeText("img2") }
            val f1 = File(dir, "00002_p1.jpg").apply { writeText("img1") }
            val ordered = listOf(f1, f2, f10)

            PageLoader.writeCacheManifest(dir, "content://comics/book1.cbz", ordered)

            val cached = PageLoader.cachedPagesIn(dir, "content://comics/book1.cbz")
            assertEquals(ordered, cached)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun cacheManifestReturnsNullWhenSourceDiffers() {
        val dir = Files.createTempDirectory("bubbl_cache_test").toFile()
        try {
            val f1 = File(dir, "00000.jpg").apply { writeText("img1") }
            PageLoader.writeCacheManifest(dir, "content://comics/book1.cbz", listOf(f1))

            assertNull(PageLoader.cachedPagesIn(dir, "content://comics/book2.cbz"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun cacheManifestReturnsNullWhenFileMissingOrNoManifest() {
        val dir = Files.createTempDirectory("bubbl_cache_test").toFile()
        try {
            assertNull(PageLoader.cachedPagesIn(dir, "content://comics/book1.cbz"))

            val f1 = File(dir, "00000.jpg").apply { writeText("img1") }
            val f2 = File(dir, "00001.jpg").apply { writeText("img2") }
            PageLoader.writeCacheManifest(dir, "content://comics/book1.cbz", listOf(f1, f2))

            f2.delete()
            assertNull(PageLoader.cachedPagesIn(dir, "content://comics/book1.cbz"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun cachedTitleRoundTrip() {
        val dir = Files.createTempDirectory("bubbl_title_test").toFile()
        try {
            assertNull(PageLoader.readCachedTitle(dir))
            PageLoader.writeCachedTitle(dir, "One Piece #1 — Romance Dawn")
            assertEquals("One Piece #1 — Romance Dawn", PageLoader.readCachedTitle(dir))
        } finally {
            dir.deleteRecursively()
        }
    }
}
