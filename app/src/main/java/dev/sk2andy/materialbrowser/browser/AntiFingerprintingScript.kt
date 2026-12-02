package dev.sk2andy.materialbrowser.browser

internal object AntiFingerprintingScript {
    private val validSeed = Regex("[A-Za-z0-9_-]{16,64}")

    fun create(sessionSeed: String): String {
        require(validSeed.matches(sessionSeed)) { "Invalid anti-fingerprinting seed" }
        return """
            (() => {
              "use strict";
              let siteSeed = 2166136261;
              const seedInput = "$sessionSeed|" + (globalThis.location?.hostname || "opaque");
              for (let index = 0; index < seedInput.length; index += 1) {
                siteSeed ^= seedInput.charCodeAt(index);
                siteSeed = Math.imul(siteSeed, 16777619);
              }
              const nextNoise = (value) => {
                value ^= value << 13;
                value ^= value >>> 17;
                value ^= value << 5;
                return value >>> 0;
              };
              const perturbPixels = (pixels) => {
                if (!pixels || typeof pixels.length !== "number") return pixels;
                let noise = siteSeed;
                for (let index = 0; index + 3 < pixels.length; index += 4) {
                  if (pixels[index + 3] === 0) continue;
                  noise = nextNoise(noise + index);
                  pixels[index + (noise % 3)] ^= 1;
                }
                return pixels;
              };
              const perturbedAudioBuffers = new WeakMap();
              const patched = new WeakSet();

              const bucket = (value) => Math.max(100, Math.round(Number(value || 0) / 100) * 100);
              const screenWidth = bucket(globalThis.screen?.width);
              const screenHeight = bucket(globalThis.screen?.height);

              const applyTo = (target) => {
                if (!target || (typeof target !== "object" && typeof target !== "function")) return;
                if (patched.has(target)) return;
                patched.add(target);

                const defineGetter = (owner, name, getter) => {
                  if (!owner) return;
                  try {
                    const descriptor = Object.getOwnPropertyDescriptor(owner, name);
                    if (descriptor && !descriptor.configurable) return;
                    Object.defineProperty(owner, name, {
                      configurable: true,
                      enumerable: descriptor?.enumerable ?? true,
                      get: getter,
                    });
                  } catch (_) {}
                };
                const fixedGetter = (value) => () => value;

                defineGetter(target.Navigator?.prototype, "hardwareConcurrency", fixedGetter(4));
                defineGetter(target.Navigator?.prototype, "deviceMemory", fixedGetter(4));
                defineGetter(target.Navigator?.prototype, "maxTouchPoints", fixedGetter(5));

                defineGetter(target.Screen?.prototype, "width", fixedGetter(screenWidth));
                defineGetter(target.Screen?.prototype, "height", fixedGetter(screenHeight));
                defineGetter(target.Screen?.prototype, "availWidth", fixedGetter(screenWidth));
                defineGetter(target.Screen?.prototype, "availHeight", fixedGetter(screenHeight));
                defineGetter(target.Screen?.prototype, "colorDepth", fixedGetter(24));
                defineGetter(target.Screen?.prototype, "pixelDepth", fixedGetter(24));

                const uaDataPrototype = target.NavigatorUAData?.prototype;
                const originalHighEntropyValues = uaDataPrototype?.getHighEntropyValues;
                if (originalHighEntropyValues) {
                  try {
                    Object.defineProperty(uaDataPrototype, "getHighEntropyValues", {
                      configurable: true,
                      value: async function(hints) {
                        const values = await originalHighEntropyValues.call(this, hints);
                        const reduced = { ...values };
                        for (const name of ["architecture", "bitness", "model", "platformVersion", "wow64"]) {
                          if (Object.prototype.hasOwnProperty.call(reduced, name)) {
                            reduced[name] = name === "wow64" ? false : "";
                          }
                        }
                        return reduced;
                      },
                      writable: true,
                    });
                  } catch (_) {}
                }

                const canvas2d = target.CanvasRenderingContext2D?.prototype;
                const originalGetImageData = canvas2d?.getImageData;
                const originalPutImageData = canvas2d?.putImageData;
                if (originalGetImageData) {
                  try {
                    Object.defineProperty(canvas2d, "getImageData", {
                      configurable: true,
                      value: function(...args) {
                        const image = originalGetImageData.apply(this, args);
                        perturbPixels(image.data);
                        return image;
                      },
                      writable: true,
                    });
                  } catch (_) {}
                }

                const canvas = target.HTMLCanvasElement?.prototype;
                const originalToDataUrl = canvas?.toDataURL;
                const originalToBlob = canvas?.toBlob;
                const protectedCanvas = (source) => {
                  if (
                    !source?.width ||
                    !source?.height ||
                    source.width * source.height > 4 * 1024 * 1024
                  ) return source;
                  try {
                    const doc = source?.ownerDocument || target.document || document;
                    const copy = doc.createElement("canvas");
                    copy.width = source.width;
                    copy.height = source.height;
                    const context = copy.getContext("2d");
                    if (!context) return source;
                    context.drawImage(source, 0, 0);
                    const image = originalGetImageData.call(context, 0, 0, copy.width, copy.height);
                    perturbPixels(image.data);
                    originalPutImageData.call(context, image, 0, 0);
                    return copy;
                  } catch (_) {
                    return source;
                  }
                };
                if (originalToDataUrl && originalGetImageData && originalPutImageData) {
                  try {
                    Object.defineProperty(canvas, "toDataURL", {
                      configurable: true,
                      value: function(...args) {
                        return originalToDataUrl.apply(protectedCanvas(this), args);
                      },
                      writable: true,
                    });
                  } catch (_) {}
                }
                if (originalToBlob && originalGetImageData && originalPutImageData) {
                  try {
                    Object.defineProperty(canvas, "toBlob", {
                      configurable: true,
                      value: function(callback, ...args) {
                        return originalToBlob.call(protectedCanvas(this), callback, ...args);
                      },
                      writable: true,
                    });
                  } catch (_) {}
                }

                const offscreen2d = target.OffscreenCanvasRenderingContext2D?.prototype;
                const originalOffscreenGetImageData = offscreen2d?.getImageData;
                const originalOffscreenPutImageData = offscreen2d?.putImageData;
                if (originalOffscreenGetImageData) {
                  try {
                    Object.defineProperty(offscreen2d, "getImageData", {
                      configurable: true,
                      value: function(...args) {
                        const image = originalOffscreenGetImageData.apply(this, args);
                        perturbPixels(image.data);
                        return image;
                      },
                      writable: true,
                    });
                  } catch (_) {}
                }

                const offscreenCanvas = target.OffscreenCanvas?.prototype;
                const originalConvertToBlob = offscreenCanvas?.convertToBlob;
                const protectedOffscreenCanvas = (source) => {
                  if (
                    !source?.width ||
                    !source?.height ||
                    source.width * source.height > 4 * 1024 * 1024 ||
                    typeof target.OffscreenCanvas !== "function"
                  ) return source;
                  try {
                    const copy = new target.OffscreenCanvas(source.width, source.height);
                    const context = copy.getContext("2d");
                    if (!context) return source;
                    context.drawImage(source, 0, 0);
                    const image = originalOffscreenGetImageData.call(context, 0, 0, copy.width, copy.height);
                    perturbPixels(image.data);
                    originalOffscreenPutImageData.call(context, image, 0, 0);
                    return copy;
                  } catch (_) {
                    return source;
                  }
                };
                if (originalConvertToBlob && originalOffscreenGetImageData && originalOffscreenPutImageData) {
                  try {
                    Object.defineProperty(offscreenCanvas, "convertToBlob", {
                      configurable: true,
                      value: function(...args) {
                        return originalConvertToBlob.apply(protectedOffscreenCanvas(this), args);
                      },
                      writable: true,
                    });
                  } catch (_) {}
                }

                const protectWebGl = (prototype) => {
                  const originalGetParameter = prototype?.getParameter;
                  if (!originalGetParameter) return;
                  try {
                    Object.defineProperty(prototype, "getParameter", {
                      configurable: true,
                      value: function(parameter) {
                        if (parameter === 37445) return "Google Inc. (Google)";
                        if (parameter === 37446) return "ANGLE (Google, Vulkan)";
                        return originalGetParameter.call(this, parameter);
                      },
                      writable: true,
                    });
                  } catch (_) {}
                };
                protectWebGl(target.WebGLRenderingContext?.prototype);
                protectWebGl(target.WebGL2RenderingContext?.prototype);

                const audioBufferProto = target.AudioBuffer?.prototype;
                const originalGetChannelData = audioBufferProto?.getChannelData;
                if (originalGetChannelData) {
                  try {
                    Object.defineProperty(audioBufferProto, "getChannelData", {
                      configurable: true,
                      writable: true,
                      value: function(channel) {
                        const data = originalGetChannelData.apply(this, arguments);
                        if (!data || typeof data.length !== "number") return data;
                        const channelIndex = Number(channel) | 0;
                        let channels = perturbedAudioBuffers.get(this);
                        if (!channels) {
                          channels = new Set();
                          perturbedAudioBuffers.set(this, channels);
                        }
                        if (channels.has(channelIndex)) return data;
                        channels.add(channelIndex);
                        const length = data.length;
                        const stride = length > 262144 ? Math.ceil(length / 262144) : 1;
                        let noise = (siteSeed ^ Math.imul(channelIndex + 1, 2654435761)) >>> 0;
                        for (let index = 0; index < length; index += stride) {
                          const sample = data[index];
                          if (sample === 0 || !Number.isFinite(sample)) continue;
                          noise = nextNoise(noise + index);
                          const sign = (noise & 1) ? 1 : -1;
                          const magnitude = ((noise >>> 1) % 999 + 1) * 1e-9;
                          const next = sample + sign * magnitude;
                          data[index] = next > 1 ? 1 : next < -1 ? -1 : next;
                        }
                        return data;
                      },
                    });
                  } catch (_) {}
                }

                // Prevent same-origin / about:blank / srcdoc iframes from exposing unpatched surfaces.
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
                          try { if (win) applyTo(win); } catch (_) {}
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
                          try { if (doc && doc.defaultView) applyTo(doc.defaultView); } catch (_) {}
                          return doc;
                        },
                      });
                    }
                  }
                } catch (_) {}
              };

              applyTo(globalThis);
            })();
        """.trimIndent()
    }
}
