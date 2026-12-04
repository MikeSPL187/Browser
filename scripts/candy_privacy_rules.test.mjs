import assert from "node:assert/strict";
import fs from "node:fs";
import test from "node:test";
import vm from "node:vm";

const context = vm.createContext({
  URL,
  Set,
  Map,
  Uint8Array,
  TextDecoder,
  atob,
});
const source = fs.readFileSync(
  new URL("../app/src/gecko/assets/candy_privacy/rules.js", import.meta.url),
  "utf8",
);
vm.runInContext(source, context);
const rules = context.CandyPrivacyRules;
const encode = (value) => Buffer.from(value, "utf8").toString("base64url");

test("advanced request rules preserve anchors, separators, party, and allow precedence", () => {
  const asset = [
    "candy-advanced-filter:2",
    "# Rules: 3",
    `B\tN\ttracker.example\t${encode("|/ads/*^")}\tnews.example\t-\t3\t-`,
    `A\tN\ttracker.example\t${encode("|/ads/allowed.js|")}\tnews.example\t-\t3\t-`,
    `B\tP\t*\t${encode("*")}\t-\t-\t*\t-`,
  ].join("\n");
  const parsed = rules.parseAdvanced(asset);

  assert.equal(parsed.length, 2);
  assert.equal(
    rules.advancedDecision(parsed, "https://tracker.example/ads/file.js?x=1", "news.example"),
    "B",
  );
  assert.equal(
    rules.advancedDecision(parsed, "https://tracker.example/ads/allowed.js", "news.example"),
    "A",
  );
  assert.equal(rules.advancedDecision(parsed, "https://tracker.example/ads/file.js", null), null);
  assert.equal(rules.urlPatternMatches("/ads/a", "|/ads/^^"), false);
});

test("cosmetic payload is host scoped, respects pause, and includes dynamic and procedural rules", () => {
  const cosmeticAsset = [
    "candy-test-cosmetic:2",
    "# Hide rules: 2",
    "# Exception rules: 1",
    "# Generic hide exceptions: 0",
    `A\tnews.example\t-\t${encode(".allowed")}`,
    `H\tnews.example\t-\t${encode(".allowed")}`,
    `H\tnews.example\t-\t${encode(".scoped-ad")}`,
  ].join("\n");
  const proceduralAsset = [
    "candy-procedural-cosmetic:1",
    "# Rules: 1",
    `H\tnews.example\t${encode(".sponsor")}\t${encode("Sponsored")}\ti`,
  ].join("\n");
  const staticRules = {
    cosmetics: rules.parseCosmetic(cosmeticAsset, "candy-test-cosmetic:2"),
    procedural: rules.parseProcedural(proceduralAsset),
    candyDefaults: [],
  };
  const policy = {
    pageHost: "news.example",
    blockAds: true,
    hideConsent: false,
    cookieBannerRemovalDisabled: true,
    pausedHosts: [],
    cosmetics: [{ id: "dynamic", h: "news.example", s: ".personal-ad" }],
  };

  const payload = rules.cosmeticPayload(staticRules, policy, "cdn.news.example");
  assert.ok(payload.selectors.includes(".scoped-ad"));
  assert.ok(payload.selectors.includes(".personal-ad"));
  assert.ok(!payload.selectors.includes(".allowed"));
  assert.equal(payload.procedural.length, 1);
  const paused = rules.cosmeticPayload(
    staticRules,
    { ...policy, pausedHosts: ["news.example"] },
    "news.example",
  );
  assert.equal(paused.selectors.length, 0);
  assert.equal(paused.procedural.length, 0);
  // A bank or payment frame: the bundled lists stay out, the person's own rule still hides.
  const exempt = rules.cosmeticPayload(staticRules, { ...policy, listsExempt: true }, "cdn.news.example");
  assert.deepEqual(Array.from(exempt.selectors), [".personal-ad"]);
  assert.equal(exempt.procedural.length, 0);
  assert.equal(exempt.generic, false);
});

test("public suffix wildcard matching mirrors Candy host rules", () => {
  assert.equal(rules.hostPatternMatches("sub.direct-cloud.co.uk", "direct-cloud.*"), true);
  assert.equal(rules.hostPatternMatches("direct-cloud.invalid.example", "direct-cloud.*"), false);
  assert.equal(rules.registrableDomain("cdn.news.co.uk"), "news.co.uk");
});

test("Reddit consent policy exposes only the observed dialog selector", () => {
  const candyDefaults = rules.parseCandyDefaults(fs.readFileSync(
    new URL("../app/src/blocking/assets/candy_default_rules.txt", import.meta.url),
    "utf8",
  ));
  const payload = rules.cosmeticPayload(
    { cosmetics: [], procedural: [], candyDefaults },
    {
      pageHost: "www.reddit.com",
      blockAds: false,
      hideConsent: true,
      cookieBannerRemovalDisabled: false,
      pausedHosts: [],
      cosmetics: [],
    },
    "www.reddit.com",
  );

  assert.deepEqual(Array.from(payload.selectors), ["#data-protection-consent-dialog"]);
});

test("Candy cookie defaults parse before the Gecko privacy host becomes ready", () => {
  const readAsset = (name) => fs.readFileSync(
    new URL(`../app/src/blocking/assets/${name}`, import.meta.url),
    "utf8",
  );
  assert.equal(rules.parseCandyDefaults(readAsset("candy_default_rules.txt")).length, 49);
});

test("safe-area policy push has a bounded content-side race fallback", () => {
  const bridge = fs.readFileSync(
    new URL("../app/src/gecko/assets/candy_privacy/content_top_inset_bridge.js", import.meta.url),
    "utf8",
  );
  const background = fs.readFileSync(
    new URL("../app/src/gecko/assets/candy_privacy/background.js", import.meta.url),
    "utf8",
  );

  assert.doesNotMatch(background, /contentPolicyRetryDelaysMillis/);
  assert.doesNotMatch(background, /scheduleContentPolicy/);
  assert.match(background, /message\.type === "content-policy-request"/);
  assert.match(background, /publishContentPolicy\(message\.token, readyPolicy\)/);
  assert.match(background, /latestPolicyRevisionByToken/);
  assert.match(background, /message\.revision < latestRevision/);
  assert.match(bridge, /policyRetryDelaysMillis/);
  assert.match(bridge, /if \(policyReady\) return/);
  assert.match(bridge, /policyRetryIndex >= policyRetryDelaysMillis\.length/);
  assert.equal((bridge.match(/policyRetryIndex = 0;/g) || []).length, 1);
  assert.match(background, /ready: Boolean\(policy\)/);
  assert.match(background, /revision: Number\.isSafeInteger\(policy\?\.revision\)/);
  assert.match(bridge, /revision < state\.revision/);
  assert.match(background, /safeAreaLayoutQuietPeriodMillis/);
  assert.match(background, /safeAreaRequiredFailureCount/);
  assert.match(bridge, /safeAreaLayoutQuietPeriodMillis/);
  assert.match(bridge, /safeAreaRequiredFailureCount/);
  assert.match(bridge, /revision !== state\.revision/);
  assert.match(bridge, /revision,/);
  assert.match(background, /policy\.revision === message\.revision/);
  assert.doesNotMatch(bridge, /console\.(?:log|warn|error)/);
});

