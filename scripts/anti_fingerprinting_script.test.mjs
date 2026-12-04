import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import vm from "node:vm";

const SESSION_SEED = "0123456789abcdef";

const kotlinSource = readFileSync(
  new URL(
    "../app/src/main/java/dev/sk2andy/materialbrowser/browser/AntiFingerprintingScript.kt",
    import.meta.url,
  ),
  "utf8",
);

const scriptTemplate = kotlinSource
  .split('        return """\n')[1]
  .split('\n        """.trimIndent()')[0]
  .replaceAll("$normalizedExempt", "[]");

const buildAntiFingerprintingScript = (exemptHosts = []) => kotlinSource
  .split('        return """\n')[1]
  .split('\n        """.trimIndent()')[0]
  .replaceAll("$normalizedExempt", JSON.stringify(exemptHosts))
  .replaceAll("$sessionSeed", SESSION_SEED);

const script = buildAntiFingerprintingScript();

const webRtcKotlinSource = readFileSync(
  new URL(
    "../app/src/main/java/dev/sk2andy/materialbrowser/browser/WebRtcBlockerScript.kt",
    import.meta.url,
  ),
  "utf8",
);

const webRtcDomHooks = webRtcKotlinSource
  .split('        val domPrototypeHooks = if (compatibilityMode) {\n            ""\n        } else {\n            """\n')[1]
  .split('\n            """.trimIndent()')[0];

const buildWebRtcScript = ({ compatibilityMode = false, exemptHosts = [] } = {}) => webRtcKotlinSource
  .split('        return """\n')[1]
  .split('\n    """.trimIndent()')[0]
  .replaceAll("$normalizedExempt", JSON.stringify(exemptHosts))
  .replaceAll("$domPrototypeHooks", compatibilityMode ? "" : webRtcDomHooks);

const webRtcScript = buildWebRtcScript();

const advancedFilterKotlinSource = readFileSync(
  new URL(
    "../app/src/main/java/dev/sk2andy/materialbrowser/blocking/AdvancedFilterRules.kt",
    import.meta.url,
  ),
  "utf8",
);

const windowOpenDefuserScript = (() => {
  const match = advancedFilterKotlinSource.match(
    /object CandyWindowOpenDefuserScript\s*\{\s*const val script =\s*([\s\S]*?)\n\}/,
  );
  assert.ok(match, "CandyWindowOpenDefuserScript.script not found");
  const literals = [...match[1].matchAll(/"((?:\\.|[^"\\])*)"/g)].map((m) => JSON.parse(`"${m[1]}"`));
  assert.ok(literals.length > 0, "CandyWindowOpenDefuserScript string literals not found");
  return literals.join("");
})();

function createPixelBuffer(length, alpha = 255) {
  const data = new Uint8ClampedArray(length);
  for (let i = 0; i + 3 < length; i += 4) {
    data[i] = 100;
    data[i + 1] = 150;
    data[i + 2] = 200;
    data[i + 3] = alpha;
  }
  return data;
}

