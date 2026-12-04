"use strict";

const NATIVE_APP = "dev.sk2andy.materialbrowser.privacy";
const PROTOCOL_VERSION = 2;
const COOKIE_RULE_FILE = "candy_default_rules.txt";
const EXEMPT_SITES_FILE = "financial_sites.txt";
const policiesByToken = new Map();
const latestPolicyRevisionByToken = new Map();
const tokenByTab = new Map();
const createdTabs = new Map();
const pendingPopupTokens = new Map();
const PENDING_POPUP_TTL_MILLIS = 15_000;
const globalBlockingPolicy = {
  blockAds: true,
  pausedHosts: [],
  rules: [],
  strictBlocking: false,
};
const pendingEvents = new Map();
const mainFrameRequestsById = new Map();
const inlineVideosByTab = new Map();
const inlineVideoGestureHapticPhases = new Set([
  "rubberband-start",
  "rubberband-stop",
  "confirm",
]);
const RECONNECT_DELAYS_MILLIS = [100, 250, 500, 1000, 2000];
let nativePort = null;
let reconnectAttempt = 0;
let reconnectTimer = null;
let hasBeforeSendHeadersListener = false;
let registeredBeforeSendHeadersListener = false;
let cookieRules = null;
let cookieRulesPromise = null;
// Vola's own Gecko blocker (network_blocker.js): lists load once, on the first policy that asks.
const NETWORK_BLOCKER_WAIT_MILLIS = 5000;
let networkBlocker = null;
let networkBlockerPromise = null;
// Ad cosmetics (EasyList, uAssets, procedural): loaded with the network lists, merged into the
// consent rules for frames whose policy blocks ads.
let adCosmetics = null;
let adCosmeticsPromise = null;
let adCosmeticsFailedAt = -Infinity;
const LIST_RETRY_PAUSE_MILLIS = 60000;
let flushTimer = null;
let latestWebRtcPolicyRevision = 0;
let webRtcPolicyQueue = Promise.resolve();
let latestPrivacySignalRevision = -1;
let latestPrivacySignalSettings = null;
let activePrivacySignalRevision = -1;
let privacySignalRegistration = null;
let privacySignalRegistrationQueue = Promise.resolve();
let privacySignalMatchOriginAsFallbackSupported = null;
let latestAnimationPolicyRevision = -1;
let latestAnimationPolicySettings = null;
let activeAnimationPolicyRevision = -1;
let animationPolicyRegistration = null;
let animationPolicyRegistrationQueue = Promise.resolve();

function privacySignalSettings(policy) {
  return {
    doNotTrackEnabled: policy?.doNotTrackEnabled === true,
    globalPrivacyControlEnabled: policy?.globalPrivacyControlEnabled === true,
  };
}

function samePrivacySignalSettings(left, right) {
  return left?.doNotTrackEnabled === right?.doNotTrackEnabled &&
    left?.globalPrivacyControlEnabled === right?.globalPrivacyControlEnabled;
}

function observePrivacySignalPolicy(policy) {
  if (!Number.isSafeInteger(policy?.privacySignalRevision) ||
      policy.privacySignalRevision < 0) {
    throw new Error("Invalid privacy signal revision");
  }
  const revision = policy.privacySignalRevision;
  const settings = privacySignalSettings(policy);
  if (revision < latestPrivacySignalRevision) return;
  if (revision === latestPrivacySignalRevision) {
    if (!samePrivacySignalSettings(settings, latestPrivacySignalSettings)) {
      throw new Error("Conflicting privacy signal policy revision");
    }
    return;
  }
  latestPrivacySignalRevision = revision;
  latestPrivacySignalSettings = settings;
}

function privacySignalRegistrationOptions(settings, revision) {
  const options = {
    matches: ["http://*/*", "https://*/*"],
    js: [{ code: CandyPrivacySignals.registrationCode(settings, revision) }],
    runAt: "document_start",
    allFrames: true,
    matchAboutBlank: true,
  };
  if (privacySignalMatchOriginAsFallbackSupported !== false) {
    options.matchOriginAsFallback = true;
  }
  return options;
}

function matchOriginAsFallbackIsUnsupported(error) {
  const reason = String(error);
  return reason.includes("matchOriginAsFallback") ||
    /unexpected property|unsupported property/i.test(reason);
}

async function registerPrivacySignalScript(settings, revision) {
  const options = privacySignalRegistrationOptions(settings, revision);
  try {
    const registration = await browser.contentScripts.register(options);
    if (options.matchOriginAsFallback === true) {
      privacySignalMatchOriginAsFallbackSupported = true;
    }
    return registration;
  } catch (error) {
    if (options.matchOriginAsFallback !== true) throw error;
    if (!matchOriginAsFallbackIsUnsupported(error)) throw error;
    privacySignalMatchOriginAsFallbackSupported = false;
    const fallbackOptions = { ...options };
    delete fallbackOptions.matchOriginAsFallback;
    return browser.contentScripts.register(fallbackOptions);
  }
}

function ensurePrivacySignalRegistration(policy) {
  observePrivacySignalPolicy(policy);
  privacySignalRegistrationQueue = privacySignalRegistrationQueue
    .catch(() => {})
    .then(async () => {
      if (activePrivacySignalRevision === latestPrivacySignalRevision) return;
      const revision = latestPrivacySignalRevision;
      const settings = latestPrivacySignalSettings;
      const registration = await registerPrivacySignalScript(settings, revision);
      if (
        revision !== latestPrivacySignalRevision ||
        !samePrivacySignalSettings(settings, latestPrivacySignalSettings)
      ) {
        await registration.unregister();
        return;
      }
      const previousRegistration = privacySignalRegistration;
      privacySignalRegistration = registration;
      activePrivacySignalRevision = revision;
      await previousRegistration?.unregister();
    });
  const scheduled = privacySignalRegistrationQueue;
  return scheduled.then(() => {
    if (activePrivacySignalRevision !== latestPrivacySignalRevision) {
      return ensurePrivacySignalRegistration(policy);
    }
    return {
      ...policy,
      ...latestPrivacySignalSettings,
      privacySignalRevision: latestPrivacySignalRevision,
    };
  });
}

function animationPolicySettings(policy) {
  return { animationsEnabled: policy?.animationsEnabled !== false };
}

function sameAnimationPolicySettings(left, right) {
  return left?.animationsEnabled === right?.animationsEnabled;
}

function observeAnimationPolicy(policy) {
  if (!Number.isSafeInteger(policy?.animationPolicyRevision) ||
      policy.animationPolicyRevision < 0) {
    throw new Error("Invalid animation policy revision");
  }
  const revision = policy.animationPolicyRevision;
  const settings = animationPolicySettings(policy);
  if (revision < latestAnimationPolicyRevision) return;
  if (revision === latestAnimationPolicyRevision) {
    if (!sameAnimationPolicySettings(settings, latestAnimationPolicySettings)) {
      throw new Error("Conflicting animation policy revision");
    }
    return;
  }
  latestAnimationPolicyRevision = revision;
  latestAnimationPolicySettings = settings;
}

function animationPolicyRegistrationOptions(revision) {
  const options = {
    matches: ["http://*/*", "https://*/*"],
    js: [{ code: CandyAnimationPolicy.registrationCode(revision) }],
    css: [{ code: CandyAnimationPolicy.stylesheet }],
    cssOrigin: "user",
    runAt: "document_start",
    allFrames: true,
    matchAboutBlank: true,
  };
  if (privacySignalMatchOriginAsFallbackSupported !== false) {
    options.matchOriginAsFallback = true;
  }
  return options;
}

async function registerAnimationPolicy(revision) {
  const options = animationPolicyRegistrationOptions(revision);
  try {
    const registration = await browser.contentScripts.register(options);
    if (options.matchOriginAsFallback === true) {
      privacySignalMatchOriginAsFallbackSupported = true;
    }
    return registration;
  } catch (error) {
    if (options.matchOriginAsFallback !== true) throw error;
    if (!matchOriginAsFallbackIsUnsupported(error)) throw error;
    privacySignalMatchOriginAsFallbackSupported = false;
    const fallbackOptions = { ...options };
    delete fallbackOptions.matchOriginAsFallback;
    return browser.contentScripts.register(fallbackOptions);
  }
}

function ensureAnimationPolicyRegistration(policy) {
  observeAnimationPolicy(policy);
  animationPolicyRegistrationQueue = animationPolicyRegistrationQueue
    .catch(() => {})
    .then(async () => {
      if (activeAnimationPolicyRevision === latestAnimationPolicyRevision) return;
      const revision = latestAnimationPolicyRevision;
      const settings = latestAnimationPolicySettings;
      const registration = settings.animationsEnabled ?
        null : await registerAnimationPolicy(revision);
      if (
        revision !== latestAnimationPolicyRevision ||
        !sameAnimationPolicySettings(settings, latestAnimationPolicySettings)
      ) {
        await registration?.unregister();
        return;
      }
      const previousRegistration = animationPolicyRegistration;
      animationPolicyRegistration = registration;
      activeAnimationPolicyRevision = revision;
      await previousRegistration?.unregister();
    });
  const scheduled = animationPolicyRegistrationQueue;
  return scheduled.then(() => {
    if (activeAnimationPolicyRevision !== latestAnimationPolicyRevision) {
      return ensureAnimationPolicyRegistration(policy);
    }
    return {
      ...policy,
      ...latestAnimationPolicySettings,
      animationPolicyRevision: latestAnimationPolicyRevision,
    };
  });
}

