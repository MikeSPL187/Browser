package dev.sk2andy.materialbrowser.browser

import java.util.Locale
import org.json.JSONArray

internal object WebRtcBlockerScript {
    fun create(
        compatibilityMode: Boolean = false,
        exemptHosts: Set<String> = emptySet(),
    ): String {
        val normalizedExempt = JSONArray(
            exemptHosts.mapNotNull { host ->
                host.trim().trimEnd('.').lowercase(Locale.ROOT).takeIf(String::isNotEmpty)
            }.distinct(),
        ).toString()
        val domPrototypeHooks = if (compatibilityMode) {
            ""
        } else {
            """
            patchDomInsertion(target.Node && target.Node.prototype, [
              "appendChild",
              "insertBefore",
              "replaceChild",
            ]);
            patchDomInsertion(target.Element && target.Element.prototype, [
              "append",
              "prepend",
              "after",
              "before",
              "replaceWith",
              "replaceChildren",
              "insertAdjacentElement",
              "insertAdjacentHTML",
              "setHTMLUnsafe",
            ]);
            patchDomInsertion(target.DocumentFragment && target.DocumentFragment.prototype, [
              "append",
              "prepend",
              "replaceChildren",
            ]);
            patchDomInsertion(target.Range && target.Range.prototype, [
              "insertNode",
              "surroundContents",
            ]);
            patchDomInsertion(target.ShadowRoot && target.ShadowRoot.prototype, [
              "setHTMLUnsafe",
            ]);
            patchDomInsertion(target.Document && target.Document.prototype, [
              "write",
              "writeln",
            ]);
            patchHtmlSetter(target.Element && target.Element.prototype, "innerHTML");
            patchHtmlSetter(target.Element && target.Element.prototype, "outerHTML");
            patchHtmlSetter(target.ShadowRoot && target.ShadowRoot.prototype, "innerHTML");
            """.trimIndent()
        }
        return """
        (() => {
          "use strict";
          const exemptHosts = $normalizedExempt;
          const currentHost = String(globalThis.location?.hostname || "").toLowerCase().replace(/\.$/, "");
          const isExempt = currentHost && (
            exemptHosts.some((host) => currentHost === host || currentHost.endsWith("." + host)) ||
            (exemptHosts.includes("accounts.google.com") && /^accounts\.google\.[a-z]{2,6}(\.[a-z]{2})?$/.test(currentHost))
          );
          if (isExempt) {
            return;
          }
          const blockedNames = [
            "RTCPeerConnection",
            "webkitRTCPeerConnection",
            "mozRTCPeerConnection",
            "RTCDataChannel",
            "RTCSessionDescription",
            "webkitRTCSessionDescription",
            "mozRTCSessionDescription",
            "RTCIceCandidate",
            "webkitRTCIceCandidate",
            "mozRTCIceCandidate",
          ];
          const patched = new WeakSet();
          const blockOn = (target) => {
            if (!target || (typeof target !== "object" && typeof target !== "function")) return;
            if (patched.has(target)) return;
            patched.add(target);
            const makeBlocked = (name) => function () {
              const ErrorCtor = target.DOMException || globalThis.DOMException || Error;
              throw new ErrorCtor("WebRTC is disabled by Vola.", "NotAllowedError");
            };
            for (const name of blockedNames) {
              const blocked = makeBlocked(name);
              try {
                Object.defineProperty(target, name, {
                  configurable: true,
                  enumerable: false,
                  get: () => blocked,
                  set: () => {},
                });
              } catch (_) {
                try { target[name] = blocked; } catch (_) {}
              }
            }
            const blockChildFrames = (win) => {
              try {
                const frames = win && win.frames;
                const length = frames ? frames.length : 0;
                for (let index = 0; index < length; index += 1) {
                  try {
                    const child = frames[index];
                    if (child) blockOn(child);
                  } catch (_) {}
                }
              } catch (_) {}
            };
            const patchFrameContainer = (proto) => {
              if (!proto) return;
              try {
                const cwDesc = Object.getOwnPropertyDescriptor(proto, "contentWindow");
                if (cwDesc && typeof cwDesc.get === "function" && cwDesc.configurable) {
                  Object.defineProperty(proto, "contentWindow", {
                    configurable: true,
                    enumerable: cwDesc.enumerable,
                    get() {
                      const win = cwDesc.get.call(this);
                      try { if (win) blockOn(win); } catch (_) {}
                      return win;
                    },
                  });
                }
                const cdDesc = Object.getOwnPropertyDescriptor(proto, "contentDocument");
                if (cdDesc && typeof cdDesc.get === "function" && cdDesc.configurable) {
                  Object.defineProperty(proto, "contentDocument", {
                    configurable: true,
                    enumerable: cdDesc.enumerable,
                    get() {
                      const doc = cdDesc.get.call(this);
                      try { if (doc && doc.defaultView) blockOn(doc.defaultView); } catch (_) {}
                      return doc;
                    },
                  });
                }
              } catch (_) {}
            };
            const patchDomInsertion = (proto, methodNames) => {
              if (!proto) return;
              for (const methodName of methodNames) {
                try {
                  const desc = Object.getOwnPropertyDescriptor(proto, methodName);
                  const original = desc ? desc.value : proto[methodName];
                  if (typeof original !== "function") continue;
                  if (desc && !desc.configurable) continue;
                  Object.defineProperty(proto, methodName, {
                    configurable: true,
                    enumerable: desc ? desc.enumerable : false,
                    writable: true,
                    value: function (...args) {
                      const result = original.apply(this, args);
                      blockChildFrames(target);
                      return result;
                    },
                  });
                } catch (_) {}
              }
            };
            const patchHtmlSetter = (proto, propName) => {
              if (!proto) return;
              try {
                const desc = Object.getOwnPropertyDescriptor(proto, propName);
                if (!desc || typeof desc.set !== "function" || !desc.configurable) return;
                Object.defineProperty(proto, propName, {
                  configurable: true,
                  enumerable: desc.enumerable,
                  get: desc.get,
                  set(value) {
                    desc.set.call(this, value);
                    blockChildFrames(target);
                  },
                });
              } catch (_) {}
            };
            // Prevent same-origin / about:blank / srcdoc iframes, frames, objects, indexed frames,
            // and window.open() popups from exposing unpatched WebRTC APIs.
            patchFrameContainer(target.HTMLIFrameElement && target.HTMLIFrameElement.prototype);
            patchFrameContainer(target.HTMLFrameElement && target.HTMLFrameElement.prototype);
            patchFrameContainer(target.HTMLObjectElement && target.HTMLObjectElement.prototype);
            $domPrototypeHooks
            try {
              const openDesc = Object.getOwnPropertyDescriptor(target, "open");
              const originalOpen = target.open;
              if (typeof originalOpen === "function" && (!openDesc || openDesc.configurable)) {
                const wrappedOpen = function (...args) {
                  const popup = originalOpen.apply(this, args);
                  try { if (popup) blockOn(popup); } catch (_) {}
                  return popup;
                };
                try {
                  Object.defineProperty(target, "open", {
                    configurable: true,
                    enumerable: openDesc ? openDesc.enumerable : true,
                    writable: true,
                    value: wrappedOpen,
                  });
                } catch (_) {
                  try { target.open = wrappedOpen; } catch (_) {}
                }
              }
            } catch (_) {}
            try {
              const doc = target.document;
              if (doc && typeof doc.addEventListener === "function") {
                if (doc.readyState === "loading") {
                  doc.addEventListener(
                    "DOMContentLoaded",
                    () => { blockChildFrames(target); },
                    { once: true, capture: true },
                  );
                } else {
                  blockChildFrames(target);
                }
              }
            } catch (_) {}
            blockChildFrames(target);
          };
          blockOn(globalThis);
        })();
    """.trimIndent()
    }

    val installScript: String = create()
}
