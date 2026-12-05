package dev.glassworks.avtransport

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/**
 * XML in and out. Everything this library parses comes off the network, so a document that declares a DTD or an
 * entity is refused before the parser sees it (no external entities, no entity expansion bombs), and the parser
 * is told the same where it supports it. Parsing ignores namespaces and compares local names: control points often
 * send DIDL-Lite with a prefix they never declared, and the prefixes themselves never matter here.
 */
internal object Xml {
    private val DTD = Regex("<!\\s*(DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE)
    private val FEATURES = listOf(
        "http://apache.org/xml/features/disallow-doctype-decl" to true,
        "http://xml.org/sax/features/external-general-entities" to false,
        "http://xml.org/sax/features/external-parameter-entities" to false,
        "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
    )
    private val SILENT = object : ErrorHandler {
        override fun warning(e: SAXParseException) {}
        override fun error(e: SAXParseException) = throw e
        override fun fatalError(e: SAXParseException) = throw e
    }

    /** The root element of [text], or null when it isn't well-formed XML, is too long, or declares a DTD. */
    fun parse(text: String, maxChars: Int = MAX_CHARS): Element? {
        if (text.length > maxChars) return null
        val doc = text.removePrefix("\uFEFF").trimStart()
        if (doc.isEmpty() || DTD.containsMatchIn(doc)) return null
        return try {
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = false
            factory.isValidating = false
            for ((feature, value) in FEATURES) {
                try { factory.setFeature(feature, value) } catch (_: Exception) {} // Android's parser knows few
            }
            try { factory.isXIncludeAware = false } catch (_: Exception) {}
            try { factory.isExpandEntityReferences = false } catch (_: Exception) {}
            val builder = factory.newDocumentBuilder()
            builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
            builder.setErrorHandler(SILENT)
            builder.parse(InputSource(StringReader(doc))).documentElement
        } catch (_: Exception) {
            null
        } catch (_: StackOverflowError) {
            null // absurdly deep nesting
        }
    }

    /** The name without its prefix: `u:Play` is `Play`. */
    fun localName(node: Node): String = node.nodeName.substringAfter(':')

    /** The element children of [element], in order. */
    fun children(element: Element): List<Element> {
        val out = ArrayList<Element>()
        var n = element.firstChild
        while (n != null) {
            if (n is Element) out += n
            n = n.nextSibling
        }
        return out
    }

    /** The first child element named [name] (local name). */
    fun child(element: Element, name: String): Element? = children(element).firstOrNull { localName(it) == name }

    /** The first child element named [name]'s text, trimmed, or null when there's none or it's blank. */
    fun childText(element: Element, name: String): String? = child(element, name)?.textContent?.trim()?.ifEmpty { null }

    /** [text] escaped for element content and attribute values. */
    fun escape(text: String): String {
        val out = StringBuilder(text.length + 16)
        for (c in text) {
            when (c) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                '"' -> out.append("&quot;")
                '\'' -> out.append("&apos;")
                else -> if (c < ' ' && c != '\t' && c != '\n' && c != '\r') out.append(' ') else out.append(c)
            }
        }
        return out.toString()
    }

    /** The longest document parsed: a SOAP request, DIDL-Lite included. */
    const val MAX_CHARS: Int = 128 * 1024
}