test("privacy host uses required MV2 web origins for document-start scripts", () => {
  assert.equal(
    fs.existsSync(new URL("../app/src/gecko/assets/candy_privacy/manifest.json", import.meta.url)),
    false,
  );
  const manifestText = fs.readFileSync(
    new URL("../app/src/gecko/candy_privacy_manifest.json", import.meta.url),
    "utf8",
  );
  const manifest = JSON.parse(manifestText);

  assert.equal(manifest.manifest_version, 2);
  assert.ok(manifest.permissions.includes("<all_urls>"));
  assert.ok(manifest.permissions.includes("privacy"));
  assert.ok(manifest.permissions.includes("nativeMessagingFromContent"));
  assert.equal(manifest.host_permissions, undefined);
  const contentText = fs.readFileSync(
    new URL("../app/src/gecko/assets/candy_privacy/content.js", import.meta.url),
    "utf8",
  );
  assert.match(contentText, /const NATIVE_APP = "dev\.sk2andy\.materialbrowser\.privacy";/);
  assert.equal(manifest.content_scripts[0].all_frames, false);
  assert.deepEqual(
    manifest.content_scripts[0].js,
    [
      "content_top_inset_bridge.js",
      "text_input_occlusion.js",
      "content_site_color.js",
      "reader_probe.js",
      "hide_distractions.js",
      "login_field_focus.js",
    ],
  );
  assert.equal(manifest.content_scripts[0].js.includes("content_top_inset.js"), false);
  assert.equal(manifest.content_scripts[1].all_frames, true);
  assert.deepEqual(
    manifest.content_scripts[1].js,
    ["privacy_signals.js", "animation_policy.js", "content.js", "tap_highlight.js"],
  );
  assert.equal(manifest.content_scripts[1].js.includes("dom_probe.js"), false);
  assert.equal(manifest.content_scripts[1].js.includes("login_field_focus.js"), false);
  assert.match(manifestText, /"privacy_signals\.js", "animation_policy\.js", "content\.js"/);
});

test("WebRTC policies use fail-closed ordering and acknowledge verified settings", async () => {
  let nativeMessageListener;
  const operations = [];
  const postedNativeMessages = [];
  const setting = (name, defaultValue) => {
    let value = defaultValue;
    let controlled = false;
    return {
      set: async (details) => {
        operations.push(`${name}:set:${details.value}`);
        value = details.value;
        controlled = true;
      },
      clear: async () => {
        operations.push(`${name}:clear`);
        value = defaultValue;
        controlled = false;
      },
      get: async () => ({
        value,
        levelOfControl: controlled ?
          "controlled_by_this_extension" : "controllable_by_this_extension",
      }),
    };
  };
  const backgroundContext = vm.createContext({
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
    CandyPrivacyRules: {},
    CandyPrivacySignals: { requestHeaders: (headers) => headers || [] },
    browser: {
      privacy: {
        network: {
          peerConnectionEnabled: setting("peer", true),
          webRTCIPHandlingPolicy: setting("ip", "default"),
        },
      },
      runtime: {
        getURL: (path) => path,
        connectNative: () => ({
          postMessage: (message) => postedNativeMessages.push(message),
          onMessage: { addListener: (listener) => { nativeMessageListener = listener; } },
          onDisconnect: { addListener: () => {} },
        }),
        onMessage: { addListener: () => {} },
      },
      tabs: {
        sendMessage: () => Promise.resolve(),
        onRemoved: { addListener: () => {} },
      },
      webRequest: {
        onBeforeRequest: { addListener: () => {} },
        onBeforeSendHeaders: { addListener: () => {} },
        onHeadersReceived: { addListener: () => {} },
        onErrorOccurred: { addListener: () => {} },
      },
    },
  });
  vm.runInContext(
    fs.readFileSync(
      new URL("../app/src/gecko/assets/candy_privacy/background.js", import.meta.url),
      "utf8",
    ),
    backgroundContext,
  );

  nativeMessageListener({
    type: "webrtc-policy",
    protocolVersion: 2,
    revision: 1,
    peerConnectionsEnabled: true,
    ipHandlingPolicy: "proxy_only",
  });
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(operations, ["ip:set:proxy_only", "peer:clear"]);

  operations.length = 0;
  nativeMessageListener({
    type: "webrtc-policy",
    protocolVersion: 2,
    revision: 2,
    peerConnectionsEnabled: true,
    ipHandlingPolicy: "default_public_interface_only",
  });
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(operations, ["ip:set:default_public_interface_only", "peer:clear"]);

  operations.length = 0;
  nativeMessageListener({
    type: "webrtc-policy",
    protocolVersion: 2,
    revision: 3,
    peerConnectionsEnabled: true,
    ipHandlingPolicy: "disable_non_proxied_udp",
  });
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(operations, ["ip:set:disable_non_proxied_udp", "peer:clear"]);

  operations.length = 0;
  nativeMessageListener({
    type: "webrtc-policy",
    protocolVersion: 2,
    revision: 4,
    peerConnectionsEnabled: false,
    ipHandlingPolicy: null,
  });
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(operations, ["peer:set:false", "ip:clear"]);

  operations.length = 0;
  nativeMessageListener({
    type: "webrtc-policy",
    protocolVersion: 2,
    revision: 5,
    peerConnectionsEnabled: true,
    ipHandlingPolicy: null,
  });
  await new Promise((resolve) => setImmediate(resolve));
  assert.deepEqual(operations, ["peer:clear", "ip:clear"]);
  assert.deepEqual(
    postedNativeMessages
      .filter((message) => message.type === "webrtc-policy-ready")
      .map((message) => message.revision),
    [1, 2, 3, 4, 5],
  );
});

