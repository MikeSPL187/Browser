import assert from "node:assert/strict";
import fs from "node:fs";
import test from "node:test";
import vm from "node:vm";

const asset = (name) => fs.readFileSync(
  new URL(`../app/src/gecko/assets/candy_privacy/${name}`, import.meta.url),
  "utf8",
);

const LIST_FIXTURES = {
  "candy_default_rules.txt": "candy-rules:1\n",
  "financial_sites.txt": "# Banks\nbank.example\npay.example\n",
  "blocked_hosts.txt": "doubleclick.net\ntracker.example\n",
  "uassets_blocked_hosts.txt": "uassets-ad.example\n",
  "easylist_blocked_hosts.txt": "easylist-ad.example\n",
  "hagezi_blocked_hosts.txt": "hagezi-ad.example\n",
  "uassets_blocked_host_pairs.txt": "",
  "easylist_allowed_host_pairs.txt": "",
  "uassets_allowed_host_pairs.txt": "",
  "first_party_family_allowed_host_pairs.txt": "",
  "uassets_advanced_filters.txt": "candy-advanced-filter:2\n# Rules: 0\n",
  "easylist_network_filters.txt": "candy-network-filter:2\n# Rules: 0\n",
  "easylist_cosmetic_rules.txt":
    "candy-easylist-cosmetic:2\n# Hide rules: 0\n# Exception rules: 0\n# Generic hide exceptions: 0\n",
  "uassets_cosmetic_rules.txt":
    "candy-uassets-cosmetic:2\n# Hide rules: 0\n# Exception rules: 0\n# Generic hide exceptions: 0\n",
  "uassets_procedural_cosmetic_rules.txt": "candy-procedural-cosmetic:1\n# Rules: 0\n",
};