async function loadText(fileName) {
  const response = await fetch(browser.runtime.getURL(`rules/${fileName}`));
  if (!response.ok) throw new Error(`Candy rule asset unavailable: ${fileName}`);
  return response.text();
}

// The bank and payment sites travel with the cookie rules: every frame's answer waits for those.
async function loadCookieRules() {
  const [candyDefaults, exemptSites] = await Promise.all([
    loadText(COOKIE_RULE_FILE),
    loadText(EXEMPT_SITES_FILE),
  ]);
  return {
    cosmetics: [],
    procedural: [],
    candyDefaults: CandyPrivacyRules.parseCandyDefaults(candyDefaults),
    exemptSites: CandyPrivacyRules.parseSiteList(exemptSites),
  };
}

// No bundled ad hiding and no window.open defusing in a bank or payment frame, or on such a
// site's page; the person's own hiding rules still apply.
function exemptFromAds(frameHost, pageHost) {
  return Boolean(cookieRules) && (cookieRules.exemptSites(frameHost) || cookieRules.exemptSites(pageHost));
}

function ensureCookieRules() {
  if (!cookieRulesPromise) {
    cookieRulesPromise = loadCookieRules().then((rules) => {
      cookieRules = rules;
      return rules;
    }, (error) => {
      cookieRulesPromise = null;
      throw error;
    });
  }
  return cookieRulesPromise;
}

function ensureNetworkBlocker() {
  if (!networkBlockerPromise) {
    networkBlockerPromise = CandyNetworkBlocker.load(loadText).then((blocker) => {
      networkBlocker = blocker;
      return blocker;
    }, (error) => {
      networkBlockerPromise = null;
      throw error;
    });
  }
  return networkBlockerPromise;
}

async function loadAdCosmetics() {
  const [easyList, uAssets, procedural] = await Promise.all([
    loadText("easylist_cosmetic_rules.txt"),
    loadText("uassets_cosmetic_rules.txt"),
    loadText("uassets_procedural_cosmetic_rules.txt"),
  ]);
  return {
    cosmetics: CandyPrivacyRules.indexCosmetics([
      ...CandyPrivacyRules.parseCosmetic(easyList, "candy-easylist-cosmetic:2"),
      ...CandyPrivacyRules.parseCosmetic(uAssets, "candy-uassets-cosmetic:2"),
    ]),
    procedural: CandyPrivacyRules.parseProcedural(procedural),
  };
}

// After a failed load the lists wait a minute before the next try, not one parse per frame.
function ensureAdCosmetics() {
  if (!adCosmeticsPromise) {
    if (Date.now() - adCosmeticsFailedAt < LIST_RETRY_PAUSE_MILLIS) {
      return Promise.reject(new Error("Ad cosmetics unavailable"));
    }
    adCosmeticsPromise = loadAdCosmetics().then((rules) => {
      adCosmetics = rules;
      return rules;
    }, (error) => {
      adCosmeticsPromise = null;
      adCosmeticsFailedAt = Date.now();
      throw error;
    });
  }
  return adCosmeticsPromise;
}

// A frame of a page that blocks ads waits for the ad cosmetics (bounded) before it is answered.
function cosmeticRulesFor(policy) {
  if (policy.blockAds !== true) return Promise.resolve(cookieRules);
  const merge = () => (adCosmetics ? { ...cookieRules, ...adCosmetics } : cookieRules);
  if (adCosmetics) return Promise.resolve(merge());
  return Promise.race([
    ensureAdCosmetics().then(merge),
    new Promise((resolve) => setTimeout(() => resolve(merge()), NETWORK_BLOCKER_WAIT_MILLIS)),
  ]).catch(() => cookieRules);
}

function networkDecision(details, token, policy, pageHost, parsedRequestUrl = null, documentHost = undefined) {
  const apply = (blocker) => {
    const resolvedDocumentHost = documentHost !== undefined ?
      documentHost : hostFromUrl(details.documentUrl);
    const decision = blocker.decide(details.url, pageHost, {
      strict: policy.strictBlocking === true,
      userRules: policy.rules,
      type: details.type,
      documentHost: resolvedDocumentHost,
      // Every enclosing frame, so a bank's page inside a payment provider's frame is left alone too.
      frameHosts: Array.isArray(details.frameAncestors) ?
        details.frameAncestors.map((ancestor) => hostFromUrl(ancestor.url)) : [],
      ...(parsedRequestUrl ? { parsedUrl: parsedRequestUrl } : {}),
    });
    if (decision === null) return {};
    if (token !== null && token !== undefined) {
      queueEvent(token, policy.revision, {
        requestUrl: details.url,
        pageUrl: pageHost ? `https://${pageHost}/` : null,
        action: decision.action,
        builtIn: decision.builtIn,
        ruleId: decision.ruleId,
        ...(decision.source ? { source: decision.source } : {}),
      });
    }
    return decision.action === "B" ? { cancel: true } : {};
  };
  if (networkBlocker) return apply(networkBlocker);
  // The first requests after start wait for the lists rather than let ads through; a list that
  // fails to load, or takes longer than the bound, never holds the page.
  return Promise.race([
    ensureNetworkBlocker().then(apply),
    new Promise((resolve) => setTimeout(() => resolve({}), NETWORK_BLOCKER_WAIT_MILLIS)),
  ]).catch(() => ({}));
}

function hostMatches(host, expected) {
  return CandyPrivacyRules.hostMatches(host, expected);
}

function parseWebUrl(rawUrl) {
  if (typeof rawUrl !== "string") return null;
  try {
    const value = new URL(rawUrl);
    if (value.protocol !== "http:" && value.protocol !== "https:") return null;
    const host = value.hostname.toLowerCase().replace(/\.$/, "");
    if (!host) return null;
    return {
      url: rawUrl,
      host,
      pathnameSearch: value.pathname + value.search,
      protocol: value.protocol,
    };
  } catch (_) {
    return null;
  }
}

function hostFromUrl(rawUrl) {
  return parseWebUrl(rawUrl)?.host || null;
}

function isPaused(policy, pageHost) {
  return pageHost && policy.pausedHosts.some((host) => hostMatches(pageHost, host));
}

function normalizeExactHost(host) {
  if (typeof host !== "string") return null;
  const normalized = host.trim().toLowerCase().replace(/\.$/, "");
  return normalized.length > 0 ? normalized : null;
}

function findTabPolicyForHost(pageHost, cookieStoreId = null) {
  const normalizedHost = normalizeExactHost(pageHost);
  if (!normalizedHost) return null;
  let matches = [];
  for (const [token, policy] of policiesByToken.entries()) {
    if (normalizeExactHost(policy?.pageHost) === normalizedHost) {
      matches.push({ token, policy });
    }
  }
  if (matches.length === 0) return null;
  if (typeof cookieStoreId === "string" && cookieStoreId.length > 0) {
    const exactStoreMatches = matches.filter(({ policy }) =>
      typeof policy.cookieStoreId === "string" && policy.cookieStoreId === cookieStoreId,
    );
    if (exactStoreMatches.length > 0) {
      matches = exactStoreMatches;
    } else if (cookieStoreId === "firefox-private") {
      const privateMatches = matches.filter(({ policy }) => policy.isPrivate === true);
      if (privateMatches.length > 0) matches = privateMatches;
    } else {
      const regularMatches = matches.filter(({ policy }) => policy.isPrivate !== true);
      if (regularMatches.length > 0) matches = regularMatches;
    }
  }
  if (matches.length === 1) return matches[0];
  const unpaused = matches.filter(({ policy }) => !isPaused(policy, normalizedHost));
  const activePolicies = unpaused.length > 0 ? unpaused.map(({ policy }) => policy) : matches.map(({ policy }) => policy);
  const blockAds = activePolicies.some((policy) => policy.blockAds === true);
  const strictBlocking = activePolicies.some((policy) => policy.strictBlocking === true);
  const rules = unpaused.length > 0
    ? activePolicies.flatMap((policy) =>
        Array.isArray(policy.rules) ? policy.rules.filter((rule) => rule?.action === "B") : [],
      )
    : [];
  return {
    token: null,
    policy: {
      blockAds,
      pausedHosts: unpaused.length > 0 ? [] : (matches[0].policy.pausedHosts || []),
      rules,
      strictBlocking,
      doNotTrackEnabled: matches.some(({ policy }) => policy.doNotTrackEnabled === true),
      globalPrivacyControlEnabled: matches.some(({ policy }) => policy.globalPrivacyControlEnabled === true),
      trimCrossSiteReferrer: matches.some(({ policy }) => policy.trimCrossSiteReferrer === true),
      pageHost: normalizedHost,
    },
  };
}

