"use strict";

const NATIVE_APP = "dev.sk2andy.materialbrowser.toppings";
const USER_SCRIPT_PORT = "candy-topping-user-script";
const PROTOCOL_VERSION = 3;
const RECONNECT_INITIAL_DELAY_MS = 250;
const RECONNECT_MAX_DELAY_MS = 4000;
const RECONCILE_WAIT_TIMEOUT_MS = 5000;
let reconciliationQueue = Promise.resolve();
let listenersInstalled = false;
let nativePort = null;
let bridgeSequence = 0;
let hasReconciled = false;
let reconnectTimer = null;
let reconnectAttempt = 0;
const reconciliationWaiters = [];
const pendingBridgeRequests = new Map();
const scriptWorlds = new Map();
const documentAuthorizations = new Map();
const userScriptPorts = new Map();

function markReconciled() {
  hasReconciled = true;
  while (reconciliationWaiters.length > 0) {
    const waiter = reconciliationWaiters.shift();
    clearTimeout(waiter.timeout);
    waiter.resolve(true);
  }
}

function waitForReconciliation() {
  if (hasReconciled) return Promise.resolve(true);
  if (!nativePort) connect();
  return new Promise((resolve) => {
    const entry = {
      resolve,
      timeout: setTimeout(() => {
        const index = reconciliationWaiters.indexOf(entry);
        if (index >= 0) reconciliationWaiters.splice(index, 1);
        resolve(false);
      }, RECONCILE_WAIT_TIMEOUT_MS),
    };
    reconciliationWaiters.push(entry);
  });
}

function documentKey(sender, scriptId) {
  if (!Number.isSafeInteger(sender?.tab?.id) || !Number.isSafeInteger(sender.frameId) ||
      typeof sender.documentId !== "string" || sender.documentId.length === 0) return null;
  return `${sender.tab.id}:${sender.frameId}:${sender.documentId}:${scriptId}`;
}

function portKey(tabId, frameId, documentId, scriptId) {
  return `${tabId}:${frameId}:${documentId}:${scriptId}`;
}

function randomChallenge() {
  const values = new Uint32Array(4);
  crypto.getRandomValues(values);
  return [...values].map((value) => value.toString(16).padStart(8, "0")).join("");
}

async function authorizeDocument(message, sender) {
  const key = documentKey(sender, message.scriptId);
  if (!key || sender.tab.incognito === true) return null;
  const cached = documentAuthorizations.get(key);
  if (cached) return cached;
  const challenge = randomChallenge();
  const response = await browser.tabs.sendMessage(sender.tab.id, {
    type: "authorize-session",
    protocolVersion: PROTOCOL_VERSION,
    challenge,
    scriptId: message.scriptId,
    frameId: sender.frameId,
    documentId: sender.documentId,
    url: String(sender.url || ""),
    topUrl: String(sender.tab.url || ""),
  }, { documentId: sender.documentId });
  if (response?.allowed !== true || response.challenge !== challenge ||
      typeof response.bindingToken !== "string" || response.bindingToken.length === 0 ||
      typeof response.candyTabId !== "string" || response.candyTabId.length === 0) return null;
  const authorization = {
    bindingToken: response.bindingToken,
    candyTabId: response.candyTabId,
    storageScope: typeof response.storageScope === "string" ? response.storageScope : "default",
    geckoTabId: sender.tab.id,
    frameId: sender.frameId,
    documentId: sender.documentId,
    url: String(sender.url || ""),
    topUrl: String(sender.tab.url || ""),
  };
  const values = typeof response.values === "string" ? response.values : undefined;
  const record = { authorization, values };
  documentAuthorizations.set(key, record);
  setTimeout(() => {
    if (documentAuthorizations.get(key) === record) documentAuthorizations.delete(key);
  }, 10000);
  return record;
}

function postToPort(port, message, requireActiveNative = false) {
  if (!port || (requireActiveNative && nativePort !== port)) return false;
  try {
    port.postMessage(message);
    return true;
  } catch (_) {
    return false;
  }
}

function notifyDocumentDisconnected(authorization, scriptId) {
  if (!nativePort || !authorization) return;
  postToPort(nativePort, {
    type: "document-disconnected",
    protocolVersion: PROTOCOL_VERSION,
    scriptId,
    ...authorization,
  }, true);
}

