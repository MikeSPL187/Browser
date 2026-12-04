package dev.sk2andy.materialbrowser.browser

import dev.sk2andy.materialbrowser.blocking.CandyWindowOpenDefuserScript
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class WebRtcProtectionRulesTest {
    @Test
    fun `unknown stored mode falls back to IP protection`() {
        assertEquals(
            WebRtcProtectionMode.ProtectIpAddresses,
            WebRtcProtectionMode.fromStableId("future-mode"),
        )
    }

    @Test
    fun `Gecko IP protection requires proxy-only connections`() {
        val policy = WebRtcProtectionRules.geckoPolicy(
            WebRtcProtectionMode.ProtectIpAddresses,
        )

        assertTrue(policy.peerConnectionsEnabled)
        assertEquals("proxy_only", policy.ipHandlingPolicy)
    }

    @Test
    fun `Gecko local address protection keeps only default public interface`() {
        val policy = WebRtcProtectionRules.geckoPolicy(
            WebRtcProtectionMode.HideLocalNetworkIp,
        )

        assertTrue(policy.peerConnectionsEnabled)
        assertEquals("default_public_interface_only", policy.ipHandlingPolicy)
    }

    @Test
    fun `Gecko non-proxied UDP protection uses matching engine policy`() {
        val policy = WebRtcProtectionRules.geckoPolicy(
            WebRtcProtectionMode.DisableNonProxiedUdp,
        )

        assertTrue(policy.peerConnectionsEnabled)
        assertEquals("disable_non_proxied_udp", policy.ipHandlingPolicy)
    }

    @Test
    fun `Gecko strict mode disables peer connections`() {
        val policy = WebRtcProtectionRules.geckoPolicy(WebRtcProtectionMode.Block)

        assertFalse(policy.peerConnectionsEnabled)
        assertNull(policy.ipHandlingPolicy)
    }

    @Test
    fun `System WebView blocks every protected mode`() {
        assertFalse(
            WebRtcProtectionRules.blocksSystemWebViewPeerConnections(
                WebRtcProtectionMode.Standard,
            ),
        )
        assertTrue(
            WebRtcProtectionRules.blocksSystemWebViewPeerConnections(
                WebRtcProtectionMode.HideLocalNetworkIp,
            ),
        )
        assertTrue(
            WebRtcProtectionRules.blocksSystemWebViewPeerConnections(
                WebRtcProtectionMode.DisableNonProxiedUdp,
            ),
        )
        assertTrue(
            WebRtcProtectionRules.blocksSystemWebViewPeerConnections(
                WebRtcProtectionMode.ProtectIpAddresses,
            ),
        )
        assertTrue(
            WebRtcProtectionRules.blocksSystemWebViewPeerConnections(
                WebRtcProtectionMode.Block,
            ),
        )
    }

    @Test
    fun `WebRTC blocker script blocks peer connection APIs and iframe bypass`() {
        val script = WebRtcBlockerScript.installScript
        listOf(
            "RTCPeerConnection",
            "webkitRTCPeerConnection",
            "mozRTCPeerConnection",
            "RTCDataChannel",
            "RTCSessionDescription",
            "RTCIceCandidate",
            "HTMLIFrameElement",
            "HTMLFrameElement",
            "HTMLObjectElement",
            "contentWindow",
            "contentDocument",
            "appendChild",
            "insertBefore",
            "insertAdjacentElement",
            "innerHTML",
            "insertNode",
            "surroundContents",
            "ShadowRoot",
            "DocumentFragment",
            "replaceChildren",
            "setHTMLUnsafe",
            "DOMContentLoaded",
            "win.frames",
            "target.open",
        ).forEach { token ->
            assertTrue("Expected WebRtcBlockerScript to guard $token", token in script)
        }
    }

    @Test
    fun `AntiFingerprinting, WebRtcBlocker, and WindowOpenDefuser compose in adapter order`() {
        assumeTrue("node runtime is required for JS execution tests", isNodeRuntimeAvailable())

        val antiFpScript = JSONObject.quote(AntiFingerprintingScript.create("0123456789abcdef"))
        val webRtcScript = JSONObject.quote(WebRtcBlockerScript.installScript)
        val defuserScript = JSONObject.quote(CandyWindowOpenDefuserScript.script)

        val harness = """
            const assert = require("node:assert/strict");
            const vm = require("node:vm");

            const antiFpScript = $antiFpScript;
            const webRtcScript = $webRtcScript;
            const defuserScript = $defuserScript;

            function makeWindow(label) {
              function FakeDOMException(message, name) {
                const err = new Error(message);
                err.name = name || "Error";
                return err;
              }
              function NativeRTCPeerConnection() {
                return { label, leaked: true };
              }
              function Navigator() {}
              Object.defineProperty(Navigator.prototype, "hardwareConcurrency", {
                configurable: true,
                enumerable: true,
                get() { return 12; },
              });
              function Screen() {}
              Object.defineProperty(Screen.prototype, "colorDepth", {
                configurable: true,
                enumerable: true,
                get() { return 30; },
              });
              function makeContainerCtor() {
                function Container(childWin) {
                  this._win = childWin;
                  this._doc = { defaultView: childWin };
                }
                Object.defineProperty(Container.prototype, "contentWindow", {
                  configurable: true,
                  enumerable: true,
                  get() { return this._win; },
                });
                Object.defineProperty(Container.prototype, "contentDocument", {
                  configurable: true,
                  enumerable: true,
                  get() { return this._doc; },
                });
                return Container;
              }
              const HTMLIFrameElement = makeContainerCtor();
              const HTMLFrameElement = makeContainerCtor();
              const HTMLObjectElement = makeContainerCtor();
              function Node() {}
              Node.prototype.appendChild = function (child) {
                if (child && child._win) win.frames.push(child._win);
                return child;
              };
              function Element() {}
              Object.defineProperty(Element.prototype, "innerHTML", {
                configurable: true,
                enumerable: true,
                get() { return this._html || ""; },
                set(v) { this._html = v; },
              });
              Element.prototype.replaceChildren = function (node) {
                if (node && node._win) win.frames.push(node._win);
              };
              Element.prototype.setHTMLUnsafe = function (html) {
                if (html && html._win) win.frames.push(html._win);
              };
              function DocumentFragment() {}
              DocumentFragment.prototype.append = function (node) {
                if (node && node._win) win.frames.push(node._win);
              };
              DocumentFragment.prototype.prepend = function (node) {
                if (node && node._win) win.frames.push(node._win);
              };
              DocumentFragment.prototype.replaceChildren = function (node) {
                if (node && node._win) win.frames.push(node._win);
              };
              function Range() {}
              Range.prototype.insertNode = function (node) {
                if (node && node._win) win.frames.push(node._win);
              };
              Range.prototype.surroundContents = function (node) {
                if (node && node._win) win.frames.push(node._win);
              };
              function ShadowRoot() {}
              Object.defineProperty(ShadowRoot.prototype, "innerHTML", {
                configurable: true,
                enumerable: true,
                get() { return this._html || ""; },
                set(v) {
                  this._html = v;
                  if (v && v._win) win.frames.push(v._win);
                },
              });
              ShadowRoot.prototype.setHTMLUnsafe = function (html) {
                if (html && html._win) win.frames.push(html._win);
              };
              function Document() {}
              Document.prototype.write = function () {};
              const dclListeners = [];
              const documentObj = {
                readyState: "loading",
                addEventListener(type, fn) {
                  if (type === "DOMContentLoaded") dclListeners.push(fn);
                },
                _fireDomContentLoaded() {
                  this.readyState = "interactive";
                  while (dclListeners.length) dclListeners.shift()();
                },
              };

              const win = {
                DOMException: FakeDOMException,
                RTCPeerConnection: NativeRTCPeerConnection,
                webkitRTCPeerConnection: NativeRTCPeerConnection,
                mozRTCPeerConnection: NativeRTCPeerConnection,
                RTCDataChannel: NativeRTCPeerConnection,
                RTCSessionDescription: NativeRTCPeerConnection,
                RTCIceCandidate: NativeRTCPeerConnection,
                Navigator,
                navigator: new Navigator(),
                Screen,
                screen: Object.assign(new Screen(), { width: 1080, height: 2400 }),
                location: { hostname: "example.test" },
                HTMLIFrameElement,
                HTMLFrameElement,
                HTMLObjectElement,
                Node,
                Element,
                DocumentFragment,
                Range,
                ShadowRoot,
                Document,
                document: documentObj,
                frames: [],
                open(url) {
                  return makeWindow("popup:" + url);
                },
              };
              win.window = win;
              win.globalThis = win;
              return win;
            }

            function assertWebRtcBlocked(win, label) {
              assert.throws(
                () => new win.RTCPeerConnection(),
                (err) => err && err.name === "NotAllowedError",
                label + " must block RTCPeerConnection",
              );
              assert.throws(
                () => new win.webkitRTCPeerConnection(),
                (err) => err && err.name === "NotAllowedError",
                label + " must block webkitRTCPeerConnection",
              );
            }

            // 1) Exact SystemWebViewBrowserEngineAdapter install order:
            //    AntiFingerprintingScript -> WebRtcBlockerScript -> CandyWindowOpenDefuserScript
            const topWin = makeWindow("top");
            const ctx = vm.createContext(topWin);
            vm.runInContext(antiFpScript, ctx);
            vm.runInContext(webRtcScript, ctx);

            // Top-level protections
            assertWebRtcBlocked(topWin, "top");
            assert.equal(topWin.navigator.hardwareConcurrency, 4);
            assert.equal(topWin.screen.colorDepth, 24);

            // Popup window opened before defuser runs gets WebRTC blocked
            const preDefusePopup = topWin.open("https://popup.example");
            assert.ok(preDefusePopup, "window.open returns popup before defuser");
            assertWebRtcBlocked(preDefusePopup, "pre-defuse popup");

            // Statically parsed <iframe>, <frame>, <object> expose BOTH AntiFP and WebRTC blocking
            for (const [name, Ctor] of [
              ["iframe", topWin.HTMLIFrameElement],
              ["frame", topWin.HTMLFrameElement],
              ["object", topWin.HTMLObjectElement],
            ]) {
              const childViaCw = makeWindow(name + "-cw");
              const elemCw = new Ctor(childViaCw);
              const accessedCw = elemCw.contentWindow;
              assertWebRtcBlocked(accessedCw, name + ".contentWindow");
              assert.equal(accessedCw.navigator.hardwareConcurrency, 4);
              assert.equal(accessedCw.screen.colorDepth, 24);

              const childViaCd = makeWindow(name + "-cd");
              const elemCd = new Ctor(childViaCd);
              const accessedDoc = elemCd.contentDocument;
              assertWebRtcBlocked(accessedDoc.defaultView, name + ".contentDocument.defaultView");
              assert.equal(accessedDoc.defaultView.navigator.hardwareConcurrency, 4);

              // Nested iframe inside child frame must also compose both wrappers
              const nestedChild = makeWindow(name + "-nested");
              const nestedIframe = new accessedCw.HTMLIFrameElement(nestedChild);
              const accessedNested = nestedIframe.contentWindow;
              assertWebRtcBlocked(accessedNested, name + " nested iframe");
              assert.equal(accessedNested.navigator.hardwareConcurrency, 4);
            }

            // DOM insertion prototypes remain configurable/writable for web frameworks & polyfills
            const appendDesc = Object.getOwnPropertyDescriptor(topWin.Node.prototype, "appendChild");
            assert.equal(appendDesc.configurable, true);
            assert.equal(appendDesc.writable, true);
            const innerHtmlDesc = Object.getOwnPropertyDescriptor(topWin.Element.prototype, "innerHTML");
            assert.equal(innerHtmlDesc.configurable, true);
            const writeDesc = Object.getOwnPropertyDescriptor(topWin.Document.prototype, "write");
            assert.equal(writeDesc.configurable, true);
            assert.equal(writeDesc.writable, true);

            // Polyfill wrapping appendChild still invokes wrapped WebRTC child-frame blocker
            const prevAppendChild = topWin.Node.prototype.appendChild;
            let polyfillRan = false;
            topWin.Node.prototype.appendChild = function (node) {
              polyfillRan = true;
              return prevAppendChild.call(this, node);
            };
            const insertedChild = makeWindow("inserted-child");
            new topWin.Node().appendChild({ _win: insertedChild });
            assert.equal(polyfillRan, true);
            assertWebRtcBlocked(insertedChild, "appendChild inserted child");

            // Range.insertNode, Range.surroundContents, ShadowRoot.innerHTML, setHTMLUnsafe, and DOMContentLoaded
            const rangeChild = makeWindow("range-child");
            new topWin.Range().insertNode({ _win: rangeChild });
            assertWebRtcBlocked(rangeChild, "Range.insertNode child");

            const surroundChild = makeWindow("surround-child");
            new topWin.Range().surroundContents({ _win: surroundChild });
            assertWebRtcBlocked(surroundChild, "Range.surroundContents child");

            const shadowChild = makeWindow("shadow-child");
            const shadowRoot = new topWin.ShadowRoot();
            shadowRoot.innerHTML = { _win: shadowChild };
            assertWebRtcBlocked(shadowChild, "ShadowRoot.innerHTML child");

            const setHtmlChild = makeWindow("sethtml-child");
            new topWin.Element().setHTMLUnsafe({ _win: setHtmlChild });
            assertWebRtcBlocked(setHtmlChild, "Element.setHTMLUnsafe child");

            const replaceChildrenChild = makeWindow("replace-children-child");
            new topWin.Element().replaceChildren({ _win: replaceChildrenChild });
            assertWebRtcBlocked(replaceChildrenChild, "Element.replaceChildren child");

            const fragmentAppendChild = makeWindow("fragment-append-child");
            new topWin.DocumentFragment().append({ _win: fragmentAppendChild });
            assertWebRtcBlocked(fragmentAppendChild, "DocumentFragment.append child");

            const fragmentPrependChild = makeWindow("fragment-prepend-child");
            new topWin.DocumentFragment().prepend({ _win: fragmentPrependChild });
            assertWebRtcBlocked(fragmentPrependChild, "DocumentFragment.prepend child");

            const fragmentReplaceChild = makeWindow("fragment-replace-child");
            new topWin.DocumentFragment().replaceChildren({ _win: fragmentReplaceChild });
            assertWebRtcBlocked(fragmentReplaceChild, "DocumentFragment.replaceChildren child");

            const shadowSetHtmlChild = makeWindow("shadow-sethtml-child");
            shadowRoot.setHTMLUnsafe({ _win: shadowSetHtmlChild });
            assertWebRtcBlocked(shadowSetHtmlChild, "ShadowRoot.setHTMLUnsafe child");

            const parsedFrameChild = makeWindow("parser-frame-child");
            topWin.frames.push(parsedFrameChild);
            topWin.document._fireDomContentLoaded();
            assertWebRtcBlocked(parsedFrameChild, "DOMContentLoaded parser-inserted frame");

            // CandyWindowOpenDefuserScript runs AFTER WebRtcBlockerScript and defuses window.open
            vm.runInContext(defuserScript, ctx);
            assert.equal(topWin.open("https://ad-popup.example"), null);

            // 2) Reverse install order (WebRtcBlockerScript -> AntiFingerprintingScript) also composes
            const revWin = makeWindow("rev-top");
            const revCtx = vm.createContext(revWin);
            vm.runInContext(webRtcScript, revCtx);
            vm.runInContext(antiFpScript, revCtx);
            const revChild = makeWindow("rev-iframe");
            const revIframe = new revWin.HTMLIFrameElement(revChild);
            const revCw = revIframe.contentWindow;
            assertWebRtcBlocked(revCw, "reverse-order iframe.contentWindow");
            assert.equal(revCw.navigator.hardwareConcurrency, 4);

            console.log("OK");
        """.trimIndent()

        val result = runNodeHarness(harness)
        assertEquals("Node JS composition harness failed:\n${result.output}", 0, result.exitCode)
        assertTrue(result.output.contains("OK"))
    }

    @Test
    fun `compatibilityMode skips DOM insertion prototype hooks and exemptHosts skip blocking cleanly`() {
        val compatScript = WebRtcBlockerScript.create(
            compatibilityMode = true,
            exemptHosts = setOf("accounts.google.com"),
        )
        assertFalse(compatScript.contains("appendChild"))
        assertFalse(compatScript.contains("innerHTML"))

        assumeTrue("node runtime is required for JS execution tests", isNodeRuntimeAvailable())
        val harness = """
            const assert = require("node:assert/strict");
            const vm = require("node:vm");
            const script = ${JSONObject.quote(compatScript)};

            function makeWindow(hostname) {
              function NativeRtc() { return { ok: true }; }
              function Node() {}
              const originalAppend = function (x) { return x; };
              Node.prototype.appendChild = originalAppend;
              const win = {
                DOMException: Error,
                RTCPeerConnection: NativeRtc,
                webkitRTCPeerConnection: NativeRtc,
                mozRTCPeerConnection: NativeRtc,
                RTCDataChannel: NativeRtc,
                RTCSessionDescription: NativeRtc,
                RTCIceCandidate: NativeRtc,
                Node,
                location: { hostname },
                document: { readyState: "complete" },
                frames: [],
              };
              win.window = win;
              win.globalThis = win;
              return { win, originalAppend };
            }

            const regular = makeWindow("example.com");
            vm.runInContext(script, vm.createContext(regular.win));
            assert.throws(() => new regular.win.RTCPeerConnection());
            assert.equal(regular.win.Node.prototype.appendChild, regular.originalAppend);
            assert.equal(Object.getOwnPropertyDescriptor(regular.win, "RTCPeerConnection").configurable, true);

            const exempt = makeWindow("accounts.google.com");
            vm.runInContext(script, vm.createContext(exempt.win));
            assert.deepEqual(new exempt.win.RTCPeerConnection(), { ok: true });
            console.log("OK");
        """.trimIndent()

        val result = runNodeHarness(harness)
        assertEquals("Node JS compat harness failed:\n${result.output}", 0, result.exitCode)
        assertTrue(result.output.contains("OK"))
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
