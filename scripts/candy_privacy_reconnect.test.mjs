import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import vm from "node:vm";

const asset = (name) => readFileSync(
  new URL(`../app/src/gecko/assets/candy_privacy/${name}`, import.meta.url),
  "utf8",
);

function backgroundRuntimeHarness() {
  const ports = [];
  const timers = [];
  let nextTimerId = 1;
  let beforeRequestListener = null;
  let runtimeMessageListener = null;

  const createPort = () => {
    const messageListeners = [];
    const disconnectListeners = [];
    const posted = [];
    const port = {
      posted,
      onMessage: { addListener: (fn) => messageListeners.push(fn) },
      onDisconnect: { addListener: (fn) => disconnectListeners.push(fn) },
      postMessage: (msg) => posted.push(msg),
      emitMessage: (msg) => messageListeners.forEach((fn) => fn(msg)),
      emitDisconnect: () => disconnectListeners.forEach((fn) => fn()),
    };
    ports.push(port);
    return port;
  };

  const context = vm.createContext({
    URL,
    Map,
    Set,
    Promise,
    Number,
    Array,
    Object,
    Math,
    String,
    Boolean,
    JSON,
    console,
    setTimeout: (fn, delay) => {
      const id = nextTimerId++;
      timers.push({ id, fn, delay, cleared: false });
      return id;
    },
    clearTimeout: (id) => {
      const entry = timers.find((timer) => timer.id === id);
      if (entry) entry.cleared = true;
    },
    CandyPrivacySignals: {
      requestHeaders: (headers) => headers,
      registrationCode: () => "",
    },
    CandyAnimationPolicy: {
      registrationCode: () => "",
    },
    CandyPrivacyRules: {
      parseRules: () => ({}),
      cosmeticPayload: () => ({ selectors: [], procedural: [] }),
      genericSelectors: () => [],
    },
    browser: {
      runtime: {
        connectNative: () => createPort(),
        onMessage: { addListener: (fn) => { runtimeMessageListener = fn; } },
        getURL: (path) => path,
      },
      contentScripts: {
        register: () => Promise.resolve({ unregister: () => Promise.resolve() }),
      },
      privacy: {
        network: {
          peerConnectionEnabled: {
            set: () => Promise.resolve(),
            clear: () => Promise.resolve(),
            get: () => Promise.resolve({ value: true, levelOfControl: "not_controllable" }),
          },
          webRTCIPHandlingPolicy: {
            set: () => Promise.resolve(),
            clear: () => Promise.resolve(),
            get: () => Promise.resolve({ value: "default", levelOfControl: "not_controllable" }),
          },
        },
      },
      webRequest: {
        onBeforeRequest: { addListener: (fn) => { beforeRequestListener = fn; } },
        onBeforeSendHeaders: { addListener: () => {} },
        onHeadersReceived: { addListener: () => {} },
        onErrorOccurred: { addListener: () => {} },
      },
      tabs: {
        onRemoved: { addListener: () => {} },
        sendMessage: () => Promise.resolve(null),
      },
    },
  });

  vm.runInContext(asset("background.js"), context);
  return {
    context,
    ports,
    timers,
    beforeRequest: (details) => beforeRequestListener(details),
    runtimeMessage: (message, sender) => runtimeMessageListener(message, sender),
  };
}

const basePolicyMessage = (overrides = {}) => ({
  type: "policy",
  protocolVersion: 2,
  token: "tab-token-1",
  revision: 1,
  pageHost: "example.com",
  blockAds: false,
  hideConsent: false,
  cookieBannerRemovalDisabled: true,
  doNotTrackEnabled: true,
  globalPrivacyControlEnabled: true,
  privacySignalRevision: 0,
  animationsEnabled: true,
  animationPolicyRevision: 0,
  topInsetPx: 0,
  navigationGeneration: 1,
  scrollMetricsEnabled: false,
  inlineMediaPlayerEnabled: false,
  pausedHosts: [],
  rules: [],
  cosmetics: [],
  ...overrides,
});