function tryInstallListeners() {
  if (listenersInstalled) return true;
  const connectEvent = browser.runtime?.onUserScriptConnect;
  const messageEvent = browser.runtime?.onUserScriptMessage;
  if (!connectEvent || !messageEvent) return false;
  connectEvent.addListener((port) => {
    if (port.name !== USER_SCRIPT_PORT) return;
    const scriptEntry = [...scriptWorlds.entries()].find(
      ([, worldId]) => worldId === port.sender?.userScriptWorldId,
    );
    if (!scriptEntry) {
      port.disconnect();
      return;
    }
    const [scriptId] = scriptEntry;
    const authorizationKey = documentKey(port.sender, scriptId);
    const authorization = authorizationKey && documentAuthorizations.get(authorizationKey)?.authorization;
    if (!authorization) {
      port.disconnect();
      return;
    }
    const key = portKey(authorization.geckoTabId, authorization.frameId,
      authorization.documentId, scriptId);
    const previous = userScriptPorts.get(key)?.port;
    if (previous && previous !== port) previous.disconnect();
    userScriptPorts.set(key, {
      port,
      scriptId,
      worldId: port.sender.userScriptWorldId,
      authorization,
    });
    port.onDisconnect.addListener(() => {
      if (userScriptPorts.get(key)?.port !== port) return;
      userScriptPorts.delete(key);
      if (authorizationKey) documentAuthorizations.delete(authorizationKey);
      notifyDocumentDisconnected(authorization, scriptId);
    });
  });
  messageEvent.addListener(async (message, sender) => {
    if (!message || message.protocolVersion !== PROTOCOL_VERSION) return undefined;
    if (!hasReconciled) {
      const ready = await waitForReconciliation();
      if (!ready) return undefined;
    }
    const expectedWorld = scriptWorlds.get(message.scriptId);
    if (!expectedWorld || sender.userScriptWorldId !== expectedWorld) return undefined;
    if (message.type === "private-check") {
      let authorized;
      try {
        authorized = await authorizeDocument(message, sender);
      } catch (_) {
        authorized = null;
      }
      return {
        allowed: authorized !== null,
        values: authorized?.values,
      };
    }
    const key = documentKey(sender, message.scriptId);
    const portEntry = key && userScriptPorts.get(portKey(
      sender.tab.id,
      sender.frameId,
      sender.documentId,
      message.scriptId,
    ));
    const authorization = portEntry?.authorization;
    if (message.type !== "bridge" || !authorization || typeof message.payload !== "string" ||
        message.payload.length > 34816) return undefined;
    return requestNative({
      type: "bridge",
      protocolVersion: PROTOCOL_VERSION,
      scriptId: message.scriptId,
      payload: message.payload,
      ...authorization,
    });
  });
  listenersInstalled = true;
  return true;
}

function ensureListeners() {
  if (!tryInstallListeners()) throw new Error("user-script messaging is unavailable");
}

function requestNative(message) {
  if (!nativePort) return Promise.reject(new Error("native bridge unavailable"));
  bridgeSequence = (bridgeSequence % 2147483647) + 1;
  const bridgeId = bridgeSequence;
  return new Promise((resolve, reject) => {
    const timeout = setTimeout(() => {
      pendingBridgeRequests.delete(bridgeId);
      reject(new Error("native bridge timed out"));
    }, 10000);
    pendingBridgeRequests.set(bridgeId, { resolve, reject, timeout });
    nativePort.postMessage({ ...message, bridgeId });
  });
}

