package dev.sk2andy.materialbrowser.browser.systemwebview

import dev.sk2andy.materialbrowser.browser.WebContentTopInsetScript
import org.json.JSONObject

internal object SystemWebViewTopInsetBridge {
    const val NAME = "CandySystemTopInsetBridge"
    const val WORLD_NAME = "candy.content.top_inset"
    const val MAX_MESSAGE_LENGTH = 2_048
    private const val MAX_THEME_COLOR_LENGTH = 64
    private val VALID_TOKEN = Regex("[A-Za-z0-9_-]{32,80}")

    data class State(
        val topInsetPx: Int,
        val viewportCoverAllowed: Boolean,
        val navigationGeneration: Int,
        val policyRevision: Long,
        val safeAreaLayoutQuietPeriodMillis: Int,
        val safeAreaRequiredFailureCount: Int,
        val nativeTopHeaderEnabled: Boolean = true,
        val performanceDiagnosticsEnabled: Boolean = false,
    )

    sealed interface ClientMessage {
        data object Ready : ClientMessage
        data class Fallback(
            val navigationGeneration: Int,
            val policyRevision: Long,
            val themeColor: String?,
            val isTopHeader: Boolean,
        ) : ClientMessage
        data class ReaderAvailable(
            val navigationGeneration: Int,
            val policyRevision: Long,
            val available: Boolean,
        ) : ClientMessage
    }

    fun stateMessageJson(state: State, reconfigure: Boolean): String = stateJson(state)
        .put("v", 1)
        .put("type", "state")
        .put("reconfigure", reconfigure)
        .toString()

    fun parseClientMessage(raw: String?, expectedToken: String): ClientMessage? {
        if (raw == null || raw.length !in 1..MAX_MESSAGE_LENGTH) return null
        return runCatching {
            val json = JSONObject(raw)
            if (json.optInt("v", -1) != 1 || json.optString("token") != expectedToken) {
                return null
            }
            when (json.optString("type")) {
                "ready" -> ClientMessage.Ready
                "fallback" -> {
                    val generation = (json.opt("navigationGeneration") as? Number)
                        ?.takeIf { it is Int || it is Long }
                        ?.toInt()
                        ?: return null
                    val revision = (json.opt("policyRevision") as? Number)
                        ?.takeIf { it is Int || it is Long }
                        ?.toLong()
                        ?: return null
                    if (generation < 0 || revision < 0L) return null
                    val rawThemeColor = if (json.isNull("themeColor")) {
                        null
                    } else {
                        json.opt("themeColor") as? String
                    }
                    val themeColor = rawThemeColor
                        ?.takeIf { color -> color.none(Char::isISOControl) }
                        ?.trim()
                        ?.take(MAX_THEME_COLOR_LENGTH)
                        ?.takeIf(String::isNotEmpty)
                    ClientMessage.Fallback(
                        navigationGeneration = generation,
                        policyRevision = revision,
                        themeColor = themeColor,
                        isTopHeader = json.optBoolean("isTopHeader", false),
                    )
                }
                "reader-available" -> {
                    val generation = (json.opt("navigationGeneration") as? Number)
                        ?.takeIf { it is Int || it is Long }
                        ?.toInt()
                        ?: return null
                    val revision = (json.opt("policyRevision") as? Number)
                        ?.takeIf { it is Int || it is Long }
                        ?.toLong()
                        ?: return null
                    if (generation < 0 || revision < 0L) return null
                    val available = json.opt("available") as? Boolean ?: return null
                    ClientMessage.ReaderAvailable(
                        navigationGeneration = generation,
                        policyRevision = revision,
                        available = available,
                    )
                }
                else -> null
            }
        }.getOrNull()
    }