test("newer privacy policy wins while older cookie rules are still loading", async () => {
  const cookieAssetResolvers = [];
  let nativeMessageListener;
  let beforeRequestListener;
  let beforeSendHeadersListener;
  let headersReceivedListener;
  let headersReceivedExtraInfoSpec;
  const runtimeMessageListeners = [];
  const postedNativeMessages = [];
  const privacyOrdering = [];
  const privacyRegistrationAttempts = [];
  const privacyRegistrations = [];
  const backgroundContext = vm.createContext({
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
      registrationCode: (_settings, revision) => `/* privacy revision ${revision} */`,
      requestHeaders: (headers, policy) => {
        const filtered = (headers || []).filter((header) =>
          !["dnt", "sec-gpc"].includes(header.name.toLowerCase()),
        );
        if (policy.doNotTrackEnabled) filtered.push({ name: "DNT", value: "1" });
        if (policy.globalPrivacyControlEnabled) {
          filtered.push({ name: "Sec-GPC", value: "1" });
        }
        return filtered;
      },
    },
    CandyAnimationPolicy: {
      registrationCode: (revision) => `/* animation revision ${revision} */`,
      stylesheet: "* { animation-duration: 0s !important; }",
    },
    fetch: () => new Promise((resolve) => { cookieAssetResolvers.push(resolve); }),
    browser: {
      runtime: {
        getURL: (path) => path,
        connectNative: () => ({
          postMessage: (message) => {
            postedNativeMessages.push(message);
            if (message.type === "policy-ready") privacyOrdering.push("policy-ready");
          },
          onMessage: { addListener: (listener) => { nativeMessageListener = listener; } },
          onDisconnect: { addListener: () => {} },
        }),
        onMessage: { addListener: (listener) => runtimeMessageListeners.push(listener) },
      },
      tabs: {
        sendMessage: () => Promise.resolve(),
        onRemoved: { addListener: () => {} },
      },
      contentScripts: {
        register: async (options) => {
          privacyOrdering.push(
            options.matchOriginAsFallback === true ? "register-primary" : "register-fallback",
          );
          privacyRegistrationAttempts.push(options);
          if (
            privacyRegistrationAttempts.length === 1 &&
            options.matchOriginAsFallback === true
          ) {
            throw new Error("matchOriginAsFallback is unsupported");
          }
          const registration = {
            options,
            unregistered: false,
            unregister: async () => { registration.unregistered = true; },
          };
          privacyRegistrations.push(registration);
          return registration;
        },
      },
      webRequest: {
        onBeforeRequest: {
          addListener: (listener) => { beforeRequestListener = listener; },
        },
        onBeforeSendHeaders: {
          addListener: (listener) => { beforeSendHeadersListener = listener; },
        },
        onHeadersReceived: {
          addListener: (listener, _filter, extraInfoSpec) => {
            headersReceivedListener = listener;
            headersReceivedExtraInfoSpec = extraInfoSpec;
          },
        },
        onErrorOccurred: { addListener: () => {} },
      },
    },
  });
  vm.runInContext(
    fs.readFileSync(
      new URL("../app/src/gecko/assets/candy_privacy/background.js", import.meta.url),
      "utf8",
    ),
    backgroundContext,
  );
  assert.equal(headersReceivedExtraInfoSpec.join(","), "responseHeaders");

  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tab-token",
    revision: 1,
    privacySignalRevision: 1,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    doNotTrackEnabled: true,
    globalPrivacyControlEnabled: true,
    navigationGeneration: 0,
    hideConsent: true,
  });
  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tab-token",
    revision: 2,
    privacySignalRevision: 1,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    doNotTrackEnabled: true,
    globalPrivacyControlEnabled: true,
    navigationGeneration: 0,
    hideConsent: false,
    safeAreaLayoutQuietPeriodMillis: 5000,
    safeAreaRequiredFailureCount: 0,
  });
  await new Promise((resolve) => setImmediate(resolve));
  cookieAssetResolvers.forEach((resolve) => resolve({ ok: true, text: () => Promise.resolve("") }));
  await new Promise((resolve) => setImmediate(resolve));

  assert.equal(privacyRegistrations.length, 1);
  assert.equal(privacyRegistrationAttempts.length, 2);
  assert.equal(privacyRegistrationAttempts[0].matchOriginAsFallback, true);
  assert.equal(privacyRegistrations[0].options.runAt, "document_start");
  assert.equal(privacyRegistrations[0].options.allFrames, true);
  assert.equal(privacyRegistrations[0].options.matchAboutBlank, true);
  assert.equal(privacyRegistrations[0].options.matchOriginAsFallback, undefined);
  assert.ok(
    privacyOrdering.indexOf("register-fallback") < privacyOrdering.indexOf("policy-ready"),
  );
  assert.ok(postedNativeMessages.some((message) => message.type === "policy-ready"));

  const sendRuntimeMessage = async (message, sender) => {
    for (const listener of runtimeMessageListeners) {
      const result = listener(message, sender);
      if (result !== undefined) return result;
    }
    return undefined;
  };
  await sendRuntimeMessage(
    { type: "bind", token: "tab-token" },
    { tab: { id: 7 } },
  );
  beforeRequestListener({
    type: "main_frame",
    tabId: 7,
    requestId: "request-404",
    url: "https://example.com/missing",
  });
  headersReceivedListener({
    type: "xmlhttprequest",
    tabId: 7,
    requestId: "request-subresource",
    url: "https://example.com/missing-api",
    statusCode: 404,
    responseHeaders: [{ name: "cf-mitigated", value: "challenge" }],
  });
  assert.equal(
    postedNativeMessages.some((message) => message.type === "main-frame-response"),
    false,
  );
  headersReceivedListener({
    type: "main_frame",
    tabId: 7,
    requestId: "request-404",
    url: "https://example.com/missing",
    statusCode: 404,
    responseHeaders: [{ name: "CF-Mitigated", value: " Challenge " }],
  });
  assert.deepEqual(
    JSON.parse(JSON.stringify(
      postedNativeMessages.find((message) => message.type === "main-frame-response"),
    )),
    {
      type: "main-frame-response",
      protocolVersion: 2,
      token: "tab-token",
      revision: 2,
      navigationGeneration: 0,
      url: "https://example.com/missing",
      statusCode: 404,
      cloudflareChallenge: true,
    },
  );
  beforeRequestListener({
    type: "main_frame",
    tabId: 7,
    requestId: "request-not-challenge",
    url: "https://example.com/ok",
  });
  headersReceivedListener({
    type: "main_frame",
    tabId: 7,
    requestId: "request-not-challenge",
    url: "https://example.com/ok",
    statusCode: 200,
    responseHeaders: [{ name: "cf-mitigated", value: "not-a-challenge" }],
  });
  assert.equal(
    Object.hasOwn(
      postedNativeMessages.filter((message) => message.type === "main-frame-response").at(-1),
      "cloudflareChallenge",
    ),
    false,
  );
  const policy = await sendRuntimeMessage(
    { type: "content-policy-request" },
    { tab: { id: 7 } },
  );

  assert.equal(policy.revision, 2);
  assert.equal(policy.safeAreaLayoutQuietPeriodMillis, 800);
  assert.equal(policy.safeAreaRequiredFailureCount, 2);
  const fallbackCount = postedNativeMessages.filter(
    (message) => message.type === "safe-area-fallback",
  ).length;
  await sendRuntimeMessage(
    { type: "safe-area-fallback", navigationGeneration: 0, revision: 1 },
    { tab: { id: 7 } },
  );
  assert.equal(
    postedNativeMessages.filter((message) => message.type === "safe-area-fallback").length,
    fallbackCount,
  );
  await sendRuntimeMessage(
    { type: "safe-area-fallback", navigationGeneration: 0, revision: 2 },
    { tab: { id: 7 } },
  );
  assert.equal(
    postedNativeMessages.filter((message) => message.type === "safe-area-fallback").at(-1).revision,
    2,
  );
  const backdropCount = postedNativeMessages.filter(
    (message) => message.type === "status-bar-backdrop",
  ).length;
  await sendRuntimeMessage(
    { type: "status-bar-backdrop", navigationGeneration: 0, revision: 1, themeColor: "#ff4500" },
    { tab: { id: 7 } },
  );
  assert.equal(
    postedNativeMessages.filter((message) => message.type === "status-bar-backdrop").length,
    backdropCount,
  );
  await sendRuntimeMessage(
    { type: "status-bar-backdrop", navigationGeneration: 0, revision: 2, themeColor: "#ff4500" },
    { tab: { id: 7 } },
  );
  assert.equal(
    postedNativeMessages.filter((message) => message.type === "status-bar-backdrop").at(-1).themeColor,
    "#ff4500",
  );
  await sendRuntimeMessage(
    { type: "status-bar-backdrop", navigationGeneration: 0, revision: 2, themeColor: null },
    { tab: { id: 7 } },
  );
  assert.equal(
    postedNativeMessages.filter((message) => message.type === "status-bar-backdrop").at(-1).themeColor,
    null,
  );
  const siteColorCount = postedNativeMessages.filter((message) => message.type === "site-color").length;
  await sendRuntimeMessage(
    { type: "site-color", navigationGeneration: 0, revision: 1, themeColor: "#1da1f2" },
    { tab: { id: 7 } },
  );
  assert.equal(
    postedNativeMessages.filter((message) => message.type === "site-color").length,
    siteColorCount,
  );
  await sendRuntimeMessage(
    { type: "site-color", navigationGeneration: 0, revision: 2, themeColor: "#1da1f2" },
    { tab: { id: 7 } },
  );
  assert.equal(
    postedNativeMessages.filter((message) => message.type === "site-color").at(-1).themeColor,
    "#1da1f2",
  );
  await sendRuntimeMessage(
    { type: "reader-available", navigationGeneration: 0, revision: 2, readerAvailable: true },
    { tab: { id: 7 } },
  );
  assert.equal(
    postedNativeMessages.filter((message) => message.type === "reader-available").at(-1).readerAvailable,
    true,
  );
  assert.ok(
    postedNativeMessages.some((message) =>
      message.type === "policy-ready" &&
      message.token === "tab-token" &&
      message.revision === 1,
    ),
  );

  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "new-signals",
    revision: 1,
    privacySignalRevision: 2,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    doNotTrackEnabled: false,
    globalPrivacyControlEnabled: false,
    navigationGeneration: 0,
    hideConsent: false,
  });
  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "stale-signals",
    revision: 1,
    privacySignalRevision: 1,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    doNotTrackEnabled: true,
    globalPrivacyControlEnabled: true,
    navigationGeneration: 0,
    hideConsent: false,
  });
  await new Promise((resolve) => setImmediate(resolve));
  await sendRuntimeMessage(
    { type: "bind", token: "stale-signals" },
    { tab: { id: 8 } },
  );
  const staleRequestResult = beforeSendHeadersListener({
    tabId: 8,
    requestHeaders: [{ name: "DNT", value: "0" }, { name: "Sec-GPC", value: "0" }],
  });
  assert.deepEqual(JSON.parse(JSON.stringify(staleRequestResult.requestHeaders)), []);
  assert.equal(privacyRegistrations.length, 2);
  assert.equal(privacyRegistrationAttempts.length, 3);
  assert.equal(privacyRegistrationAttempts[2].matchOriginAsFallback, undefined);
  assert.equal(privacyRegistrations[0].unregistered, true);
  assert.match(privacyRegistrations[1].options.js[0].code, /privacy revision 2/);

  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "animations-disabled",
    revision: 1,
    privacySignalRevision: 2,
    doNotTrackEnabled: false,
    globalPrivacyControlEnabled: false,
    animationPolicyRevision: 2,
    animationsEnabled: false,
    navigationGeneration: 0,
    hideConsent: false,
  });
  await new Promise((resolve) => setImmediate(resolve));
  await new Promise((resolve) => setImmediate(resolve));
  const animationRegistration = privacyRegistrations.at(-1);
  assert.equal(privacyRegistrations.length, 3);
  assert.equal(animationRegistration.options.cssOrigin, "user");
  assert.equal(animationRegistration.options.runAt, "document_start");
  assert.equal(animationRegistration.options.allFrames, true);
  assert.match(animationRegistration.options.js[0].code, /animation revision 2/);

  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "animations-enabled",
    revision: 1,
    privacySignalRevision: 2,
    doNotTrackEnabled: false,
    globalPrivacyControlEnabled: false,
    animationPolicyRevision: 3,
    animationsEnabled: true,
    navigationGeneration: 0,
    hideConsent: false,
  });
  await new Promise((resolve) => setImmediate(resolve));
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(animationRegistration.unregistered, true);
  assert.equal(privacyRegistrations.length, 3);
});

