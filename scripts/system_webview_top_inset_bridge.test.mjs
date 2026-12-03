import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import vm from "node:vm";

const TOKEN = "0123456789abcdef0123456789abcdef";
const BRIDGE_NAME = "CandySystemTopInsetBridge";
const GLOBAL_NAME = "CandyContentTopInset";

const bridgeKotlinSource = readFileSync(
  new URL(
    "../app/src/main/java/dev/sk2andy/materialbrowser/browser/systemwebview/SystemWebViewTopInsetBridge.kt",
    import.meta.url,
  ),
  "utf8",
);

const bridgeTemplate = bridgeKotlinSource
  .split("        return \"\"\"\n")[1]
  .split("\n        \"\"\".trimIndent()")[0];

const topInsetKotlinSource = readFileSync(
  new URL(
    "../app/src/main/java/dev/sk2andy/materialbrowser/browser/WebContentTopInsetScript.kt",
    import.meta.url,
  ),
  "utf8",
);

const topInsetScript = topInsetKotlinSource
  .split("        \"\"\"\n")[1]
  .split("\n        \"\"\".trimIndent()")[0]
  .replaceAll("${'$'}", "$")
  .replaceAll("$bridgeName", GLOBAL_NAME);

function buildBridgeScript(initialState = {
  topInsetPx: 96,
  viewportCoverAllowed: true,
  navigationGeneration: 1,
  policyRevision: 1,
  safeAreaLayoutQuietPeriodMillis: 400,
  safeAreaRequiredFailureCount: 3,
  nativeTopHeaderEnabled: true,
  performanceDiagnosticsEnabled: false,
}) {
  return bridgeTemplate
    .replaceAll("$NAME", BRIDGE_NAME)
    .replaceAll("$token", TOKEN)
    .replaceAll("$initialJson", JSON.stringify(initialState))
    .replaceAll("$bridgeGlobal", GLOBAL_NAME);
}

function createBridgeContext({ withHooks = true } = {}) {
  const posted = [];
  const messageListeners = [];
  let reconcileCount = 0;
  let reconfigureCount = 0;

  const context = {
    [BRIDGE_NAME]: {
      postMessage(raw) {
        posted.push(JSON.parse(raw));
      },
      addEventListener(type, listener) {
        if (type === "message") messageListeners.push(listener);
      },
    },
  };
  if (withHooks) {
    context.__candyReconcileContentTopInset = () => {
      reconcileCount += 1;
    };
    context.__candyReconfigureContentTopInset = () => {
      reconfigureCount += 1;
    };
  }
  context.globalThis = context;
  vm.createContext(context);
  vm.runInContext(buildBridgeScript(), context);
  return {
    context,
    posted,
    deliverState(payload) {
      const serialized = typeof payload === "string" ? payload : JSON.stringify(payload);
      messageListeners.forEach((listener) => listener({ data: serialized }));
    },
    get reconcileCount() {
      return reconcileCount;
    },
    get reconfigureCount() {
      return reconfigureCount;
    },
  };
}

test("bridge posts ready handshake, freezes CandyContentTopInset, isolates token, and guards duplicate install", () => {
  const harness = createBridgeContext();
  assert.deepEqual(harness.posted, [{ v: 1, token: TOKEN, type: "ready" }]);

  const api = harness.context[GLOBAL_NAME];
  assert.equal(Object.isFrozen(api), true);
  assert.equal(api.nativeSafeAreaOnly(), false);
  assert.equal(api.topInsetPx(), 96);
  assert.equal(api.viewportCoverAllowed(), true);
  assert.equal(api.navigationGeneration(), 1);
  assert.equal(api.policyRevision(), 1);
  assert.equal(api.safeAreaLayoutQuietPeriodMillis(), 400);
  assert.equal(api.safeAreaRequiredFailureCount(), 3);
  assert.equal(api.nativeTopHeaderEnabled(), true);
  assert.equal(api.performanceDiagnosticsEnabled(), false);

  // Token must never be exposed on the global or CandyContentTopInset object
  assert.equal("token" in api, false);
  assert.equal(harness.context.token, undefined);
  assert.equal(JSON.stringify(Object.keys(api)).includes(TOKEN), false);

  // Duplicate install in the same world is ignored
  vm.runInContext(buildBridgeScript({ topInsetPx: 12 }), harness.context);
  assert.equal(harness.posted.length, 1);
  assert.equal(harness.context[GLOBAL_NAME].topInsetPx(), 96);
});

test("state messages update closure state and dispatch reconcile vs reconfigure hooks", () => {
  const harness = createBridgeContext();

  harness.deliverState({
    v: 1,
    type: "state",
    reconfigure: false,
    topInsetPx: 144,
    viewportCoverAllowed: false,
    navigationGeneration: 4,
    policyRevision: 7,
    safeAreaLayoutQuietPeriodMillis: 250,
    safeAreaRequiredFailureCount: 5,
    nativeTopHeaderEnabled: false,
    performanceDiagnosticsEnabled: true,
  });

  const api = harness.context[GLOBAL_NAME];
  assert.equal(api.topInsetPx(), 144);
  assert.equal(api.viewportCoverAllowed(), false);
  assert.equal(api.navigationGeneration(), 4);
  assert.equal(api.policyRevision(), 7);
  assert.equal(api.safeAreaLayoutQuietPeriodMillis(), 250);
  assert.equal(api.safeAreaRequiredFailureCount(), 5);
  assert.equal(api.nativeTopHeaderEnabled(), false);
  assert.equal(api.performanceDiagnosticsEnabled(), true);
  assert.equal(harness.reconcileCount, 1);
  assert.equal(harness.reconfigureCount, 0);

  harness.deliverState({
    v: 1,
    type: "state",
    reconfigure: true,
    topInsetPx: 108,
  });
  assert.equal(api.topInsetPx(), 108);
  assert.equal(harness.reconcileCount, 1);
  assert.equal(harness.reconfigureCount, 1);

  // Invalid or mismatched messages are ignored cleanly
  harness.deliverState("not-json");
  harness.deliverState({ v: 2, type: "state", topInsetPx: 999 });
  harness.deliverState({ v: 1, type: "other", topInsetPx: 999 });
  assert.equal(api.topInsetPx(), 108);
  assert.equal(harness.reconcileCount, 1);
  assert.equal(harness.reconfigureCount, 1);
});