function createServiceWorkerHarness() {
  let nativeMessageListener = null;
  let beforeRequestListener = null;
  let activeBeforeSendHeadersListener = null;
  let tabRemovedListener = null;
  let tabCreatedListener = null;
  let runtimeMessageListener = null;
  let headersReceivedListener = null;
  let sendMessageResponder = () => Promise.resolve();
  const posted = [];
  const timers = [];
  let nextTimerId = 1;

  const context = vm.createContext({
    URL,
    Map,
    Set,
    Array,
    Object,
    Promise,
    Number,
    String,
    Boolean,
    Date,
    Uint8Array,
    Uint32Array,
    RegExp,
    Math,
    Error,
    JSON,
    atob,
    TextDecoder,
    console,
    setTimeout: (fn, delay) => {
      const entry = { id: nextTimerId++, fn, delay, cleared: false };
      timers.push(entry);
      return entry.id;
    },
    clearTimeout: (id) => {
      const entry = timers.find((timer) => timer.id === id);
      if (entry) entry.cleared = true;
    },
    fetch: async (url) => {
      const name = String(url).split("/").pop();
      if (Object.hasOwn(LIST_FIXTURES, name)) {
        return { ok: true, text: async () => LIST_FIXTURES[name] };
      }
      return { ok: false, text: async () => "" };
    },
    browser: {
      runtime: {
        getURL: (path) => `moz-extension://ext-self/${path}`,
        connectNative: () => ({
          postMessage: (msg) => posted.push(msg),
          onMessage: { addListener: (fn) => { nativeMessageListener = fn; } },
          onDisconnect: { addListener: () => {} },
        }),
        onMessage: { addListener: (fn) => { runtimeMessageListener = fn; } },
      },
      tabs: {
        sendMessage: (...args) => sendMessageResponder(...args),
        onCreated: { addListener: (fn) => { tabCreatedListener = fn; } },
        onRemoved: { addListener: (fn) => { tabRemovedListener = fn; } },
      },
      contentScripts: { register: async () => ({ unregister: async () => {} }) },
      webNavigation: { onCommitted: { addListener: () => {} } },
      webRequest: {
        onBeforeRequest: { addListener: (fn) => { beforeRequestListener = fn; } },
        onBeforeSendHeaders: {
          addListener: (fn) => { activeBeforeSendHeadersListener = fn; },
          removeListener: (fn) => {
            if (activeBeforeSendHeadersListener === fn) activeBeforeSendHeadersListener = null;
          },
        },
        onHeadersReceived: { addListener: (fn) => { headersReceivedListener = fn; } },
        onCompleted: { addListener: () => {} },
        onErrorOccurred: { addListener: () => {} },
      },
    },
  });

  for (const script of [
    "rules.js",
    "host_blocker.js",
    "network_filters.js",
    "network_blocker.js",
    "privacy_signals.js",
    "animation_policy.js",
    "background.js",
  ]) {
    vm.runInContext(asset(script), context);
  }

  const settle = async () => {
    for (let i = 0; i < 20; i++) await new Promise((resolve) => setImmediate(resolve));
  };

  let nextSignalRevision = 1;
  async function publishPolicy(overrides = {}) {
    const rev = nextSignalRevision++;
    nativeMessageListener({
      type: "policy",
      protocolVersion: 2,
      token: "tab-1",
      tabId: 1,
      revision: rev,
      privacySignalRevision: rev,
      animationPolicyRevision: 1,
      animationsEnabled: true,
      doNotTrackEnabled: false,
      globalPrivacyControlEnabled: true,
      trimCrossSiteReferrer: false,
      strictBlocking: false,
      pageHost: "news.example",
      blockAds: true,
      globalBlockAds: true,
      hideConsent: false,
      cookieBannerRemovalDisabled: true,
      pausedHosts: [],
      rules: [],
      cosmetics: [],
      ...overrides,
    });
    await settle();
  }

  function flushEventTimers() {
    for (const timer of timers) {
      if (!timer.cleared && timer.delay === 100) {
        timer.cleared = true;
        timer.fn();
      }
    }
  }

  return {
    posted,
    publishPolicy,
    createTab: (tab) => tabCreatedListener(tab),
    sendRuntimeMessage: (msg, sender) => runtimeMessageListener(msg, sender),
    setSendMessageResponder: (fn) => { sendMessageResponder = fn; },
    removeTab: (tabId) => tabRemovedListener(tabId),
    removePolicy: (token) => nativeMessageListener({ type: "remove", protocolVersion: 2, token }),
    beforeRequest: async (details) => JSON.parse(JSON.stringify(await beforeRequestListener(details))),
    beforeSendHeaders: (details) => {
      if (!activeBeforeSendHeadersListener) return {};
      return JSON.parse(JSON.stringify(activeBeforeSendHeadersListener(details)));
    },
    headersReceived: (details) => headersReceivedListener(details),
    hasBeforeSendHeadersListener: () => activeBeforeSendHeadersListener !== null,
    flushEventTimers,
  };
}

test("service worker tracker fetch (tabId = -1) is blocked and attributes source to matching tab", async () => {
  const harness = createServiceWorkerHarness();
  await harness.publishPolicy({ token: "tab-1", tabId: 1, pageHost: "news.example" });

  const decision = await harness.beforeRequest({
    tabId: -1,
    type: "xmlhttprequest",
    url: "https://doubleclick.net/collect",
    originUrl: "https://news.example/sw.js",
  });
  assert.deepEqual(decision, { cancel: true });

  harness.flushEventTimers();
  const eventBatch = harness.posted.find((m) => m.type === "events");
  assert.ok(eventBatch);
  assert.equal(eventBatch.token, "tab-1");
  assert.equal(eventBatch.events[0].action, "B");
  assert.equal(eventBatch.events[0].source, "curated_hosts");

  // Unrelated Service Worker without a matching tab uses globalBlockingPolicy and emits no tab event.
  const postedCountBefore = harness.posted.length;
  const globalDecision = await harness.beforeRequest({
    tabId: -1,
    type: "xmlhttprequest",
    url: "https://uassets-ad.example/pixel",
    originUrl: "https://other.example/sw.js",
  });
  assert.deepEqual(globalDecision, { cancel: true });
  harness.flushEventTimers();
  assert.equal(harness.posted.length, postedCountBefore);
});