test("the host index gives every frame the same ad selectors as the full scan", () => {
  const readList = (name) => fs.readFileSync(
    new URL(`../app/src/blocking/assets/${name}`, import.meta.url),
    "utf8",
  );
  const cosmetics = [
    ...rules.parseCosmetic(readList("easylist_cosmetic_rules.txt"), "candy-easylist-cosmetic:2"),
    ...rules.parseCosmetic(readList("uassets_cosmetic_rules.txt"), "candy-uassets-cosmetic:2"),
  ];
  const indexed = rules.indexCosmetics(cosmetics);
  const procedural = rules.parseProcedural(readList("uassets_procedural_cosmetic_rules.txt"));
  const policy = { blockAds: true, pausedHosts: [], cosmetics: [], hideConsent: false, pageHost: null };
  // Every 100th host the lists scope rules to, so the compact buckets are checked across the lists.
  const listedHosts = [...new Set(cosmetics.map((rule) => rule.host))]
    .filter((host) => host !== "*" && !host.endsWith(".*")).filter((_, i) => i % 100 === 0);
  assert.ok(listedHosts.length > 50);
  const hosts = ["www.reddit.com", "news.ycombinator.com", "www.google.de", "m.youtube.com",
    "www.skai.gr", "example.com", "www.9anime.vip", ...listedHosts.map((host) => `www.${host}`)];
  for (const host of hosts) {
    const full = rules.cosmeticPayload({ cosmetics, procedural, candyDefaults: [] }, policy, host);
    const fast = rules.cosmeticPayload({ cosmetics: indexed, procedural, candyDefaults: [] }, policy, host);
    assert.deepEqual(Array.from(fast.selectors).sort(), Array.from(full.selectors).sort(), host);
  }
  const started = performance.now();
  for (let i = 0; i < 200; i++) {
    rules.cosmeticPayload({ cosmetics: indexed, procedural, candyDefaults: [] }, policy, `s${i}.example.org`);
  }
  console.log(`ad cosmetics: ${((performance.now() - started) / 200).toFixed(3)} ms per frame`);
  assert.equal(rules.cosmeticPayload({ cosmetics: indexed, procedural, candyDefaults: [] },
    { ...policy, blockAds: false }, "www.reddit.com").selectors.length, 0);
});

