package dev.sk2andy.materialbrowser.browser

internal object WebRtcBlockerScript {
    val installScript = """
        (() => {
          "use strict";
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
                  configurable: false,
                  enumerable: false,
                  get: () => blocked,
                  set: () => {},
                });
              } catch (_) {
                try { target[name] = blocked; } catch (_) {}
              }
            }
            // Prevent same-origin / about:blank / srcdoc iframes from exposing unpatched WebRTC APIs.
            try {
              const iframeProto = target.HTMLIFrameElement && target.HTMLIFrameElement.prototype;
              if (iframeProto) {
                const cwDesc = Object.getOwnPropertyDescriptor(iframeProto, "contentWindow");
                if (cwDesc && typeof cwDesc.get === "function" && cwDesc.configurable) {
                  Object.defineProperty(iframeProto, "contentWindow", {
                    configurable: false,
                    enumerable: cwDesc.enumerable,
                    get() {
                      const win = cwDesc.get.call(this);
                      try { if (win) blockOn(win); } catch (_) {}
                      return win;
                    },
                  });
                }
                const cdDesc = Object.getOwnPropertyDescriptor(iframeProto, "contentDocument");
                if (cdDesc && typeof cdDesc.get === "function" && cdDesc.configurable) {
                  Object.defineProperty(iframeProto, "contentDocument", {
                    configurable: false,
                    enumerable: cdDesc.enumerable,
                    get() {
                      const doc = cdDesc.get.call(this);
                      try { if (doc && doc.defaultView) blockOn(doc.defaultView); } catch (_) {}
                      return doc;
                    },
                  });
                }
              }
            } catch (_) {}
          };
          blockOn(globalThis);
        })();
    """.trimIndent()
}