test("service worker fetch honors pausedHosts on matching tab policy", async () => {
  const harness = createServiceWorkerHarness();
  await harness.publishPolicy({
    token: "tab-1",
    tabId: 1,
    pageHost: "news.example",
    blockAds: true,
    pausedHosts: ["news.example"],
  });

  const decision = await harness.beforeRequest({
    tabId: -1,
    type: "xmlhttprequest",
    url: "https://doubleclick.net/collect",
    originUrl: "https://news.example/sw.js",
  });
  assert.deepEqual(decision, {});
});

test("service worker honors financial_sites in Standard mode and blocks in Strict mode", async () => {
  const harness = createServiceWorkerHarness();
  await harness.publishPolicy({
    token: "tab-bank",
    tabId: 1,
    pageHost: "bank.example",
    strictBlocking: false,
  });

  const standardDecision = await harness.beforeRequest({
    tabId: -1,
    type: "xmlhttprequest",
    url: "https://doubleclick.net/collect",
    originUrl: "https://bank.example/sw.js",
  });
  assert.deepEqual(standardDecision, {});

  await harness.publishPolicy({
    token: "tab-bank",
    tabId: 1,
    pageHost: "bank.example",
    strictBlocking: true,
  });

  const strictDecision = await harness.beforeRequest({
    tabId: -1,
    type: "xmlhttprequest",
    url: "https://doubleclick.net/collect",
    originUrl: "https://bank.example/sw.js",
  });
  assert.deepEqual(strictDecision, { cancel: true });
});

test("service worker and tab safety guards allow extension URLs, extension contexts, non-http schemes, and tabId=-1 main_frame", async () => {
  const harness = createServiceWorkerHarness();
  await harness.publishPolicy();

  const allowedCases = [
    { tabId: -1, type: "script", url: "moz-extension://ext-self/content.js", originUrl: "https://news.example/sw.js" },
    { tabId: 1, type: "script", url: "moz-extension://ext-self/content.js" },
    { tabId: -1, type: "xmlhttprequest", url: "https://doubleclick.net/collect", originUrl: "moz-extension://ext-self/background.html" },
    { tabId: -1, type: "xmlhttprequest", url: "https://doubleclick.net/collect", documentUrl: "moz-extension://ext-self/popup.html" },
    {
      tabId: -1,
      type: "xmlhttprequest",
      url: "https://doubleclick.net/collect",
      originUrl: "https://news.example/sw.js",
      frameAncestors: [{ frameId: 0, url: "moz-extension://ext-self/panel.html" }],
    },
    { tabId: -1, type: "xmlhttprequest", url: "data:text/plain,hello", originUrl: "https://news.example/sw.js" },
    { tabId: -1, type: "xmlhttprequest", url: "blob:https://news.example/1234", originUrl: "https://news.example/sw.js" },
    { tabId: -1, type: "xmlhttprequest", url: "about:blank", originUrl: "https://news.example/sw.js" },
    { tabId: -1, type: "main_frame", url: "https://doubleclick.net/", originUrl: "https://news.example/sw.js" },
  ];

  for (const details of allowedCases) {
    assert.deepEqual(await harness.beforeRequest(details), {}, JSON.stringify(details));
  }
});