    fun script(token: String, initialState: State): String {
        require(VALID_TOKEN.matches(token)) { "Invalid top-inset bridge token" }
        val initialJson = stateJson(initialState).toString()
        val bridgeGlobal = WebContentTopInsetScript.bridgeName
        return """
            (() => {
              "use strict";
              if (globalThis.__candySystemTopInsetBridgeInstalled) return;
              const bridge = globalThis.$NAME;
              if (!bridge || typeof bridge.postMessage !== "function") return;
              const stringify = JSON.stringify;
              const parse = JSON.parse;
              const post = bridge.postMessage.bind(bridge);
              globalThis.__candySystemTopInsetBridgeInstalled = true;
              const token = "$token";
              const state = $initialJson;
              globalThis.$bridgeGlobal = Object.freeze({
                nativeSafeAreaOnly: () => false,
                topInsetPx: () => state.topInsetPx,
                viewportCoverAllowed: () => state.viewportCoverAllowed,
                navigationGeneration: () => state.navigationGeneration,
                policyRevision: () => state.policyRevision,
                safeAreaLayoutQuietPeriodMillis: () => state.safeAreaLayoutQuietPeriodMillis,
                safeAreaRequiredFailureCount: () => state.safeAreaRequiredFailureCount,
                nativeTopHeaderEnabled: () => state.nativeTopHeaderEnabled,
                performanceDiagnosticsEnabled: () => state.performanceDiagnosticsEnabled,
                fallbackToNative: (generation, revision, themeColor, isTopHeader) => {
                  post(stringify({
                    v: 1,
                    token,
                    type: "fallback",
                    navigationGeneration: Number(generation) || 0,
                    policyRevision: Number(revision) || 0,
                    themeColor: typeof themeColor === "string" ? themeColor : null,
                    isTopHeader: Boolean(isTopHeader)
                  }));
                },
                readerAvailable: (available) => {
                  post(stringify({
                    v: 1,
                    token,
                    type: "reader-available",
                    navigationGeneration: state.navigationGeneration,
                    policyRevision: state.policyRevision,
                    available: Boolean(available)
                  }));
                  return true;
                }
              });
              if (typeof bridge.addEventListener === "function") {
                bridge.addEventListener("message", (event) => {
                  let msg;
                  try {
                    msg = typeof event?.data === "string" ? parse(event.data) : event?.data;
                  } catch (_) {
                    return;
                  }
                  if (!msg || msg.v !== 1 || msg.type !== "state") return;
                  if (typeof msg.topInsetPx === "number") state.topInsetPx = msg.topInsetPx;
                  if (typeof msg.viewportCoverAllowed === "boolean") state.viewportCoverAllowed = msg.viewportCoverAllowed;
                  if (typeof msg.navigationGeneration === "number") state.navigationGeneration = msg.navigationGeneration;
                  if (typeof msg.policyRevision === "number") state.policyRevision = msg.policyRevision;
                  if (typeof msg.safeAreaLayoutQuietPeriodMillis === "number") {
                    state.safeAreaLayoutQuietPeriodMillis = msg.safeAreaLayoutQuietPeriodMillis;
                  }
                  if (typeof msg.safeAreaRequiredFailureCount === "number") {
                    state.safeAreaRequiredFailureCount = msg.safeAreaRequiredFailureCount;
                  }
                  if (typeof msg.nativeTopHeaderEnabled === "boolean") {
                    state.nativeTopHeaderEnabled = msg.nativeTopHeaderEnabled;
                  }
                  if (typeof msg.performanceDiagnosticsEnabled === "boolean") {
                    state.performanceDiagnosticsEnabled = msg.performanceDiagnosticsEnabled;
                  }
                  if (msg.reconfigure === true) {
                    globalThis.__candyReconfigureContentTopInset?.();
                  } else {
                    globalThis.__candyReconcileContentTopInset?.();
                  }
                  globalThis.__candyReportReaderAvailable?.();
                });
              }
              post(stringify({ v: 1, token, type: "ready" }));
            })();
        """.trimIndent()
    }