test("generic cosmetics follow exceptions, generichide and host exclusions", () => {
  const rule = (action, host, selector, excluded = []) => ({ action, host, selector, excluded });
  const indexed = rules.indexCosmetics([
    rule("H", "*", ".ad-banner"),
    rule("H", "*", "#sponsor"),
    rule("H", "*", "div[data-ad]"),
    rule("H", "*", ".partner", ["shop.example"]),
    rule("H", "*", ".promo", ["shop.example"]),
    rule("H", "*", ".promo"),
    rule("A", "news.example", ".ad-banner"),
    rule("A", "*", "div[data-ad]"),
    rule("D", "forum.example", ""),
    rule("H", "news.example", ".scoped"),
  ]);
  const names = { classes: ["ad-banner", "partner", "promo", "plain"], ids: ["sponsor", "main"] };
  const sorted = (values) => Array.from(values).sort();

  assert.deepEqual(sorted(rules.genericSelectors(indexed, "www.example.org", names)),
    ["#sponsor", ".ad-banner", ".partner", ".promo"]);
  assert.deepEqual(sorted(rules.genericSelectors(indexed, "cdn.news.example", names)),
    ["#sponsor", ".partner", ".promo"]);
  // Every copy of `.partner` excludes the shop; `.promo` also has a copy without exclusions.
  assert.deepEqual(sorted(rules.genericSelectors(indexed, "shop.example", names)),
    ["#sponsor", ".ad-banner", ".promo"]);
  assert.deepEqual(Array.from(rules.genericSelectors(indexed, "m.forum.example", names)), []);
  assert.deepEqual(Array.from(rules.genericSelectors(indexed, "accounts.google.com", names)), []);
  assert.deepEqual(Array.from(rules.genericSelectors(indexed, "www.example.org", { classes: "ad-banner" })), []);

  const policy = { blockAds: true, pausedHosts: [], cosmetics: [], hideConsent: false, pageHost: null };
  const payload = rules.cosmeticPayload({ cosmetics: indexed, procedural: [], candyDefaults: [] }, policy, "a.example");
  assert.equal(payload.generic, true);
  assert.deepEqual(Array.from(payload.genericSelectors), []);
  assert.ok(!payload.selectors.includes(".ad-banner"));
  const forum = rules.cosmeticPayload({ cosmetics: indexed, procedural: [], candyDefaults: [] }, policy, "forum.example");
  assert.equal(forum.generic, false);
  const off = rules.cosmeticPayload({ cosmetics: indexed, procedural: [], candyDefaults: [] },
    { ...policy, blockAds: false }, "a.example");
  assert.equal(off.generic, false);
  assert.equal(rules.cosmeticPayload({ cosmetics: [], procedural: [], candyDefaults: [] }, policy, "a.example")
    .generic, false);
});

test("generic cosmetics on the bundled lists match a full scan of the lists", () => {
  const readList = (name) => fs.readFileSync(
    new URL(`../app/src/blocking/assets/${name}`, import.meta.url),
    "utf8",
  );
  const cosmetics = [
    ...rules.parseCosmetic(readList("easylist_cosmetic_rules.txt"), "candy-easylist-cosmetic:2"),
    ...rules.parseCosmetic(readList("uassets_cosmetic_rules.txt"), "candy-uassets-cosmetic:2"),
  ];
  const indexed = rules.indexCosmetics(cosmetics);
  const generic = cosmetics.filter((rule) => rule.host === "*" && rule.action === "H");
  assert.ok(indexed.generic.classes.size + indexed.generic.ids.size > 12000);
  assert.ok(indexed.generic.complex.length > 0 && indexed.generic.complex.length <= 1024);

  // The full scan the index replaces: a generic selector applies on a host unless generichide
  // covers the host, an exception names it there, or every copy of it excludes the host.
  const applies = (host, selector) => {
    if (["accounts.google.*", "mail.google.*", "maps.google.*"].some((p) => rules.hostPatternMatches(host, p))) {
      return false;
    }
    const matches = (rule) => rules.hostPatternMatches(host, rule.host) &&
      !rule.excluded.some((pattern) => rules.hostPatternMatches(host, pattern));
    if (cosmetics.some((rule) => rule.action === "D" && matches(rule))) return false;
    if (cosmetics.some((rule) => rule.action === "A" && rule.selector === selector &&
      rules.hostPatternMatches(host, rule.host))) return false;
    return generic.some((rule) => rule.selector === selector &&
      !rule.excluded.some((pattern) => rules.hostPatternMatches(host, pattern)));
  };
  const names = { classes: [], ids: [] };
  const sample = [...indexed.generic.classes].filter((_, i) => i % 40 === 0)
    .concat([...indexed.generic.ids].filter((_, i) => i % 40 === 0));
  for (const name of sample) (indexed.generic.classes.has(name) ? names.classes : names.ids).push(name);
  const hosts = ["www.reddit.com", "news.ycombinator.com", "www.google.de", "m.youtube.com",
    "www.skai.gr", "example.com", "mail.yahoo.com", "www.9anime.vip"];
  for (const host of hosts) {
    const fast = new Set(rules.genericSelectors(indexed, host, names));
    for (const name of names.classes) assert.equal(fast.has(`.${name}`), applies(host, `.${name}`), `${host} .${name}`);
    for (const name of names.ids) assert.equal(fast.has(`#${name}`), applies(host, `#${name}`), `${host} #${name}`);
  }

  const pageNames = {
    classes: Array.from({ length: 1500 }, (_, i) => `site-class-${i}`).concat(names.classes.slice(0, 50)),
    ids: Array.from({ length: 300 }, (_, i) => `site-id-${i}`),
  };
  const started = performance.now();
  for (let i = 0; i < 100; i++) rules.genericSelectors(indexed, `s${i % 10}.example.org`, pageNames);
  console.log(`generic cosmetics: ${((performance.now() - started) / 100).toFixed(3)} ms per 1 850 names`);
});