test("per-tab blockAds=false, strictBlocking=true, and private pausedHosts do not corrupt globalBlockingPolicy, while globalBlockAds=false disables unrelated SW blocking", async () => {
  const harness = createServiceWorkerHarness();
  // Seed networkBlocker first with an active globalBlockAds=true policy.
  await harness.publishPolicy({
    token: "tab-init",
    tabId: 1,
    pageHost: "seed.example",
    blockAds: true,
    globalBlockAds: true,
  });
  assert.deepEqual(
    await harness.beforeRequest({
      tabId: -1,
      type: "xmlhttprequest",
      url: "https://doubleclick.net/collect",
      originUrl: "https://unrelated.example/sw.js",
    }),
    { cancel: true },
  );

  // Per-tab paused/off tab (blockAds: false) + strict tab + private pausedHosts must NOT leak globally.
  await harness.publishPolicy({
    token: "tab-paused",
    tabId: 2,
    pageHost: "paused-tab.example",
    blockAds: false,
    globalBlockAds: true,
    pausedHosts: ["private-only.example"],
  });
  await harness.publishPolicy({
    token: "tab-strict",
    tabId: 3,
    pageHost: "strict-tab.example",
    blockAds: true,
    globalBlockAds: true,
    strictBlocking: true,
    trimCrossSiteReferrer: true,
  });

  // Unrelated SW still blocks trackers.
  assert.deepEqual(
    await harness.beforeRequest({
      tabId: -1,
      type: "xmlhttprequest",
      url: "https://doubleclick.net/collect",
      originUrl: "https://unrelated.example/sw.js",
    }),
    { cancel: true },
  );
  // Private tab's pausedHosts did not leak into globalBlockingPolicy for other sites or after removal.
  assert.deepEqual(
    await harness.beforeRequest({
      tabId: -1,
      type: "xmlhttprequest",
      url: "https://doubleclick.net/collect",
      originUrl: "https://private-only.example/sw.js",
    }),
    { cancel: true },
  );
  // Strict tab did not turn strictBlocking=true globally for bank.example SW.
  assert.deepEqual(
    await harness.beforeRequest({
      tabId: -1,
      type: "xmlhttprequest",
      url: "https://doubleclick.net/collect",
      originUrl: "https://bank.example/sw.js",
    }),
    {},
  );

  // Global disable (globalBlockAds: false) stops unrelated SW blocking, then re-enabling restores it.
  await harness.publishPolicy({
    token: "tab-init",
    tabId: 1,
    pageHost: "seed.example",
    blockAds: false,
    globalBlockAds: false,
  });
  assert.deepEqual(
    await harness.beforeRequest({
      tabId: -1,
      type: "xmlhttprequest",
      url: "https://doubleclick.net/collect",
      originUrl: "https://unrelated.example/sw.js",
    }),
    {},
  );
  await harness.publishPolicy({
    token: "tab-init",
    tabId: 1,
    pageHost: "seed.example",
    blockAds: true,
    globalBlockAds: true,
  });
  assert.deepEqual(
    await harness.beforeRequest({
      tabId: -1,
      type: "xmlhttprequest",
      url: "https://doubleclick.net/collect",
      originUrl: "https://unrelated.example/sw.js",
    }),
    { cancel: true },
  );
});

test("tabId >= 0 missing-policy requests remain fail-closed", async () => {
  const harness = createServiceWorkerHarness();
  await harness.publishPolicy({ token: "tab-1", tabId: 1, pageHost: "news.example" });

  assert.deepEqual(
    await harness.beforeRequest({
      tabId: 99,
      type: "script",
      url: "https://example.com/app.js",
    }),
    { cancel: true },
  );
});

test("onBeforeSendHeaders handles tabId = -1 only when matching a tab policy and preserves listener lifecycle", async () => {
  const harness = createServiceWorkerHarness();
  await harness.publishPolicy({
    token: "tab-1",
    tabId: 1,
    pageHost: "news.example",
    doNotTrackEnabled: true,
    globalPrivacyControlEnabled: true,
    trimCrossSiteReferrer: true,
  });
  assert.equal(harness.hasBeforeSendHeadersListener(), true);

  // Matching tab policy applies DNT/GPC and trims cross-site Referer for Service Worker request.
  const matchedHeaders = harness.beforeSendHeaders({
    tabId: -1,
    url: "https://cdn.other.example/api",
    originUrl: "https://news.example/sw.js",
    requestHeaders: [{ name: "Referer", value: "https://news.example/sw.js" }],
  });
  assert.deepEqual(matchedHeaders, {
    requestHeaders: [
      { name: "DNT", value: "1" },
      { name: "Sec-GPC", value: "1" },
    ],
  });

  // Unmatched Service Worker origin returns {} (no Referer trimming fallback).
  assert.deepEqual(
    harness.beforeSendHeaders({
      tabId: -1,
      url: "https://cdn.other.example/api",
      originUrl: "https://unrelated.example/sw.js",
      requestHeaders: [{ name: "Referer", value: "https://unrelated.example/sw.js" }],
    }),
    {},
  );

  // Extension URLs / extension-originated requests return {}.
  assert.deepEqual(
    harness.beforeSendHeaders({
      tabId: -1,
      url: "https://cdn.other.example/api",
      originUrl: "moz-extension://ext-self/bg.html",
      requestHeaders: [],
    }),
    {},
  );

  // Disabling DNT and trimCrossSiteReferrer removes the listener completely.
  await harness.publishPolicy({
    token: "tab-1",
    tabId: 1,
    pageHost: "news.example",
    doNotTrackEnabled: false,
    trimCrossSiteReferrer: false,
  });
  assert.equal(harness.hasBeforeSendHeadersListener(), false);
});