function makeRealm({
  hostname = "example.test",
  screenWidth = 412,
  screenHeight = 915,
  tainted = false,
  iframeTarget = null,
  crossOriginDocThrows = false,
} = {}) {
  class Navigator {}
  Navigator.prototype.hardwareConcurrency = 12;
  Navigator.prototype.deviceMemory = 16;
  Navigator.prototype.maxTouchPoints = 10;

  class Screen {}
  Screen.prototype.width = screenWidth;
  Screen.prototype.height = screenHeight;
  Screen.prototype.availWidth = screenWidth;
  Screen.prototype.availHeight = screenHeight;
  Screen.prototype.colorDepth = 30;
  Screen.prototype.pixelDepth = 30;

  class NavigatorUAData {
    async getHighEntropyValues() {
      return {
        architecture: "arm",
        bitness: "64",
        model: "Pixel 9",
        platformVersion: "15.0.0",
        wow64: true,
        platform: "Android",
      };
    }
  }

  class CanvasRenderingContext2D {
    constructor(canvas) {
      this._canvas = canvas;
    }
    drawImage(source) {
      if (source?._tainted) {
        const err = new Error("Tainted canvas");
        err.name = "SecurityError";
        throw err;
      }
      this._canvas._data = new Uint8ClampedArray(source._data);
    }
    getImageData() {
      if (this._canvas._tainted) {
        const err = new Error("Tainted canvas");
        err.name = "SecurityError";
        throw err;
      }
      return { data: new Uint8ClampedArray(this._canvas._data) };
    }
    putImageData(image) {
      this._canvas._data = new Uint8ClampedArray(image.data);
    }
  }

  class HTMLCanvasElement {
    constructor(width = 4, height = 1, data = createPixelBuffer(16), isTainted = tainted) {
      this.width = width;
      this.height = height;
      this._data = data;
      this._tainted = isTainted;
      this.ownerDocument = realmDocument;
    }
    getContext(kind) {
      if (kind !== "2d") return null;
      return new CanvasRenderingContext2D(this);
    }
    toDataURL() {
      if (this._tainted) {
        const err = new Error("Tainted canvas");
        err.name = "SecurityError";
        throw err;
      }
      return `data:image/png;base64,${Buffer.from(this._data).toString("base64")}`;
    }
    toBlob(callback) {
      if (this._tainted) {
        const err = new Error("Tainted canvas");
        err.name = "SecurityError";
        throw err;
      }
      callback(Buffer.from(this._data));
    }
  }

  class OffscreenCanvasRenderingContext2D {
    constructor(canvas) {
      this._canvas = canvas;
    }
    drawImage(source) {
      if (source?._tainted) {
        const err = new Error("Tainted offscreen canvas");
        err.name = "SecurityError";
        throw err;
      }
      this._canvas._data = new Uint8ClampedArray(source._data);
    }
    getImageData() {
      if (this._canvas._tainted) {
        const err = new Error("Tainted offscreen canvas");
        err.name = "SecurityError";
        throw err;
      }
      return { data: new Uint8ClampedArray(this._canvas._data) };
    }
    putImageData(image) {
      this._canvas._data = new Uint8ClampedArray(image.data);
    }
  }

  class OffscreenCanvas {
    constructor(width = 4, height = 1, data = createPixelBuffer(16), isTainted = tainted) {
      this.width = width;
      this.height = height;
      this._data = data;
      this._tainted = isTainted;
    }
    getContext(kind) {
      if (kind !== "2d") return null;
      return new OffscreenCanvasRenderingContext2D(this);
    }
    async convertToBlob() {
      if (this._tainted) {
        const err = new Error("Tainted offscreen canvas");
        err.name = "SecurityError";
        throw err;
      }
      return Buffer.from(this._data);
    }
  }

  class WebGLRenderingContext {
    getParameter(param) {
      return `raw-${param}`;
    }
  }
  class WebGL2RenderingContext {
    getParameter(param) {
      return `raw2-${param}`;
    }
  }

  class AudioBuffer {
    constructor(channels) {
      this._channels = channels;
      this.calls = [];
    }
    getChannelData(channel) {
      this.calls.push(channel);
      if (typeof channel === "number" && (channel < 0 || channel >= this._channels.length)) {
        const err = new Error("Index out of range");
        err.name = "IndexSizeError";
        throw err;
      }
      const idx = Number(channel) | 0;
      if (idx < 0 || idx >= this._channels.length) {
        const err = new Error("Index out of range");
        err.name = "IndexSizeError";
        throw err;
      }
      return this._channels[idx];
    }
  }

  class HTMLIFrameElement {
    constructor(targetWin) {
      this._targetWin = targetWin ?? iframeTarget;
    }
    get contentWindow() {
      return this._targetWin;
    }
    get contentDocument() {
      if (crossOriginDocThrows) {
        return {
          get defaultView() {
            const err = new Error("Blocked a frame with origin");
            err.name = "SecurityError";
            throw err;
          },
        };
      }
      return this._targetWin ? { defaultView: this._targetWin } : null;
    }
  }

  const realmDocument = {
    createElement(tag) {
      if (tag === "canvas") return new HTMLCanvasElement(0, 0, new Uint8ClampedArray(0), false);
      return {};
    },
  };

  const realm = {
    location: { hostname },
    screen: { width: screenWidth, height: screenHeight },
    document: realmDocument,
    Navigator,
    Screen,
    NavigatorUAData,
    CanvasRenderingContext2D,
    HTMLCanvasElement,
    OffscreenCanvasRenderingContext2D,
    OffscreenCanvas,
    WebGLRenderingContext,
    WebGL2RenderingContext,
    AudioBuffer,
    HTMLIFrameElement,
  };
  realm.globalThis = realm;
  return realm;
}