function contentPolicy(policy) {
  const inlineMediaPlayerModes = new Set([
    "button_fullscreen",
    "button_inline_and_fullscreen",
    "always_for_fullscreen",
    "automatic",
  ]);
  const inlineMediaPlayerMode = inlineMediaPlayerModes.has(policy?.inlineMediaPlayerMode) ?
    policy.inlineMediaPlayerMode : "button_inline_and_fullscreen";
  return {
    type: "content-policy",
    ready: Boolean(policy),
    revision: Number.isSafeInteger(policy?.revision) ? Math.max(0, policy.revision) : 0,
    topInsetPx: Number.isSafeInteger(policy?.topInsetPx) ? Math.max(0, policy.topInsetPx) : 0,
    navigationGeneration: Number.isSafeInteger(policy?.navigationGeneration) ?
      Math.max(0, policy.navigationGeneration) : 0,
    scrollMetricsEnabled: policy?.scrollMetricsEnabled === true,
    inlineMediaPlayerEnabled: policy?.inlineMediaPlayerEnabled === true,
    doNotTrackEnabled: policy?.doNotTrackEnabled === true,
    globalPrivacyControlEnabled: policy?.globalPrivacyControlEnabled === true,
    privacySignalRevision: Number.isSafeInteger(policy?.privacySignalRevision) ?
      Math.max(0, policy.privacySignalRevision) : 0,
    animationsEnabled: policy?.animationsEnabled !== false,
    animationPolicyRevision: Number.isSafeInteger(policy?.animationPolicyRevision) ?
      Math.max(0, policy.animationPolicyRevision) : 0,
    inlineMediaPlayerMode,
    // The site's hidden distracting items (`hide_distractions.js`); Vola sends this site's only.
    hiddenElements: Array.isArray(policy?.hiddenElements) ?
      policy.hiddenElements.filter((selector) => typeof selector === "string").slice(0, 32) : [],
    inlineMediaPlayerActionLabel:
      typeof policy?.inlineMediaPlayerActionLabel === "string" ?
        policy.inlineMediaPlayerActionLabel.slice(0, 80) : "Open in Vola Player",
    inlineMediaPlayerPlayLabel:
      typeof policy?.inlineMediaPlayerPlayLabel === "string" ?
        policy.inlineMediaPlayerPlayLabel.slice(0, 80) : "Play",
    inlineMediaPlayerPauseLabel:
      typeof policy?.inlineMediaPlayerPauseLabel === "string" ?
        policy.inlineMediaPlayerPauseLabel.slice(0, 80) : "Pause",
    inlineMediaPlayerSeekLabel:
      typeof policy?.inlineMediaPlayerSeekLabel === "string" ?
        policy.inlineMediaPlayerSeekLabel.slice(0, 80) : "Seek",
    inlineMediaPlayerEnterFullscreenLabel:
      typeof policy?.inlineMediaPlayerEnterFullscreenLabel === "string" ?
        policy.inlineMediaPlayerEnterFullscreenLabel.slice(0, 80) : "Enter fullscreen",
    inlineMediaPlayerExitFullscreenLabel:
      typeof policy?.inlineMediaPlayerExitFullscreenLabel === "string" ?
        policy.inlineMediaPlayerExitFullscreenLabel.slice(0, 80) : "Exit fullscreen",
    inlineMediaPlayerCloseLabel:
      typeof policy?.inlineMediaPlayerCloseLabel === "string" ?
        policy.inlineMediaPlayerCloseLabel.slice(0, 80) : "Close Vola Player",
    inlineMediaPlayerShowControlsLabel:
      typeof policy?.inlineMediaPlayerShowControlsLabel === "string" ?
        policy.inlineMediaPlayerShowControlsLabel.slice(0, 80) : "Show controls",
    inlineMediaPlayerHideControlsLabel:
      typeof policy?.inlineMediaPlayerHideControlsLabel === "string" ?
        policy.inlineMediaPlayerHideControlsLabel.slice(0, 80) : "Hide controls",
    performanceDiagnosticsEnabled: policy?.performanceDiagnosticsEnabled === true,
    domDiagnosticsEnabled: policy?.domDiagnosticsEnabled === true,
    safeAreaLayoutQuietPeriodMillis:
      Number.isSafeInteger(policy?.safeAreaLayoutQuietPeriodMillis) ?
        Math.min(800, Math.max(100, policy.safeAreaLayoutQuietPeriodMillis)) : 400,
    safeAreaRequiredFailureCount:
      Number.isSafeInteger(policy?.safeAreaRequiredFailureCount) ?
        Math.min(5, Math.max(2, policy.safeAreaRequiredFailureCount)) : 3,
  };
}

function contentPolicyChanged(previousPolicy, nextPolicy) {
  if (!previousPolicy) return true;
  const previous = contentPolicy(previousPolicy);
  const next = contentPolicy(nextPolicy);
  for (const key of Object.keys(next)) {
    const left = previous[key];
    const right = next[key];
    if (Array.isArray(left) && Array.isArray(right)) {
      if (left.length !== right.length || left.some((value, index) => value !== right[index])) {
        return true;
      }
    } else if (left !== right) {
      return true;
    }
  }
  return false;
}

function publishContentPolicy(token, policy) {
  const tabEntry = Array.from(tokenByTab.entries()).find(([, value]) => value === token);
  if (!tabEntry) return;
  browser.tabs.sendMessage(tabEntry[0], contentPolicy(policy)).catch(() => {});
}

function publishPerformanceDiagnosticsState(message) {
  const policy = policiesByToken.get(message.token);
  if (!policy || message.revision !== policy.revision) return;
  const enabled = message.performanceDiagnosticsEnabled === true;
  if (policy.performanceDiagnosticsEnabled === enabled) return;
  policiesByToken.set(message.token, { ...policy, performanceDiagnosticsEnabled: enabled });
  const tabEntry = Array.from(tokenByTab.entries()).find(([, token]) => token === message.token);
  if (!tabEntry) return;
  browser.tabs.sendMessage(tabEntry[0], {
    type: "performance-diagnostics-state",
    revision: policy.revision,
    performanceDiagnosticsEnabled: enabled,
  }).catch(() => {});
}

function publishPerformanceDiagnosticsGap(message) {
  const policy = policiesByToken.get(message.token);
  if (!policy || message.revision !== policy.revision ||
      policy.performanceDiagnosticsEnabled !== true) return;
  const tabEntry = Array.from(tokenByTab.entries()).find(([, token]) => token === message.token);
  if (!tabEntry) return;
  browser.tabs.sendMessage(tabEntry[0], {
    type: "performance-diagnostics-gap",
    revision: policy.revision,
  }).catch(() => {});
}

function publishInlineVideoState(tabId) {
  const token = tokenByTab.get(tabId);
  const policy = token && policiesByToken.get(token);
  if (!nativePort || !policy) return;
  const candidates = Array.from(inlineVideosByTab.get(tabId)?.values() || [])
    .filter((candidate) => candidate.active)
    .sort((first, second) => {
      const playbackDifference = Number(second.playing) - Number(first.playing);
      return playbackDifference || second.area - first.area;
    });
  const selected = candidates[0];
  nativePort.postMessage({
    type: "inline-video-state",
    protocolVersion: PROTOCOL_VERSION,
    token,
    revision: policy.revision,
    navigationGeneration: policy.navigationGeneration,
    active: Boolean(selected),
    playing: selected?.playing === true,
    presented: selected?.presented === true,
    videoWidth: selected?.videoWidth || 0,
    videoHeight: selected?.videoHeight || 0,
    documentNonce: selected?.documentNonce || "",
    elementNonce: selected?.elementNonce || "",
  });
}

function updateInlineVideoState(message, sender) {
  const tabId = sender.tab?.id;
  const frameId = sender.frameId;
  if (!Number.isInteger(tabId) || frameId !== 0) return;
  const token = tokenByTab.get(tabId);
  const policy = token && policiesByToken.get(token);
  if (
    !policy ||
    message.revision !== policy.revision ||
    message.navigationGeneration !== policy.navigationGeneration
  ) return;
  if (policy?.inlineMediaPlayerEnabled !== true) {
    inlineVideosByTab.delete(tabId);
    publishInlineVideoState(tabId);
    return;
  }
  const noncePattern = /^[a-f0-9]{32}$/;
  if (
    message.active === true &&
    (
      ![message.videoWidth, message.videoHeight]
        .every((value) => Number.isSafeInteger(value) && value > 0 && value <= 16384) ||
      !Number.isSafeInteger(message.area) ||
      message.area < 4096 ||
      !noncePattern.test(message.documentNonce) ||
      !noncePattern.test(message.elementNonce)
    )
  ) return;
  const frames = inlineVideosByTab.get(tabId) || new Map();
  if (message.active === true) {
    frames.set(frameId, {
      active: true,
      playing: message.playing === true,
      presented: message.presented === true,
      videoWidth: message.videoWidth,
      videoHeight: message.videoHeight,
      area: message.area,
      documentNonce: message.documentNonce,
      elementNonce: message.elementNonce,
    });
    inlineVideosByTab.set(tabId, frames);
  } else {
    frames.delete(frameId);
    if (frames.size) inlineVideosByTab.set(tabId, frames);
    else inlineVideosByTab.delete(tabId);
  }
  publishInlineVideoState(tabId);
}