test("tabId = -1 fallback requires exact pageHost match and merges conflicting same-host tabs strictly without misattributing telemetry", async () => {
  const harness = createServiceWorkerHarness();
  // Older paused parent domain tab must NOT match a subdomain SW (evil.github.io != github.io).
  await harness.publishPolicy({
    token: "tab-parent",
    tabId: 1,
    pageHost: "github.io",
    blockAds: true,
    pausedHosts: ["github.io"],
  });

  const subdomainDecision = await harness.beforeRequest({
    tabId: -1,
    type: "xmlhttprequest",
    url: "https://doubleclick.net/collect",
    originUrl: "https://evil.github.io/sw.js",
  });
  assert.deepEqual(subdomainDecision, { cancel: true });
  harness.flushEventTimers();
  assert.equal(harness.posted.filter((m) => m.type === "events").length, 0);

  // Two tabs on the exact same host: older paused tab + newer unpaused strict tab.
  // Merged fallback must honor the stricter unpaused protection and emit no ambiguous tab telemetry.
  await harness.publishPolicy({
    token: "tab-a",
    tabId: 2,
    pageHost: "bank.example",
    blockAds: true,
    pausedHosts: ["bank.example"],
    strictBlocking: false,
  });
  await harness.publishPolicy({
    token: "tab-b",
    tabId: 3,
    pageHost: "bank.example",
    blockAds: true,
    pausedHosts: [],
    strictBlocking: true,
  });

  const mergedDecision = await harness.beforeRequest({
    tabId: -1,
    type: "xmlhttprequest",
    url: "https://doubleclick.net/collect",
    originUrl: "https://bank.example/sw.js",
  });
  assert.deepEqual(mergedDecision, { cancel: true });
  harness.flushEventTimers();
  assert.equal(harness.posted.filter((m) => m.type === "events").length, 0);
});