function runScriptInRealm(realm) {
  const ctx = vm.createContext(realm);
  vm.runInContext(script, ctx);
  return ctx;
}

test("patches top window surfaces and reduces high-entropy navigator/screen/webgl values", async () => {
  const realm = runScriptInRealm(makeRealm({ screenWidth: 412, screenHeight: 915 }));
  const nav = new realm.Navigator();
  const scr = new realm.Screen();
  const ua = new realm.NavigatorUAData();
  const gl = new realm.WebGLRenderingContext();
  const gl2 = new realm.WebGL2RenderingContext();

  assert.equal(nav.hardwareConcurrency, 4);
  assert.equal(nav.deviceMemory, 4);
  assert.equal(nav.maxTouchPoints, 5);
  assert.equal(scr.width, 400);
  assert.equal(scr.height, 900);
  assert.equal(scr.colorDepth, 24);
  assert.equal(scr.pixelDepth, 24);

  const highEntropy = await ua.getHighEntropyValues(["model", "platformVersion", "platform"]);
  assert.deepEqual({ ...highEntropy }, {
    architecture: "",
    bitness: "",
    model: "",
    platformVersion: "",
    wow64: false,
    platform: "Android",
  });

  assert.equal(gl.getParameter(37445), "Google Inc. (Google)");
  assert.equal(gl.getParameter(37446), "ANGLE (Google, Vulkan)");
  assert.equal(gl2.getParameter(37446), "ANGLE (Google, Vulkan)");
  assert.equal(gl.getParameter(7936), "raw-7936");
});

test("closes HTMLIFrameElement contentWindow and contentDocument bypass and resists cross-origin errors", () => {
  const childFromWindow = makeRealm({ hostname: "example.test" });
  const childFromDoc = makeRealm({ hostname: "example.test" });
  const parent = runScriptInRealm(makeRealm({ iframeTarget: childFromWindow }));

  // Keep contentWindow/contentDocument configurable so WebRtcBlockerScript composes cleanly
  // regardless of install order (native getters stay hidden in closure).
  const cwDesc = Object.getOwnPropertyDescriptor(parent.HTMLIFrameElement.prototype, "contentWindow");
  const cdDesc = Object.getOwnPropertyDescriptor(parent.HTMLIFrameElement.prototype, "contentDocument");
  assert.equal(cwDesc.configurable, true);
  assert.equal(cdDesc.configurable, true);

  const iframe1 = new parent.HTMLIFrameElement(childFromWindow);
  assert.equal(iframe1.contentWindow, childFromWindow);
  assert.equal(new childFromWindow.Navigator().hardwareConcurrency, 4);
  assert.equal(new childFromWindow.WebGLRenderingContext().getParameter(37445), "Google Inc. (Google)");

  // Repeated access is idempotent (WeakSet guard)
  assert.equal(iframe1.contentWindow, childFromWindow);

  // contentDocument patches doc.defaultView too
  const iframe2 = new parent.HTMLIFrameElement(childFromDoc);
  const doc = iframe2.contentDocument;
  assert.equal(doc.defaultView, childFromDoc);
  assert.equal(new childFromDoc.Navigator().deviceMemory, 4);

  // Cross-origin frame whose defaultView getter throws SecurityError must not throw on contentDocument read
  const crossOriginParent = runScriptInRealm(makeRealm({ crossOriginDocThrows: true }));
  const crossIframe = new crossOriginParent.HTMLIFrameElement(null);
  assert.doesNotThrow(() => crossIframe.contentDocument);
});

