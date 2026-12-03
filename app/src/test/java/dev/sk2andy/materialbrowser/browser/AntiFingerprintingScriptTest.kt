package dev.sk2andy.materialbrowser.browser

import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class AntiFingerprintingScriptTest {
    @Test
    fun `script standardizes high entropy surfaces and partitions canvas noise`() {
        val script = AntiFingerprintingScript.create("0123456789abcdef")

        assertTrue(script.contains("hardwareConcurrency"))
        assertTrue(script.contains("deviceMemory"))
        assertTrue(script.contains("platformVersion"))
        assertTrue(script.contains("location?.hostname"))
        assertTrue(script.contains("getImageData"))
        assertTrue(script.contains("toDataURL"))
        assertTrue(script.contains("toBlob"))
        assertTrue(script.contains("ANGLE (Google, Vulkan)"))
        assertFalse(script.contains("Pixel 9"))
    }

    @Test
    fun `script hardens iframes, offscreen canvas, and audio channel data`() {
        val script = AntiFingerprintingScript.create("0123456789abcdef")

        assertTrue(script.contains("const patched = new WeakSet()"))
        assertTrue(script.contains("HTMLIFrameElement"))
        assertTrue(script.contains("contentWindow"))
        assertTrue(script.contains("contentDocument"))
        assertTrue(script.contains("OffscreenCanvasRenderingContext2D"))
        assertTrue(script.contains("OffscreenCanvas"))
        assertTrue(script.contains("convertToBlob"))
        assertTrue(script.contains("AudioBuffer"))
        assertTrue(script.contains("getChannelData"))
        assertTrue(script.contains("copyFromChannel"))
        assertTrue(script.contains("perturbedAudioBuffers"))
        assertTrue(script.contains("HTMLFrameElement"))
        assertTrue(script.contains("HTMLObjectElement"))
        assertTrue(script.contains("uaFullVersion"))
        assertTrue(script.contains("fullVersionList"))
        assertTrue(script.contains("formFactors"))
        assertTrue(script.contains("configurable: false"))
        assertTrue(script.contains("writable: false"))
        assertFalse("perturbPixels must not use self-inverse XOR ^= 1", script.contains("^= 1"))
    }

    @Test
    fun `perturbPixels flips direction at channel boundaries and stays non-self-inverse`() {
        assumeTrue("node runtime is required for JS execution tests", isNodeRuntimeAvailable())

        val scriptsJson = (0 until 64).joinToString(prefix = "[", postfix = "]") { index ->
            val seed = "seed_${index.toString().padStart(16, '0')}"
            JSONObject.quote(AntiFingerprintingScript.create(seed))
        }
        val harness = """
            const assert = require("node:assert/strict");
            const vm = require("node:vm");
            const scripts = $scriptsJson;

            for (const script of scripts) {
              function CanvasRenderingContext2D() {}
              CanvasRenderingContext2D.prototype.getImageData = function (pixels) {
                return { data: pixels };
              };
              CanvasRenderingContext2D.prototype.putImageData = function () {};
              function Navigator() {}
              Object.defineProperty(Navigator.prototype, "hardwareConcurrency", {
                configurable: true,
                enumerable: true,
                get() { return 16; },
              });
              function Screen() {}
              Object.defineProperty(Screen.prototype, "colorDepth", {
                configurable: true,
                enumerable: true,
                get() { return 30; },
              });
              const context = vm.createContext({
                location: { hostname: "example.test" },
                screen: { width: 1080, height: 2400 },
                Navigator,
                Screen,
                CanvasRenderingContext2D,
              });
              context.globalThis = context;
              context.window = context;

              vm.runInContext(script, context);

              const ctx = new context.CanvasRenderingContext2D();
              for (const boundary of [
                [255, 0, 0, 255],
                [0, 0, 0, 255],
                [255, 255, 255, 255],
              ]) {
                const input = new Uint8ClampedArray(boundary);
                const out = ctx.getImageData(input).data;
                const changed =
                  out[0] !== boundary[0] || out[1] !== boundary[1] || out[2] !== boundary[2];
                assert.equal(changed, true, "Opaque boundary pixel must always be perturbed");
                assert.equal(out[3], 255, "Alpha channel must remain untouched");
              }

              const transparent = new Uint8ClampedArray([255, 0, 0, 0]);
              const transparentOut = ctx.getImageData(transparent).data;
              assert.deepEqual(Array.from(transparentOut), [255, 0, 0, 0]);

              const mid = new Uint8ClampedArray([128, 128, 128, 255]);
              ctx.getImageData(mid);
              const afterFirst = Array.from(mid);
              assert.notDeepEqual(afterFirst, [128, 128, 128, 255]);
              ctx.getImageData(mid);
              assert.notDeepEqual(
                Array.from(mid),
                [128, 128, 128, 255],
                "Repeated perturbation on non-boundary pixel must not self-invert",
              );
            }
            console.log("OK");
        """.trimIndent()

        val result = runNodeHarness(harness)
        assertEquals("Node JS harness failed:\n${result.output}", 0, result.exitCode)
        assertTrue(result.output.contains("OK"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `script rejects unsafe seed interpolation`() {
        AntiFingerprintingScript.create("');alert(1);//")
    }

    private data class NodeResult(val exitCode: Int, val output: String)

    private fun isNodeRuntimeAvailable(): Boolean = try {
        val process = ProcessBuilder("node", "--version")
            .redirectErrorStream(true)
            .start()
        process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0
    } catch (_: Exception) {
        false
    }

    private fun runNodeHarness(script: String): NodeResult {
        val process = ProcessBuilder("node")
            .redirectErrorStream(true)
            .start()
        process.outputStream.use { stdin ->
            stdin.write(script.toByteArray(StandardCharsets.UTF_8))
        }
        val output = process.inputStream.bufferedReader(StandardCharsets.UTF_8).readText()
        val finished = process.waitFor(15, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            return NodeResult(-1, "Timed out waiting for node:\n$output")
        }
        return NodeResult(process.exitValue(), output)
    }
}
