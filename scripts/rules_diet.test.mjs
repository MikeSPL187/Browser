import assert from "node:assert/strict";
import fs from "node:fs";
import test from "node:test";
import vm from "node:vm";

const asset = (name) => fs.readFileSync(
  new URL(`../app/src/gecko/assets/candy_privacy/${name}`, import.meta.url),
  "utf8",
);

const encode = (value) => Buffer.from(value, "utf8").toString("base64url");

test("rules.js hoists single UTF8_DECODER and stream-parses CRLF, UTF-8, and error cases", () => {
  const source = asset("rules.js");
  assert.equal((source.match(/new TextDecoder\(/g) || []).length, 1);
  assert.doesNotMatch(source, /split\(\/\\r\?\\n\/\)/);

  const context = vm.createContext({
    URL,
    Set,
    Map,
    Uint8Array,
    Uint32Array,
    TextDecoder,
    atob,
  });
  vm.runInContext(source, context);
  const rules = context.CandyPrivacyRules;

  const cosmeticText = [
    "candy-test-cosmetic:2\r",
    "# Hide rules: 2\r",
    "# Exception rules: 1\r",
    "# Generic hide exceptions: 1\r",
    "\r",
    `  H\tnews.example\t-\t${encode(".реклама-banner")}  \r`,
    `H\tnews.example\tother.news.example\t${encode(".promo")}\r`,
    `A\tnews.example\t-\t${encode(".promo")}\r`,
    "D\tforum.example\t-\t-\r",
  ].join("\n");
  const cosmetics = rules.parseCosmetic(cosmeticText, "candy-test-cosmetic:2");
  assert.equal(cosmetics.length, 4);
  assert.equal(cosmetics[0].selector, ".реклама-banner");
  assert.deepEqual(Array.from(cosmetics[1].excluded), ["other.news.example"]);
  assert.equal(cosmetics[3].selector, "");

  assert.throws(
    () => rules.parseCosmetic(cosmeticText.replace("# Hide rules: 2", "# Hide rules: 1"), "candy-test-cosmetic:2"),
    /Cosmetic count mismatch/,
  );
  assert.throws(
    () => rules.parseCosmetic("candy-test-cosmetic:2\n# Hide rules: 1\n# Exception rules: 0\n# Generic hide exceptions: 0\nH\tbad", "candy-test-cosmetic:2"),
    /Invalid cosmetic rule/,
  );

  const advancedText = [
    "candy-advanced-filter:2\r",
    "# Rules: 2\r",
    `B\tN\ttracker.example\t${encode("/ads/*")}\tnews.example\t-\t3\t-\r`,
    `B\tP\t*\t${encode("*")}\tmovies.example\tkids.movies.example\t*\tW\r`,
  ].join("\n");
  const advanced = rules.parseAdvanced(advancedText);
  assert.equal(advanced.length, 1);
  assert.equal(advanced[0].pattern, "/ads/*");
  const defusers = rules.parseWindowOpenDefusers(advancedText);
  assert.equal(defusers.length, 1);
  assert.equal(rules.defusesWindowOpen(defusers, "www.movies.example"), true);
  assert.equal(rules.defusesWindowOpen(defusers, "kids.movies.example"), false);

  const proceduralText = [
    "candy-procedural-cosmetic:1\r",
    "# Rules: 2\r",
    `H\tnews.example\t${encode(".card")}\t${encode("Реклама")}\ti\r`,
    `R\tnews.example\t${encode(".popup")}\t-\t-\r`,
  ].join("\n");
  const procedural = rules.parseProcedural(proceduralText);
  assert.equal(procedural.length, 2);
  assert.equal(procedural[0].text, "Реклама");
  assert.equal(procedural[0].ignoreCase, true);
  assert.equal(procedural[1].text, "");
  assert.equal(procedural[1].ignoreCase, false);
});

test("registrableDomain bounded LRU cache preserves semantics across > 2000 distinct hosts", () => {
  const context = vm.createContext({ URL, Set, Map, Uint8Array, Uint32Array, TextDecoder, atob });
  vm.runInContext(asset("rules.js"), context);
  const { registrableDomain } = context.CandyPrivacyRules;

  assert.equal(registrableDomain(null), null);
  assert.equal(registrableDomain(""), null);
  assert.equal(registrableDomain("localhost"), null);
  assert.equal(registrableDomain("com"), null);
  assert.equal(registrableDomain("cdn.news.co.uk"), "news.co.uk");
  assert.equal(registrableDomain("sub.school.k12.ca.us"), "school.k12.ca.us");

  for (let i = 0; i < 2500; i++) {
    assert.equal(registrableDomain(`sub${i}.site${i}.example`), `site${i}.example`);
  }
  assert.equal(registrableDomain("cdn.news.co.uk"), "news.co.uk");
  assert.equal(registrableDomain("sub0.site0.example"), "site0.example");
});

test("sortedHostIndex packs ASCII bytes into Uint8Array + single Uint32Array without TextEncoder", () => {
  const hostBlockerSource = asset("host_blocker.js");
  assert.match(hostBlockerSource, /new Uint8Array\(totalBytes\)/);
  assert.match(hostBlockerSource, /new Uint32Array\(count \+ 1\)/);

  const context = vm.createContext({
    Map,
    Set,
    URL,
    Uint8Array,
    Uint32Array,
    Math,
    String,
    Error,
    atob,
    TextDecoder,
  });
  vm.runInContext(asset("rules.js"), context);
  vm.runInContext(hostBlockerSource, context);
  const { sortedHostIndex } = context.CandyHostBlocker;

  const empty = sortedHostIndex("# comment only\r\n\n");
  assert.equal(empty.size, 0);
  assert.equal(empty.has("a.example"), false);

  const index = sortedHostIndex("a.example\r\na.example.com\nb.example\n");
  assert.equal(index.size, 3);
  assert.equal(index.has("a.example"), true);
  assert.equal(index.has("a.example.com"), true);
  assert.equal(index.has("b.example"), true);
  assert.equal(index.has("a.examplea.example.com"), false);
  assert.equal(index.has("a\u012eexample"), false);
  assert.equal(index.has(null), false);

  assert.throws(() => sortedHostIndex("a\u012eexample\n"), /ASCII/);
  assert.throws(() => sortedHostIndex("a.example\na.example\n"), /strictly sorted/);
  assert.throws(() => sortedHostIndex("b.example\na.example\n"), /strictly sorted/);
});

test("background onBeforeRequest parses details.url once and passes parsedUrl to network_blocker and rules", async () => {
  let urlConstructCount = 0;
  class CountingURL extends URL {
    constructor(input) {
      urlConstructCount += 1;
      super(input);
    }
  }
  let nativeMessageListener;
  let beforeRequestListener;
  const posted = [];
  const context = vm.createContext({
    URL: CountingURL,
    Map,
    Set,
    Array,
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
    atob,
    TextDecoder,
    setTimeout,
    clearTimeout,
    fetch: async (url) => {
      const name = String(url).split("/").pop();
      if (name === "candy_default_rules.txt") {
        return { ok: true, text: async () => "candy-rules:1\n" };
      }
      if (name === "uassets_advanced_filters.txt") {
        return {
          ok: true,
          text: async () => [
            "candy-advanced-filter:2",
            "# Rules: 1",
            `B\tN\ttracker.example\t${encode("/pixel*")}\tnews.example\t-\t3\t-`,
          ].join("\n"),
        };
      }
      if (name === "easylist_network_filters.txt") {
        return {
          ok: true,
          text: async () => "candy-network-filter:2\n# Rules: 0",
        };
      }
      return { ok: true, text: async () => "" };
    },
    browser: {
      runtime: {
        getURL: (path) => path,
        connectNative: () => ({
          postMessage: (msg) => posted.push(msg),
          onMessage: { addListener: (fn) => { nativeMessageListener = fn; } },
          onDisconnect: { addListener: () => {} },
        }),
        onMessage: { addListener: () => {} },
      },
      tabs: { sendMessage: () => Promise.resolve(), onRemoved: { addListener: () => {} } },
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
    token: "tok",
    tabId: 1,
    revision: 1,
    privacySignalRevision: 1,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    doNotTrackEnabled: false,
    globalPrivacyControlEnabled: true,
    blockAds: true,
    hideConsent: false,
    pageHost: "news.example",
    pausedHosts: [],
  });
  for (let i = 0; i < 15; i++) await new Promise((resolve) => setImmediate(resolve));
  assert.ok(posted.some((m) => m.type === "policy-ready"), JSON.stringify(posted));

  urlConstructCount = 0;
  const blocked = await beforeRequestListener({
    tabId: 1,
    type: "script",
    url: "https://tracker.example/pixel.js?cb=1",
  });
  assert.deepEqual(JSON.parse(JSON.stringify(blocked)), { cancel: true });
  assert.equal(urlConstructCount, 1);

  urlConstructCount = 0;
  const allowed = await beforeRequestListener({
    tabId: 1,
    type: "script",
    url: "https://cdn.example/app.js?v=1",
  });
  assert.deepEqual(JSON.parse(JSON.stringify(allowed)), {});
  assert.equal(urlConstructCount, 1);

  // Direct test-style calls without parsedUrl remain backward-compatible.
  urlConstructCount = 0;
  const blocker = context.CandyNetworkBlocker.create({
    advancedText: [
      "candy-advanced-filter:2",
      "# Rules: 1",
      `B\tN\ttracker.example\t${encode("/pixel*")}\tnews.example\t-\t3\t-`,
    ].join("\n"),
  });
  assert.equal(blocker.decide("https://tracker.example/pixel.js", "news.example")?.action, "B");
  assert.equal(urlConstructCount, 1);

  urlConstructCount = 0;
  assert.equal(
    blocker.decide("https://tracker.example/pixel.js", "news.example", {
      parsedUrl: {
        url: "https://tracker.example/pixel.js",
        host: "tracker.example",
        pathnameSearch: "/pixel.js",
        protocol: "https:",
      },
    })?.action,
    "B",
  );
  assert.equal(urlConstructCount, 0);
});

test("background attaches webRequest.onBeforeSendHeaders only when DNT or referrer trimming is active", async () => {
  let nativeMessageListener;
  let removedListener;
  const addCalls = [];
  const removeCalls = [];
  let activeListener = null;

  const context = vm.createContext({
    URL,
    Map,
    Set,
    Array,
    Promise,
    Number,
    String,
    Boolean,
    setTimeout,
    clearTimeout,
    CandyPrivacyRules: {
      parseCandyDefaults: () => [],
      parseSiteList: () => () => false,
      hostMatches: () => false,
      cosmeticPayload: () => ({ selectors: [], procedural: [] }),
    },
    CandyPrivacySignals: {
      registrationCode: () => "",
      requestHeaders: (headers, policy) => [
        ...(headers || []),
        ...(policy.doNotTrackEnabled ? [{ name: "DNT", value: "1" }] : []),
      ],
    },
    CandyAnimationPolicy: { registrationCode: () => "", stylesheet: "" },
    fetch: async () => ({ ok: true, text: async () => "" }),
    browser: {
      runtime: {
        getURL: (path) => path,
        connectNative: () => ({
          postMessage: () => {},
          onMessage: { addListener: (fn) => { nativeMessageListener = fn; } },
          onDisconnect: { addListener: () => {} },
        }),
        onMessage: { addListener: () => {} },
      },
      tabs: {
        sendMessage: () => Promise.resolve(),
        onRemoved: { addListener: (fn) => { removedListener = fn; } },
      },
      contentScripts: { register: async () => ({ unregister: async () => {} }) },
      webRequest: {
        onBeforeRequest: { addListener: () => {} },
        onBeforeSendHeaders: {
          addListener: (fn) => {
            addCalls.push(fn);
            activeListener = fn;
          },
          removeListener: (fn) => {
            removeCalls.push(fn);
            if (activeListener === fn) activeListener = null;
          },
        },
        onHeadersReceived: { addListener: () => {} },
        onErrorOccurred: { addListener: () => {} },
      },
    },
  });
  vm.runInContext(asset("background.js"), context);
  const settle = async () => {
    for (let i = 0; i < 8; i++) await new Promise((resolve) => setImmediate(resolve));
  };

  assert.equal(addCalls.length, 0);

  // GPC-only policy leaves onBeforeSendHeaders unattached (Gecko native GPC handles Sec-GPC).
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
  });
  await settle();
  assert.equal(addCalls.length, 0);
  assert.equal(activeListener, null);

  // Enabling DNT attaches listener once.
  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tab-1",
    tabId: 1,
    revision: 2,
    privacySignalRevision: 2,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    doNotTrackEnabled: true,
    globalPrivacyControlEnabled: true,
    trimCrossSiteReferrer: false,
  });
  await settle();
  assert.equal(addCalls.length, 1);
  assert.ok(activeListener);

  // Second policy with trimCrossSiteReferrer keeps listener attached without duplicate registration.
  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tab-2",
    tabId: 2,
    revision: 1,
    privacySignalRevision: 2,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    doNotTrackEnabled: true,
    globalPrivacyControlEnabled: true,
    trimCrossSiteReferrer: true,
  });
  await settle();
  assert.equal(addCalls.length, 1);
  assert.equal(removeCalls.length, 0);

  // Removing tab-1 still keeps listener because tab-2 needs trimCrossSiteReferrer.
  nativeMessageListener({ type: "remove", protocolVersion: 2, token: "tab-1" });
  assert.equal(removeCalls.length, 0);
  assert.ok(activeListener);

  // Closing tab-2 detaches listener cleanly.
  removedListener(2);
  assert.equal(removeCalls.length, 1);
  assert.equal(activeListener, null);
});