test("a frame reports its class and id names and hides the generic selectors it is sent", async () => {
  const source = fs.readFileSync(
    new URL("../app/src/gecko/assets/candy_privacy/content.js", import.meta.url),
    "utf8",
  );
  const start = source.indexOf("(function installCandyCosmetics() {");
  const end = source.indexOf("})();", start) + "})();".length;
  const installer = source.slice(start, end);

  const element = (id, classes, children = []) => {
    const node = { nodeType: 1, id, classList: new Set(classes), children };
    children.forEach((child, index) => { child.nextElementSibling = children[index + 1] || null; });
    node.firstElementChild = children[0] || null;
    return node;
  };
  const ad = element("", ["ad-banner", "card"]);
  const root = element("", [], [element("", [], [ad, element("sponsor", [])])]);
  const insertedRules = [];
  const styles = [];
  const messages = [];
  const frames = [];
  let observer = null;
  const document = {
    documentElement: root,
    head: { appendChild: (style) => { style.isConnected = true; styles.push(style); } },
    createElement: () => ({
      dataset: {},
      isConnected: false,
      appendChild: (node) => insertedRules.push(node.text.trim()),
    }),
    createTextNode: (text) => ({ text }),
  };
  const browser = {
    runtime: {
      sendMessage: (message) => {
        messages.push(message);
        if (message.type === "cosmetics") {
          return Promise.resolve({
            type: "cosmetics", selectors: [], procedural: [], generic: true,
            genericSelectors: ["div[data-ad]"],
          });
        }
        return Promise.resolve({
          type: "genericCosmetics",
          selectors: [...message.classes.filter((name) => name === "ad-banner").map((name) => `.${name}`),
            ...message.ids.filter((name) => name === "sponsor").map((name) => `#${name}`), ".bad selector"],
        });
      },
    },
  };
  const context = vm.createContext({
    self: null, top: null, document, browser, location: { href: "https://news.example/" },
    performance, Promise, Set, WeakSet, Array,
    requestAnimationFrame: (callback) => frames.push(callback),
    MutationObserver: class {
      constructor(callback) { this.callback = callback; observer = this; }
      observe() {}
      disconnect() {}
    },
    setTimeout,
    addEventListener: () => {},
  });
  context.self = context;
  context.top = context;
  vm.runInContext(installer, context);
  const settle = async () => {
    for (let i = 0; i < 10; i++) {
      while (frames.length) frames.shift()();
      await new Promise((resolve) => setImmediate(resolve));
    }
  };
  await settle();

  const reports = messages.filter((message) => message.type === "genericCosmetics");
  assert.equal(reports.length, 1);
  assert.deepEqual(Array.from(reports[0].classes).sort(), ["ad-banner", "card"]);
  assert.deepEqual(Array.from(reports[0].ids), ["sponsor"]);
  assert.ok(styles.some((style) => style.textContent === "div[data-ad]{display:none!important}"));
  assert.deepEqual(insertedRules, [".ad-banner,#sponsor{display:none!important}"]);

  // Names already reported are not sent again; new ones from later nodes are.
  observer.callback([{ type: "childList", addedNodes: [element("", ["card", "promo"])] }]);
  await settle();
  const later = messages.filter((message) => message.type === "genericCosmetics");
  assert.equal(later.length, 2);
  assert.deepEqual(Array.from(later[1].classes), ["promo"]);
});

test("a defused page's window.open is replaced in the page's own scope", async () => {
  const source = fs.readFileSync(
    new URL("../app/src/gecko/assets/candy_privacy/content.js", import.meta.url),
    "utf8",
  );
  const start = source.indexOf("(function installCandyCosmetics() {");
  const installer = source.slice(start, source.indexOf("})();", start) + "})();".length);
  const page = { open: () => "window" };
  const exported = [];
  const run = (defuseWindowOpen) => {
    const context = vm.createContext({
      browser: {
        runtime: {
          sendMessage: () => Promise.resolve({
            type: "cosmetics", selectors: [], procedural: [], defuseWindowOpen,
          }),
        },
      },
      exportFunction: (fn, target, { defineAs }) => {
        exported.push(defineAs);
        target[defineAs] = fn;
      },
      location: { href: "https://0xxx.ws/" },
      Promise,
    });
    context.self = context;
    context.top = context;
    context.window = { wrappedJSObject: page };
    vm.runInContext(installer, context);
    return new Promise((resolve) => setImmediate(resolve));
  };

  await run(false);
  assert.equal(page.open(), "window");
  await run(true);
  assert.deepEqual(exported, ["open"]);
  assert.equal(page.open("https://ads.example/"), null);
});

test("ad cosmetics reach frames when consent banners are left alone", async () => {
  let nativeMessageListener;
  const runtimeMessageListeners = [];
  const payloadRules = [];
  const payloadPolicies = [];
  const backgroundContext = vm.createContext({
    URL,
    Map,
    Set,
    Array,
    Promise,
    Number,
    String,
    Boolean,
    Date,
    setTimeout,
    clearTimeout,
    CandyPrivacyRules: {
      parseCandyDefaults: () => [],
      parseSiteList: () => (host) => host === "bank.example",
      parseCosmetic: () => [],
      parseProcedural: () => [],
      indexCosmetics: () => ({ size: 0, candidates: () => [] }),
      hostMatches: () => false,
      cosmeticPayload: (rules, policy) => {
        payloadRules.push(rules);
        payloadPolicies.push(policy);
        return { selectors: ["#ad-slot"], procedural: [] };
      },
    },
    CandyNetworkBlocker: { load: () => new Promise(() => {}) },
    CandyPrivacySignals: {
      registrationCode: () => "",
      requestHeaders: (headers) => headers || [],
    },
    CandyAnimationPolicy: { registrationCode: () => "", stylesheet: "" },
    fetch: () => Promise.resolve({ ok: true, text: () => Promise.resolve("") }),
    browser: {
      runtime: {
        getURL: (path) => path,
        connectNative: () => ({
          postMessage: () => {},
          onMessage: { addListener: (listener) => { nativeMessageListener = listener; } },
          onDisconnect: { addListener: () => {} },
        }),
        onMessage: { addListener: (listener) => runtimeMessageListeners.push(listener) },
      },
      tabs: { sendMessage: () => Promise.resolve(), onRemoved: { addListener: () => {} } },
      contentScripts: {
        register: async () => ({ unregister: async () => {} }),
      },
      webRequest: {
        onBeforeRequest: { addListener: () => {} },
        onBeforeSendHeaders: { addListener: () => {} },
        onHeadersReceived: { addListener: () => {} },
        onErrorOccurred: { addListener: () => {} },
      },
    },
  });
  vm.runInContext(
    fs.readFileSync(
      new URL("../app/src/gecko/assets/candy_privacy/background.js", import.meta.url),
      "utf8",
    ),
    backgroundContext,
  );
  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tab-token",
    revision: 1,
    privacySignalRevision: 1,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    navigationGeneration: 0,
    hideConsent: false,
    blockAds: true,
    pageHost: "news.example",
    pausedHosts: [],
  });
  for (let i = 0; i < 10; i++) await new Promise((resolve) => setImmediate(resolve));
  const sendRuntimeMessage = async (message, sender) => {
    for (const listener of runtimeMessageListeners) {
      const result = listener(message, sender);
      if (result !== undefined) return result;
    }
    return undefined;
  };
  await sendRuntimeMessage({ type: "bind", token: "tab-token" }, { tab: { id: 7 } });
  const payload = await sendRuntimeMessage(
    { type: "cosmetics", url: "https://news.example/" },
    { tab: { id: 7 }, url: "https://news.example/" },
  );

  assert.deepEqual(Array.from(payload.selectors), ["#ad-slot"]);
  assert.equal(payloadRules.length, 1);
  assert.equal(payloadPolicies[0].blockAds, true);

  // A bank's frame on the page gets no ad hiding and keeps its window.open.
  const bankPayload = await sendRuntimeMessage(
    { type: "cosmetics", url: "https://bank.example/3ds" },
    { tab: { id: 7 }, url: "https://bank.example/3ds" },
  );
  assert.equal(payloadPolicies[1].blockAds, true);
  assert.equal(payloadPolicies[1].listsExempt, true);
  assert.equal(bankPayload.defuseWindowOpen, false);
  const generic = await sendRuntimeMessage(
    { type: "genericCosmetics", classes: ["ad"], ids: [] },
    { tab: { id: 7 }, url: "https://bank.example/3ds" },
  );
  assert.deepEqual(Array.from(generic.selectors), []);
});