function requestInlineVideoOpen(message, sender) {
  const tabId = sender.tab?.id;
  if (!Number.isInteger(tabId) || sender.frameId !== 0 || !nativePort) return false;
  const token = tokenByTab.get(tabId);
  const policy = token && policiesByToken.get(token);
  const candidate = inlineVideosByTab.get(tabId)?.get(0);
  if (
    !policy ||
    policy.inlineMediaPlayerEnabled !== true ||
    message.revision !== policy.revision ||
    message.navigationGeneration !== policy.navigationGeneration ||
    (message.expected !== false && message.mode !== policy.inlineMediaPlayerMode) ||
    !candidate?.active ||
    message.documentNonce !== candidate.documentNonce ||
    message.elementNonce !== candidate.elementNonce
  ) return false;
  nativePort.postMessage({
    type: "inline-video-open-request",
    protocolVersion: PROTOCOL_VERSION,
    token,
    revision: policy.revision,
    navigationGeneration: policy.navigationGeneration,
    documentNonce: candidate.documentNonce,
    elementNonce: candidate.elementNonce,
    ...(message.expected !== false ? { mode: policy.inlineMediaPlayerMode } : {}),
    expected: message.expected !== false,
  });
  return true;
}

function inlineVideoOpenResponse(message, sender) {
  const forwarded = requestInlineVideoOpen(message, sender);
  if (forwarded || message.expected === false) return { forwarded };
  const tabId = sender.tab?.id;
  const policy = policiesByToken.get(tokenByTab.get(tabId));
  const candidate = inlineVideosByTab.get(tabId)?.get(0);
  if (
    !Number.isInteger(tabId) ||
    sender.frameId !== 0 ||
    !nativePort ||
    policy?.inlineMediaPlayerEnabled !== true ||
    !Number.isSafeInteger(message.revision) ||
    message.revision >= policy.revision ||
    message.navigationGeneration !== policy.navigationGeneration ||
    message.mode !== policy.inlineMediaPlayerMode ||
    !candidate?.active ||
    message.documentNonce !== candidate.documentNonce ||
    message.elementNonce !== candidate.elementNonce
  ) return { forwarded: false };
  // Insets can publish a new revision while a trusted click is in transit.
  // Revalidation still requires a fresh candidate report and exact current revision.
  return { forwarded: false, retryPolicy: contentPolicy(policy) };
}

function forwardInlineVideoGestureHaptic(message, sender) {
  const tabId = sender.tab?.id;
  if (!Number.isInteger(tabId) || sender.frameId !== 0 || !nativePort) return false;
  const token = tokenByTab.get(tabId);
  const policy = token && policiesByToken.get(token);
  const candidate = inlineVideosByTab.get(tabId)?.get(0);
  if (
    !policy ||
    policy.inlineMediaPlayerEnabled !== true ||
    message.revision !== policy.revision ||
    message.navigationGeneration !== policy.navigationGeneration ||
    !inlineVideoGestureHapticPhases.has(message.phase) ||
    candidate?.presented !== true ||
    message.documentNonce !== candidate.documentNonce ||
    message.elementNonce !== candidate.elementNonce
  ) return false;
  nativePort.postMessage({
    type: "inline-video-gesture-haptic",
    protocolVersion: PROTOCOL_VERSION,
    token,
    revision: policy.revision,
    navigationGeneration: policy.navigationGeneration,
    documentNonce: candidate.documentNonce,
    elementNonce: candidate.elementNonce,
    phase: message.phase,
  });
  return true;
}

function queueEvent(token, revision, event) {
  const key = `${token}\0${revision}`;
  const batch = pendingEvents.get(key) || { token, revision, events: [] };
  if (batch.events.length < 512) batch.events.push(event);
  pendingEvents.set(key, batch);
  if (!flushTimer) flushTimer = setTimeout(flushEvents, 100);
}

function postToNativePort(message) {
  const activePort = nativePort;
  if (!activePort) return false;
  try {
    activePort.postMessage(message);
    return true;
  } catch (_) {
    if (nativePort === activePort) {
      nativePort = null;
      scheduleReconnect();
    }
    return false;
  }
}

function flushEvents() {
  flushTimer = null;
  if (!nativePort) {
    pendingEvents.clear();
    return;
  }
  const batches = Array.from(pendingEvents.values());
  pendingEvents.clear();
  for (const batch of batches) {
    if (!postToNativePort({ type: "events", protocolVersion: PROTOCOL_VERSION, ...batch })) {
      break;
    }
  }
}

function isExtensionUrl(url) {
  return typeof url === "string" && url.startsWith("moz-extension://");
}

function isExtensionContextRequest(details) {
  if (isExtensionUrl(details?.originUrl) || isExtensionUrl(details?.documentUrl)) {
    return true;
  }
  return Array.isArray(details?.frameAncestors) &&
    details.frameAncestors.some((ancestor) => isExtensionUrl(ancestor?.url));
}

function topFrameHostFromDetails(details, documentHost) {
  if (Array.isArray(details?.frameAncestors) && details.frameAncestors.length > 0) {
    const topAncestor = details.frameAncestors.find((ancestor) => ancestor?.frameId === 0) ||
      details.frameAncestors[details.frameAncestors.length - 1];
    return hostFromUrl(topAncestor?.url);
  }
  if (details?.frameId === 0 || details?.type === "sub_frame") {
    return (documentHost !== undefined ? documentHost : hostFromUrl(details.documentUrl)) ||
      hostFromUrl(details.originUrl);
  }
  return null;
}

function prunePendingPopups(now = Date.now()) {
  if (pendingPopupTokens.size === 0) return;
  const boundTokens = new Set(tokenByTab.values());
  for (const [token, createdAt] of Array.from(pendingPopupTokens.entries())) {
    if (
      boundTokens.has(token) ||
      !policiesByToken.has(token) ||
      !Number.isFinite(createdAt) ||
      now - createdAt > PENDING_POPUP_TTL_MILLIS
    ) {
      pendingPopupTokens.delete(token);
    }
  }
}

function resolvePopupFallback(tabId, details) {
  prunePendingPopups();
  if (!createdTabs.has(tabId) || pendingPopupTokens.size === 0) return null;
  const openerTabId = createdTabs.get(tabId)?.openerTabId;
  const openerToken = openerTabId != null ? tokenByTab.get(openerTabId) : null;
  const openerPolicy = openerToken ? policiesByToken.get(openerToken) : null;
  const pageHost = hostFromUrl(details?.originUrl) ||
    hostFromUrl(details?.documentUrl) ||
    topFrameHostFromDetails(details) ||
    openerPolicy?.pageHost ||
    null;
  if (openerPolicy) {
    return { token: openerToken, policy: openerPolicy, pageHost };
  }
  const matched = findTabPolicyForHost(pageHost, details?.cookieStoreId);
  if (matched) {
    return {
      token: matched.token,
      policy: matched.policy,
      pageHost: pageHost || matched.policy.pageHost || null,
    };
  }
  if (pendingPopupTokens.size === 1) {
    const [pendingToken] = pendingPopupTokens.keys();
    const pendingPolicy = policiesByToken.get(pendingToken);
    if (pendingPolicy) {
      return {
        token: pendingToken,
        policy: pendingPolicy,
        pageHost: pageHost || pendingPolicy.pageHost || null,
      };
    }
  }
  return { token: null, policy: globalBlockingPolicy, pageHost };
}

function evaluateSubresourcePolicy(
  details,
  token,
  policy,
  pageHost,
  parsedRequestUrl,
  requestHost,
  documentHost,
) {
  const observesCompatibility = Array.isArray(policy.compatibilityRequestHosts) &&
    policy.compatibilityRequestHosts.some((host) => hostMatches(requestHost, host));
  if (observesCompatibility && token) {
    queueEvent(token, policy.revision, {
      requestUrl: details.url,
      pageUrl: pageHost ? `https://${pageHost}/` : null,
      compatibilityObservation: true,
    });
  }
  if (isPaused(policy, pageHost)) return {};
  if (policy.hideConsent && !cookieRules) return { cancel: true };
  if (policy.hideConsent && !policy.cookieBannerRemovalDisabled &&
      (requestHost === "cmp.inmobi.com" || requestHost.endsWith(".cmp.inmobi.com"))) {
    if (token) {
      queueEvent(token, policy.revision, {
        requestUrl: details.url,
        pageUrl: pageHost ? `https://${pageHost}/` : null,
        action: "B",
        builtIn: true,
        source: "consent_rules",
      });
    }
    return { cancel: true };
  }
  if (policy.blockAds === true) {
    return networkDecision(details, token, policy, pageHost, parsedRequestUrl, documentHost);
  }
  return {};
}