test("protects OffscreenCanvas getImageData and convertToBlob and preserves SecurityError on tainted canvas", async () => {
  const realm = runScriptInRealm(makeRealm());

  // OffscreenCanvasRenderingContext2D.getImageData perturbs non-transparent pixels deterministically
  const sourcePixels = createPixelBuffer(16, 255);
  const transparentPixels = createPixelBuffer(16, 0);
  const offscreen = new realm.OffscreenCanvas(4, 1, new Uint8ClampedArray(sourcePixels));
  const ctx2d = offscreen.getContext("2d");
  const img1 = ctx2d.getImageData(0, 0, 4, 1);
  const img2 = ctx2d.getImageData(0, 0, 4, 1);
  assert.deepEqual(img1.data, img2.data);
  assert.notDeepEqual(img1.data, sourcePixels);

  const offscreenZeroAlpha = new realm.OffscreenCanvas(4, 1, new Uint8ClampedArray(transparentPixels));
  assert.deepEqual(offscreenZeroAlpha.getContext("2d").getImageData(0, 0, 4, 1).data, transparentPixels);

  // convertToBlob perturbs a copy without mutating source._data
  const blobBuf = await offscreen.convertToBlob();
  assert.deepEqual(offscreen._data, sourcePixels);
  assert.notDeepEqual(new Uint8ClampedArray(blobBuf), sourcePixels);

  // Tainted OffscreenCanvas and HTMLCanvasElement fall back to source and preserve SecurityError
  const taintedRealm = runScriptInRealm(makeRealm({ tainted: true }));
  const taintedOffscreen = new taintedRealm.OffscreenCanvas(4, 1, createPixelBuffer(16), true);
  await assert.rejects(() => taintedOffscreen.convertToBlob(), { name: "SecurityError" });

  const taintedCanvas = new taintedRealm.HTMLCanvasElement(4, 1, createPixelBuffer(16), true);
  assert.throws(() => taintedCanvas.toDataURL(), { name: "SecurityError" });
  assert.throws(() => taintedCanvas.toBlob(() => {}), { name: "SecurityError" });
});

test("AudioBuffer.getChannelData calls original first, normalizes channel key, and applies bounded idempotent noise", () => {
  const realm = runScriptInRealm(makeRealm());
  const originalSamples = new Float32Array([0, 0.5, -0.5, 1.0, -1.0, Number.NaN, Infinity, -Infinity]);
  const buffer = new realm.AudioBuffer([new Float32Array(originalSamples)]);

  // Invalid channel throws before WeakMap insertion, so channel 0 still gets perturbed afterward
  assert.throws(() => buffer.getChannelData(99), { name: "IndexSizeError" });

  const first = buffer.getChannelData(0);
  const snapshotAfterFirst = new Float32Array(first);
  assert.equal(first[0], 0);
  assert.ok(Number.isNaN(first[5]));
  assert.equal(first[6], Infinity);
  assert.equal(first[7], -Infinity);

  // Non-zero finite samples were perturbed within <= 1e-6 and clamped to [-1, 1]
  let anyChanged = false;
  for (const idx of [1, 2, 3, 4]) {
    const delta = Math.abs(first[idx] - originalSamples[idx]);
    if (delta > 0) anyChanged = true;
    assert.ok(delta <= 1e-6, `delta at ${idx} exceeded 1e-6: ${delta}`);
    assert.ok(first[idx] >= -1 && first[idx] <= 1);
  }
  assert.ok(anyChanged);

  // Number(channel) | 0 deduplication: "0" and undefined map to channel 0 without re-perturbing
  assert.deepEqual(buffer.getChannelData("0"), snapshotAfterFirst);
  assert.deepEqual(buffer.getChannelData(), snapshotAfterFirst);

  // Deterministic across identical AudioBuffers on the same siteSeed
  const buffer2 = new realm.AudioBuffer([new Float32Array(originalSamples)]);
  assert.deepEqual(buffer2.getChannelData(0), snapshotAfterFirst);

  // Huge buffer (> 262_144 samples) uses stride Math.ceil(length / 262_144)
  const huge = new Float32Array(524_288).fill(0.25);
  const hugeBuffer = new realm.AudioBuffer([huge]);
  const hugeOut = hugeBuffer.getChannelData(0);
  assert.notEqual(hugeOut[0], 0.25);
  assert.equal(hugeOut[1], 0.25);
  assert.notEqual(hugeOut[2], 0.25);
});