test("privacy host allows extension/background requests, keeps fail-closed for unbound web tabs, and commits pageHost on onCommitted only", async () => {
  let nativeMessageListener;
  let beforeRequestListener;
  let committedListener;
  const runtimeMessageListeners = [];
  const blockerCalls = [];
  const postedNativeMessages = [];
  const backgroundContext = vm.createContext({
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
      hostMatches: (host, expected) => host === expected,
      cosmeticPayload: () => ({ selectors: [], procedural: [] }),
    },
    CandyNetworkBlocker: {
      load: async () => ({
        decide: (url, pageHost, opts) => {
          blockerCalls.push({ url, pageHost, opts });
          return null;
        },
        defusesWindowOpen: () => false,
      }),
    },
    CandyPrivacySignals: {
      registrationCode: () => "",
      requestHeaders: (headers) => headers || [],
    },
    CandyAnimationPolicy: { registrationCode: () => "", stylesheet: "" },
    fetch: () => Promise.resolve({ ok: true, text: () => Promise.resolve("") }),
    browser: {
      runtime: {
        getURL: (path) => path,
        connectNative: () => ({
          postMessage: (message) => postedNativeMessages.push(message),
          onMessage: { addListener: (listener) => { nativeMessageListener = listener; } },
          onDisconnect: { addListener: () => {} },
        }),
        onMessage: { addListener: (listener) => runtimeMessageListeners.push(listener) },
      },
      tabs: { sendMessage: () => Promise.resolve(), onRemoved: { addListener: () => {} } },
      contentScripts: {
        register: async () => ({ unregister: async () => {} }),
      },
      webNavigation: {
        onCommitted: { addListener: (listener) => { committedListener = listener; } },
      },
      webRequest: {
        onBeforeRequest: { addListener: (listener) => { beforeRequestListener = listener; } },
        onBeforeSendHeaders: { addListener: () => {} },
        onHeadersReceived: { addListener: () => {} },
        onErrorOccurred: { addListener: () => {} },
      },
    },
  });
  vm.runInContext(
    fs.readFileSync(
      new URL("../app/src/gecko/assets/candy_privacy/background.js", import.meta.url),
      "utf8",
    ),
    backgroundContext,
  );
  const sendRuntimeMessage = async (message, sender) => {
    for (const listener of runtimeMessageListeners) {
      const result = listener(message, sender);
      if (result !== undefined) return result;
    }
    return undefined;
  };

  // 1. Background / Service Worker requests (tabId < 0) pass without cancellation.
  assert.deepEqual(
    JSON.parse(JSON.stringify(beforeRequestListener({
      tabId: -1,
      type: "xmlhttprequest",
      url: "https://api.bitwarden.com/sync",
      originUrl: "moz-extension://ext-id/bg.html",
    }))),
    {},
  );
  // 2. Extension popup/options tabs without a Vola policy pass.
  assert.deepEqual(
    JSON.parse(JSON.stringify(beforeRequestListener({
      tabId: 15,
      type: "xmlhttprequest",
      url: "https://api.bitwarden.com/sync",
      originUrl: "moz-extension://ext-id/popup.html",
      documentUrl: "moz-extension://ext-id/popup.html",
    }))),
    {},
  );
  assert.deepEqual(
    JSON.parse(JSON.stringify(beforeRequestListener({
      tabId: 15,
      type: "script",
      url: "https://auth.example/app.js",
      originUrl: "https://auth.example/",
      documentUrl: "https://auth.example/",
      frameAncestors: [{ frameId: 0, url: "moz-extension://ext-id/popup.html" }],
    }))),
    {},
  );
  // 3. Unbound regular web tabs stay fail-closed for subresources.
  assert.deepEqual(
    JSON.parse(JSON.stringify(beforeRequestListener({
      tabId: 16,
      type: "script",
      url: "https://tracker.example/pixel.js",
      originUrl: "https://web.example/",
      documentUrl: "https://web.example/",
    }))),
    { cancel: true },
  );

  // Bind tab 7 to site.example with an active inline video candidate.
  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tab-token",
    revision: 1,
    privacySignalRevision: 1,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    navigationGeneration: 1,
    hideConsent: false,
    blockAds: true,
    inlineMediaPlayerEnabled: true,
    inlineMediaPlayerMode: "button_inline_and_fullscreen",
    pageHost: "site.example",
    pausedHosts: [],
  });
  for (let i = 0; i < 10; i++) await new Promise((resolve) => setImmediate(resolve));
  await sendRuntimeMessage({ type: "bind", token: "tab-token" }, { tab: { id: 7 } });
  await sendRuntimeMessage(
    {
      type: "inline-video-state",
      revision: 1,
      navigationGeneration: 1,
      active: true,
      playing: true,
      presented: false,
      videoWidth: 1280,
      videoHeight: 720,
      area: 921600,
      documentNonce: "a".repeat(32),
      elementNonce: "b".repeat(32),
    },
    { tab: { id: 7 }, frameId: 0 },
  );
  const openVideoRequest = () => sendRuntimeMessage(
    {
      type: "inline-video-open-request",
      mode: "button_inline_and_fullscreen",
      revision: 1,
      navigationGeneration: 1,
      documentNonce: "a".repeat(32),
      elementNonce: "b".repeat(32),
    },
    { tab: { id: 7 }, frameId: 0 },
  );
  const currentPolicyPageHost = async () => {
    await beforeRequestListener({
      tabId: 7,
      type: "script",
      url: "https://check.example/probe.js",
    });
    return blockerCalls.at(-1).pageHost;
  };
  assert.equal((await openVideoRequest()).forwarded, true);
  assert.equal(await currentPolicyPageHost(), "site.example");

  // 4. Main-frame download before commit must not corrupt pageHost or clear inlineVideosByTab.
  beforeRequestListener({
    tabId: 7,
    type: "main_frame",
    requestId: "req-download",
    url: "https://cdn.other.example/file.zip",
  });
  assert.equal(await currentPolicyPageHost(), "site.example");
  assert.equal((await openVideoRequest()).forwarded, true);

  // 5. Transition subresource uses documentUrl without mutating policy.pageHost; iframe keeps top-frame host.
  await beforeRequestListener({
    tabId: 7,
    frameId: 0,
    type: "script",
    url: "https://cdn.transition.example/app.js",
    documentUrl: "https://transition.example/page",
  });
  assert.equal(blockerCalls.at(-1).pageHost, "transition.example");
  assert.equal(await currentPolicyPageHost(), "site.example");
  await beforeRequestListener({
    tabId: 7,
    frameId: 5,
    type: "script",
    url: "https://ads.example/ad.js",
    documentUrl: "https://embed.example/frame.html",
    frameAncestors: [{ frameId: 0, url: "https://site.example/article" }],
  });
  assert.equal(blockerCalls.at(-1).pageHost, "site.example");

  // 6. Subframe commit does not overwrite pageHost; top-frame commit updates pageHost and clears video.
  committedListener({ tabId: 7, frameId: 5, url: "https://embed.example/frame.html" });
  assert.equal(await currentPolicyPageHost(), "site.example");
  assert.equal((await openVideoRequest()).forwarded, true);

  committedListener({ tabId: 7, frameId: 0, url: "https://next.example/article" });
  assert.equal(await currentPolicyPageHost(), "next.example");
  assert.equal((await openVideoRequest()).forwarded, false);
});