async function bindPopupTab(tabId) {
  if (!Number.isInteger(tabId) || tabId < 0) return null;
  const existing = tokenByTab.get(tabId);
  if (existing) return existing;
  prunePendingPopups();
  for (const candidateToken of Array.from(pendingPopupTokens.keys())) {
    const candidatePolicy = policiesByToken.get(candidateToken);
    if (!candidatePolicy) {
      pendingPopupTokens.delete(candidateToken);
      continue;
    }
    let accepted = false;
    try {
      const reply = await browser.tabs.sendMessage(
        tabId,
        {
          type: "popup-bind-request",
          token: candidateToken,
          revision: candidatePolicy.revision,
        },
        { frameId: 0 },
      );
      accepted = reply?.accepted === true;
    } catch (_) {
      accepted = false;
    }
    if (
      accepted &&
      policiesByToken.get(candidateToken) === candidatePolicy &&
      !tokenByTab.has(tabId)
    ) {
      tokenByTab.set(tabId, candidateToken);
      pendingPopupTokens.delete(candidateToken);
      createdTabs.delete(tabId);
      if (nativePort) {
        nativePort.postMessage({
          type: "session-bound",
          protocolVersion: PROTOCOL_VERSION,
          token: candidateToken,
          revision: candidatePolicy.revision,
          tabId,
        });
      }
      return candidateToken;
    }
  }
  return tokenByTab.get(tabId) || null;
}

browser.tabs?.onCreated?.addListener((tab) => {
  if (!Number.isInteger(tab?.id) || tab.id < 0) return;
  createdTabs.set(tab.id, {
    openerTabId: Number.isInteger(tab.openerTabId) && tab.openerTabId >= 0 ? tab.openerTabId : null,
  });
});

browser.webNavigation?.onCommitted?.addListener((details) => {
  if (details?.frameId !== 0 || !Number.isInteger(details.tabId) || details.tabId < 0) return;
  inlineVideosByTab.delete(details.tabId);
  publishInlineVideoState(details.tabId);
  const token = tokenByTab.get(details.tabId);
  const policy = token && policiesByToken.get(token);
  if (policy) {
    policy.pageHost = hostFromUrl(details.url);
  } else if (pendingPopupTokens.size > 0) {
    bindPopupTab(details.tabId).then((boundToken) => {
      const boundPolicy = boundToken && policiesByToken.get(boundToken);
      if (boundPolicy) boundPolicy.pageHost = hostFromUrl(details.url);
    }).catch(() => {});
  }
});

const MAX_TRACKED_REQUESTS = 512;

function trackMainFrameRequest(requestId, entry) {
  if (typeof requestId !== "string") return;
  if (mainFrameRequestsById.has(requestId)) mainFrameRequestsById.delete(requestId);
  while (mainFrameRequestsById.size >= MAX_TRACKED_REQUESTS) {
    const oldestKey = mainFrameRequestsById.keys().next().value;
    if (oldestKey === undefined) break;
    mainFrameRequestsById.delete(oldestKey);
  }
  mainFrameRequestsById.set(requestId, entry);
}

browser.webRequest.onBeforeRequest.addListener((details) => {
  if (isExtensionUrl(details?.url) || isExtensionContextRequest(details)) return {};
  const parsedRequestUrl = parseWebUrl(details?.url);
  const requestHost = parsedRequestUrl ? parsedRequestUrl.host : null;
  if (!requestHost) return {};
  if (!Number.isInteger(details?.tabId) || details.tabId < 0) {
    if (details?.type === "main_frame") return {};
    const pageHost = hostFromUrl(details?.originUrl) || hostFromUrl(details?.documentUrl);
    const documentHost = hostFromUrl(details?.documentUrl) || pageHost;
    const matched = findTabPolicyForHost(pageHost, details?.cookieStoreId);
    const matchedToken = matched ? matched.token : null;
    const effectivePolicy = matched ? matched.policy : globalBlockingPolicy;
    if (effectivePolicy.blockAds === true && (!pageHost || !isPaused(effectivePolicy, pageHost))) {
      return networkDecision(
        details,
        matchedToken,
        effectivePolicy,
        pageHost,
        parsedRequestUrl,
        documentHost,
      );
    }
    return {};
  }
  const token = tokenByTab.get(details.tabId);
  const policy = token && policiesByToken.get(token);
  if (details.type === "main_frame") {
    const mainTarget = policy ?
      { token, policy } :
      resolvePopupFallback(details.tabId, details);
    if (mainTarget?.token && mainTarget.policy) {
      trackMainFrameRequest(details.requestId, {
        token: mainTarget.token,
        revision: mainTarget.policy.revision,
        navigationGeneration: mainTarget.policy.navigationGeneration,
      });
    }
    return {};
  }
  const hasAncestors = Array.isArray(details?.frameAncestors) && details.frameAncestors.length > 0;
  const documentHost = !hasAncestors && (details?.frameId === 0 || details?.type === "sub_frame") ?
    hostFromUrl(details.documentUrl) : undefined;
  if (!policy) {
    const fallback = resolvePopupFallback(details.tabId, details);
    if (!fallback) return { cancel: true };
    return evaluateSubresourcePolicy(
      details,
      fallback.token,
      fallback.policy,
      fallback.pageHost || hostFromUrl(details?.documentUrl),
      parsedRequestUrl,
      requestHost,
      documentHost,
    );
  }
  const pageHost = topFrameHostFromDetails(details, documentHost) || policy.pageHost;
  return evaluateSubresourcePolicy(
    details,
    token,
    policy,
    pageHost,
    parsedRequestUrl,
    requestHost,
    documentHost,
  );
}, { urls: ["http://*/*", "https://*/*"] }, ["blocking"]);

function handleBeforeSendHeaders(details) {
  if (!hasBeforeSendHeadersListener) return {};
  if (isExtensionUrl(details?.url) || isExtensionContextRequest(details)) return {};
  let policy = null;
  if (Number.isInteger(details?.tabId) && details.tabId >= 0) {
    const token = tokenByTab.get(details.tabId);
    policy = (token && policiesByToken.get(token)) ||
      resolvePopupFallback(details.tabId, details)?.policy ||
      null;
  } else {
    const pageHost = hostFromUrl(details?.originUrl) || hostFromUrl(details?.documentUrl);
    policy = findTabPolicyForHost(pageHost, details?.cookieStoreId)?.policy || null;
  }
  if (!policy) return {};
  return {
    requestHeaders: CandyPrivacySignals.requestHeaders(
      details.requestHeaders,
      policy,
      details.url,
      details.originUrl,
    ),
  };
}

function anyPolicyNeedsBeforeSendHeaders() {
  for (const policy of policiesByToken.values()) {
    if (policy?.doNotTrackEnabled === true || policy?.trimCrossSiteReferrer === true) {
      return true;
    }
  }
  return false;
}

function reconcileBeforeSendHeadersListener() {
  const beforeSendHeaders = browser.webRequest?.onBeforeSendHeaders;
  if (!beforeSendHeaders || typeof beforeSendHeaders.addListener !== "function") return;
  const needed = anyPolicyNeedsBeforeSendHeaders();
  if (typeof beforeSendHeaders.removeListener !== "function") {
    if (needed && !registeredBeforeSendHeadersListener) {
      beforeSendHeaders.addListener(
        handleBeforeSendHeaders,
        { urls: ["http://*/*", "https://*/*"] },
        ["blocking", "requestHeaders"],
      );
      registeredBeforeSendHeadersListener = true;
    }
    hasBeforeSendHeadersListener = needed;
    return;
  }
  if (needed && !hasBeforeSendHeadersListener) {
    beforeSendHeaders.addListener(
      handleBeforeSendHeaders,
      { urls: ["http://*/*", "https://*/*"] },
      ["blocking", "requestHeaders"],
    );
    hasBeforeSendHeadersListener = true;
    registeredBeforeSendHeadersListener = true;
  } else if (!needed && hasBeforeSendHeadersListener) {
    beforeSendHeaders.removeListener(handleBeforeSendHeaders);
    hasBeforeSendHeadersListener = false;
    registeredBeforeSendHeadersListener = false;
  }
}

browser.webRequest.onHeadersReceived.addListener((details) => {
  if (details.type !== "main_frame" || !nativePort || !Number.isInteger(details.statusCode)) {
    return;
  }
  const request = mainFrameRequestsById.get(details.requestId);
  mainFrameRequestsById.delete(details.requestId);
  if (!request) return;
  const cloudflareChallenge = (details.responseHeaders || []).some((header) =>
    typeof header.name === "string" &&
    header.name.toLowerCase() === "cf-mitigated" &&
    typeof header.value === "string" &&
    header.value.trim().toLowerCase() === "challenge"
  );
  nativePort.postMessage({
    type: "main-frame-response",
    protocolVersion: PROTOCOL_VERSION,
    token: request.token,
    revision: request.revision,
    navigationGeneration: request.navigationGeneration,
    url: details.url,
    statusCode: details.statusCode,
    ...(cloudflareChallenge ? { cloudflareChallenge: true } : {}),
  });
}, { urls: ["http://*/*", "https://*/*"] }, ["responseHeaders"]);

browser.webRequest.onCompleted?.addListener((details) => {
  if (details.type === "main_frame") mainFrameRequestsById.delete(details.requestId);
}, { urls: ["http://*/*", "https://*/*"] });

browser.webRequest.onErrorOccurred.addListener((details) => {
  if (details.type === "main_frame") mainFrameRequestsById.delete(details.requestId);
}, { urls: ["http://*/*", "https://*/*"] });

