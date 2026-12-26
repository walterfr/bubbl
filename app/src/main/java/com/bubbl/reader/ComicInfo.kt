package com.bubbl.reader

import java.io.ByteArrayInputStream
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException

/**
 * Parser mínimo de metadados `ComicInfo.xml` (padrão ComicRack/CBZ).
 * Usa `DocumentBuilderFactory` com DTD e entidades externas desabilitadas para rodar
 * com segurança tanto no Android quanto em testes JVM.
 */
object ComicInfo {

    data class Info(
        val series: String? = null,
        val number: String? = null,
        val volume: String? = null,
        val title: String? = null
    ) {
        fun displayTitle(): String? {
            val s = series?.trim()?.takeIf { it.isNotEmpty() }
            val n = number?.trim()?.takeIf { it.isNotEmpty() }
            val v = volume?.trim()?.takeIf { it.isNotEmpty() }
            val t = title?.trim()?.takeIf { it.isNotEmpty() }

            val head = when {
                s != null && n != null -> "$s #$n"
                s != null && v != null -> "$s Vol.$v"
                s != null -> s
                else -> null
            }
            return when {
                head != null && t != null -> "$head — $t"
                head != null -> head
                t != null -> t
                else -> null
            }
        }
    }

    fun parse(bytes: ByteArray): Info? {
        if (bytes.isEmpty()) return null
        return runCatching {
            val factory = newSafeFactory()
            val builder = factory.newDocumentBuilder().apply {
                setEntityResolver { _, _ -> InputSource(StringReader("")) }
                setErrorHandler(quietErrorHandler)
            }
            val doc = builder.parse(ByteArrayInputStream(bytes))
            val root = doc.documentElement ?: return null

            var series: String? = null
            var number: String? = null
            var volume: String? = null
            var title: String? = null

            val children = root.childNodes
            for (i in 0 until children.length) {
                val node = children.item(i)
                if (node.nodeType != Node.ELEMENT_NODE) continue
                val text = node.textContent?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                when (node.nodeName) {
                    "Series" -> if (series == null) series = text
                    "Number" -> if (number == null) number = text
                    "Volume" -> if (volume == null) volume = text
                    "Title" -> if (title == null) title = text
                }
            }
            val info = Info(series = series, number = number, volume = volume, title = title)
            if (info.displayTitle() == null) null else info
        }.getOrNull()
    }

    private fun newSafeFactory(): DocumentBuilderFactory {
        val f = DocumentBuilderFactory.newInstance()
        f.isExpandEntityReferences = false
        runCatching { f.isXIncludeAware = false }
        val features = listOf(
            XMLConstants.FEATURE_SECURE_PROCESSING to true,
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
            "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false
        )
        for ((name, value) in features) {
            runCatching { f.setFeature(name, value) }
        }
        return f
    }

    private val quietErrorHandler = object : ErrorHandler {
        override fun warning(e: SAXParseException?) = Unit
        override fun error(e: SAXParseException?) = Unit
        override fun fatalError(e: SAXParseException?) = Unit
    }
}