test("nativePort disconnect schedules reconnect with backoff and resets on valid message", () => {
  const harness = backgroundRuntimeHarness();
  assert.equal(harness.ports.length, 1);
  assert.equal(harness.ports[0].posted[0].type, "ready");

  harness.ports[0].emitDisconnect();
  assert.equal(harness.timers.length, 1);
  assert.equal(harness.timers[0].delay, 100);

  harness.timers[0].fn();
  assert.equal(harness.ports.length, 2);
  assert.equal(harness.ports[1].posted[0].type, "ready");

  harness.ports[1].emitDisconnect();
  assert.equal(harness.timers.length, 2);
  assert.equal(harness.timers[1].delay, 250);

  harness.timers[1].fn();
  assert.equal(harness.ports.length, 3);
  harness.ports[2].emitMessage({ type: "remove", protocolVersion: 2, token: "unused" });
  harness.ports[2].emitDisconnect();
  assert.equal(harness.timers.length, 3);
  assert.equal(harness.timers[2].delay, 100);
});

test("binding-acknowledged includes tabId in session-bound and rejects mismatched tab", async () => {
  const harness = backgroundRuntimeHarness();
  harness.ports[0].emitMessage(basePolicyMessage());
  await new Promise((resolve) => setImmediate(resolve));

  const boundReply = await harness.runtimeMessage(
    { type: "bind", token: "tab-token-1" },
    { tab: { id: 42 } },
  );
  assert.equal(boundReply.type, "bound");

  harness.runtimeMessage(
    { type: "binding-acknowledged", protocolVersion: 2, token: "tab-token-1", revision: 1 },
    { tab: { id: 99 } },
  );
  assert.equal(
    harness.ports[0].posted.filter((msg) => msg.type === "session-bound").length,
    0,
  );

  harness.runtimeMessage(
    { type: "binding-acknowledged", protocolVersion: 2, token: "tab-token-1", revision: 1 },
    { tab: { id: 42 } },
  );
  const sessionBound = harness.ports[0].posted.find((msg) => msg.type === "session-bound");
  assert.ok(sessionBound);
  assert.equal(sessionBound.token, "tab-token-1");
  assert.equal(sessionBound.tabId, 42);
});

test("fresh background instance restores tokenByTab from republished policy tabId", async () => {
  const harness = backgroundRuntimeHarness();

  const before = harness.beforeRequest({
    tabId: 42,
    type: "script",
    url: "https://example.com/app.js",
  });
  assert.deepEqual(JSON.parse(JSON.stringify(before)), { cancel: true });

  harness.ports[0].emitMessage(basePolicyMessage({ revision: 5, tabId: 42 }));
  await new Promise((resolve) => setImmediate(resolve));

  const after = harness.beforeRequest({
    tabId: 42,
    type: "script",
    url: "https://example.com/app.js",
  });
  assert.deepEqual(JSON.parse(JSON.stringify(after)), {});
});

test("updateInlineVideoPresentation fails fast when disabled or tab is unbound", async () => {
  const harness = backgroundRuntimeHarness();
  harness.ports[0].emitMessage(basePolicyMessage({ revision: 2, navigationGeneration: 3 }));
  await new Promise((resolve) => setImmediate(resolve));

  harness.ports[0].emitMessage({
    type: "inline-video-presentation",
    protocolVersion: 2,
    token: "tab-token-1",
    revision: 2,
    navigationGeneration: 3,
    requestId: 77,
    expected: true,
    documentNonce: "a".repeat(32),
    elementNonce: "b".repeat(32),
  });

  const result = harness.ports[0].posted.find(
    (msg) => msg.type === "inline-video-presentation-result" && msg.requestId === 77,
  );
  assert.ok(result);
  assert.equal(result.accepted, false);
});
