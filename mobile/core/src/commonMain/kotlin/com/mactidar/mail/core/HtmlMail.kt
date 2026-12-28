package com.mactidar.mail.core

import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.safety.Cleaner
import com.fleeksoft.ksoup.safety.Safelist

/**
 * Makes HTML mail safe to show: the rules of components/mail/live/sanitize.ts, but as an allowlist.
 * The result is shown in a web view with JavaScript off, so this is the first of two locks.
 */
object HtmlMail {
    class Safe(val html: String, val blockedImages: Int, val links: Int, val suspiciousLinks: Int)

    private val remoteStyle = Regex("(?:url|image-set|image|cross-fade|src)\\s*\\(|expression|@import|javascript:|\\\\", RegexOption.IGNORE_CASE)
    private val embedded = Regex("^data:image/(png|jpe?g|gif|webp);base64,", RegexOption.IGNORE_CASE)
    private val https = Regex("^https://", RegexOption.IGNORE_CASE)
    private val link = Regex("^(https?:|mailto:)", RegexOption.IGNORE_CASE)
    private val hostInText = Regex("^(?:https?://)?(?:www\\.)?((?:[a-z0-9-]+\\.)+[a-z]{2,})(?:[/:?#]\\S*)?$")

    fun linkHost(href: String): String? {
        val rest = Regex("^https?://", RegexOption.IGNORE_CASE).find(href.trim())?.let { href.trim().substring(it.range.last + 1) } ?: return null
        val authority = rest.takeWhile { it !in "/?#\\" }.substringAfterLast('@').substringBefore(':')
        return authority.lowercase().removePrefix("www.").ifEmpty { null }
    }

    /** The text names one site and the link goes to another (subdomains of the named site are fine). */
    fun isMismatched(text: String, href: String): Boolean {
        val claimed = hostInText.matchEntire(text.trim().lowercase())?.groupValues?.get(1) ?: return false
        val real = linkHost(href) ?: return false
        return !(real == claimed || real.endsWith(".$claimed"))
    }

    private val allowed = Safelist.relaxed()
        .addTags("font", "center", "hr", "s", "del", "ins", "address", "article", "section", "header", "footer", "main", "figure", "figcaption", "details", "summary", "big", "tt", "abbr", "bdi", "bdo", "wbr")
        .addAttributes(":all", "style", "title", "dir", "lang", "align", "valign", "width", "height", "bgcolor", "data-mt-link")
        .addAttributes("table", "border", "cellpadding", "cellspacing", "role")
        .addAttributes("font", "color", "face", "size")
        .addProtocols("a", "href", "http", "https", "mailto")
        .addProtocols("img", "src", "https", "data")

    fun sanitize(html: String, inlineImages: Map<String, String> = emptyMap(), links: Boolean = false, images: Boolean = false): Safe {
        var blocked = 0
        var linkCount = 0
        var suspicious = 0
        val doc: Document = Ksoup.parse(html)
        doc.select("script,style,noscript,template,title").remove()
        for (img in doc.select("img")) {
            val src = img.attr("src").trim()
            img.removeAttr("srcset")
            val cid = if (src.startsWith("cid:", ignoreCase = true)) src.drop(4).trim('<', '>') else null
            when {
                cid != null && inlineImages[cid]?.let(embedded::containsMatchIn) == true -> img.attr("src", inlineImages.getValue(cid))
                embedded.containsMatchIn(src) -> {}
                images && https.containsMatchIn(src) -> {}
                else -> { if (src.isNotEmpty()) blocked++; img.removeAttr("src") }
            }
        }
        for (el in doc.select("[background]")) { blocked++; el.removeAttr("background") }
        for (el in doc.select("[style]")) if (remoteStyle.containsMatchIn(el.attr("style"))) {
            if (Regex("url|image|cross-fade|src", RegexOption.IGNORE_CASE).containsMatchIn(el.attr("style"))) blocked++
            el.removeAttr("style")
        } else if (el.attr("style").contains("position", ignoreCase = true)) el.attr("style", el.attr("style").split(';').filterNot { it.trim().startsWith("position", ignoreCase = true) }.joinToString(";"))
        for (el in doc.select("[data-mt-link]")) el.removeAttr("data-mt-link")
        for (a in doc.select("a[href]")) {
            val href = a.attr("href").trim()
            if (!link.containsMatchIn(href)) { a.removeAttr("href"); continue }
            linkCount++
            val bad = isMismatched(a.text(), href)
            if (bad) suspicious++
            if (!links) { a.removeAttr("href"); a.attr("data-mt-link", "off") } else if (bad) a.attr("data-mt-link", "suspicious")
        }
        val clean = Cleaner(allowed).clean(doc)
        clean.outputSettings().prettyPrint(false)
        return Safe(clean.body().html(), if (images) 0 else blocked, linkCount, suspicious)
    }

    /** Readable text from an HTML-only message, for previews, search and quoting. */
    fun toText(html: String): String {
        val doc = Ksoup.parse(html)
        doc.select("script,style,head,title").remove()
        for (br in doc.select("br")) br.after("\u0001")
        for (block in doc.select("p,div,tr,li,h1,h2,h3,h4,blockquote")) block.after("\u0001")
        return (doc.body() as Element).text().split('\u0001').joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
    }

    /** Plain text split into words and links, so both follow the same rules as HTML mail. */
    fun splitLinks(text: String): List<Pair<String, Boolean>> {
        val out = mutableListOf<Pair<String, Boolean>>()
        var last = 0
        for (m in Regex("\\bhttps?://[^\\s<>\"')\\]]+[^\\s<>\"')\\].,;:!?]", RegexOption.IGNORE_CASE).findAll(text)) {
            if (m.range.first > last) out += text.substring(last, m.range.first) to false
            out += m.value to true
            last = m.range.last + 1
        }
        if (last < text.length) out += text.substring(last) to false
        return out
    }
}