test("flushEvents clears pendingEvents and schedules reconnect if nativePort.postMessage throws", async () => {
  let nativeMessageListener = null;
  let beforeRequestListener = null;
  let connectCount = 0;
  let throwOnEvents = true;
  const posted = [];
  const timers = [];
  let nextTimerId = 1;

  const context = vm.createContext({
    URL,
    Map,
    Set,
    Array,
    Object,
    Promise,
    Number,
    String,
    Boolean,
    Date,
    Uint8Array,
    Uint32Array,
    RegExp,
    Math,
    Error,
    JSON,
    atob,
    TextDecoder,
    console,
    setTimeout: (fn, delay) => {
      const entry = { id: nextTimerId++, fn, delay, cleared: false };
      timers.push(entry);
      return entry.id;
    },
    clearTimeout: (id) => {
      const entry = timers.find((timer) => timer.id === id);
      if (entry) entry.cleared = true;
    },
    fetch: async (url) => {
      const name = String(url).split("/").pop();
      if (Object.hasOwn(LIST_FIXTURES, name)) {
        return { ok: true, text: async () => LIST_FIXTURES[name] };
      }
      return { ok: false, text: async () => "" };
    },
    browser: {
      runtime: {
        getURL: (path) => `moz-extension://ext-self/${path}`,
        connectNative: () => {
          connectCount += 1;
          return {
            postMessage: (msg) => {
              if (throwOnEvents && msg.type === "events") {
                throw new Error("Attempt to postMessage on disconnected port");
              }
              posted.push(msg);
            },
            onMessage: { addListener: (fn) => { nativeMessageListener = fn; } },
            onDisconnect: { addListener: () => {} },
          };
        },
        onMessage: { addListener: () => {} },
      },
      tabs: {
        sendMessage: () => Promise.resolve(),
        onRemoved: { addListener: () => {} },
      },
      contentScripts: { register: async () => ({ unregister: async () => {} }) },
      webNavigation: { onCommitted: { addListener: () => {} } },
      webRequest: {
        onBeforeRequest: { addListener: (fn) => { beforeRequestListener = fn; } },
        onBeforeSendHeaders: { addListener: () => {}, removeListener: () => {} },
        onHeadersReceived: { addListener: () => {} },
        onCompleted: { addListener: () => {} },
        onErrorOccurred: { addListener: () => {} },
      },
    },
  });

  for (const script of [
    "rules.js",
    "host_blocker.js",
    "network_filters.js",
    "network_blocker.js",
    "privacy_signals.js",
    "animation_policy.js",
    "background.js",
  ]) {
    vm.runInContext(asset(script), context);
  }
  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tab-1",
    tabId: 1,
    revision: 1,
    privacySignalRevision: 1,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    doNotTrackEnabled: false,
    globalPrivacyControlEnabled: true,
    trimCrossSiteReferrer: false,
    strictBlocking: false,
    pageHost: "news.example",
    blockAds: true,
    globalBlockAds: true,
    hideConsent: false,
    cookieBannerRemovalDisabled: true,
    pausedHosts: [],
    rules: [],
    cosmetics: [],
  });
  for (let i = 0; i < 20; i++) await new Promise((resolve) => setImmediate(resolve));

  await beforeRequestListener({
    tabId: -1,
    type: "xmlhttprequest",
    url: "https://doubleclick.net/collect",
    originUrl: "https://news.example/sw.js",
  });

  // Trigger the 100ms flush timer while postMessage throws: must NOT throw and must schedule reconnect.
  const flushTimer = timers.find((t) => !t.cleared && t.delay === 100);
  assert.ok(flushTimer);
  flushTimer.cleared = true;
  assert.doesNotThrow(() => flushTimer.fn());

  // Reconnect timer fires and reconnects without replaying stale dropped batches.
  throwOnEvents = false;
  const reconnectTimer = timers.find((t) => !t.cleared && t.id > flushTimer.id);
  assert.ok(reconnectTimer);
  reconnectTimer.cleared = true;
  reconnectTimer.fn();
  assert.equal(connectCount, 2);
  assert.equal(posted.filter((m) => m.type === "events").length, 0);
});

