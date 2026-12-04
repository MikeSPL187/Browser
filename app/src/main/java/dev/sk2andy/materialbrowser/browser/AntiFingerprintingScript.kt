package dev.sk2andy.materialbrowser.browser

import java.util.Locale
import org.json.JSONArray

internal object AntiFingerprintingScript {
    private val validSeed = Regex("[A-Za-z0-9_-]{16,64}")

    fun create(
        sessionSeed: String,
        exemptHosts: Set<String> = emptySet(),
    ): String {
        require(validSeed.matches(sessionSeed)) { "Invalid anti-fingerprinting seed" }
        val normalizedExempt = JSONArray(
            exemptHosts.mapNotNull { host ->
                host.trim().trimEnd('.').lowercase(Locale.ROOT).takeIf(String::isNotEmpty)
            }.distinct(),
        ).toString()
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
                  const channel = index + (noise % 3);
                  const current = pixels[channel];
                  const delta = current >= 255 ? -1 : current <= 0 ? 1 : ((noise & 8) ? 1 : -1);
                  const next = current + delta;
                  pixels[channel] = next > 255 ? 255 : next < 0 ? 0 : next;
                }
                return pixels;
              };
              const reduceVersion = (value) => {
                if (typeof value !== "string") return "";
                const match = value.match(/^(\d+)/);
                return match ? match[1] + ".0.0.0" : "";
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
                const defineMethod = (owner, name, fn) => {
                  if (!owner) return;
                  try {
                    const descriptor = Object.getOwnPropertyDescriptor(owner, name);
                    if (descriptor && !descriptor.configurable) return;
                    Object.defineProperty(owner, name, {
                      configurable: true,
                      enumerable: descriptor?.enumerable ?? false,
                      writable: true,
                      value: fn,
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
                  defineMethod(uaDataPrototype, "getHighEntropyValues", async function(hints) {
                    const values = await originalHighEntropyValues.call(this, hints);
                    const reduced = { ...values };
                    for (const name of ["architecture", "bitness", "model", "platformVersion", "wow64"]) {
                      if (Object.prototype.hasOwnProperty.call(reduced, name)) {
                        reduced[name] = name === "wow64" ? false : "";
                      }
                    }
                    if (Object.prototype.hasOwnProperty.call(reduced, "uaFullVersion")) {
                      reduced.uaFullVersion = reduceVersion(reduced.uaFullVersion);
                    }
                    if (
                      Object.prototype.hasOwnProperty.call(reduced, "fullVersionList") &&
                      Array.isArray(reduced.fullVersionList)
                    ) {
                      reduced.fullVersionList = reduced.fullVersionList.map((entry) =>
                        entry && typeof entry === "object"
                          ? { ...entry, version: reduceVersion(entry.version) }
                          : entry
                      );
                    }
                    if (Object.prototype.hasOwnProperty.call(reduced, "formFactors")) {
                      reduced.formFactors = [];
                    }
                    return reduced;
                  });
                }

                const canvas2d = target.CanvasRenderingContext2D?.prototype;
                const originalGetImageData = canvas2d?.getImageData;
                const originalPutImageData = canvas2d?.putImageData;
                if (originalGetImageData) {
                  defineMethod(canvas2d, "getImageData", function(...args) {
                    const image = originalGetImageData.apply(this, args);
                    perturbPixels(image.data);
                    return image;
                  });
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
                  defineMethod(canvas, "toDataURL", function(...args) {
                    return originalToDataUrl.apply(protectedCanvas(this), args);
                  });
                }
                if (originalToBlob && originalGetImageData && originalPutImageData) {
                  defineMethod(canvas, "toBlob", function(callback, ...args) {
                    return originalToBlob.call(protectedCanvas(this), callback, ...args);
                  });
                }

                const offscreen2d = target.OffscreenCanvasRenderingContext2D?.prototype;
                const originalOffscreenGetImageData = offscreen2d?.getImageData;
                const originalOffscreenPutImageData = offscreen2d?.putImageData;
                if (originalOffscreenGetImageData) {
                  defineMethod(offscreen2d, "getImageData", function(...args) {
                    const image = originalOffscreenGetImageData.apply(this, args);
                    perturbPixels(image.data);
                    return image;
                  });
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
                  defineMethod(offscreenCanvas, "convertToBlob", function(...args) {
                    return originalConvertToBlob.apply(protectedOffscreenCanvas(this), args);
                  });
                }

                const protectWebGl = (prototype) => {
                  if (!prototype) return;
                  const originalGetParameter = prototype.getParameter;
                  if (originalGetParameter) {
                    defineMethod(prototype, "getParameter", function(parameter) {
                      if (parameter === 37445) return "Google Inc. (Google)";
                      if (parameter === 37446) return "ANGLE (Google, Vulkan)";
                      return originalGetParameter.call(this, parameter);
                    });
                  }
                  const originalReadPixels = prototype.readPixels;
                  if (originalReadPixels) {
                    defineMethod(prototype, "readPixels", function(...args) {
                      const result = originalReadPixels.apply(this, args);
                      const pixels = args[6];
                      const tag = pixels ? Object.prototype.toString.call(pixels) : "";
                      const isByteBuffer =
                        (tag === "[object Uint8Array]" || tag === "[object Uint8ClampedArray]") &&
                        typeof pixels.subarray === "function";
                      if (isByteBuffer) {
                        const dstOffset = args.length >= 8 && typeof args[7] === "number" && args[7] > 0
                          ? (args[7] | 0)
                          : 0;
                        if (dstOffset >= 0 && dstOffset < pixels.length) {
                          const width = typeof args[2] === "number" && Number.isFinite(args[2]) && args[2] > 0
                            ? Math.floor(args[2])
                            : 0;
                          const height = typeof args[3] === "number" && Number.isFinite(args[3]) && args[3] > 0
                            ? Math.floor(args[3])
                            : 0;
                          const remaining = pixels.length - dstOffset;
                          const expectedBytes = width > 0 && height > 0 ? width * height * 4 : remaining;
                          const sliceLength = Math.min(remaining, expectedBytes);
                          if (sliceLength > 0) {
                            perturbPixels(pixels.subarray(dstOffset, dstOffset + sliceLength));
                          }
                        }
                      }
                      return result;
                    });
                  }
                };
                protectWebGl(target.WebGLRenderingContext?.prototype);
                protectWebGl(target.WebGL2RenderingContext?.prototype);

                const audioBufferProto = target.AudioBuffer?.prototype;
                const originalGetChannelData = audioBufferProto?.getChannelData;
                const originalCopyFromChannel = audioBufferProto?.copyFromChannel;
                const perturbAudioSamples = (data, channelIndex, startOffset) => {
                  if (!data || typeof data.length !== "number") return;
                  const length = data.length;
                  const stride = length > 262144 ? Math.ceil(length / 262144) : 1;
                  let noise = (siteSeed ^ Math.imul(channelIndex + 1, 2654435761)) >>> 0;
                  for (let index = 0; index < length; index += stride) {
                    const sample = data[index];
                    if (sample === 0 || !Number.isFinite(sample)) continue;
                    noise = nextNoise(noise + startOffset + index);
                    const sign = (noise & 1) ? 1 : -1;
                    const magnitude = ((noise >>> 1) % 999 + 1) * 1e-9;
                    const next = sample + sign * magnitude;
                    data[index] = next > 1 ? 1 : next < -1 ? -1 : next;
                  }
                };
                const perturbAudioChannelOnce = (buffer, channelIndex, data) => {
                  if (!data || typeof data.length !== "number") return data;
                  let channels = perturbedAudioBuffers.get(buffer);
                  if (!channels) {
                    channels = new Set();
                    perturbedAudioBuffers.set(buffer, channels);
                  }
                  if (channels.has(channelIndex)) return data;
                  channels.add(channelIndex);
                  perturbAudioSamples(data, channelIndex, 0);
                  return data;
                };
                if (originalGetChannelData) {
                  defineMethod(audioBufferProto, "getChannelData", function(channel) {
                    const data = originalGetChannelData.apply(this, arguments);
                    const channelIndex = Number(channel) | 0;
                    return perturbAudioChannelOnce(this, channelIndex, data);
                  });
                }
                if (originalCopyFromChannel) {
                  defineMethod(audioBufferProto, "copyFromChannel", function(destination, channelNumber, bufferOffset) {
                    const channelIndex = Number(channelNumber) | 0;
                    if (originalGetChannelData) {
                      try {
                        const backing = originalGetChannelData.call(this, channelIndex);
                        perturbAudioChannelOnce(this, channelIndex, backing);
                      } catch (_) {}
                      return originalCopyFromChannel.apply(this, arguments);
                    }
                    const result = originalCopyFromChannel.apply(this, arguments);
                    const offset = Number(bufferOffset || 0) | 0;
                    perturbAudioSamples(destination, channelIndex, offset);
                    return result;
                  });
                }

                // Prevent same-origin / about:blank / srcdoc iframes, frames, and objects from
                // exposing unpatched surfaces.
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
                          try { if (win) applyTo(win); } catch (_) {}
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
                          try { if (doc && doc.defaultView) applyTo(doc.defaultView); } catch (_) {}
                          return doc;
                        },
                      });
                    }
                  } catch (_) {}
                };
                patchFrameContainer(target.HTMLIFrameElement && target.HTMLIFrameElement.prototype);
                patchFrameContainer(target.HTMLFrameElement && target.HTMLFrameElement.prototype);
                patchFrameContainer(target.HTMLObjectElement && target.HTMLObjectElement.prototype);
              };

              applyTo(globalThis);
            })();
        """.trimIndent()
    }
}