test("background onBeforeSendHeaders stays idempotent without removeListener across DNT toggles", async () => {
  let nativeMessageListener;
  const addCalls = [];

  const context = vm.createContext({
    URL,
    Map,
    Set,
    Array,
    Promise,
    Number,
    String,
    Boolean,
    setTimeout,
    clearTimeout,
    CandyPrivacyRules: {
      parseCandyDefaults: () => [],
      parseSiteList: () => () => false,
      hostMatches: () => false,
      cosmeticPayload: () => ({ selectors: [], procedural: [] }),
    },
    CandyPrivacySignals: {
      registrationCode: () => "",
      requestHeaders: (headers, policy) => [
        ...(headers || []),
        ...(policy.doNotTrackEnabled ? [{ name: "DNT", value: "1" }] : []),
      ],
    },
    CandyAnimationPolicy: { registrationCode: () => "", stylesheet: "" },
    fetch: async () => ({ ok: true, text: async () => "" }),
    browser: {
      runtime: {
        getURL: (path) => path,
        connectNative: () => ({
          postMessage: () => {},
          onMessage: { addListener: (fn) => { nativeMessageListener = fn; } },
          onDisconnect: { addListener: () => {} },
        }),
        onMessage: { addListener: () => {} },
      },
      tabs: { sendMessage: () => Promise.resolve(), onRemoved: { addListener: () => {} } },
      contentScripts: { register: async () => ({ unregister: async () => {} }) },
      webRequest: {
        onBeforeRequest: { addListener: () => {} },
        onBeforeSendHeaders: { addListener: (fn) => { addCalls.push(fn); } },
        onHeadersReceived: { addListener: () => {} },
        onErrorOccurred: { addListener: () => {} },
      },
    },
  });
  vm.runInContext(asset("background.js"), context);
  const settle = async () => {
    for (let i = 0; i < 8; i++) await new Promise((resolve) => setImmediate(resolve));
  };

  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tab-1",
    tabId: 1,
    revision: 1,
    privacySignalRevision: 1,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    doNotTrackEnabled: true,
    globalPrivacyControlEnabled: true,
  });
  await settle();
  assert.equal(addCalls.length, 1);
  assert.deepEqual(
    JSON.parse(JSON.stringify(addCalls[0]({ tabId: 1, requestHeaders: [] }))),
    { requestHeaders: [{ name: "DNT", value: "1" }] },
  );

  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tab-1",
    tabId: 1,
    revision: 2,
    privacySignalRevision: 2,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    doNotTrackEnabled: false,
    globalPrivacyControlEnabled: true,
  });
  await settle();
  assert.equal(addCalls.length, 1);
  assert.deepEqual(JSON.parse(JSON.stringify(addCalls[0]({ tabId: 1, requestHeaders: [] }))), {});

  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tab-1",
    tabId: 1,
    revision: 3,
    privacySignalRevision: 3,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    doNotTrackEnabled: true,
    globalPrivacyControlEnabled: true,
  });
  await settle();
  assert.equal(addCalls.length, 1);
  assert.deepEqual(
    JSON.parse(JSON.stringify(addCalls[0]({ tabId: 1, requestHeaders: [] }))),
    { requestHeaders: [{ name: "DNT", value: "1" }] },
  );
});

