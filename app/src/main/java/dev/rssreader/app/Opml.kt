package dev.rssreader.app

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URI
import java.util.UUID

internal data class OpmlFeed(val title: String, val url: String, val path: List<String>)
internal data class OpmlDocument(
    val folders: List<List<String>>,
    val feeds: List<OpmlFeed>,
    val skipped: Int,
)

internal data class OpmlImport(
    val folders: List<Folder>,
    val feeds: List<FeedSource>,
    val duplicates: Int,
    val skipped: Int,
)

private const val MAX_OUTLINES = 50_000
private const val MAX_BYTES = 5 * 1024 * 1024

internal fun readOpml(input: InputStream): OpmlDocument {
    val bytes = input.readNBytes(MAX_BYTES + 1)
    require(bytes.size <= MAX_BYTES) { "OPML file exceeds 5 MB" }
    val xml = Xml.newPullParser()
    xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
    xml.setInput(bytes.inputStream(), null)
    val folders = mutableListOf<List<String>>()
    val feeds = mutableListOf<OpmlFeed>()
    var skipped = 0
    var body = false
    var outlines = 0

    fun next(): Int {
        val token = xml.nextToken()
        require(token != XmlPullParser.DOCDECL && xml.depth <= 35)
        return token
    }

    fun attribute(key: String) = (0 until xml.attributeCount)
        .firstOrNull { xml.getAttributeName(it).equals(key, ignoreCase = true) }
        ?.let { xml.getAttributeValue(it).trim() }

    fun children(path: List<String>) {
        val depth = xml.depth
        while (true) {
            when (next()) {
                XmlPullParser.END_TAG -> return
                XmlPullParser.END_DOCUMENT -> error("Incomplete OPML")
                XmlPullParser.START_TAG -> {
                    require(xml.depth == depth + 1 && xml.name == "outline")
                    require(++outlines <= MAX_OUTLINES && path.size <= 32)
                    val title = attribute("text").orEmpty().ifBlank { attribute("title").orEmpty() }
                    require(title.length <= 2048 && path.sumOf { it.length } <= 4096)
                    val url = attribute("xmlUrl")
                    val type = attribute("type").orEmpty().lowercase()
                    val childPath = when {
                        url != null || type in setOf("rss", "atom") -> {
                            val normalized = url?.let(::normalizeFeedUrl)
                            if (normalized == null) skipped++
                            else feeds += OpmlFeed(title.ifBlank { URI(normalized).host }, normalized, path)
                            path
                        }
                        title.isBlank() || type in setOf("link", "include") -> {
                            skipped++
                            path
                        }
                        else -> (path + title).also { folders.add(it) }
                    }
                    children(childPath)
                }
            }
        }
    }

    var root = false
    while (next() != XmlPullParser.END_DOCUMENT) {
        if (xml.eventType != XmlPullParser.START_TAG) continue
        when (xml.depth) {
            1 -> {
                require(!root && xml.name == "opml")
                root = true
            }
            2 -> when (xml.name) {
                "head" -> Unit
                "body" -> {
                    require(!body)
                    body = true
                    children(emptyList())
                }
                else -> error("Unexpected OPML element")
            }
        }
    }
    require(root && body)
    return OpmlDocument(folders, feeds, skipped)
}

// Resolve relative to the current library. Never replace or move a matching subscription.
internal fun planOpml(doc: OpmlDocument, existing: List<Folder>, feeds: List<FeedSource>): OpmlImport {
    val known = feeds.mapNotNullTo(hashSetOf()) { normalizeFeedUrl(it.url) }
    val names = existing.mapTo(hashSetOf()) { it.name.lowercase() }
    val byParent = existing.associateBy { it.parent to (it.leaf ?: it.name).lowercase() }.toMutableMap()
    val added = mutableListOf<Folder>()
    var position = (existing.maxOfOrNull { it.position } ?: -1) + 1
    fun resolve(path: List<String>): String {
        var parent: String? = null
        for (part in path.ifEmpty { listOf("Unfiled") }) {
            val key = parent to part.lowercase()
            val folder = byParent.getOrPut(key) {
                val base = if (parent == null) part else "$parent › $part"
                var name = base
                var suffix = 2
                while (!names.add(name.lowercase())) name = "$base (${suffix++})"
                Folder(name, position++, parent, part.takeIf { parent != null || name != part }).also { added.add(it) }
            }
            parent = folder.name
        }
        return checkNotNull(parent)
    }
    doc.folders.forEach { resolve(it) }
    val fresh = doc.feeds.filter { known.add(it.url) }.map {
        FeedSource(UUID.randomUUID().toString(), it.title, resolve(it.path), it.url)
    }
    return OpmlImport(added, fresh, doc.feeds.size - fresh.size, doc.skipped)
}

internal class OpmlLimitException : Exception()

// Validate the exact output against the reader before writing to the chosen document.
internal fun exportBytes(folders: List<Folder>, feeds: List<FeedSource>): ByteArray {
    if (folders.size + feeds.size > MAX_OUTLINES) throw OpmlLimitException()
    val buffer = object : ByteArrayOutputStream() {
        override fun write(b: Int) {
            if (size() >= MAX_BYTES) throw OpmlLimitException()
            super.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len > MAX_BYTES - size()) throw OpmlLimitException()
            super.write(b, off, len)
        }
    }
    writeOpml(buffer, folders, feeds)
    val bytes = buffer.toByteArray()
    val restored = readOpml(bytes.inputStream())
    check(restored.feeds.size == feeds.size && restored.folders.size == folders.size)
    return bytes
}

private fun writeOpml(output: OutputStream, folders: List<Folder>, feeds: List<FeedSource>) {
    val xml = Xml.newSerializer()
    xml.setOutput(output, "UTF-8")
    xml.startDocument("UTF-8", true)
    xml.startTag(null, "opml").attribute(null, "version", "2.0")
    xml.startTag(null, "head").startTag(null, "title").text("RSS Reader")
        .endTag(null, "title").endTag(null, "head")
    xml.startTag(null, "body")
    val grouped = feeds.groupBy { it.category }
    val children = folders.groupBy { it.parent }
    fun writeFolder(folder: Folder) {
        xml.startTag(null, "outline").attribute(null, "text", folder.leaf ?: folder.name)
        for (feed in grouped[folder.name].orEmpty()) {
            xml.startTag(null, "outline").attribute(null, "type", "rss")
                .attribute(null, "text", feed.name)
                .attribute(null, "xmlUrl", feed.url).endTag(null, "outline")
        }
        children[folder.name].orEmpty().forEach { writeFolder(it) }
        xml.endTag(null, "outline")
    }
    children[null].orEmpty().forEach { writeFolder(it) }
    xml.endTag(null, "body").endTag(null, "opml")
    xml.endDocument()
}