async function reconcile(port, message) {
  if (message?.type !== "reconcile" || message.protocolVersion !== PROTOCOL_VERSION ||
      !Number.isSafeInteger(message.revision) || message.revision < 0 ||
      !Array.isArray(message.scripts)) return;
  try {
    ensureListeners();
    const existing = await browser.userScripts.getScripts();
    const incomingIds = new Set(message.scripts.map((script) => script.id));
    const existingIds = new Set(existing.map((script) => script.id));
    const removedIds = existing.map((script) => script.id).filter((id) => !incomingIds.has(id));
    const asRegistration = ({ scriptId, ...registration }) => registration;
    const updated = message.scripts.filter((script) => existingIds.has(script.id)).map(asRegistration);
    const added = message.scripts.filter((script) => !existingIds.has(script.id)).map(asRegistration);
    scriptWorlds.clear();
    message.scripts.forEach((script) => scriptWorlds.set(script.scriptId, script.worldId));
    documentAuthorizations.clear();
    for (const [key, entry] of userScriptPorts.entries()) {
      if (scriptWorlds.get(entry.scriptId) !== entry.worldId) {
        userScriptPorts.delete(key);
        entry.port.disconnect();
      }
    }
    for (const worldId of new Set(message.scripts.map((script) => script.worldId))) {
      await browser.userScripts.configureWorld({ worldId, messaging: true });
    }
    if (removedIds.length > 0) await browser.userScripts.unregister({ ids: removedIds });
    if (updated.length > 0) await browser.userScripts.update(updated);
    if (added.length > 0) await browser.userScripts.register(added);
    markReconciled();
    postToPort(port, { type: "ready", protocolVersion: PROTOCOL_VERSION, revision: message.revision }, true);
  } catch (error) {
    postToPort(port, {
      type: "failed",
      protocolVersion: PROTOCOL_VERSION,
      revision: message.revision,
      reason: String(error).slice(0, 512),
    }, true);
  }
}

function scheduleReconnect() {
  if (reconnectTimer !== null || nativePort !== null) return;
  const delay = Math.min(
    RECONNECT_MAX_DELAY_MS,
    RECONNECT_INITIAL_DELAY_MS * Math.pow(2, reconnectAttempt),
  );
  reconnectAttempt += 1;
  reconnectTimer = setTimeout(() => {
    reconnectTimer = null;
    connect();
  }, delay);
}

function connect() {
  if (nativePort) return;
  if (reconnectTimer !== null) {
    clearTimeout(reconnectTimer);
    reconnectTimer = null;
  }
  let port;
  try {
    port = browser.runtime.connectNative(NATIVE_APP);
  } catch (_) {
    scheduleReconnect();
    return;
  }
  nativePort = port;
  port.onMessage.addListener((message) => {
    reconnectAttempt = 0;
    if (message?.type === "reconcile") {
      reconciliationQueue = reconciliationQueue
        .catch(() => {})
        .then(() => reconcile(port, message));
    } else if (message?.type === "bridge-response" && Number.isSafeInteger(message.bridgeId)) {
      const pending = pendingBridgeRequests.get(message.bridgeId);
      if (!pending) return;
      pendingBridgeRequests.delete(message.bridgeId);
      clearTimeout(pending.timeout);
      pending.resolve(message.response);
    } else if (message?.type === "values-updated" && typeof message.scriptId === "string" &&
        typeof message.values === "string") {
      const targetScope = typeof message.storageScope === "string" && message.storageScope.length > 0
        ? message.storageScope
        : null;
      for (const entry of userScriptPorts.values()) {
        if (entry.scriptId !== message.scriptId) continue;
        if (targetScope && entry.authorization.storageScope !== targetScope) continue;
        postToPort(entry.port, {
          type: "values-updated",
          scriptId: message.scriptId,
          values: message.values,
        });
      }
    } else if (message?.type === "menu-invoke" && Number.isSafeInteger(message.geckoTabId) &&
        Number.isSafeInteger(message.frameId) && typeof message.documentId === "string" &&
        typeof message.scriptId === "string" && typeof message.commandId === "string") {
      const targetEntry = userScriptPorts.get(portKey(message.geckoTabId, message.frameId,
        message.documentId, message.scriptId));
      postToPort(targetEntry?.port, {
        type: "menu-invoke",
        scriptId: message.scriptId,
        commandId: message.commandId,
      });
    }
  });
  port.onDisconnect.addListener(() => {
    if (nativePort === port) {
      nativePort = null;
      hasReconciled = false;
    }
    for (const pending of pendingBridgeRequests.values()) {
      clearTimeout(pending.timeout);
      pending.reject(new Error("native bridge disconnected"));
    }
    pendingBridgeRequests.clear();
    scheduleReconnect();
  });
}

tryInstallListeners();
browser.permissions?.onAdded?.addListener(() => {
  tryInstallListeners();
});
connect();
