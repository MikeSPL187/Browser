"use strict";

(function installPrivacySignalHelpers(global) {
  function hostOf(url) {
    try {
      return new URL(url).hostname.toLowerCase();
    } catch (_) {
      return null;
    }
  }

  // A site is a registrable domain (rules.js), so www.example.com and img.example.com are one site.
  // IP addresses and hosts without a known suffix stay their own site.
  function siteOf(host) {
    if (/^[0-9.]+$/.test(host) || host.includes(":")) return host;
    const rules = global.CandyPrivacyRules;
    return (typeof rules?.registrableDomain === "function" && rules.registrableDomain(host)) || host;
  }

  // Strict site protection: a request to another site carries no Referer at all. The source is the
  // document that made the request (its originUrl), so a link from a strict page to another site
  // loses the Referer too; without one, the tab's page stands in.
  function dropsReferrer(policy, requestUrl, originUrl) {
    if (policy?.trimCrossSiteReferrer !== true) return false;
    const sourceHost = hostOf(originUrl) ||
      (typeof policy.pageHost === "string" ? policy.pageHost.toLowerCase() : null);
    const requestHost = hostOf(requestUrl);
    if (!sourceHost || !requestHost) return false;
    return siteOf(requestHost) !== siteOf(sourceHost);
  }

  function requestHeaders(currentHeaders, policy, requestUrl, originUrl) {
    const names = new Set(["dnt", "sec-gpc"]);
    if (dropsReferrer(policy, requestUrl, originUrl)) names.add("referer");
    const headers = Array.isArray(currentHeaders) ?
      currentHeaders.filter((header) =>
        typeof header?.name !== "string" || !names.has(header.name.toLowerCase()),
      ) : [];
    if (policy?.doNotTrackEnabled === true) {
      headers.push({ name: "DNT", value: "1" });
    }
    if (policy?.globalPrivacyControlEnabled === true) {
      headers.push({ name: "Sec-GPC", value: "1" });
    }
    return headers;
  }

  const installedDocumentSignalRevisions = typeof WeakMap === "function" ? new WeakMap() : null;

  function installDocumentSignals(target, policy) {
    const targetNavigator = target?.navigator;
    if (!targetNavigator) return false;
    const revision = Number.isSafeInteger(policy?.privacySignalRevision) &&
      policy.privacySignalRevision >= 0 ? policy.privacySignalRevision : 0;
    try {
      const installedRevision = installedDocumentSignalRevisions?.get(targetNavigator);
      if (Number.isSafeInteger(installedRevision) && installedRevision > revision) return false;
    } catch (_) { }
    const defineSignal = (name, value) => {
      try {
        Object.defineProperty(targetNavigator, name, {
          configurable: true,
          enumerable: true,
          value,
          writable: false,
        });
      } catch (_) { }
    };
    defineSignal("doNotTrack", policy?.doNotTrackEnabled === true ? "1" : null);
    defineSignal("globalPrivacyControl", policy?.globalPrivacyControlEnabled === true);
    try {
      installedDocumentSignalRevisions?.set(targetNavigator, revision);
    } catch (_) { }
    return true;
  }

  function registrationCode(policy, revision) {
    const safeRevision = Number.isSafeInteger(revision) && revision >= 0 ? revision : 0;
    const doNotTrack = policy?.doNotTrackEnabled === true ? '"1"' : "null";
    const globalPrivacyControl = policy?.globalPrivacyControlEnabled === true;
    return `(() => {
  "use strict";
  const sandbox = globalThis;
  const page = sandbox.wrappedJSObject || sandbox;
  const pageNavigator = page.navigator;
  if (!pageNavigator) return;
  const revisionKey = "__candyPrivacySignalRevision";
  const installedRevision = sandbox[revisionKey];
  if (Number.isSafeInteger(installedRevision) && installedRevision > ${safeRevision}) return;
  try {
    Object.defineProperty(pageNavigator, "doNotTrack", {
      configurable: true,
      enumerable: true,
      value: ${doNotTrack},
      writable: false,
    });
  } catch (_) {}
  try {
    Object.defineProperty(pageNavigator, "globalPrivacyControl", {
      configurable: true,
      enumerable: true,
      value: ${globalPrivacyControl},
      writable: false,
    });
  } catch (_) {}
  sandbox[revisionKey] = ${safeRevision};
})();`;
  }

  global.CandyPrivacySignals = { installDocumentSignals, registrationCode, requestHeaders };
})(globalThis);