browser.runtime.onMessage.addListener((message, sender) => {
  if (!message || !sender.tab) {
    return undefined;
  }
  if (message.type === "bind" && policiesByToken.has(message.token)) {
    tokenByTab.set(sender.tab.id, message.token);
    pendingPopupTokens.delete(message.token);
    createdTabs.delete(sender.tab.id);
    const policy = policiesByToken.get(message.token);
    return Promise.resolve({ type: "bound", revision: policy.revision });
  }
  if (
    message.type === "binding-acknowledged" &&
    message.protocolVersion === PROTOCOL_VERSION &&
    typeof message.token === "string" &&
    Number.isSafeInteger(message.revision)
  ) {
    const policy = policiesByToken.get(message.token);
    if (
      policy &&
      tokenByTab.get(sender.tab.id) === message.token &&
      message.revision >= 1 &&
      message.revision <= policy.revision &&
      nativePort
    ) {
      nativePort.postMessage({
        type: "session-bound",
        protocolVersion: PROTOCOL_VERSION,
        token: message.token,
        revision: message.revision,
        tabId: sender.tab.id,
      });
    }
    return undefined;
  }
  if (message.type === "content-policy-request") {
    const token = tokenByTab.get(sender.tab.id);
    if (token) {
      return Promise.resolve(contentPolicy(policiesByToken.get(token)));
    }
    prunePendingPopups();
    if (pendingPopupTokens.size > 0) {
      return bindPopupTab(sender.tab.id).then((boundToken) => {
        const boundPolicy = boundToken && policiesByToken.get(boundToken);
        if (boundPolicy && !boundPolicy.pageHost) {
          boundPolicy.pageHost = hostFromUrl(
            sender.tab?.url || (sender.frameId === 0 ? sender.url : null),
          );
        }
        return contentPolicy(boundPolicy);
      });
    }
    return Promise.resolve(contentPolicy(null));
  }
  if (message.type === "inline-video-state") {
    updateInlineVideoState(message, sender);
    return undefined;
  }
  if (message.type === "inline-video-open-request") {
    return Promise.resolve(inlineVideoOpenResponse(message, sender));
  }
  if (message.type === "inline-video-gesture-haptic") {
    return Promise.resolve({
      forwarded: forwardInlineVideoGestureHaptic(message, sender),
    });
  }
  if (
    (message.type === "safe-area-fallback" || message.type === "status-bar-backdrop" ||
      message.type === "site-color" || message.type === "reader-available") &&
    Number.isSafeInteger(message.navigationGeneration) &&
    Number.isSafeInteger(message.revision)
  ) {
    const token = tokenByTab.get(sender.tab.id);
    const policy = token && policiesByToken.get(token);
    if (
      policy &&
      policy.navigationGeneration === message.navigationGeneration &&
      policy.revision === message.revision &&
      nativePort
    ) {
      nativePort.postMessage({
        type: message.type,
        protocolVersion: PROTOCOL_VERSION,
        token,
        revision: message.revision,
        navigationGeneration: message.navigationGeneration,
        themeColor: typeof message.themeColor === "string" ? message.themeColor : null,
        topHeader: message.topHeader === true,
        readerAvailable: message.readerAvailable === true,
      });
    }
    return undefined;
  }
  if (message.type === "distraction-hidden" || message.type === "distraction-outlined") {
    relayDistractionHidden(message, sender);
    return undefined;
  }
  if (message.type === "login-field-focus") {
    // The vault offers the top-level site's logins, so only the top frame may ask: a sign-in field
    // in an embedded frame, often another site's, must not bring them up.
    if (sender.frameId !== 0) return undefined;
    const token = tokenByTab.get(sender.tab.id);
    const policy = token && policiesByToken.get(token);
    if (policy && nativePort) {
      nativePort.postMessage({
        type: "login-field-focus",
        protocolVersion: PROTOCOL_VERSION,
        token,
        revision: policy.revision,
        navigationGeneration: policy.navigationGeneration,
      });
    }
    return undefined;
  }
  if (message.type === "scroll-metrics") {
    const token = tokenByTab.get(sender.tab.id);
    const policy = token && policiesByToken.get(token);
    if (
      policy?.scrollMetricsEnabled === true &&
      Number.isSafeInteger(message.revision) &&
      message.revision === policy.revision &&
      nativePort
    ) {
      nativePort.postMessage({
        type: "scroll-metrics",
        protocolVersion: PROTOCOL_VERSION,
        token,
        revision: policy.revision,
        offsetPx: message.offsetPx,
        extentPx: message.extentPx,
        rangePx: message.rangePx,
      });
    }
    return undefined;
  }
  if (message.type === "cosmetics") {
    const token = tokenByTab.get(sender.tab.id);
    const policy = token && policiesByToken.get(token);
    const frameHost = hostFromUrl(sender.url || message.url);
    if (!cookieRules || !policy || !frameHost) {
      return Promise.resolve({ type: "cosmetics", selectors: [], procedural: [] });
    }
    const pageHost = policy.pageHost || frameHost;
    const exempt = policy.strictBlocking !== true && exemptFromAds(frameHost, pageHost);
    const framePolicy = exempt ? { ...policy, listsExempt: true } : policy;
    // An exempt frame needs no bundled ad cosmetics: only the cookie rules and the person's own.
    return cosmeticRulesFor(exempt ? { blockAds: false } : policy).then((rules) => ({
      type: "cosmetics",
      revision: policy.revision,
      ...CandyPrivacyRules.cosmeticPayload(rules, framePolicy, frameHost),
      defuseWindowOpen: policy.blockAds === true && !exempt && Boolean(networkBlocker) &&
        !isPaused(policy, pageHost) &&
        networkBlocker.defusesWindowOpen(pageHost, { strict: policy.strictBlocking === true }),
    }));
  }
  // A frame that got `generic: true` reports the class and id names it uses; the answer is the
  // generic `.class` / `#id` selectors among them to hide.
  if (message.type === "genericCosmetics") {
    const token = tokenByTab.get(sender.tab.id);
    const policy = token && policiesByToken.get(token);
    const frameHost = hostFromUrl(sender.url);
    if (!policy || policy.blockAds !== true || !adCosmetics || !frameHost ||
        isPaused(policy, policy.pageHost || frameHost) ||
        (policy.strictBlocking !== true && exemptFromAds(frameHost, policy.pageHost || frameHost))) {
      return Promise.resolve({ type: "genericCosmetics", selectors: [] });
    }
    return Promise.resolve({
      type: "genericCosmetics",
      selectors: CandyPrivacyRules.genericSelectors(adCosmetics.cosmetics, frameHost, {
        classes: message.classes,
        ids: message.ids,
      }),
    });
  }
  return undefined;
});

browser.tabs.onRemoved.addListener((tabId) => {
  const token = tokenByTab.get(tabId);
  const wasCreated = createdTabs.has(tabId);
  tokenByTab.delete(tabId);
  createdTabs.delete(tabId);
  inlineVideosByTab.delete(tabId);
  if (token) {
    pendingPopupTokens.delete(token);
    policiesByToken.delete(token);
    latestPolicyRevisionByToken.delete(token);
    reconcileBeforeSendHeadersListener();
  } else {
    prunePendingPopups();
    if (wasCreated && createdTabs.size === 0 && pendingPopupTokens.size === 1) {
      const [onlyToken] = pendingPopupTokens.keys();
      pendingPopupTokens.delete(onlyToken);
      policiesByToken.delete(onlyToken);
      latestPolicyRevisionByToken.delete(onlyToken);
      reconcileBeforeSendHeadersListener();
    }
  }
});

// Hide distracting items (v5 V20): Vola starts and stops choosing on a tab's top frame, and the
// top frame reports each hidden block for the page it was bound to.
function forwardDistractionPick(message) {
  const tabEntry = Array.from(tokenByTab.entries()).find(([, token]) => token === message.token);
  if (!tabEntry) return;
  browser.tabs.sendMessage(tabEntry[0], {
    type: "distractions-pick",
    active: message.active === true,
    highlightColor: typeof message.highlightColor === "string" ? message.highlightColor : null,
  }, { frameId: 0 }).catch(() => {});
}

// The choice card's answer for the outlined block: hide it, take the larger one, or let go.
function forwardDistractionAct(message) {
  const tabEntry = Array.from(tokenByTab.entries()).find(([, token]) => token === message.token);
  if (!tabEntry || !["hide", "larger", "cancel"].includes(message.action)) return;
  browser.tabs.sendMessage(tabEntry[0], { type: "distractions-act", action: message.action }, { frameId: 0 })
    .catch(() => {});
}

// A hidden block carries its selector; an outlined one whether a block is outlined now and
// whether a larger one is around it.
function relayDistractionHidden(message, sender) {
  const hidden = message.type === "distraction-hidden";
  if (
    sender.frameId !== 0 ||
    (hidden && typeof message.selector !== "string") ||
    !Number.isSafeInteger(message.navigationGeneration)
  ) {
    return;
  }
  const token = tokenByTab.get(sender.tab.id);
  const policy = token && policiesByToken.get(token);
  if (!policy || policy.navigationGeneration !== message.navigationGeneration || !nativePort) return;
  nativePort.postMessage({
    type: message.type,
    protocolVersion: PROTOCOL_VERSION,
    token,
    revision: policy.revision,
    navigationGeneration: message.navigationGeneration,
    ...(hidden
      ? { selector: message.selector.slice(0, 256) }
      : { outlined: message.outlined === true, larger: message.larger === true }),
  });
}

