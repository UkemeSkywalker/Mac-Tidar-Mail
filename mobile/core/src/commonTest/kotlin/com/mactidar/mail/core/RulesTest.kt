package com.mactidar.mail.core

import kotlin.test.*

class RulesTest {
    private fun clean(html: String, links: Boolean = false, images: Boolean = false, inline: Map<String, String> = emptyMap()) = HtmlMail.sanitize(html, inline, links, images)

    @Test fun removesAnythingThatRuns() {
        for (bad in listOf("<script>alert(1)</script>", "<img src=x onerror=alert(1)>", "<svg onload=alert(1)>", "<iframe src='https://x.example'></iframe>", "<form action='https://x.example'><input name=p></form>",
            "<a href='javascript:alert(1)'>x</a>", "<a href=' java\nscript:alert(1)'>x</a>", "<style>@import url(https://x.example)</style>", "<link rel=stylesheet href=https://x.example>", "<meta http-equiv=refresh content='0;url=https://x.example'>",
            "<base href='https://x.example'>", "<object data=x></object>", "<video src='https://x.example/v'></video>", "<div style='background:url(https://x.example/t)'>x</div>", "<div style='background:\\75rl(https://x.example/t)'>x</div>", "<div style='background-image:image-set(\"https://x.example/t\" 1x)'>x</div>",
            "<math><mtext><table><mglyph><style><img src=x onerror=alert(1)></style></mglyph></table></mtext></math>", "<noscript><p title='</noscript><img src=x onerror=alert(1)>'></noscript>", "<table background='https://x.example/t'><tr><td>x</td></tr></table>")) {
            val html = clean("<p>hi</p>$bad", links = true, images = true).html.lowercase()
            for (word in listOf("alert", "script:", "onerror", "onload", "iframe", "<form", "<input", "<style", "<link", "<meta", "<base", "<object", "<video", "url(", "image-set", "75rl", "background=", "<svg")) assertFalse(word in html, "$word survived in: $html (from $bad)")
            assertTrue("hi" in html)
        }
    }

    @Test fun linksAndImagesStayOffUntilAsked() {
        val html = "<p><a href='https://shop.example/x'>Shop</a> <img src='https://shop.example/t.gif'><img src='http://shop.example/u.gif'></p>"
        val off = clean(html)
        assertFalse("href" in off.html || "src=" in off.html)
        assertEquals(1, off.links); assertEquals(2, off.blockedImages)
        val on = clean(html, links = true, images = true)
        assertTrue("https://shop.example/x" in on.html && "https://shop.example/t.gif" in on.html)
        assertFalse("http://shop.example/u.gif" in on.html, "plain http image")
    }

    @Test fun flagsLinksThatLie() {
        assertEquals(1, clean("<a href='https://evil.example'>paypal.com</a>").suspiciousLinks)
        assertEquals(0, clean("<a href='https://www.paypal.com/x'>paypal.com</a>").suspiciousLinks)
        assertEquals("evil.example", HtmlMail.linkHost("https://paypal.com@evil.example/x"))
        assertTrue(HtmlMail.isMismatched("https://bank.example/login", "https://bank.example.evil.example"))
    }

    @Test fun showsInlineImages() {
        val png = "data:image/png;base64,AAAA"
        assertTrue(png in clean("<img src='cid:logo'>", inline = mapOf("logo" to png)).html)
        assertFalse("text/html" in clean("<img src='cid:logo'>", inline = mapOf("logo" to "data:text/html;base64,AAAA")).html)
    }

    @Test fun turnsHtmlIntoText() {
        assertEquals("Hello\nWorld", HtmlMail.toText("<style>x</style><p>Hello</p><p>World</p>"))
        assertEquals(listOf("see " to false, "https://a.example/b" to true, "." to false), HtmlMail.splitLinks("see https://a.example/b."))
    }

    @Test fun names() {
        assertTrue(Rules.misleadingName("ceo@bank.example", "x@evil.example"))
        assertTrue(Rules.misleadingName("Mac-Tidar Support", "x@evil.example"))
        assertFalse(Rules.misleadingName("Mac Tidar", "hello@mactidar.com"))
        assertFalse(Rules.misleadingName("Zoë", "zoe@a.example"))
        assertTrue(Rules.isRiskyFile("invoice.pdf.EXE ")); assertFalse(Rules.isRiskyFile("photo.png"))
        assertEquals("+2348012345678", Rules.e164("234", "0801 234 5678"))
        assertTrue(Rules.password("Abcdef1!").ok); assertFalse(Rules.password("abcdef1!").ok)
    }

    @Test fun recoveryCodes() {
        val code = Recovery.newCode()
        assertEquals(13, code.split('-').size)
        assertEquals(code, Recovery.normalize(code.lowercase().replace("-", " ").replace('0', 'o').replace('1', 'l')))
        assertEquals(code, Recovery.parse(Recovery.file("a@mactidar.com", code, "ff")).code)
        assertFailsWith<Recovery.Invalid> { Recovery.normalize(code.dropLast(1)) }
        // The web app encodes 32 zero bytes the same way.
        assertEquals(List(13) { "0000" }.joinToString("-"), Recovery.newCode(ByteArray(32)))
    }
}
