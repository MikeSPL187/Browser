"use strict";

// Vola's own Gecko blocker, host lists (step 1 of replacing the bundled uBlock Origin).
// The same lists and decision order as System WebView's RequestBlocker.kt, so both engines block
// the same hosts. Large lists stay one string with line offsets: no string per host in memory.
(function exposeCandyHostBlocker(global) {
  const HOST_RULE = /^[a-z0-9.-]+$/;
  const WEB_SCHEMES = new Set(["http:", "https:"]);

  function trimDots(value) {
    return value.replace(/^\.+|\.+$/g, "");
  }

  function isHostRule(value) {
    return value.length > 0 && HOST_RULE.test(value);
  }

  function ruleLines(text) {
    return String(text || "").split(/\r?\n/).map((line) => line.trim())
      .filter((line) => line && !line.startsWith("#"));
  }

  function listEntry(item) {
    if (typeof item === "string") return { source: null, text: item };
    return {
      source: typeof item?.source === "string" && item.source ? item.source : null,
      text: item?.text || "",
    };
  }

  function hostSourceMap(items) {
    const hosts = new Map();
    for (const item of items) {
      const { source, text } = listEntry(item);
      for (const line of ruleLines(text)) {
        let rule = line.toLowerCase();
        if (rule.startsWith("||")) rule = rule.slice(2);
        if (rule.endsWith("^")) rule = rule.slice(0, -1);
        rule = trimDots(rule);
        if (isHostRule(rule) && !hosts.has(rule)) hosts.set(rule, source);
      }
    }
    return hosts;
  }

  // A strictly sorted host list, packed into one ASCII Uint8Array + Uint32Array(count + 1) offsets
  // (matching SortedHostIndex in Kotlin), so the source string is collected immediately.
  function sortedHostIndex(text) {
    const source = String(text || "");
    let count = 0;
    let totalBytes = 0;
    let prevStart = -1;
    let prevEnd = -1;
    let start = 0;
    while (start < source.length) {
      let end = source.indexOf("\n", start);
      if (end < 0) end = source.length;
      const contentEnd = end > start && source.charCodeAt(end - 1) === 13 ? end - 1 : end;
      if (contentEnd > start && source.charCodeAt(start) !== 35) {
        if (prevStart >= 0 &&
          compareRange(source, prevStart, prevEnd, start, contentEnd) >= 0) {
          throw new Error("Host index must be strictly sorted");
        }
        prevStart = start;
        prevEnd = contentEnd;
        count++;
        totalBytes += contentEnd - start;
      }
      start = end + 1;
    }
    if (count === 0) {
      return {
        size: 0,
        has() {
          return false;
        },
      };
    }
    const bytes = new Uint8Array(totalBytes);
    const offsets = new Uint32Array(count + 1);
    let entryIndex = 0;
    let writePos = 0;
    start = 0;
    while (start < source.length) {
      let end = source.indexOf("\n", start);
      if (end < 0) end = source.length;
      const contentEnd = end > start && source.charCodeAt(end - 1) === 13 ? end - 1 : end;
      if (contentEnd > start && source.charCodeAt(start) !== 35) {
        for (let offset = start; offset < contentEnd; offset++) {
          const code = source.charCodeAt(offset);
          if (code > 127) throw new Error("Host index must be ASCII");
          bytes[writePos++] = code;
        }
        offsets[++entryIndex] = writePos;
      }
      start = end + 1;
    }

    function compareHost(host, index) {
      const lineStart = offsets[index];
      const length = offsets[index + 1] - lineStart;
      const common = Math.min(host.length, length);
      for (let offset = 0; offset < common; offset++) {
        const difference = host.charCodeAt(offset) - bytes[lineStart + offset];
        if (difference !== 0) return difference;
      }
      return host.length - length;
    }

    return {
      size: count,
      has(host) {
        if (typeof host !== "string") return false;
        for (let offset = 0; offset < host.length; offset++) {
          if (host.charCodeAt(offset) > 127) return false;
        }
        let low = 0;
        let high = count - 1;
        while (low <= high) {
          const middle = (low + high) >>> 1;
          const comparison = compareHost(host, middle);
          if (comparison < 0) high = middle - 1;
          else if (comparison > 0) low = middle + 1;
          else return true;
        }
        return false;
      },
    };
  }

  function compareRange(source, firstStart, firstEnd, secondStart, secondEnd) {
    const firstLength = firstEnd - firstStart;
    const secondLength = secondEnd - secondStart;
    const common = Math.min(firstLength, secondLength);
    for (let offset = 0; offset < common; offset++) {
      const difference = source.charCodeAt(firstStart + offset) - source.charCodeAt(secondStart + offset);
      if (difference !== 0) return difference;
    }
    return firstLength - secondLength;
  }

  function hostPairs(items, acceptsPage, tagged = false) {
    const byRequestHost = new Map();
    for (const item of items) {
      const { source, text } = listEntry(item);
      for (const line of ruleLines(text)) {
        const tab = line.indexOf("\t");
        if (tab < 0) continue;
        const requestHost = trimDots(line.slice(0, tab).toLowerCase());
        const page = acceptsPage(line.slice(tab + 1).toLowerCase());
        if (!isHostRule(requestHost) || page === null) continue;
        if (!byRequestHost.has(requestHost)) byRequestHost.set(requestHost, []);
        byRequestHost.get(requestHost).push(tagged ? { page, source } : page);
      }
    }
    return byRequestHost;
  }

  function pageHostOrAny(value) {
    const host = trimDots(value);
    return host === "*" || isHostRule(host) ? host : null;
  }

  // CosmeticHostPattern.canonicalize in Kotlin: a host, or "label.label.*" for any public suffix.
  function pageHostPattern(value) {
    const candidate = value.trim().replace(/\.+$/, "");
    if (!candidate.endsWith(".*")) return isHostRule(trimDots(candidate)) ? trimDots(candidate) : null;
    const labels = candidate.slice(0, -2).split(".");
    return labels.length > 0 && labels.every((label) => /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/.test(label)) ?
      candidate : null;
  }

  function matchesHostOrSubdomain(host, ruleHost) {
    return host === ruleHost || host.endsWith(`.${ruleHost}`);
  }

  function isSameHostOrSubdomain(first, second) {
    return first === second || first.endsWith(`.${second}`) || second.endsWith(`.${first}`);
  }

  // Calls test(candidate) for the host and each parent domain, stopping at the first true.
  function anyParent(host, test) {
    let candidate = host;
    while (true) {
      if (test(candidate)) return true;
      const dot = candidate.indexOf(".");
      if (dot < 0) return false;
      candidate = candidate.slice(dot + 1);
    }
  }

  function firstParentMatch(host, match) {
    let candidate = host;
    while (true) {
      const matched = match(candidate);
      if (matched !== null && matched !== undefined) return matched;
      const dot = candidate.indexOf(".");
      if (dot < 0) return null;
      candidate = candidate.slice(dot + 1);
    }
  }

  function normalizeHost(host) {
    if (typeof host !== "string") return null;
    const normalized = trimDots(host.toLowerCase());
    return isHostRule(normalized) ? normalized : null;
  }

  function hostOfWebUrl(url) {
    try {
      const parsed = new URL(url);
      return WEB_SCHEMES.has(parsed.protocol) ? parsed.hostname : null;
    } catch (_) {
      return null;
    }
  }

  function hostOfUrl(url) {
    try {
      return new URL(url).hostname || null;
    } catch (_) {
      return null;
    }
  }

  function create({
    hostLists = [],
    indexedLists = [],
    blockedPairs = [],
    allowedPairs = [],
    familyPairs = [],
    hostPatternMatches = global.CandyPrivacyRules?.hostPatternMatches,
  } = {}) {
    const blockedHostSources = hostSourceMap(hostLists);
    const indexedEntries = indexedLists.map((item) => {
      const { source, text } = listEntry(item);
      return { source, index: sortedHostIndex(text) };
    });
    const blockedPageHosts = hostPairs(blockedPairs, pageHostOrAny, true);
    const allowedPageHosts = hostPairs(allowedPairs, pageHostOrAny);
    const familyPatterns = hostPairs(familyPairs, pageHostPattern);
    // Without the matcher the owner family exceptions would vanish silently and block Google's own
    // ad service on google.* pages; refuse instead (rules.js loads before this file).
    if (familyPatterns.size > 0 && typeof hostPatternMatches !== "function") {
      throw new Error("Family exceptions need CandyPrivacyRules.hostPatternMatches");
    }

    function matchListedHost(candidate) {
      if (blockedHostSources.has(candidate)) {
        return { blocked: true, source: blockedHostSources.get(candidate) };
      }
      for (const entry of indexedEntries) {
        if (entry.index.has(candidate)) {
          return { blocked: true, source: entry.source };
        }
      }
      return null;
    }

    // Strict site protection drops the lists' compatibility exceptions (allow pairs and owner
    // families); the current site itself still never blocks its own hosts.
    function decideHosts(requestHost, pageHost, { strict = false } = {}) {
      const request = normalizeHost(requestHost);
      if (request === null) return null;
      const page = normalizeHost(pageHost);
      // The current site keeps working even when a list names its own host.
      if (page !== null && isSameHostOrSubdomain(request, page)) return null;
      if (!strict && anyParent(request, (candidate) => (allowedPageHosts.get(candidate) || []).some((allowed) =>
        allowed === "*" || (page !== null && matchesHostOrSubdomain(page, allowed))))) return null;
      if (!strict && page !== null && anyParent(request, (candidate) =>
        (familyPatterns.get(candidate) || []).some((pattern) => hostPatternMatches(page, pattern)))) return null;
      if (page !== null) {
        const pairMatch = firstParentMatch(request, (candidate) => {
          const entries = blockedPageHosts.get(candidate);
          if (!entries) return null;
          for (const entry of entries) {
            if (matchesHostOrSubdomain(page, entry.page)) return entry;
          }
          return null;
        });
        if (pairMatch) return { blocked: true, source: pairMatch.source };
      }
      return firstParentMatch(request, matchListedHost);
    }

    function shouldBlockHosts(requestHost, pageHost, options) {
      return decideHosts(requestHost, pageHost, options) !== null;
    }

    return {
      indexedSizes: indexedEntries.map((entry) => entry.index.size),
      decideHosts,
      shouldBlockHosts,
      shouldBlock(requestUrl, pageUrl) {
        const requestHost = hostOfWebUrl(requestUrl);
        return requestHost !== null && shouldBlockHosts(requestHost, hostOfUrl(pageUrl));
      },
    };
  }

  global.CandyHostBlocker = { create, sortedHostIndex };
})(globalThis);