function postReaderResult(message, payload) {
  if (!nativePort) return;
  nativePort.postMessage({
    type: "reader-result",
    protocolVersion: PROTOCOL_VERSION,
    token: message.token,
    revision: message.revision,
    requestId: message.requestId,
    payload,
  });
}

function extractReader(message) {
  const policy = policiesByToken.get(message.token);
  if (!policy || policy.revision !== message.revision || !Number.isSafeInteger(message.requestId)) {
    postReaderResult(message, null);
    return;
  }
  const tabEntry = Array.from(tokenByTab.entries()).find(([, token]) => token === message.token);
  if (!tabEntry) {
    postReaderResult(message, null);
    return;
  }
  browser.tabs.sendMessage(tabEntry[0], { type: "reader-extract" }, { frameId: 0 }).then(
    (payload) => postReaderResult(message, payload || null),
    () => postReaderResult(message, null),
  );
}

function probeDom(message) {
  const policy = policiesByToken.get(message.token);
  if (!policy || policy.revision !== message.revision ||
      policy.navigationGeneration !== message.navigationGeneration ||
      !Number.isSafeInteger(message.requestId)) return;
  const postFailure = () => {
    if (!nativePort) return;
    nativePort.postMessage({
      type: "dom-probe-result", protocolVersion: PROTOCOL_VERSION,
      token: message.token, revision: message.revision, requestId: message.requestId,
      navigationGeneration: message.navigationGeneration, payload: null,
    });
  };
  if (policy.domDiagnosticsEnabled !== true) {
    postFailure();
    return;
  }
  const tabEntry = Array.from(tokenByTab.entries()).find(([, token]) => token === message.token);
  if (!tabEntry) {
    postFailure();
    return;
  }
  const postResult = (payload) => {
    const current = policiesByToken.get(message.token);
    if (!nativePort || current?.domDiagnosticsEnabled !== true ||
        current.revision !== message.revision || current.navigationGeneration !== message.navigationGeneration ||
        tokenByTab.get(tabEntry[0]) !== message.token) return;
    nativePort.postMessage({
      type: "dom-probe-result", protocolVersion: PROTOCOL_VERSION,
      token: message.token, revision: message.revision, requestId: message.requestId,
      navigationGeneration: message.navigationGeneration, payload,
    });
  };
  browser.tabs.sendMessage(tabEntry[0], {
    type: "dom-probe", revision: message.revision, navigationGeneration: message.navigationGeneration,
  }, { frameId: 0 }).then(postResult, () => postResult(null));
}

function normalizedViewportRect(value) {
  const values = [value?.left, value?.top, value?.right, value?.bottom];
  if (!values.every(Number.isFinite) || value.left < 0 || value.top < 0 ||
      value.right > 1 || value.bottom > 1 ||
      value.right <= value.left || value.bottom <= value.top) return null;
  return { left: value.left, top: value.top, right: value.right, bottom: value.bottom };
}

function probeTextInputOcclusion(message) {
  const policy = policiesByToken.get(message.token);
  const viewportRect = normalizedViewportRect(message.viewportRect);
  if (!policy || policy.revision !== message.revision ||
      policy.navigationGeneration !== message.navigationGeneration ||
      !Number.isSafeInteger(message.requestId)) return;
  const postFailure = () => {
    if (!nativePort) return;
    nativePort.postMessage({
      type: "text-input-occlusion-result",
      protocolVersion: PROTOCOL_VERSION,
      token: message.token,
      revision: message.revision,
      navigationGeneration: message.navigationGeneration,
      requestId: message.requestId,
      result: 0,
    });
  };
  if (!viewportRect) {
    postFailure();
    return;
  }
  const tabEntry = Array.from(tokenByTab.entries()).find(([, token]) => token === message.token);
  if (!tabEntry) {
    postFailure();
    return;
  }
  const postResult = (result) => {
    const current = policiesByToken.get(message.token);
    if (!nativePort || current?.revision !== message.revision ||
        current.navigationGeneration !== message.navigationGeneration ||
        tokenByTab.get(tabEntry[0]) !== message.token) return;
    nativePort.postMessage({
      type: "text-input-occlusion-result",
      protocolVersion: PROTOCOL_VERSION,
      token: message.token,
      revision: message.revision,
      navigationGeneration: message.navigationGeneration,
      requestId: message.requestId,
      result: Number.isInteger(result) && result >= 0 && result <= 2 ? result : 0,
    });
  };
  browser.tabs.sendMessage(tabEntry[0], {
    type: "text-input-occlusion-probe",
    viewportRect,
    focusedOnly: message.focusedOnly === true,
  }, { frameId: 0 }).then(postResult, () => postResult(0));
}

function updatePictureInPicturePlayback(message) {
  const policy = policiesByToken.get(message.token);
  if (
    !policy ||
    policy.revision !== message.revision ||
    typeof message.expected !== "boolean"
  ) {
    return;
  }
  const preparationRequested = Number.isSafeInteger(message.requestId);
  if (
    preparationRequested &&
    (
      policy.navigationGeneration !== message.navigationGeneration ||
      (
        message.expected === true &&
        (
          !/^[a-f0-9]{32}$/.test(message.documentNonce) ||
          !/^[a-f0-9]{32}$/.test(message.elementNonce)
        )
      )
    )
  ) return;
  const tabEntry = Array.from(tokenByTab.entries()).find(([, token]) => token === message.token);
  if (!tabEntry) {
    if (preparationRequested && nativePort) {
      nativePort.postMessage({
        type: "picture-in-picture-playback-result",
        protocolVersion: PROTOCOL_VERSION,
        token: message.token,
        revision: message.revision,
        navigationGeneration: message.navigationGeneration,
        requestId: message.requestId,
        prepared: false,
        documentNonce: "",
        elementNonce: "",
      });
    }
    return;
  }
  const payload = {
    type: "picture-in-picture-playback",
    expected: message.expected,
    requestId: preparationRequested ? message.requestId : undefined,
    documentNonce: preparationRequested ? message.documentNonce : undefined,
    elementNonce: preparationRequested ? message.elementNonce : undefined,
  };
  if (!preparationRequested) {
    browser.tabs.sendMessage(tabEntry[0], payload, { frameId: 0 }).catch(() => {});
    return;
  }
  const postResult = (result) => {
    const current = policiesByToken.get(message.token);
    if (
      !nativePort ||
      current?.revision !== message.revision ||
      current.navigationGeneration !== message.navigationGeneration ||
      tokenByTab.get(tabEntry[0]) !== message.token
    ) return;
    nativePort.postMessage({
      type: "picture-in-picture-playback-result",
      protocolVersion: PROTOCOL_VERSION,
      token: message.token,
      revision: message.revision,
      navigationGeneration: message.navigationGeneration,
      requestId: message.requestId,
      prepared: result?.prepared === true,
      documentNonce: result?.documentNonce || "",
      elementNonce: result?.elementNonce || "",
      videoLeft: result?.videoLeft,
      videoTop: result?.videoTop,
      videoRight: result?.videoRight,
      videoBottom: result?.videoBottom,
      viewportWidth: result?.viewportWidth,
      viewportHeight: result?.viewportHeight,
    });
  };
  browser.tabs.sendMessage(tabEntry[0], payload, { frameId: 0 }).then(
    postResult,
    () => postResult(null),
  );
}

function updateInlineVideoPresentation(message) {
  const policy = policiesByToken.get(message.token);
  if (
    !policy ||
    policy.revision !== message.revision ||
    policy.navigationGeneration !== message.navigationGeneration ||
    typeof message.expected !== "boolean" ||
    !Number.isSafeInteger(message.requestId) ||
    (
      message.expected &&
      (
        !/^[a-f0-9]{32}$/.test(message.documentNonce) ||
        !/^[a-f0-9]{32}$/.test(message.elementNonce)
      )
    )
  ) return;
  const postFailure = () => {
    if (!nativePort) return;
    nativePort.postMessage({
      type: "inline-video-presentation-result",
      protocolVersion: PROTOCOL_VERSION,
      token: message.token,
      revision: message.revision,
      navigationGeneration: message.navigationGeneration,
      requestId: message.requestId,
      accepted: false,
    });
  };
  if (message.expected && policy.inlineMediaPlayerEnabled !== true) {
    postFailure();
    return;
  }
  const tabEntry = Array.from(tokenByTab.entries()).find(([, token]) => token === message.token);
  if (!tabEntry) {
    postFailure();
    return;
  }
  const payload = {
    type: "inline-video-presentation",
    expected: message.expected,
    documentNonce: message.documentNonce,
    elementNonce: message.elementNonce,
  };
  const postResult = (accepted) => {
    const current = policiesByToken.get(message.token);
    if (
      !nativePort ||
      current?.revision !== message.revision ||
      current.navigationGeneration !== message.navigationGeneration ||
      tokenByTab.get(tabEntry[0]) !== message.token
    ) return;
    nativePort.postMessage({
      type: "inline-video-presentation-result",
      protocolVersion: PROTOCOL_VERSION,
      token: message.token,
      revision: message.revision,
      navigationGeneration: message.navigationGeneration,
      requestId: message.requestId,
      accepted: accepted === true,
    });
  };
  browser.tabs.sendMessage(tabEntry[0], payload, { frameId: 0 }).then(
    (result) => postResult(result?.accepted === true),
    () => postResult(false),
  );
}