test("perturbPixels flips direction at 0/255 channel boundaries across seeds and avoids self-inverse XOR", () => {
  for (let i = 0; i < 200; i += 1) {
    const seed = `seed_${String(i).padStart(16, "0")}`;
    const seededScript = scriptTemplate.replaceAll("$sessionSeed", seed);
    const realm = vm.createContext(makeRealm());
    vm.runInContext(seededScript, realm);

    for (const boundary of [
      [255, 0, 0, 255],
      [0, 0, 0, 255],
      [255, 255, 255, 255],
    ]) {
      const canvas = new realm.HTMLCanvasElement(1, 1, new Uint8ClampedArray(boundary));
      const out = canvas.getContext("2d").getImageData(0, 0, 1, 1).data;
      const changed =
        out[0] !== boundary[0] || out[1] !== boundary[1] || out[2] !== boundary[2];
      assert.equal(changed, true, `seed ${seed} left boundary pixel ${boundary.join(",")} unchanged`);
      assert.equal(out[3], 255);
    }

    const transparentCanvas = new realm.HTMLCanvasElement(1, 1, new Uint8ClampedArray([255, 0, 0, 0]));
    assert.deepEqual(
      Array.from(transparentCanvas.getContext("2d").getImageData(0, 0, 1, 1).data),
      [255, 0, 0, 0],
    );

    const mid = new Uint8ClampedArray([128, 128, 128, 255]);
    const midCanvas = new realm.HTMLCanvasElement(1, 1, mid);
    const ctx2d = midCanvas.getContext("2d");
    const first = ctx2d.getImageData(0, 0, 1, 1);
    assert.notDeepEqual(Array.from(first.data), [128, 128, 128, 255]);
    ctx2d.putImageData(first, 0, 0);
    const second = ctx2d.getImageData(0, 0, 1, 1);
    assert.notDeepEqual(Array.from(second.data), [128, 128, 128, 255]);
  }
});