test("background eliminates 7-timer content-policy storm and pushes only on policy change", async () => {
  let nativeMessageListener;
  let beforeRequestListener;
  let committedListener;
  const runtimeListeners = [];
  const pushedMessages = [];
  const timers = [];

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
    setTimeout: (fn, delay) => {
      timers.push({ fn, delay });
      return timers.length;
    },
    clearTimeout: () => {},
    CandyPrivacyRules: {
      parseCandyDefaults: () => [],
      parseSiteList: () => () => false,
      hostMatches: () => false,
      cosmeticPayload: () => ({ selectors: [], procedural: [] }),
    },
    CandyPrivacySignals: {
      registrationCode: () => "",
      requestHeaders: (headers) => headers || [],
    },
    CandyAnimationPolicy: { registrationCode: () => "", stylesheet: "" },
    fetch: async () => ({ ok: true, text: async () => "" }),
    browser: {
      runtime: {
        getURL: (path) => path,
        connectNative: () => ({
          postMessage: () => {},
          onMessage: { addListener: (fn) => { nativeMessageListener = fn; } },
          onDisconnect: { addListener: () => {} },
        }),
        onMessage: { addListener: (fn) => runtimeListeners.push(fn) },
      },
      tabs: {
        sendMessage: (tabId, message) => {
          pushedMessages.push({ tabId, message });
          return Promise.resolve();
        },
        onRemoved: { addListener: () => {} },
      },
      contentScripts: { register: async () => ({ unregister: async () => {} }) },
      webNavigation: { onCommitted: { addListener: (fn) => { committedListener = fn; } } },
      webRequest: {
        onBeforeRequest: { addListener: (fn) => { beforeRequestListener = fn; } },
        onBeforeSendHeaders: { addListener: () => {}, removeListener: () => {} },
        onHeadersReceived: { addListener: () => {} },
        onErrorOccurred: { addListener: () => {} },
      },
    },
  });
  vm.runInContext(asset("background.js"), context);
  const settle = async () => {
    for (let i = 0; i < 8; i++) await new Promise((resolve) => setImmediate(resolve));
  };

  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tok",
    tabId: 5,
    revision: 1,
    privacySignalRevision: 1,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    navigationGeneration: 1,
    topInsetPx: 48,
  });
  await settle();
  assert.equal(pushedMessages.length, 1);

  // Duplicate policy with identical content-policy fields does not re-push.
  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tok",
    tabId: 5,
    revision: 1,
    privacySignalRevision: 1,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    navigationGeneration: 1,
    topInsetPx: 48,
  });
  await settle();
  assert.equal(pushedMessages.length, 1);

  // Navigations do not spawn retry timers or push storms.
  timers.length = 0;
  pushedMessages.length = 0;
  beforeRequestListener({ tabId: 5, type: "main_frame", requestId: "r1", url: "https://example.com/" });
  committedListener({ tabId: 5, frameId: 0, url: "https://example.com/" });
  assert.equal(timers.length, 0);
  assert.equal(pushedMessages.length, 0);

  // Pull-on-start returns current content policy synchronously.
  const pulled = await runtimeListeners[0]({ type: "content-policy-request" }, { tab: { id: 5 } });
  assert.equal(pulled.ready, true);
  assert.equal(pulled.topInsetPx, 48);
});