test("unbound popup tab inherits opener policy for subresources and binds cleanly without cancel-all", async () => {
  const harness = createServiceWorkerHarness();
  await harness.publishPolicy({
    token: "opener-token",
    tabId: 1,
    pageHost: "app.example",
    blockAds: true,
    hideConsent: true,
    cookieBannerRemovalDisabled: false,
    doNotTrackEnabled: true,
    trimCrossSiteReferrer: true,
    rules: [],
  });
  await harness.publishPolicy({
    token: "popup-token",
    tabId: undefined,
    skipBootstrap: true,
    pageHost: null,
    blockAds: true,
    hideConsent: true,
    cookieBannerRemovalDisabled: false,
    doNotTrackEnabled: true,
    trimCrossSiteReferrer: true,
    rules: [],
  });
  harness.createTab({ id: 2, openerTabId: 1 });

  // Arbitrary unknown non-popup tabId must STILL be fail-closed even while pendingPopupTokens > 0!
  assert.deepEqual(
    await harness.beforeRequest({
      tabId: 99,
      type: "script",
      url: "https://example.com/unknown-tab.js",
    }),
    { cancel: true },
  );

  // Unbound popup main_frame request is tracked so cf-mitigated/status reaches native pre-bind.
  assert.deepEqual(
    await harness.beforeRequest({
      requestId: "req-popup-main",
      tabId: 2,
      type: "main_frame",
      url: "https://accounts.google.com/o/oauth2/v2/auth",
    }),
    {},
  );
  harness.headersReceived({
    requestId: "req-popup-main",
    type: "main_frame",
    url: "https://accounts.google.com/o/oauth2/v2/auth",
    statusCode: 403,
    responseHeaders: [{ name: "cf-mitigated", value: "challenge" }],
  });
  assert.ok(
    harness.posted.some(
      (msg) =>
        msg.type === "main-frame-response" &&
        msg.token === "opener-token" &&
        msg.cloudflareChallenge === true,
    ),
  );

  // Pre-bind beforeSendHeaders applies opener DNT and cross-site Referer trimming.
  const preBindHeaders = harness.beforeSendHeaders({
    tabId: 2,
    url: "https://accounts.google.com/gsi/client",
    originUrl: "https://app.example/",
    requestHeaders: [{ name: "Referer", value: "https://app.example/login" }],
  });
  assert.deepEqual(preBindHeaders, {
    requestHeaders: [
      { name: "DNT", value: "1" },
      { name: "Sec-GPC", value: "1" },
    ],
  });

  // Normal OAuth script on unbound popup tab must NOT be cancelled while tabId binds.
  assert.deepEqual(
    await harness.beforeRequest({
      tabId: 2,
      type: "script",
      url: "https://accounts.google.com/gsi/client",
    }),
    {},
  );
  // Inherited opener blocker & consent rules still block trackers and cmp.inmobi.com on unbound popups.
  assert.deepEqual(
    await harness.beforeRequest({
      tabId: 2,
      type: "script",
      url: "https://doubleclick.net/collect.js",
    }),
    { cancel: true },
  );
  assert.deepEqual(
    await harness.beforeRequest({
      tabId: 2,
      type: "script",
      url: "https://cmp.inmobi.com/choice.js",
    }),
    { cancel: true },
  );

  // Subframe request before top-frame bind MUST NOT overwrite boundPolicy.pageHost with subframe URL.
  harness.setSendMessageResponder(async (tabId, message) => {
    assert.equal(tabId, 2);
    assert.equal(message.type, "popup-bind-request");
    assert.equal(message.token, "popup-token");
    return { accepted: true };
  });
  const subframeReply = await harness.sendRuntimeMessage(
    { type: "content-policy-request" },
    {
      frameId: 12,
      url: "https://malicious-subframe.example/embed",
      tab: { id: 2, url: "https://accounts.google.com/o/oauth2/v2/auth" },
    },
  );
  assert.equal(subframeReply.ready, true);

  // Verify poisoned subframe host was NOT saved as top-level pageHost (pause/blocker stays scoped to accounts.google.com).
  assert.ok(
    harness.posted.some(
      (msg) => msg.type === "session-bound" && msg.token === "popup-token" && msg.tabId === 2,
    ),
  );
  // Even without tab.url, frameId !== 0 never sets pageHost to sender.url.
  await harness.publishPolicy({
    token: "popup-token-2",
    tabId: undefined,
    skipBootstrap: true,
    pageHost: null,
    pausedHosts: ["subframe.evil"],
  });
  harness.createTab({ id: 3, openerTabId: 1 });
  harness.setSendMessageResponder(async () => ({ accepted: true }));
  await harness.sendRuntimeMessage(
    { type: "content-policy-request" },
    { frameId: 5, url: "https://subframe.evil/frame", tab: { id: 3 } },
  );
  assert.deepEqual(
    await harness.beforeRequest({
      tabId: 3,
      type: "script",
      url: "https://doubleclick.net/collect.js",
      originUrl: "https://accounts.google.com/",
      documentUrl: "https://accounts.google.com/",
    }),
    { cancel: true },
  );

  // Removing an unbound popup tab cleans up pendingPopupTokens cleanly so unknown tabs remain closed.
  await harness.publishPolicy({
    token: "popup-token-3",
    tabId: undefined,
    skipBootstrap: true,
    pageHost: "accounts.google.com",
  });
  harness.createTab({ id: 4, openerTabId: 1 });
  harness.removeTab(4);
  assert.deepEqual(
    await harness.beforeRequest({
      tabId: 4,
      type: "script",
      url: "https://example.com/after-close.js",
    }),
    { cancel: true },
  );
});
