package com.bubbl.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ComicInfoTest {

    @Test fun fullXmlFormatsSeriesNumberAndTitle() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <ComicInfo>
                <Title>Romance Dawn</Title>
                <Series>One Piece</Series>
                <Number>1</Number>
                <Volume>1</Volume>
            </ComicInfo>
        """.trimIndent().toByteArray()

        val info = ComicInfo.parse(xml)
        assertNotNull(info)
        assertEquals("One Piece #1 — Romance Dawn", info?.displayTitle())
    }

    @Test fun partialSeriesAndNumber() {
        val xml = """
            <ComicInfo>
                <Series>Naruto</Series>
                <Number>42</Number>
            </ComicInfo>
        """.trimIndent().toByteArray()

        val info = ComicInfo.parse(xml)
        assertEquals("Naruto #42", info?.displayTitle())
    }

    @Test fun seriesAndVolumeFallback() {
        val xml = """
            <ComicInfo>
                <Series>Akira</Series>
                <Volume>3</Volume>
            </ComicInfo>
        """.trimIndent().toByteArray()

        val info = ComicInfo.parse(xml)
        assertEquals("Akira Vol.3", info?.displayTitle())
    }

    @Test fun titleOnly() {
        val xml = """
            <ComicInfo>
                <Title>The Killing Joke</Title>
            </ComicInfo>
        """.trimIndent().toByteArray()

        val info = ComicInfo.parse(xml)
        assertEquals("The Killing Joke", info?.displayTitle())
    }

    @Test fun malformedXmlReturnsNull() {
        val bad = "<ComicInfo><Series>Unclosed".toByteArray()
        assertNull(ComicInfo.parse(bad))
    }

    @Test fun emptyReturnsNull() {
        assertNull(ComicInfo.parse(ByteArray(0)))
        assertNull(ComicInfo.parse("<ComicInfo><Series>   </Series></ComicInfo>".toByteArray()))
    }

    @Test fun doctypeIsRejectedSafely() {
        val xxe = """
            <?xml version="1.0"?>
            <!DOCTYPE ComicInfo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
            <ComicInfo><Title>&xxe;</Title></ComicInfo>
        """.trimIndent().toByteArray()

        assertNull(ComicInfo.parse(xxe))
    }
}
