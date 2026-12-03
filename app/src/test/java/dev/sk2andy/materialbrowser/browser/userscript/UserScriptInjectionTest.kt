package dev.sk2andy.materialbrowser.browser.userscript

import dev.sk2andy.materialbrowser.shared.topping.ToppingFrameScope
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserScriptInjectionTest {
    @Test
    fun `execution worlds are stable and isolated by script id`() {
        assertTrue(
            UserScriptInjection.executionWorldName("script-a")
                .startsWith("candy.topping."),
        )
        assertNotEquals(
            UserScriptInjection.executionWorldName("script-a"),
            UserScriptInjection.executionWorldName("script-b"),
        )
        assertTrue(
            UserScriptInjection.executionWorldName("script-a") ==
                UserScriptInjection.executionWorldName("script-a"),
        )
    }

    @Test
    fun `frame validation reads url and immutable guard marker in sender world`() {
        val source = UserScriptInjection.frameValidationSource("script-a")

        assertTrue(source.startsWith("JSON.stringify({url:String(location.href)"))
        assertTrue(source.contains("__candy_userscript_allowed:script-a"))
        assertTrue(source.contains("allowed:globalThis["))
        assertTrue(source.endsWith("]===true})"))
    }

    @Test
    fun `guard checks main frame protocol path and excludes before page scripts`() {
        val sources = requireNotNull(
            UserScriptInjection.sources(
                script(body = "window.started = true;"),
            ),
        )

        assertTrue(sources.guardSource.contains("window.top === window.self"))
        assertTrue(sources.guardSource.contains("const __candyFrameScope = \"top\""))
        assertTrue(sources.guardSource.contains("window.location.protocol === \"http:\""))
        assertTrue(sources.guardSource.contains("const __candyMatchUrl = __candyUrl.split(\"#\", 1)[0];"))
        assertTrue(sources.guardSource.contains("some(__candyTestMatch)"))
        assertTrue(sources.guardSource.contains("some(__candyTestFullUrl)"))
        assertTrue(sources.guardSource.contains("writable: false"))
        assertTrue(sources.guardSource.contains("configurable: false"))
        assertTrue(sources.guardSource.contains("enumerable: false"))
        assertTrue(sources.userSource.startsWith("if (this[\"__candy_userscript_allowed:script-id\"] !== true) throw 0;"))
        assertTrue(sources.userSource.contains("window.started = true;"))
        assertFalse(sources.guardSource.contains("window.started = true;"))
        assertFalse(sources.userSource.contains("eval"))
        assertFalse(sources.userSource.contains("DOMContentLoaded"))
    }

    @Test
    fun `guard carries effective same origin and all matching scope`() {
        val sameOrigin = script(body = "window.same = true;").copy(
            declaredFrameScope = ToppingFrameScope.SameOrigin,
            allowedFrameScope = ToppingFrameScope.SameOrigin,
            source = script(body = "window.same = true;").source.replace(
                "// @run-at document-start",
                "// @run-at document-start\n// @candy-frames same-origin",
            ),
        )
        val canonicalSameOrigin = (UserScriptParser.parse(sameOrigin.id, sameOrigin.source) as
            UserScriptParseResult.Accepted).script
        val allSource = sameOrigin.source.replace("same-origin", "all-matching")
        val allMatching = (UserScriptParser.parse("all", allSource) as
            UserScriptParseResult.Accepted).script

        val sameGuard = requireNotNull(UserScriptInjection.sources(canonicalSameOrigin)).guardSource
        val allGuard = requireNotNull(UserScriptInjection.sources(allMatching)).guardSource

        assertTrue(sameGuard.contains("const __candyFrameScope = \"same-origin\""))
        assertTrue(sameGuard.contains("window.top.location.origin === window.location.origin"))
        assertTrue(allGuard.contains("const __candyFrameScope = \"all-matching\""))
    }

    @Test
    fun `raw source stays separate so source syntax cannot escape trusted guard`() {
        val hostileSource = "\";\n}); window.escaped = true; (function() { // trailing"
        val sources = requireNotNull(
            UserScriptInjection.sources(
                script(body = hostileSource, name = "Name \"quoted\""),
            ),
        )

        assertFalse(sources.guardSource.contains(hostileSource))
        assertTrue(sources.userSource.contains(hostileSource))
        assertTrue(sources.guardSource.trimEnd().endsWith("})();"))
        assertTrue(sources.userSource.indexOf("throw 0;") < sources.userSource.indexOf(hostileSource))
    }

    @Test
    fun `syntax error remains confined to separately registered user source`() {
        val sources = requireNotNull(
            UserScriptInjection.sources(
                script(body = "window.broken = ;"),
            ),
        )

        assertFalse(sources.guardSource.contains("window.broken = ;"))
        assertTrue(sources.userSource.contains("window.broken = ;"))
        assertFalse(sources.userSource.contains("catch"))
    }

    @Test
    fun `invalid script produces no injectable sources`() {
        val valid = script(body = "window.ok = true;")

        assertNull(UserScriptInjection.sources(valid.copy(name = "forged")))
    }

    @Test
    fun `resolved requires execute after api and before main source`() {
        val parsed = script(body = "window.main = true;")
        val resolved = parsed.copy(
            requires = listOf(
                UserScriptRequire(
                    url = "https://cdn.example/one.js",
                    source = "window.requiredOne = typeof GM_info !== 'undefined';",
                ),
                UserScriptRequire(
                    url = "https://cdn.example/two.js",
                    source = "window.requiredTwo = true;",
                ),
            ),
            source = parsed.source.replace(
                "// @run-at document-start",
                """
                // @run-at document-start
                // @require https://cdn.example/one.js
                // @require https://cdn.example/two.js
                """.trimIndent(),
            ),
        )
        val sources = requireNotNull(UserScriptInjection.sources(resolved))

        val apiIndex = sources.userSource.indexOf("GM_info")
        val firstIndex = sources.userSource.indexOf("window.requiredOne")
        val secondIndex = sources.userSource.indexOf("window.requiredTwo")
        val mainIndex = sources.userSource.indexOf("window.main")
        assertTrue(apiIndex in 0 until firstIndex)
        assertTrue(firstIndex in 0 until secondIndex)
        assertTrue(secondIndex in 0 until mainIndex)
    }

    @Test
    fun `unresolved dependency produces no injectable sources`() {
        val parsed = script(body = "window.main = true;")
        val source = parsed.source.replace(
            "// @run-at document-start",
            "// @run-at document-start\n// @require https://cdn.example/a.js",
        )
        val unresolved = (UserScriptParser.parse("script-id", source) as UserScriptParseResult.Accepted).script

        assertNull(UserScriptInjection.sources(unresolved))
    }

    @Test
    fun `document-end user source re-checks URL match and exclude rules while document-start does not`() {
        val docStartSources = requireNotNull(UserScriptInjection.sources(script(body = "window.start = true;")))
        assertFalse(docStartSources.userSource.contains("const __candyMatchUrl = __candyUrl.split(\"#\", 1)[0];"))

        val docEndScript = (UserScriptParser.parse(
            id = "doc-end-id",
            source = """
                // ==UserScript==
                // @name Document end check
                // @match https://*.example.com/articles/*
                // @exclude https://*.example.com/articles/private/*
                // @run-at document-end
                // ==/UserScript==
                window.end = true;
            """.trimIndent(),
        ) as UserScriptParseResult.Accepted).script
        val docEndSources = requireNotNull(UserScriptInjection.sources(docEndScript))

        assertTrue(docEndSources.userSource.startsWith("if (this[\"__candy_userscript_allowed:doc-end-id\"] !== true) throw 0;"))
        assertTrue(docEndSources.userSource.contains("const __candyMatchUrl = __candyUrl.split(\"#\", 1)[0];"))
        assertTrue(docEndSources.userSource.contains("some(__candyTestMatch)"))
        assertTrue(docEndSources.userSource.contains("some(__candyTestFullUrl)"))
        assertTrue(docEndSources.userSource.indexOf("some(__candyTestFullUrl)") < docEndSources.userSource.indexOf("window.end = true;"))
        assertFalse(docEndSources.userSource.contains("catch"))
    }

    @Test
    fun `rebuilding user source reflects GM_setValue mutations and clearValues resets`() {
        val valueScript = (UserScriptParser.parse(
            id = "value-script",
            source = """
                // ==UserScript==
                // @name Value script
                // @match https://example.com/*
                // @grant GM_getValue
                // @grant GM_setValue
                // ==/UserScript==
                window.val = GM_getValue("theme", "light");
            """.trimIndent(),
        ) as UserScriptParseResult.Accepted).script

        val initial = requireNotNull(UserScriptInjection.sources(valueScript, emptyMap()))
        assertFalse(initial.userSource.contains("dark"))

        val afterSet = requireNotNull(
            UserScriptInjection.sources(valueScript, mapOf("theme" to "\"dark\"")),
        )
        assertTrue(afterSet.userSource.contains("\"theme\""))
        assertTrue(afterSet.userSource.contains("dark"))

        val afterClear = requireNotNull(UserScriptInjection.sources(valueScript, emptyMap()))
        assertFalse(afterClear.userSource.contains("dark"))
    }

    @Test
    fun `generation check allows in-flight DOCUMENT_START across single matching onPageStarted and rejects stale URLs or extra hops`() {
        // Exact generation match always passes.
        assertTrue(
            UserScriptRuntimeRules.isGenerationValidForFrame(
                capturedGeneration = 3L,
                currentGeneration = 3L,
                frameUrl = "https://example.com/articles/1",
                lastPageStartedUrl = null,
            ),
        )
        // Single intervening onPageStarted for the same URL (ignoring #fragment) allows in-flight DOCUMENT_START.
        assertTrue(
            UserScriptRuntimeRules.isGenerationValidForFrame(
                capturedGeneration = 3L,
                currentGeneration = 4L,
                frameUrl = "https://example.com/articles/1#top",
                lastPageStartedUrl = "https://example.com/articles/1",
            ),
        )
        // Single intervening onPageStarted for a different URL rejects the previous page's message.
        assertFalse(
            UserScriptRuntimeRules.isGenerationValidForFrame(
                capturedGeneration = 3L,
                currentGeneration = 4L,
                frameUrl = "https://example.com/articles/1",
                lastPageStartedUrl = "https://example.com/articles/2",
            ),
        )
        // Missing startingUrl rejects across generation bump.
        assertFalse(
            UserScriptRuntimeRules.isGenerationValidForFrame(
                capturedGeneration = 3L,
                currentGeneration = 4L,
                frameUrl = "https://example.com/articles/1",
                lastPageStartedUrl = null,
            ),
        )
        // Multiple generation bumps reject even if the URL matches (e.g., repeated same-URL reloads).
        assertFalse(
            UserScriptRuntimeRules.isGenerationValidForFrame(
                capturedGeneration = 3L,
                currentGeneration = 5L,
                frameUrl = "https://example.com/articles/1",
                lastPageStartedUrl = "https://example.com/articles/1",
            ),
        )
    }

    private fun script(
        body: String,
        name: String = "Injection test",
    ): UserScript {
        val source = """
            // ==UserScript==
            // @name $name
            // @match https://*.example.com/articles/*
            // @exclude https://private.example.com/*
            // @run-at document-start
            // ==/UserScript==
            $body
        """.trimIndent()
        return (UserScriptParser.parse("script-id", source) as UserScriptParseResult.Accepted).script
    }
}