test("composes AntiFingerprintingScript, WebRtcBlockerScript, and CandyWindowOpenDefuserScript in adapter order", () => {
  function makeFullWindow(label) {
    const base = makeRealm({ hostname: "example.test" });
    function FakeDOMException(message, name) {
      const err = new Error(message);
      err.name = name || "Error";
      return err;
    }
    function NativeRTCPeerConnection() {
      return { label, leaked: true };
    }
    function makeContainerCtor() {
      class Container {
        constructor(childWin) {
          this._win = childWin;
          this._doc = { defaultView: childWin };
        }
        get contentWindow() {
          return this._win;
        }
        get contentDocument() {
          return this._doc;
        }
      }
      return Container;
    }
    class Node {
      appendChild(child) {
        if (child?._win) win.frames.push(child._win);
        return child;
      }
    }
    class Element {
      get innerHTML() {
        return this._html || "";
      }
      set innerHTML(v) {
        this._html = v;
      }
    }
    class Document {
      write() {}
    }
    const win = Object.assign(base, {
      DOMException: FakeDOMException,
      RTCPeerConnection: NativeRTCPeerConnection,
      webkitRTCPeerConnection: NativeRTCPeerConnection,
      mozRTCPeerConnection: NativeRTCPeerConnection,
      RTCDataChannel: NativeRTCPeerConnection,
      RTCSessionDescription: NativeRTCPeerConnection,
      RTCIceCandidate: NativeRTCPeerConnection,
      navigator: new base.Navigator(),
      HTMLIFrameElement: makeContainerCtor(),
      HTMLFrameElement: makeContainerCtor(),
      HTMLObjectElement: makeContainerCtor(),
      Node,
      Element,
      Document,
      frames: [],
      open(url) {
        return makeFullWindow(`popup:${url}`);
      },
    });
    win.window = win;
    win.globalThis = win;
    return win;
  }

  function assertWebRtcBlocked(win, label) {
    assert.throws(() => new win.RTCPeerConnection(), { name: "NotAllowedError" }, label);
    assert.throws(() => new win.webkitRTCPeerConnection(), { name: "NotAllowedError" }, label);
  }

  // Exact SystemWebViewBrowserEngineAdapter order:
  // AntiFingerprintingScript -> WebRtcBlockerScript -> CandyWindowOpenDefuserScript
  const topWin = makeFullWindow("top");
  const ctx = vm.createContext(topWin);
  vm.runInContext(script, ctx);
  vm.runInContext(webRtcScript, ctx);

  assertWebRtcBlocked(topWin, "top");
  assert.equal(topWin.navigator.hardwareConcurrency, 4);

  // Popup opened before defuser gets WebRTC blocked
  const popup = topWin.open("https://popup.example");
  assert.ok(popup);
  assertWebRtcBlocked(popup, "popup");

  // All 3 frame container prototypes compose both wrappers for contentWindow, contentDocument, and nested frames
  for (const [tag, Ctor] of [
    ["iframe", topWin.HTMLIFrameElement],
    ["frame", topWin.HTMLFrameElement],
    ["object", topWin.HTMLObjectElement],
  ]) {
    const childCw = makeFullWindow(`${tag}-cw`);
    const accessedCw = new Ctor(childCw).contentWindow;
    assertWebRtcBlocked(accessedCw, `${tag}.contentWindow`);
    assert.equal(accessedCw.navigator.hardwareConcurrency, 4);

    const childCd = makeFullWindow(`${tag}-cd`);
    const accessedDoc = new Ctor(childCd).contentDocument;
    assertWebRtcBlocked(accessedDoc.defaultView, `${tag}.contentDocument.defaultView`);
    assert.equal(accessedDoc.defaultView.navigator.hardwareConcurrency, 4);

    const nested = makeFullWindow(`${tag}-nested`);
    const accessedNested = new accessedCw.HTMLIFrameElement(nested).contentWindow;
    assertWebRtcBlocked(accessedNested, `${tag}-nested`);
    assert.equal(accessedNested.navigator.hardwareConcurrency, 4);
  }

  // DOM prototype methods/setters remain configurable & writable for legitimate polyfills
  const appendDesc = Object.getOwnPropertyDescriptor(topWin.Node.prototype, "appendChild");
  assert.equal(appendDesc.configurable, true);
  assert.equal(appendDesc.writable, true);
  const innerHtmlDesc = Object.getOwnPropertyDescriptor(topWin.Element.prototype, "innerHTML");
  assert.equal(innerHtmlDesc.configurable, true);
  const writeDesc = Object.getOwnPropertyDescriptor(topWin.Document.prototype, "write");
  assert.equal(writeDesc.configurable, true);
  assert.equal(writeDesc.writable, true);

  // CandyWindowOpenDefuserScript installed after WebRtcBlockerScript defuses window.open cleanly
  vm.runInContext(windowOpenDefuserScript, ctx);
  assert.equal(topWin.open("https://ad-popup.example"), null);

  // Reverse install order (WebRtcBlockerScript -> AntiFingerprintingScript) also composes cleanly
  const revWin = makeFullWindow("rev-top");
  const revCtx = vm.createContext(revWin);
  vm.runInContext(webRtcScript, revCtx);
  vm.runInContext(script, revCtx);
  const revChild = makeFullWindow("rev-iframe");
  const accessedRev = new revWin.HTMLIFrameElement(revChild).contentWindow;
  assertWebRtcBlocked(accessedRev, "reverse-order iframe");
  assert.equal(accessedRev.navigator.hardwareConcurrency, 4);
});

test("exemptHosts bypasses anti-fingerprinting and WebRTC hooks for auth, regional Google accounts, and paused origins", () => {
  for (const host of ["accounts.google.com", "accounts.google.co.uk"]) {
    const exemptRealm = makeRealm({ hostname: host });
    const exemptCtx = vm.createContext(exemptRealm);
    vm.runInContext(buildAntiFingerprintingScript(["accounts.google.com"]), exemptCtx);
    const nav = new exemptRealm.Navigator();
    const scr = new exemptRealm.Screen();
    assert.equal(nav.hardwareConcurrency, 12);
    assert.equal(scr.width, 412);

    const compatWin = {
      location: { hostname: host },
      Node: { prototype: { appendChild: function appendChild() {} } },
      RTCPeerConnection: function RTCPeerConnection() {},
      DOMException: Error,
    };
    compatWin.globalThis = compatWin;
    compatWin.window = compatWin;
    vm.runInContext(
      buildWebRtcScript({ compatibilityMode: true, exemptHosts: ["accounts.google.com"] }),
      vm.createContext(compatWin),
    );
    assert.doesNotThrow(() => new compatWin.RTCPeerConnection());
  }
});
