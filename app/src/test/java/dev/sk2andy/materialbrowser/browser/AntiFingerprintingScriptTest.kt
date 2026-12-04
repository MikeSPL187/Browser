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
        assertTrue(script.contains("WebGLRenderingContext"))
        assertTrue(script.contains("WebGL2RenderingContext"))
        assertTrue(script.contains("readPixels"))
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
        assertTrue(script.contains("configurable: true"))
        assertTrue(script.contains("writable: true"))
        assertFalse(script.contains("configurable: false"))
        assertFalse(script.contains("writable: false"))
        assertFalse("perturbPixels must not use self-inverse XOR ^= 1", script.contains("^= 1"))
    }

    @Test
    fun `exempt hosts skip anti-fingerprinting prototype overrides cleanly`() {
        assumeTrue("node runtime is required for JS execution tests", isNodeRuntimeAvailable())

        val scriptJson = JSONObject.quote(
            AntiFingerprintingScript.create(
                sessionSeed = "0123456789abcdef",
                exemptHosts = setOf("accounts.google.com", "paused.example"),
            ),
        )
        val harness = """
            const assert = require("node:assert/strict");
            const vm = require("node:vm");
            const script = $scriptJson;

            function runForHost(hostname) {
              function Navigator() {}
              Object.defineProperty(Navigator.prototype, "hardwareConcurrency", {
                configurable: true,
                enumerable: true,
                get() { return 12; },
              });
              const context = vm.createContext({
                location: { hostname },
                screen: { width: 1080, height: 2400 },
                Navigator,
              });
              context.globalThis = context;
              context.window = context;
              vm.runInContext(script, context);
              return new context.Navigator().hardwareConcurrency;
            }

            assert.equal(runForHost("accounts.google.com"), 12);
            assert.equal(runForHost("sub.paused.example"), 12);
            assert.equal(runForHost("tracker.example"), 4);
            console.log("OK");
        """.trimIndent()

        val result = runNodeHarness(harness)
        assertEquals("Node JS harness failed:\n${result.output}", 0, result.exitCode)
        assertTrue(result.output.contains("OK"))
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
              function WebGLRenderingContext() {}
              WebGLRenderingContext.prototype.getParameter = function (p) { return "real-" + p; };
              WebGLRenderingContext.prototype.readPixels = function (x, y, w, h, fmt, type, pixels) {
                if (pixels && typeof pixels.set === "function") {
                  pixels.set([128, 128, 128, 255], 0);
                }
              };
              function WebGL2RenderingContext() {}
              WebGL2RenderingContext.prototype.getParameter = function (p) { return "real2-" + p; };
              WebGL2RenderingContext.prototype.readPixels = function (x, y, w, h, fmt, type, pixels, dstOffset) {
                if (pixels && typeof pixels.set === "function") {
                  pixels.set([200, 100, 50, 255], dstOffset || 0);
                }
              };
              const context = vm.createContext({
                location: { hostname: "example.test" },
                screen: { width: 1080, height: 2400 },
                Navigator,
                Screen,
                CanvasRenderingContext2D,
                WebGLRenderingContext,
                WebGL2RenderingContext,
              });
              context.globalThis = context;
              context.window = context;

              vm.runInContext(script, context);

              const gl1 = new context.WebGLRenderingContext();
              const gl1Pixels = new Uint8Array(4);
              gl1.readPixels(0, 0, 1, 1, 0, 0, gl1Pixels);
              assert.notDeepEqual(
                Array.from(gl1Pixels),
                [128, 128, 128, 255],
                "WebGL1 readPixels Uint8Array must be perturbed",
              );
              assert.equal(gl1Pixels[3], 255, "WebGL1 alpha channel must remain untouched");

              const gl2 = new context.WebGL2RenderingContext();
              const gl2Pixels = new Uint8Array([10, 20, 30, 255, 0, 0, 0, 0, 77, 88, 99, 255]);
              gl2.readPixels(0, 0, 1, 1, 0, 0, gl2Pixels, 4);
              assert.deepEqual(
                Array.from(gl2Pixels.subarray(0, 4)),
                [10, 20, 30, 255],
                "WebGL2 readPixels must not modify bytes before dstOffset",
              );
              assert.notDeepEqual(
                Array.from(gl2Pixels.subarray(4, 8)),
                [200, 100, 50, 255],
                "WebGL2 readPixels Uint8Array slice must be perturbed",
              );
              assert.equal(gl2Pixels[7], 255, "WebGL2 alpha channel must remain untouched");
              assert.deepEqual(
                Array.from(gl2Pixels.subarray(8, 12)),
                [77, 88, 99, 255],
                "WebGL2 readPixels must not perturb trailing bytes beyond width * height * 4 in reused scratch buffers",
              );
              // Numeric PBO offset must pass through without throwing.
              gl2.readPixels(0, 0, 1, 1, 0, 0, 0);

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
