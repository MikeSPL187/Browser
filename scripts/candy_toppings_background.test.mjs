import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import test from "node:test";
import vm from "node:vm";

const BACKGROUND_PATH = path.resolve("app/src/main/assets/candy_toppings/background.js");
const BACKGROUND_SOURCE = fs.readFileSync(BACKGROUND_PATH, "utf8");

function createHarness({ hasUserScriptsPermission = true } = {}) {
  const ports = [];
  const connectListeners = [];
  const messageListeners = [];
  const permissionAddedListeners = [];
  const registeredScripts = [];
  const scheduledTimers = [];
  let nextTimerId = 1;

  function makePort() {
    const port = {
      posted: [],
      messageListeners: [],
      disconnectListeners: [],
      onMessage: { addListener(fn) { port.messageListeners.push(fn); } },
      onDisconnect: { addListener(fn) { port.disconnectListeners.push(fn); } },
      postMessage(msg) { port.posted.push(JSON.parse(JSON.stringify(msg))); },
      emitMessage(msg) { port.messageListeners.forEach((fn) => fn(msg)); },
      emitDisconnect() { port.disconnectListeners.forEach((fn) => fn()); },
    };
    ports.push(port);
    return port;
  }

  const runtime = {
    connectNative() {
      return makePort();
    },
  };

  function grantUserScripts() {
    runtime.onUserScriptConnect = { addListener(fn) { connectListeners.push(fn); } };
    runtime.onUserScriptMessage = { addListener(fn) { messageListeners.push(fn); } };
  }

  if (hasUserScriptsPermission) {
    grantUserScripts();
  }

  const browser = {
    runtime,
    permissions: {
      onAdded: { addListener(fn) { permissionAddedListeners.push(fn); } },
    },
    tabs: {
      async sendMessage(_tabId, message) {
        return {
          allowed: true,
          challenge: message.challenge,
          bindingToken: "binding-1",
          candyTabId: "tab-1",
        };
      },
    },
    userScripts: {
      async getScripts() { return registeredScripts.slice(); },
      async configureWorld() {},
      async unregister() {},
      async update() {},
      async register(items) { registeredScripts.push(...items); },
    },
  };

  const context = vm.createContext({
    browser,
    crypto: {
      getRandomValues(arr) {
        arr.fill(0x12345678);
        return arr;
      },
    },
    setTimeout(fn, delay) {
      const id = nextTimerId++;
      scheduledTimers.push({ id, fn, delay, cleared: false });
      return id;
    },
    clearTimeout(id) {
      const timer = scheduledTimers.find((t) => t.id === id);
      if (timer) timer.cleared = true;
    },
    Promise,
    Map,
    Set,
    Uint32Array,
    Number,
    String,
    Array,
    Math,
    Error,
  });

  vm.runInContext(BACKGROUND_SOURCE, context, { filename: "candy_toppings/background.js" });

  return {
    ports,
    connectListeners,
    messageListeners,
    permissionAddedListeners,
    scheduledTimers,
    grantUserScripts,
    firePendingTimer(predicate = () => true) {
      const timer = scheduledTimers.find((t) => !t.cleared && predicate(t));
      assert.ok(timer, "expected pending timer");
      timer.cleared = true;
      timer.fn();
      return timer.delay;
    },
  };
}

test("registers onUserScript listeners synchronously at top level on MV3 wake-up", () => {
  const harness = createHarness({ hasUserScriptsPermission: true });
  assert.equal(harness.connectListeners.length, 1);
  assert.equal(harness.messageListeners.length, 1);
  assert.equal(harness.ports.length, 1);
});

test("waits for initial reconcile when MV3 event page wakes directly on onUserScriptMessage", async () => {
  const harness = createHarness({ hasUserScriptsPermission: true });
  const listener = harness.messageListeners[0];
  const sender = {
    userScriptWorldId: "world-1",
    tab: { id: 7, url: "https://example.com/", incognito: false },
    frameId: 0,
    documentId: "doc-1",
    url: "https://example.com/",
  };

  // User script message arrives BEFORE reconcile completes on wake-up.
  const pendingResult = listener(
    { type: "private-check", protocolVersion: 3, scriptId: "script-1" },
    sender,
  );

  // Now native host delivers reconcile on the newly connected port.
  harness.ports[0].emitMessage({
    type: "reconcile",
    protocolVersion: 3,
    revision: 1,
    scripts: [{ id: "candy-1", scriptId: "script-1", worldId: "world-1" }],
  });

  const result = await pendingResult;
  assert.deepEqual(JSON.parse(JSON.stringify(result)), { allowed: true });
  assert.deepEqual(harness.ports[0].posted, [
    { type: "ready", protocolVersion: 3, revision: 1 },
  ]);
});

test("reconnects with backoff after native port disconnect and installs listeners on late permission grant", () => {
  const harness = createHarness({ hasUserScriptsPermission: false });
  assert.equal(harness.connectListeners.length, 0);
  assert.equal(harness.messageListeners.length, 0);

  harness.grantUserScripts();
  harness.permissionAddedListeners.forEach((fn) => fn());
  assert.equal(harness.connectListeners.length, 1);
  assert.equal(harness.messageListeners.length, 1);

  assert.equal(harness.ports.length, 1);
  harness.ports[0].emitDisconnect();
  const firstDelay = harness.firePendingTimer();
  assert.equal(firstDelay, 250);
  assert.equal(harness.ports.length, 2);

  harness.ports[1].emitDisconnect();
  const secondDelay = harness.firePendingTimer();
  assert.equal(secondDelay, 500);
  assert.equal(harness.ports.length, 3);
});