test("network_filters rejects excessive wildcards and bounds long URL matching time (VOLA-051)", () => {
  const ctx = vm.createContext({
    URL,
    Map,
    Set,
    Array,
    RegExp,
    Math,
    String,
    Number,
    Boolean,
  });
  vm.runInContext(
    fs.readFileSync(
      new URL("../app/src/gecko/assets/candy_privacy/network_filters.js", import.meta.url),
      "utf8",
    ),
    ctx,
  );
  const redosPattern = "a*a*a*a*a*a*a*a*a*a*b";
  assert.equal(ctx.CandyNetworkFilters.patternToRegExp(redosPattern), null);
  const text = [
    "candy-network-filter:2",
    "# Rules: 2",
    `B\t-\t${redosPattern}\t*\t-\t-\t*`,
    "B\tbanner\t||ads.example/banner*pixel^\t*\t-\t-\t*",
  ].join("\n");
  const decide = ctx.CandyNetworkFilters.index(
    ctx.CandyNetworkFilters.parse(text),
    {
      hostMatches: (host, expected) => host === expected,
      registrableDomain: (host) => host,
    },
  );
  const longUrl = `https://example.com/${"a".repeat(32768)}c`;
  const start = Date.now();
  assert.equal(decide(longUrl, "script", "example.com", "news.example"), null);
  const elapsedMs = Date.now() - start;
  assert.ok(elapsedMs < 200, `expected bounded matching time, got ${elapsedMs}ms`);
  assert.equal(
    decide("https://ads.example/banner/123pixel", "script", "ads.example", "news.example"),
    "B",
  );
});

test("background ensureCookieRules recovers after transient fetch failure and cleans up mainFrameRequestsById (VOLA-051)", async () => {
  let fetchAttempt = 0;
  let beforeRequestListener;
  let completedListener;
  let errorOccurredListener;
  let nativeMessageListener;
  const runtimeMessageListeners = [];
  const backgroundContext = vm.createContext({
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
      parseCandyDefaults: (text) => (text ? [{ site: "news.example", selector: ".cookie" }] : []),
      parseSiteList: () => () => false,
      hostMatches: (host, expected) => host === expected,
      cosmeticPayload: (rules) => ({ selectors: rules.candyDefaults.map((r) => r.selector), procedural: [] }),
    },
    CandyNetworkBlocker: {
      load: async () => ({
        decide: () => null,
        defusesWindowOpen: () => false,
      }),
    },
    CandyPrivacySignals: {
      registrationCode: () => "",
      requestHeaders: (headers) => headers || [],
    },
    CandyAnimationPolicy: { registrationCode: () => "", stylesheet: "" },
    fetch: (url) => {
      if (String(url).includes("candy_default_rules.txt")) {
        fetchAttempt += 1;
        if (fetchAttempt === 1) {
          return Promise.reject(new Error("transient asset error"));
        }
        return Promise.resolve({ ok: true, text: () => Promise.resolve("news.example##.cookie") });
      }
      return Promise.resolve({ ok: true, text: () => Promise.resolve("") });
    },
    browser: {
      runtime: {
        getURL: (path) => path,
        connectNative: () => ({
          postMessage: () => {},
          onMessage: { addListener: (listener) => { nativeMessageListener = listener; } },
          onDisconnect: { addListener: () => {} },
        }),
        onMessage: { addListener: (listener) => runtimeMessageListeners.push(listener) },
      },
      tabs: { sendMessage: () => Promise.resolve(), onRemoved: { addListener: () => {} } },
      contentScripts: { register: async () => ({ unregister: async () => {} }) },
      webNavigation: { onCommitted: { addListener: () => {} } },
      webRequest: {
        onBeforeRequest: { addListener: (listener) => { beforeRequestListener = listener; } },
        onBeforeSendHeaders: { addListener: () => {} },
        onHeadersReceived: { addListener: () => {} },
        onCompleted: { addListener: (listener) => { completedListener = listener; } },
        onErrorOccurred: { addListener: (listener) => { errorOccurredListener = listener; } },
      },
    },
  });
  vm.runInContext(
    fs.readFileSync(
      new URL("../app/src/gecko/assets/candy_privacy/background.js", import.meta.url),
      "utf8",
    ),
    backgroundContext,
  );
  const sendRuntimeMessage = async (message, sender) => {
    for (const listener of runtimeMessageListeners) {
      const result = listener(message, sender);
      if (result !== undefined) return result;
    }
    return undefined;
  };
  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tok",
    revision: 1,
    privacySignalRevision: 1,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    navigationGeneration: 1,
    hideConsent: true,
    blockAds: false,
    pageHost: "news.example",
    pausedHosts: [],
  });
  for (let i = 0; i < 10; i++) await new Promise((resolve) => setImmediate(resolve));
  // First attempt fails during policy warmup and resets cookieRulesPromise; next policy retries and succeeds.
  assert.equal(fetchAttempt, 1);
  nativeMessageListener({
    type: "policy",
    protocolVersion: 2,
    token: "tok",
    revision: 2,
    privacySignalRevision: 1,
    animationPolicyRevision: 1,
    animationsEnabled: true,
    navigationGeneration: 1,
    hideConsent: true,
    blockAds: false,
    pageHost: "news.example",
    pausedHosts: [],
  });
  for (let i = 0; i < 10; i++) await new Promise((resolve) => setImmediate(resolve));
  await sendRuntimeMessage({ type: "bind", token: "tok" }, { tab: { id: 1 } });
  const recovered = await sendRuntimeMessage(
    { type: "cosmetics", url: "https://news.example/" },
    { tab: { id: 1 }, url: "https://news.example/" },
  );
  assert.equal(fetchAttempt, 2);
  assert.deepEqual(Array.from(recovered.selectors), [".cookie"]);

  // mainFrameRequestsById cleans up on onCompleted / onErrorOccurred and caps at 512.
  beforeRequestListener({ tabId: 1, type: "main_frame", requestId: "req-ok", url: "https://news.example/1" });
  completedListener({ tabId: 1, type: "main_frame", requestId: "req-ok" });
  beforeRequestListener({ tabId: 1, type: "main_frame", requestId: "req-err", url: "https://news.example/2" });
  errorOccurredListener({ tabId: 1, type: "main_frame", requestId: "req-err" });
  for (let i = 0; i < 600; i++) {
    beforeRequestListener({ tabId: 1, type: "main_frame", requestId: `req-${i}`, url: `https://news.example/${i}` });
  }
  const mapSize = vm.runInContext("mainFrameRequestsById.size", backgroundContext);
  assert.ok(mapSize <= 512, `expected mainFrameRequestsById.size <= 512, got ${mapSize}`);
});
