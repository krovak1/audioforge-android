package cz.marek.audioforge

import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** Soubor nebo složka v cloudu; path začíná lomítkem a není kódovaná. */
data class Entry(val name: String, val path: String, val dir: Boolean, val size: Long = 0, val mtime: Long = 0)

object DavXml {
    const val QUERY = "<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\"><d:prop><d:resourcetype/><d:getcontentlength/>" +
        "<d:getlastmodified/></d:prop></d:propfind>"

    fun decode(s: String): String = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")

    /** Složky první, potom podle názvu. [prefix] = cesta v adrese účtu, [self] = právě vypisovaná složka. */
    fun parse(xml: ByteArray, prefix: String, self: String): List<Entry> {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        val l = f.newDocumentBuilder().parse(xml.inputStream()).getElementsByTagNameNS("DAV:", "response")
        val pre = decode(prefix).trimEnd('/')
        val me = "/" + self.trim('/')
        val out = ArrayList<Entry>()
        for (i in 0 until l.length) {
            val e = l.item(i) as Element
            fun t(n: String) = e.getElementsByTagNameNS("DAV:", n).let { if (it.length > 0) it.item(0).textContent.trim() else "" }
            var p = t("href")
            if ("://" in p) p = "/" + p.substringAfter("://").substringAfter('/', "")
            p = decode(p)
            if (pre.isNotEmpty() && p.startsWith(pre)) p = p.substring(pre.length)
            p = "/" + p.trim('/')
            if (p == me) continue
            out += Entry(p.substringAfterLast('/'), p, e.getElementsByTagNameNS("DAV:", "collection").length > 0,
                t("getcontentlength").toLongOrNull() ?: 0, date(t("getlastmodified")))
        }
        return sort(out)
    }

    fun sort(l: List<Entry>) = l.sortedWith(compareBy({ !it.dir }, { fold(it.name) }))

    private fun date(s: String): Long = runCatching {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }.parse(s)!!.time
    }.getOrDefault(0)
}