test("fallbackToNative posts authenticated fallback payload with closure token", () => {
  const harness = createBridgeContext();
  harness.context[GLOBAL_NAME].fallbackToNative(3, 9, "#112233", true);

  assert.deepEqual(harness.posted.at(-1), {
    v: 1,
    token: TOKEN,
    type: "fallback",
    navigationGeneration: 3,
    policyRevision: 9,
    themeColor: "#112233",
    isTopHeader: true,
  });
});

test("bridge integrates with WebContentTopInsetScript in isolated world without re-evaluating installScript", () => {
  const styleProps = new Map();
  const rootElement = {
    style: {
      getPropertyValue: (name) => styleProps.get(name)?.value || "",
      getPropertyPriority: (name) => styleProps.get(name)?.priority || "",
      setProperty: (name, value, priority = "") => styleProps.set(name, { value, priority }),
      removeProperty: (name) => styleProps.delete(name),
    },
    attributes: new Map(),
    getAttribute: (name) => rootElement.attributes.get(name) ?? null,
    setAttribute: (name, value) => rootElement.attributes.set(name, String(value)),
    hasAttribute: (name) => rootElement.attributes.has(name),
    removeAttribute: (name) => rootElement.attributes.delete(name),
    appendChild() {},
    isConnected: true,
  };
  const doc = {
    readyState: "complete",
    documentElement: rootElement,
    body: null,
    querySelector: () => null,
    querySelectorAll: () => [],
    createElement: () => ({ style: rootElement.style, dataset: {} }),
    elementsFromPoint: () => [],
    addEventListener() {},
  };

  const harness = createBridgeContext({ withHooks: false });
  Object.assign(harness.context, {
    document: doc,
    devicePixelRatio: 2,
    innerWidth: 400,
    innerHeight: 800,
    scrollX: 0,
    scrollY: 0,
    getComputedStyle: () => ({
      position: "static",
      display: "block",
      visibility: "visible",
      opacity: "1",
      backgroundColor: "rgba(0, 0, 0, 0)",
      backgroundImage: "none",
      transitionProperty: "none",
      transitionDuration: "0s",
      animationName: "none",
    }),
    addEventListener() {},
    requestAnimationFrame: () => 1,
    cancelAnimationFrame() {},
    setTimeout: () => 1,
    clearTimeout() {},
    MutationObserver: class {
      observe() {}
      disconnect() {}
    },
    Element: class {
      attachShadow() {
        return null;
      }
    },
  });

  vm.runInContext(topInsetScript, harness.context);
  assert.equal(typeof harness.context.__candyReconcileContentTopInset, "function");
  assert.equal(typeof harness.context.__candyReconfigureContentTopInset, "function");
  assert.equal(styleProps.get("--candy-browser-content-top-inset")?.value, "48px");

  // Pushing a state update updates the CSS variable via __candyReconcileContentTopInset
  harness.deliverState({
    v: 1,
    type: "state",
    reconfigure: false,
    topInsetPx: 144,
  });
  assert.equal(styleProps.get("--candy-browser-content-top-inset")?.value, "72px");
});

test("readerAvailable posts authenticated reader-available message and readerProbeScript detects articles", () => {
  const harness = createBridgeContext();
  const api = harness.context[GLOBAL_NAME];
  assert.equal(typeof api.readerAvailable, "function");
  assert.equal(api.readerAvailable(true), true);
  assert.deepEqual(harness.posted.at(-1), {
    v: 1,
    token: TOKEN,
    type: "reader-available",
    navigationGeneration: 1,
    policyRevision: 1,
    available: true,
  });

  const probeMatch = bridgeKotlinSource.match(/val readerProbeScript: String = """\n([\s\S]*?)\n    """\.trimIndent\(\)/);
  assert.ok(probeMatch, "expected readerProbeScript in SystemWebViewTopInsetBridge.kt");
  const probeScript = probeMatch[1].replaceAll("${WebContentTopInsetScript.bridgeName}", GLOBAL_NAME);

  const probeHarness = createBridgeContext({ withHooks: false });
  const listeners = new Map();
  const longText = "A".repeat(420);
  const articleParagraphs = [
    { textContent: longText, hidden: false, parentElement: null, closest: () => null, getAttribute: () => null },
    { textContent: longText, hidden: false, parentElement: null, closest: () => null, getAttribute: () => null },
  ];
  Object.assign(probeHarness.context, {
    Set,
    Math,
    String,
    setTimeout: () => 1,
    addEventListener(type, fn) { listeners.set(type, fn); },
    document: {
      readyState: "complete",
      querySelector(sel) {
        if (sel === "article") return { contains: () => true, querySelectorAll: () => articleParagraphs };
        return null;
      },
      body: { contains: () => true, querySelectorAll: () => [] },
    },
  });
  vm.runInContext(probeScript, probeHarness.context);
  listeners.get("load")();
  const readerMessages = probeHarness.posted.filter((m) => m.type === "reader-available");
  assert.equal(readerMessages.length, 1);
  assert.equal(readerMessages[0].available, true);
  assert.equal(readerMessages[0].navigationGeneration, 1);
});