test("startGenericCosmetics coalesces rapid mutation bursts and disconnects on idle settle", async () => {
  const source = asset("content.js");
  const start = source.indexOf("(function installCandyCosmetics() {");
  const installer = source.slice(start, source.indexOf("})();", start) + "})();".length);

  const element = (id, classes, children = []) => {
    const node = { nodeType: 1, id, classList: new Set(classes), children };
    children.forEach((child, index) => { child.nextElementSibling = children[index + 1] || null; });
    node.firstElementChild = children[0] || null;
    return node;
  };
  const root = element("", [], [element("", ["ad-banner"])]);
  const messages = [];
  const frames = [];
  const timers = [];
  let observer = null;
  let disconnected = false;
  let now = 100;

  const document = {
    documentElement: root,
    head: { appendChild: (style) => { style.isConnected = true; } },
    createElement: () => ({ dataset: {}, isConnected: false, appendChild: () => {} }),
    createTextNode: (text) => ({ text }),
  };
  const context = vm.createContext({
    self: null,
    top: null,
    document,
    browser: {
      runtime: {
        sendMessage: (message) => {
          messages.push(message);
          if (message.type === "cosmetics") {
            return Promise.resolve({
              type: "cosmetics",
              selectors: [],
              procedural: [],
              generic: true,
              genericSelectors: [],
            });
          }
          return Promise.resolve({ type: "genericCosmetics", selectors: [] });
        },
      },
    },
    location: { href: "https://news.example/" },
    performance: { now: () => now },
    Promise,
    Set,
    WeakSet,
    Array,
    requestAnimationFrame: (callback) => frames.push(callback),
    MutationObserver: class {
      constructor(callback) { this.callback = callback; observer = this; }
      observe() {}
      disconnect() { disconnected = true; }
    },
    setTimeout: (fn, delay) => {
      const entry = { id: timers.length + 1, fn, delay, cleared: false, unref() {} };
      timers.push(entry);
      return entry;
    },
    clearTimeout: (entry) => {
      if (entry) entry.cleared = true;
    },
    addEventListener: () => {},
  });
  context.self = context;
  context.top = context;
  vm.runInContext(installer, context);

  const pumpFrames = async () => {
    for (let i = 0; i < 6; i++) {
      while (frames.length) frames.shift()();
      await new Promise((resolve) => setImmediate(resolve));
    }
  };
  await pumpFrames();
  assert.equal(messages.filter((m) => m.type === "genericCosmetics").length, 1);

  // First mutation batch runs promptly via rAF.
  now += 5;
  observer.callback([{ type: "childList", addedNodes: [element("", ["burst-1"])] }]);
  assert.equal(frames.length, 1);
  await pumpFrames();
  assert.equal(messages.filter((m) => m.type === "genericCosmetics").length, 2);

  // Subsequent rapid mutations within 120ms are coalesced into one throttle timer.
  now += 10;
  observer.callback([{ type: "childList", addedNodes: [element("", ["burst-2"])] }]);
  observer.callback([{ type: "childList", addedNodes: [element("", ["burst-3"])] }]);
  assert.equal(frames.length, 0);
  const throttleTimers = timers.filter((t) => !t.cleared && t.delay === 120);
  assert.equal(throttleTimers.length, 1);

  now += 120;
  throttleTimers[0].fn();
  await pumpFrames();
  const thirdReport = messages.filter((m) => m.type === "genericCosmetics").at(-1);
  assert.deepEqual(Array.from(thirdReport.classes).sort(), ["burst-2", "burst-3"]);

  // Idle settle timer disconnects the MutationObserver.
  const idleTimer = timers.filter((t) => !t.cleared && t.delay === 10000).at(-1);
  assert.ok(idleTimer);
  assert.equal(disconnected, false);
  idleTimer.fn();
  assert.equal(disconnected, true);
});