    /**
     * Lightweight readability probe mirroring Gecko's `reader_probe.js` so System WebView tabs
     * expose the same V5 Reader capsule CTA (`readerAvailableNavigationGeneration`).
     */
    val readerProbeScript: String = """
        (() => {
          "use strict";
          if (globalThis.__candySystemReaderProbeInstalled) return;
          globalThis.__candySystemReaderProbeInstalled = true;
          const minParagraphLength = 140;
          const enoughScore = 20;
          const maxParagraphs = 600;
          const maxAncestors = 6;
          const lateLooksMillis = [500, 1500];
          const furnitureWords = new Set([
            "nav", "navbar", "navigation", "menu", "footer", "header", "comment", "comments", "sidebar",
            "related", "share", "sharing", "social", "promo", "banner", "cookie", "cookies", "subscribe",
            "newsletter", "advert", "ad", "ads", "sponsor", "sponsored", "breadcrumb", "breadcrumbs",
            "pagination",
          ]);
          const storyWords = new Set(["article", "content", "main", "post", "story", "entry", "body", "text"]);
          const droppedByReader = "nav, aside, footer, form";
          function furnitureLabel(text) {
            const words = String(text).toLowerCase().split(/[^a-z0-9]+/).filter(Boolean);
            return words.some((word) => furnitureWords.has(word)) && !words.some((word) => storyWords.has(word));
          }
          function isFurniture(node, root) {
            const dropped = node.closest?.(droppedByReader);
            if (dropped && root.contains?.(dropped)) return true;
            let element = node.parentElement;
            for (let depth = 0; element && element !== root && depth < maxAncestors; element = element.parentElement, depth++) {
              const cls = typeof element.className === "string" ? element.className : "";
              if (furnitureLabel(cls + " " + (element.id || ""))) return true;
            }
            return false;
          }
          function isVisible(node) {
            if (node.hidden || node.getAttribute?.("aria-hidden") === "true") return false;
            if (typeof node.checkVisibility === "function") {
              return node.checkVisibility({ checkOpacity: true, checkVisibilityCSS: true });
            }
            if (typeof getComputedStyle !== "function") return true;
            const style = getComputedStyle(node);
            return style.display !== "none" && style.visibility !== "hidden";
          }
          function isReadable(doc) {
            const root = doc.querySelector?.("article") || doc.querySelector?.("main") || doc.body;
            const nodes = root?.querySelectorAll?.("p") || [];
            let score = 0;
            for (let index = 0; index < nodes.length && index < maxParagraphs; index++) {
              const node = nodes[index];
              const length = (node.textContent || "").trim().length;
              if (length < minParagraphLength) continue;
              if (!isVisible(node) || isFurniture(node, root)) continue;
              score += Math.sqrt(length - minParagraphLength);
              if (score > enoughScore) return true;
            }
            return false;
          }
          let measured = null;
          let reportedKey = null;
          function report(remeasure = false) {
            const bridge = globalThis.${WebContentTopInsetScript.bridgeName};
            if (!bridge?.readerAvailable || document.readyState !== "complete") return;
            const generation = bridge.navigationGeneration();
            const fresh = measured?.generation !== generation;
            if (fresh || remeasure) {
              measured = { generation, available: isReadable(document) };
            }
            if (fresh) {
              for (const delay of lateLooksMillis) {
                setTimeout(() => {
                  if (globalThis.${WebContentTopInsetScript.bridgeName}?.navigationGeneration() === generation) report(true);
                }, delay);
              }
            }
            const key = generation + ":" + bridge.policyRevision() + ":" + measured.available;
            if (key === reportedKey) return;
            if (bridge.readerAvailable(measured.available)) reportedKey = key;
          }
          globalThis.__candyReportReaderAvailable = () => report();
          globalThis.addEventListener?.("load", () => report(true), { once: true });
          globalThis.addEventListener?.("pageshow", () => report(true));
        })();
    """.trimIndent()

    private fun stateJson(state: State): JSONObject = JSONObject()
        .put("topInsetPx", state.topInsetPx)
        .put("viewportCoverAllowed", state.viewportCoverAllowed)
        .put("navigationGeneration", state.navigationGeneration)
        .put("policyRevision", state.policyRevision)
        .put("safeAreaLayoutQuietPeriodMillis", state.safeAreaLayoutQuietPeriodMillis)
        .put("safeAreaRequiredFailureCount", state.safeAreaRequiredFailureCount)
        .put("nativeTopHeaderEnabled", state.nativeTopHeaderEnabled)
        .put("performanceDiagnosticsEnabled", state.performanceDiagnosticsEnabled)
}