async function applyWebRtcPolicy(message) {
  const network = browser.privacy?.network;
  const peerConnectionEnabled = network?.peerConnectionEnabled;
  const ipHandlingPolicy = network?.webRTCIPHandlingPolicy;
  if (!peerConnectionEnabled || !ipHandlingPolicy) {
    throw new Error("WebRTC privacy settings unavailable");
  }
  const details = { scope: "regular" };
  const clearOwnSetting = async (setting) => {
    await setting.clear(details);
    const current = await setting.get({});
    if (current.levelOfControl === "controlled_by_this_extension") {
      throw new Error("WebRTC privacy setting could not be cleared");
    }
  };
  const setAndVerify = async (setting, value) => {
    await setting.set({ ...details, value });
    const current = await setting.get({});
    if (current.value !== value || current.levelOfControl !== "controlled_by_this_extension") {
      throw new Error("WebRTC privacy setting is controlled elsewhere");
    }
  };
  if (message.peerConnectionsEnabled === false) {
    await setAndVerify(peerConnectionEnabled, false);
    await clearOwnSetting(ipHandlingPolicy);
  } else if (message.peerConnectionsEnabled === true && message.ipHandlingPolicy !== null) {
    await setAndVerify(ipHandlingPolicy, message.ipHandlingPolicy);
    await clearOwnSetting(peerConnectionEnabled);
  } else if (message.peerConnectionsEnabled === true && message.ipHandlingPolicy === null) {
    await clearOwnSetting(peerConnectionEnabled);
    await clearOwnSetting(ipHandlingPolicy);
  } else {
    throw new Error("Invalid WebRTC peer connection policy");
  }
}

function scheduleReconnect() {
  if (reconnectTimer !== null) return;
  const delay = RECONNECT_DELAYS_MILLIS[
    Math.min(reconnectAttempt, RECONNECT_DELAYS_MILLIS.length - 1)
  ];
  reconnectAttempt += 1;
  reconnectTimer = setTimeout(() => {
    reconnectTimer = null;
    connectNative();
  }, delay);
}

function connectNative() {
  if (reconnectTimer !== null) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
  let currentPort;
  try {
    currentPort = browser.runtime.connectNative(NATIVE_APP);
  } catch (_) {
    scheduleReconnect();
    return;
  }
  nativePort = currentPort;
  currentPort.onMessage.addListener((message) => {
    if (nativePort !== currentPort) return;
    if (!message || message.protocolVersion !== PROTOCOL_VERSION) return;
    reconnectAttempt = 0;
    if (
      message.type === "webrtc-policy" &&
      Number.isSafeInteger(message.revision)
    ) {
      if (message.revision < latestWebRtcPolicyRevision) return;
      latestWebRtcPolicyRevision = message.revision;
      webRtcPolicyQueue = webRtcPolicyQueue.then(async () => {
        if (message.revision !== latestWebRtcPolicyRevision) return;
        await applyWebRtcPolicy(message);
        if (message.revision !== latestWebRtcPolicyRevision) return;
        nativePort?.postMessage({
          type: "webrtc-policy-ready",
          protocolVersion: PROTOCOL_VERSION,
          revision: message.revision,
        });
      }).catch((error) => {
        if (message.revision === latestWebRtcPolicyRevision) {
          nativePort?.postMessage({
            type: "failed",
            protocolVersion: PROTOCOL_VERSION,
            reason: String(error).slice(0, 512),
          });
        }
      });
    } else if (message.type === "performance-diagnostics-state") {
      publishPerformanceDiagnosticsState(message);
    } else if (message.type === "performance-diagnostics-gap") {
      publishPerformanceDiagnosticsGap(message);
    } else if (
      message.type === "policy" &&
      typeof message.token === "string" &&
      Number.isSafeInteger(message.revision)
    ) {
      const latestRevision = latestPolicyRevisionByToken.get(message.token) || 0;
      const acknowledgePolicy = () => {
        nativePort?.postMessage({
          type: "policy-ready",
          protocolVersion: PROTOCOL_VERSION,
          token: message.token,
          revision: message.revision,
        });
      };
      let documentPoliciesReady;
      try {
        documentPoliciesReady = ensurePrivacySignalRegistration(message)
          .then(ensureAnimationPolicyRegistration);
      } catch (error) {
        nativePort?.postMessage({
          type: "failed",
          protocolVersion: PROTOCOL_VERSION,
          reason: String(error).slice(0, 512),
        });
        return;
      }
      if (message.revision < latestRevision) {
        documentPoliciesReady.then(acknowledgePolicy).catch((error) => {
          nativePort?.postMessage({
            type: "failed",
            protocolVersion: PROTOCOL_VERSION,
            reason: String(error).slice(0, 512),
          });
        });
        return;
      }
      latestPolicyRevisionByToken.set(message.token, message.revision);
      const publishPolicy = (readyPolicy) => {
        if (latestPolicyRevisionByToken.get(message.token) !== message.revision) {
          acknowledgePolicy();
          return;
        }
        const previousPolicy = policiesByToken.get(message.token);
        policiesByToken.set(message.token, readyPolicy);
        if (typeof readyPolicy.globalBlockAds === "boolean") {
          globalBlockingPolicy.blockAds = readyPolicy.globalBlockAds;
        }
        reconcileBeforeSendHeadersListener();
        if (
          Number.isSafeInteger(message.tabId) &&
          message.tabId >= 0 &&
          !tokenByTab.has(message.tabId)
        ) {
          tokenByTab.set(message.tabId, message.token);
          pendingPopupTokens.delete(message.token);
          createdTabs.delete(message.tabId);
        } else if (
          message.skipBootstrap === true &&
          !Array.from(tokenByTab.values()).includes(message.token)
        ) {
          pendingPopupTokens.set(message.token, Date.now());
        }
        if (readyPolicy.blockAds === true) {
          ensureNetworkBlocker().catch(() => {});
          ensureAdCosmetics().catch(() => {});
        }
        const tabEntry = Array.from(tokenByTab.entries())
          .find(([, token]) => token === message.token);
        if (
          tabEntry &&
          (
            readyPolicy.inlineMediaPlayerEnabled !== true ||
            (previousPolicy && previousPolicy.navigationGeneration !== readyPolicy.navigationGeneration)
          )
        ) {
          inlineVideosByTab.delete(tabEntry[0]);
          publishInlineVideoState(tabEntry[0]);
        }
        if (contentPolicyChanged(previousPolicy, readyPolicy)) {
          publishContentPolicy(message.token, readyPolicy);
        }
        acknowledgePolicy();
      };
      const policyReady = documentPoliciesReady.then(async (readyPolicy) => {
        // The cosmetics answer needs the Candy defaults whenever ads or consent banners are hidden.
        if (readyPolicy.hideConsent || readyPolicy.blockAds === true) await ensureCookieRules();
        return readyPolicy;
      });
      policyReady.then(publishPolicy).catch((error) => {
        if (latestPolicyRevisionByToken.get(message.token) !== message.revision) {
          acknowledgePolicy();
          return;
        }
        nativePort?.postMessage({
          type: "failed",
          protocolVersion: PROTOCOL_VERSION,
          reason: String(error).slice(0, 512),
        });
      });
    } else if (message.type === "remove" && typeof message.token === "string") {
      pendingPopupTokens.delete(message.token);
      policiesByToken.delete(message.token);
      latestPolicyRevisionByToken.delete(message.token);
      reconcileBeforeSendHeadersListener();
      for (const [tabId, token] of tokenByTab) {
        if (token === message.token) {
          tokenByTab.delete(tabId);
          inlineVideosByTab.delete(tabId);
        }
      }
    } else if (message.type === "distractions-pick" && typeof message.token === "string") {
      forwardDistractionPick(message);
    } else if (message.type === "distractions-act" && typeof message.token === "string") {
      forwardDistractionAct(message);
    } else if (message.type === "reader-extract" && typeof message.token === "string") {
      extractReader(message);
    } else if (
      message.type === "text-input-occlusion-probe" &&
      typeof message.token === "string"
    ) {
      probeTextInputOcclusion(message);
    } else if (message.type === "dom-probe" && typeof message.token === "string") {
      probeDom(message);
    } else if (
      message.type === "picture-in-picture-playback" &&
      typeof message.token === "string"
    ) {
      updatePictureInPicturePlayback(message);
    } else if (
      message.type === "inline-video-presentation" &&
      typeof message.token === "string"
    ) {
      updateInlineVideoPresentation(message);
    }
  });
  currentPort.onDisconnect.addListener(() => {
    if (nativePort === currentPort) {
      nativePort = null;
      scheduleReconnect();
    }
  });
  try {
    currentPort.postMessage({ type: "ready", protocolVersion: PROTOCOL_VERSION });
  } catch (_) {
    if (nativePort === currentPort) {
      nativePort = null;
      scheduleReconnect();
    }
  }
}

connectNative();
