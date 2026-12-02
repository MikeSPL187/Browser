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
                  bridge.postMessage(JSON.stringify({
                    v: 1,
                    token,
                    type: "fallback",
                    navigationGeneration: Number(generation) || 0,
                    policyRevision: Number(revision) || 0,
                    themeColor: typeof themeColor === "string" ? themeColor : null,
                    isTopHeader: Boolean(isTopHeader)
                  }));
                }
              });
              if (typeof bridge.addEventListener === "function") {
                bridge.addEventListener("message", (event) => {
                  let msg;
                  try {
                    msg = typeof event?.data === "string" ? JSON.parse(event.data) : event?.data;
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
                });
              }
              bridge.postMessage(JSON.stringify({ v: 1, token, type: "ready" }));
            })();
        """.trimIndent()
    }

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
