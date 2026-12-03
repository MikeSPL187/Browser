"use strict";

(function exposeCandyPrivacyRules(global) {
  const COMMON_SECOND_LEVEL = new Set([
    "ac", "co", "com", "edu", "firm", "gen", "go", "gov", "ind", "mil", "ne",
    "net", "nom", "or", "org",
  ]);
  const MULTI_LABEL_SUFFIXES = new Set([
    "ac.uk", "co.uk", "gov.uk", "ltd.uk", "me.uk", "net.uk", "org.uk", "plc.uk",
    "asn.au", "com.au", "conf.au", "csiro.au", "edu.au", "gov.au", "id.au", "net.au",
    "org.au", "oz.au", "ac.nz", "co.nz", "geek.nz", "gen.nz", "govt.nz", "health.nz",
    "iwi.nz", "maori.nz", "mil.nz", "net.nz", "org.nz", "parliament.nz", "school.nz",
    "com.ar", "edu.ar", "gob.ar", "gov.ar", "int.ar", "mil.ar", "net.ar", "org.ar",
    "com.br", "net.br", "org.br", "com.cn", "net.cn", "org.cn", "co.in", "firm.in",
    "gen.in", "ind.in", "net.in", "org.in", "co.jp", "ne.jp", "or.jp", "com.mx",
    "com.tr", "co.za", "appspot.com", "blogspot.com", "github.io", "netlify.app",
    "pages.dev", "vercel.app",
  ]);
  const HIGH_CONFIDENCE_SELECTORS = [
    ":is(img, iframe, embed)[src*=\"/ads_banner.\" i]",
    ":is(img, iframe, embed)[src*=\"_ads_banner.\" i]",
    "object[data*=\"/ads_banner.\" i]",
    "object[data*=\"_ads_banner.\" i]",
    "#ad_banner + #AlternateMessage",
  ];
  const SENSITIVE_HOSTS = ["accounts.google.*", "mail.google.*", "maps.google.*"];
  const SIMPLE_SELECTOR = /^([.#])([A-Za-z_][A-Za-z0-9_-]*)$/;
  const GENERIC_POLICY_CACHE_SIZE = 128;
  const REGISTRABLE_DOMAIN_CACHE_SIZE = 1024;
  const MAX_GENERIC_NAMES = 2048;
  const MAX_GENERIC_COMPLEX = 1024;
  // Shared by every cosmetic rule without host exclusions: one frozen array, not 40 000 empty ones.
  const NO_HOSTS = Object.freeze([]);
  const UTF8_DECODER = typeof TextDecoder === "function" ?
    new TextDecoder("utf-8", { fatal: true }) : null;
  const registrableDomainCache = new Map();

  function forEachLineAndComment(text, callback) {
    const length = text.length;
    let start = 0;
    while (start < length) {
      let end = text.indexOf("\n", start);
      if (end < 0) end = length;
      let lineStart = start;
      let lineEnd = end;
      while (lineStart < lineEnd && text.charCodeAt(lineStart) <= 32) lineStart++;
      while (lineEnd > lineStart && text.charCodeAt(lineEnd - 1) <= 32) lineEnd--;
      if (lineEnd > lineStart) {
        let line = text.slice(lineStart, lineEnd);
        if (line.charCodeAt(0) > 127 || line.charCodeAt(line.length - 1) > 127) {
          line = line.trim();
        }
        if (line) callback(line, line.charCodeAt(0) === 35);
      }
      start = end + 1;
    }
  }

  function forEachLine(text, callback) {
    forEachLineAndComment(text, (line, isComment) => {
      if (!isComment) callback(line);
    });
  }

  function decode(value) {
    if (!UTF8_DECODER) throw new Error("TextDecoder unavailable");
    const binary = atob(value.replace(/-/g, "+").replace(/_/g, "/"));
    const bytes = new Uint8Array(binary.length);
    for (let index = 0; index < binary.length; index++) {
      bytes[index] = binary.charCodeAt(index);
    }
    return UTF8_DECODER.decode(bytes);
  }

  function parseCountValue(line, prefix) {
    const count = Number(line.slice(prefix.length).trim());
    if (!Number.isSafeInteger(count) || count < 0) throw new Error(`Missing ${prefix}`);
    return count;
  }

  function hostMatches(host, expected) {
    return host === expected || host.endsWith(`.${expected}`);
  }

  function isRegistrySuffix(value) {
    const labels = value.split(".");
    if (MULTI_LABEL_SUFFIXES.has(value)) return true;
    if (labels.length === 1) return /^[a-z]{2,63}$/.test(value) || /^xn--[a-z0-9-]+$/.test(value);
    return labels.length === 2 && labels[1].length === 2 && COMMON_SECOND_LEVEL.has(labels[0]);
  }

  function hostPatternMatches(host, pattern) {
    if (pattern === "*") return true;
    if (!pattern.endsWith(".*")) return hostMatches(host, pattern);
    const prefix = pattern.slice(0, -1);
    const suffix = host.startsWith(prefix) ? host.slice(prefix.length) :
      host.includes(`.${prefix}`) ? host.slice(host.indexOf(`.${prefix}`) + prefix.length + 1) : "";
    return Boolean(suffix) && isRegistrySuffix(suffix);
  }

  // A list of domains, one per line (financial_sites.txt): whether a host is one of them or under one.
  function parseSiteList(text) {
    const sites = new Set();
    forEachLine(text, (line) => sites.add(line.toLowerCase()));
    return function listed(host) {
      if (typeof host !== "string" || !host) return false;
      for (let candidate = host; ; candidate = candidate.slice(candidate.indexOf(".") + 1)) {
        if (sites.has(candidate)) return true;
        if (!candidate.includes(".")) return false;
      }
    };
  }

  function isUsK12Suffix(labels) {
    return labels.length === 3 && labels[0] === "k12" && labels[1].length === 2 && labels[2] === "us";
  }

  const IPV4_HOST = /^\d+(?:\.\d+){3}$/;

  function registrableDomain(host) {
    if (typeof host !== "string" || !host) return null;
    const cached = registrableDomainCache.get(host);
    if (cached !== undefined) {
      registrableDomainCache.delete(host);
      registrableDomainCache.set(host, cached);
      return cached;
    }
    let result = null;
    if (!host.includes(":") && !IPV4_HOST.test(host)) {
      const labels = host.split(".");
      if (labels.length >= 2) {
        const lastTwo = labels.slice(-2).join(".");
        const suffixLength = labels.length >= 3 && isUsK12Suffix(labels.slice(-3)) ? 3 :
          MULTI_LABEL_SUFFIXES.has(lastTwo) ||
            (labels[labels.length - 1].length === 2 && COMMON_SECOND_LEVEL.has(labels[labels.length - 2])) ? 2 : 1;
        result = labels.length > suffixLength ? labels.slice(-(suffixLength + 1)).join(".") : null;
      }
    }
    if (host.length <= 256) {
      if (registrableDomainCache.size >= REGISTRABLE_DOMAIN_CACHE_SIZE) {
        registrableDomainCache.delete(registrableDomainCache.keys().next().value);
      }
      registrableDomainCache.set(host, result);
    }
    return result;
  }

  function urlPatternMatches(value, pattern) {
    const anchoredStart = pattern.startsWith("|");
    const anchoredEnd = pattern.endsWith("|") && pattern.length > 1;
    const body = pattern.replace(/^\|/, "").replace(/\|$/, "");
    if (!body) return false;
    const matchAt = (start) => {
      let valueIndex = start;
      let patternIndex = 0;
      let starPatternIndex = -1;
      let starValueIndex = -1;
      while (valueIndex < value.length) {
        if (patternIndex === body.length) return !anchoredEnd;
        if (body[patternIndex] === "*") {
          starPatternIndex = patternIndex++;
          starValueIndex = valueIndex;
        } else {
          const token = body[patternIndex];
          const character = value[valueIndex];
          const separator = token === "^" &&
            !/[\p{L}\p{N}]/u.test(character) && !["_", "-", ".", "%"].includes(character);
          if (separator || (token !== "^" && token.toLowerCase() === character.toLowerCase())) {
            patternIndex++;
            valueIndex++;
          } else if (starPatternIndex >= 0) {
            patternIndex = starPatternIndex + 1;
            valueIndex = ++starValueIndex;
          } else {
            return false;
          }
        }
      }
      while (body[patternIndex] === "*") patternIndex++;
      const matched = patternIndex === body.length ||
        (patternIndex === body.length - 1 && body[patternIndex] === "^");
      return matched && (!anchoredEnd || valueIndex === value.length);
    };
    if (anchoredStart) return matchAt(0);
    for (let start = 0; start <= value.length; start++) if (matchAt(start)) return true;
    return false;
  }

  function parseAdvanced(text) {
    if (!text.startsWith("candy-advanced-filter:2")) throw new Error("Invalid advanced header");
    let expectedCount = null;
    let sawHeader = false;
    let rowCount = 0;
    const rules = [];
    forEachLineAndComment(text, (line, isComment) => {
      if (isComment) {
        if (expectedCount === null && line.startsWith("# Rules:")) {
          expectedCount = parseCountValue(line, "# Rules:");
        }
        return;
      }
      if (!sawHeader) {
        sawHeader = true;
        return;
      }
      rowCount++;
      const fields = line.split("\t");
      if (fields.length !== 8) throw new Error("Invalid advanced rule");
      if (fields[1] !== "N") return;
      rules.push({
        action: fields[0], scope: fields[1], target: fields[2] === "*" ? null : fields[2],
        pattern: decode(fields[3]), pages: fields[4] === "-" ? [] : fields[4].split(","),
        excluded: fields[5] === "-" ? [] : fields[5].split(","), party: fields[6],
      });
    });
    if (expectedCount === null) throw new Error("Missing # Rules:");
    if (rowCount !== expectedCount) throw new Error("Advanced count mismatch");
    return rules;
  }

  // uAssets `$popup` rules marked "W": on these pages window.open opens nothing (System WebView's
  // CandyWindowOpenDefuserScript).
  function parseWindowOpenDefusers(text) {
    if (!text.startsWith("candy-advanced-filter:2")) throw new Error("Invalid advanced header");
    let sawHeader = false;
    const defusers = [];
    forEachLine(text, (line) => {
      if (!sawHeader) {
        sawHeader = true;
        return;
      }
      const fields = line.split("\t");
      if (fields.length === 8 && fields[0] === "B" && fields[1] === "P" && fields[7] === "W" && fields[4] !== "-") {
        defusers.push({
          pages: fields[4].split(","),
          excluded: fields[5] === "-" ? [] : fields[5].split(","),
        });
      }
    });
    return defusers;
  }

  function defusesWindowOpen(defusers, pageHost) {
    return Boolean(pageHost) && defusers.some((rule) =>
      rule.pages.some((pattern) => hostPatternMatches(pageHost, pattern)) &&
      !rule.excluded.some((pattern) => hostPatternMatches(pageHost, pattern)));
  }

  function advancedDecision(rules, rawUrl, pageHost, parsedUrl = null) {
    let targetHost;
    let pathnameSearch;
    const preParsed = parsedUrl || (rawUrl && typeof rawUrl === "object" ? rawUrl : null);
    if (preParsed && typeof preParsed.host === "string" && typeof preParsed.pathnameSearch === "string") {
      targetHost = preParsed.host.toLowerCase().replace(/\.$/, "");
      pathnameSearch = preParsed.pathnameSearch;
    } else {
      let target;
      try { target = new URL(rawUrl); } catch (_) { return null; }
      targetHost = target.hostname.toLowerCase().replace(/\.$/, "");
      pathnameSearch = target.pathname + target.search;
    }
    const targetParty = registrableDomain(targetHost) || targetHost;
    const pageParty = pageHost ? (registrableDomain(pageHost) || pageHost) : null;
    const thirdParty = pageHost ? targetParty !== pageParty : null;
    let blocked = false;
    for (const rule of rules) {
      if (rule.target && !hostPatternMatches(targetHost, rule.target)) continue;
      if (rule.pages.length && (!pageHost || !rule.pages.some((value) => hostPatternMatches(pageHost, value)))) continue;
      if (pageHost && rule.excluded.some((value) => hostPatternMatches(pageHost, value))) continue;
      if (rule.party !== "*" && thirdParty === null) continue;
      if (rule.party === "1" && thirdParty) continue;
      if (rule.party === "3" && !thirdParty) continue;
      if (!urlPatternMatches(pathnameSearch, rule.pattern)) continue;
      if (rule.action === "A") return "A";
      blocked = true;
    }
    return blocked ? "B" : null;
  }

  function parseCosmetic(text, expectedHeader) {
    if (!text.startsWith(expectedHeader)) throw new Error("Invalid cosmetic header");
    let expectedHide = null;
    let expectedAllow = null;
    let expectedDisabled = null;
    let sawHeader = false;
    let hideCount = 0;
    let allowCount = 0;
    let disabledCount = 0;
    const rules = [];
    forEachLineAndComment(text, (line, isComment) => {
      if (isComment) {
        if (expectedHide === null && line.startsWith("# Hide rules:")) {
          expectedHide = parseCountValue(line, "# Hide rules:");
        } else if (expectedAllow === null && line.startsWith("# Exception rules:")) {
          expectedAllow = parseCountValue(line, "# Exception rules:");
        } else if (expectedDisabled === null && line.startsWith("# Generic hide exceptions:")) {
          expectedDisabled = parseCountValue(line, "# Generic hide exceptions:");
        }
        return;
      }
      if (!sawHeader) {
        sawHeader = true;
        return;
      }
      const firstTab = line.indexOf("\t");
      const secondTab = firstTab < 0 ? -1 : line.indexOf("\t", firstTab + 1);
      const thirdTab = secondTab < 0 ? -1 : line.indexOf("\t", secondTab + 1);
      if (firstTab < 0 || secondTab < 0 || thirdTab < 0 || line.indexOf("\t", thirdTab + 1) >= 0) {
        throw new Error("Invalid cosmetic rule");
      }
      const action = line.slice(0, firstTab);
      const host = line.slice(firstTab + 1, secondTab);
      const excludedRaw = line.slice(secondTab + 1, thirdTab);
      const selectorRaw = line.slice(thirdTab + 1);
      if (action === "H") hideCount++;
      else if (action === "A") allowCount++;
      else if (action === "D") disabledCount++;
      rules.push({
        action,
        host,
        excluded: excludedRaw === "-" ? NO_HOSTS : excludedRaw.split(","),
        selector: selectorRaw === "-" ? "" : decode(selectorRaw),
      });
    });
    if (expectedHide === null) throw new Error("Missing # Hide rules:");
    if (expectedAllow === null) throw new Error("Missing # Exception rules:");
    if (expectedDisabled === null) throw new Error("Missing # Generic hide exceptions:");
    if (hideCount !== expectedHide || allowCount !== expectedAllow || disabledCount !== expectedDisabled) {
      throw new Error("Cosmetic count mismatch");
    }
    return rules;
  }

  function parseProcedural(text) {
    if (!text.startsWith("candy-procedural-cosmetic:1")) throw new Error("Invalid procedural header");
    let expectedCount = null;
    let sawHeader = false;
    const rules = [];
    forEachLineAndComment(text, (line, isComment) => {
      if (isComment) {
        if (expectedCount === null && line.startsWith("# Rules:")) {
          expectedCount = parseCountValue(line, "# Rules:");
        }
        return;
      }
      if (!sawHeader) {
        sawHeader = true;
        return;
      }
      const firstTab = line.indexOf("\t");
      const secondTab = firstTab < 0 ? -1 : line.indexOf("\t", firstTab + 1);
      const thirdTab = secondTab < 0 ? -1 : line.indexOf("\t", secondTab + 1);
      const fourthTab = thirdTab < 0 ? -1 : line.indexOf("\t", thirdTab + 1);
      if (firstTab < 0 || secondTab < 0 || thirdTab < 0 || fourthTab < 0 ||
          line.indexOf("\t", fourthTab + 1) >= 0) {
        throw new Error("Invalid procedural rule");
      }
      const textRaw = line.slice(thirdTab + 1, fourthTab);
      rules.push({
        action: line.slice(0, firstTab),
        host: line.slice(firstTab + 1, secondTab),
        selector: decode(line.slice(secondTab + 1, thirdTab)),
        text: textRaw === "-" ? "" : decode(textRaw),
        ignoreCase: line.slice(fourthTab + 1) === "i",
      });
    });
    if (expectedCount === null) throw new Error("Missing # Rules:");
    if (rules.length !== expectedCount) throw new Error("Procedural count mismatch");
    return rules;
  }

  function parseCandyDefaults(text) {
    if (!text.startsWith("candy-rules:1")) throw new Error("Invalid Candy defaults header");
    let sawHeader = false;
    const rules = [];
    forEachLine(text, (line) => {
      if (!sawHeader) {
        sawHeader = true;
        return;
      }
      const fields = line.split("\t");
      if (fields.length !== 9 || fields[0] !== "rule" || fields[1] !== "css") {
        throw new Error("Invalid Candy default rule");
      }
      rules.push({ host: fields[3], selector: decode(fields[4]), group: fields[7] });
    });
    return rules;
  }

  // Strings stored as one joined string and their offsets: no string object per entry. `find`
  // needs the values sorted (plain code-unit order, as Array.prototype.sort leaves them).
  function packedStrings(values) {
    const starts = new Uint32Array(values.length + 1);
    for (let index = 0; index < values.length; index++) starts[index + 1] = starts[index] + values[index].length;
    const text = values.join("");
    const compare = (value, index) => {
      const start = starts[index];
      const length = starts[index + 1] - start;
      const common = Math.min(value.length, length);
      for (let offset = 0; offset < common; offset++) {
        const difference = value.charCodeAt(offset) - text.charCodeAt(start + offset);
        if (difference !== 0) return difference;
      }
      return value.length - length;
    };
    const size = values.length;
    return {
      size,
      at: (index) => text.slice(starts[index], starts[index + 1]),
      find(value) {
        let low = 0;
        let high = size - 1;
        while (low <= high) {
          const middle = (low + high) >>> 1;
          const comparison = compare(value, middle);
          if (comparison < 0) high = middle - 1;
          else if (comparison > 0) low = middle + 1;
          else return middle;
        }
        return -1;
      },
    };
  }

  // Plain scoped hide rules (no exclusions; 23 000 of the 25 000 scoped ones) as sorted hosts,
  // each with a range of ids into one table of distinct selectors.
  function packPlainRules(selectorsByHost) {
    const hosts = Array.from(selectorsByHost.keys()).sort();
    const hostStarts = new Uint32Array(hosts.length + 1);
    const selectorIds = new Map();
    const selectors = [];
    const ids = [];
    hosts.forEach((host, index) => {
      for (const selector of selectorsByHost.get(host)) {
        let id = selectorIds.get(selector);
        if (id === undefined) {
          id = selectors.length;
          selectorIds.set(selector, id);
          selectors.push(selector);
        }
        ids.push(id);
      }
      hostStarts[index + 1] = ids.length;
    });
    return { hosts: packedStrings(hosts), hostStarts, ids: Uint32Array.from(ids), selectors: packedStrings(selectors) };
  }

  // Scoped cosmetic rules bucketed by host, so a frame looks at its own hosts' rules instead of
  // all 40 000. Generic rules (host "*") stay out of the buckets: plain `.class` and `#id` ones go
  // to sets a page looks up with the names it actually uses, the rest to a short list.
  // The index lives as long as the extension does, so plain hide rules are packed (packPlainRules)
  // and their rule objects rebuilt only for the hosts a frame asks about.
  function indexCosmetics(cosmeticRules) {
    const byHost = new Map();
    const plainByHost = new Map();
    const everyHost = [];
    const generic = { classes: new Set(), ids: new Set(), complex: [], complexSet: new Set(), conditional: new Map() };
    const unconditional = new Set();
    for (const rule of cosmeticRules) {
      if (rule.host === "*") {
        if (rule.action === "A") everyHost.push(rule);
        if (rule.action === "H") addGeneric(generic, unconditional, rule);
      } else if (rule.host.endsWith(".*")) {
        everyHost.push(rule);
      } else {
        const buckets = rule.action === "H" && !rule.excluded.length ? plainByHost : byHost;
        if (!buckets.has(rule.host)) buckets.set(rule.host, []);
        buckets.get(rule.host).push(rule.action === "H" && !rule.excluded.length ? rule.selector : rule);
      }
    }
    // A selector with a copy that excludes no host is never dropped by the copies that do.
    for (const selector of unconditional) generic.conditional.delete(selector);
    const plain = packPlainRules(plainByHost);
    const candidates = (host) => {
      const found = everyHost.slice();
      let candidate = host;
      while (true) {
        const bucket = byHost.get(candidate);
        if (bucket) found.push(...bucket);
        const hostIndex = plain.hosts.find(candidate);
        for (let index = hostIndex < 0 ? 0 : plain.hostStarts[hostIndex];
          hostIndex >= 0 && index < plain.hostStarts[hostIndex + 1]; index++) {
          found.push({ action: "H", host: candidate, excluded: NO_HOSTS, selector: plain.selectors.at(plain.ids[index]) });
        }
        const dot = candidate.indexOf(".");
        if (dot < 0) return found;
        candidate = candidate.slice(dot + 1);
      }
    };
    const policies = new Map();
    return {
      size: cosmeticRules.length,
      candidates,
      generic,
      // null when generic hiding is off on this host, else the generic selectors it must keep.
      genericPolicy(host) {
        if (policies.has(host)) return policies.get(host);
        const policy = resolveGenericPolicy(generic, candidates(host), host);
        if (policies.size >= GENERIC_POLICY_CACHE_SIZE) policies.delete(policies.keys().next().value);
        policies.set(host, policy);
        return policy;
      },
    };
  }

  function addGeneric(generic, unconditional, rule) {
    const simple = SIMPLE_SELECTOR.exec(rule.selector);
    if (simple) {
      (simple[1] === "." ? generic.classes : generic.ids).add(simple[2]);
    } else if (!generic.complexSet.has(rule.selector)) {
      generic.complexSet.add(rule.selector);
      generic.complex.push(rule.selector);
    }
    if (!rule.excluded.length) {
      unconditional.add(rule.selector);
    } else {
      if (!generic.conditional.has(rule.selector)) generic.conditional.set(rule.selector, []);
      generic.conditional.get(rule.selector).push(rule.excluded);
    }
  }

  function isGenericSelector(generic, selector) {
    const simple = SIMPLE_SELECTOR.exec(selector);
    if (!simple) return generic.complexSet.has(selector);
    return (simple[1] === "." ? generic.classes : generic.ids).has(simple[2]);
  }

  function resolveGenericPolicy(generic, rules, host) {
    if (SENSITIVE_HOSTS.some((pattern) => hostPatternMatches(host, pattern))) return null;
    const disabled = rules.some((rule) => rule.action === "D" && hostPatternMatches(host, rule.host) &&
      !rule.excluded.some((pattern) => hostPatternMatches(host, pattern)));
    if (disabled) return null;
    const denied = new Set();
    for (const rule of rules) {
      if (rule.action === "A" && isGenericSelector(generic, rule.selector) &&
          (rule.host === "*" || hostPatternMatches(host, rule.host))) {
        denied.add(rule.selector);
      }
    }
    // A selector some copies exclude on a host is kept there only when no copy applies to it.
    for (const [selector, exclusions] of generic.conditional) {
      if (exclusions.every((excluded) => excluded.some((pattern) => hostPatternMatches(host, pattern)))) {
        denied.add(selector);
      }
    }
    return { denied };
  }

  // The generic `.class` / `#id` selectors a frame's names hit, minus the ones its host keeps.
  function genericSelectors(cosmetics, host, names) {
    const policy = cosmetics.genericPolicy(host);
    if (!policy) return [];
    const found = [];
    const add = (prefix, set, values) => {
      for (const value of values.slice(0, MAX_GENERIC_NAMES)) {
        if (typeof value !== "string" || !set.has(value)) continue;
        const selector = prefix + value;
        if (!policy.denied.has(selector)) found.push(selector);
      }
    };
    add(".", cosmetics.generic.classes, Array.isArray(names.classes) ? names.classes : []);
    add("#", cosmetics.generic.ids, Array.isArray(names.ids) ? names.ids : []);
    return found;
  }

  function scopedSelectors(cosmetics, host) {
    if (SENSITIVE_HOSTS.some((pattern) => hostPatternMatches(host, pattern))) return [];
    const cosmeticRules = Array.isArray(cosmetics) ? cosmetics : cosmetics.candidates(host);
    const allowed = new Set(cosmeticRules.filter((rule) =>
      rule.action === "A" && (rule.host === "*" || hostPatternMatches(host, rule.host)),
    ).map((rule) => rule.selector));
    return cosmeticRules.filter((rule) =>
      rule.action === "H" && rule.host !== "*" && hostPatternMatches(host, rule.host) &&
      !rule.excluded.some((pattern) => hostPatternMatches(host, pattern)) && !allowed.has(rule.selector),
    ).map((rule) => rule.selector);
  }

  function cosmeticPayload(staticRules, policy, frameHost) {
    if (!frameHost || policy.pausedHosts.some((host) => hostMatches(policy.pageHost || frameHost, host))) {
      return { selectors: [], procedural: [] };
    }
    const selectors = [];
    // `listsExempt` (a bank or payment frame) keeps the bundled lists out, never the person's rules.
    const bundled = Boolean(policy.blockAds) && policy.listsExempt !== true;
    if (bundled) {
      selectors.push(...HIGH_CONFIDENCE_SELECTORS);
      selectors.push(...scopedSelectors(staticRules.cosmetics, frameHost));
      selectors.push(...staticRules.candyDefaults.filter((rule) =>
        rule.group === "Built-in ads" && hostPatternMatches(frameHost, rule.host),
      ).map((rule) => rule.selector));
    }
    if (policy.blockAds) {
      selectors.push(...policy.cosmetics.filter((rule) =>
        hostMatches(frameHost, rule.h),
      ).map((rule) => rule.s));
    }
    if (policy.hideConsent && !policy.cookieBannerRemovalDisabled) {
      selectors.push(...staticRules.candyDefaults.filter((rule) =>
        rule.group === "Built-in cookies" && hostPatternMatches(frameHost, rule.host),
      ).map((rule) => rule.selector));
    }
    const unique = [...new Set(selectors)].slice(0, 4096);
    const procedural = bundled ? staticRules.procedural.filter((rule) =>
      hostPatternMatches(frameHost, rule.host),
    ).slice(0, 64) : [];
    // `generic` asks the frame to report its class and id names; the complex generic selectors
    // (attribute and descendant ones, a few hundred) come with the payload.
    const genericPolicy = bundled && !Array.isArray(staticRules.cosmetics) &&
      staticRules.cosmetics.genericPolicy ? staticRules.cosmetics.genericPolicy(frameHost) : null;
    const genericSelectorList = genericPolicy ? staticRules.cosmetics.generic.complex.filter((selector) =>
      !genericPolicy.denied.has(selector),
    ).slice(0, MAX_GENERIC_COMPLEX) : [];
    return { selectors: unique, procedural, generic: genericPolicy !== null, genericSelectors: genericSelectorList };
  }

  global.CandyPrivacyRules = {
    advancedDecision,
    cosmeticPayload,
    defusesWindowOpen,
    genericSelectors,
    hostMatches,
    hostPatternMatches,
    indexCosmetics,
    parseAdvanced,
    parseCandyDefaults,
    parseCosmetic,
    parseProcedural,
    parseSiteList,
    parseWindowOpenDefusers,
    registrableDomain,
    urlPatternMatches,
  };
})(globalThis);
