import assert from "node:assert/strict";
import test from "node:test";

import type { StoredSettings, TabDeltaOutbox, TabMutationState, VaultSecrets } from "../src/core/models.js";
import { decryptTabMutation, encryptTabCheckpoint, encryptTabMutation, randomBytes } from "../src/crypto/crypto.js";
import { bytesToBase64Url } from "../src/crypto/encoding.js";

test("v2 pull retires only the confirmed prefix and still pushes a locally applied pending mutation", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://recovery.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.0", tabRevision: "0", protocolVersion: 2,
    v2Cursor: "epoch-v2.0", v2TabRevision: "0", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "device-token", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const mutation = {
    schemaVersion: 2 as const, mutationId: "lost-response-mutation", targetDeviceId: settings.deviceId,
    type: "navigate" as const, candyId: "tab-1", title: "Recovered", url: "https://example.com/recovered",
  };
  const envelope = await encryptTabMutation(workspaceKey, {
    changeId: "lost-response-change", mutationId: mutation.mutationId, workspaceId: settings.workspaceId,
    deviceId: settings.deviceId, entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "0", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, mutation);
  const pendingMutation = {
    schemaVersion: 2 as const, mutationId: "still-pending-mutation", targetDeviceId: settings.deviceId,
    type: "navigate" as const, candyId: "tab-1", title: "Pending", url: "https://example.com/pending",
  };
  const pendingEnvelope = await encryptTabMutation(workspaceKey, {
    changeId: "still-pending-change", mutationId: pendingMutation.mutationId, workspaceId: settings.workspaceId,
    deviceId: settings.deviceId, entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "1", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, pendingMutation);
  const outbox: TabDeltaOutbox = {
    schemaVersion: 2,
    items: [
      { envelope, mutationType: mutation.type, candyId: mutation.candyId, createdAt: new Date(0).toISOString() },
      { envelope: pendingEnvelope, mutationType: pendingMutation.type, candyId: pendingMutation.candyId, createdAt: new Date(1).toISOString() },
    ],
  };
  const mutationState: TabMutationState = {
    schemaVersion: 2, tabs: {}, tombstones: {}, appliedMutationIds: [mutation.mutationId, pendingMutation.mutationId],
  };
  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabDeltaOutboxV2", outbox],
    ["candySyncTabMutationStateV2", mutationState],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const writes: string[][] = [];
  const area = (values: Map<string, unknown>, track = false) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => {
      if (track) writes.push(Object.keys(items).sort());
      for (const [key, value] of Object.entries(items)) values.set(key, value);
    },
    remove: async (key: string) => { values.delete(key); },
  });
  const event = { addListener: () => undefined };
  const fakeChrome = {
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    tabs: { onCreated: event, onRemoved: event, onMoved: event, onUpdated: event },
    storage: { local: area(local, true), session: area(session) },
  } as unknown as typeof chrome;
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = fakeChrome;

  let pushedChangeId = "";
  const originalFetch = globalThis.fetch;
  const originalWebSocket = globalThis.WebSocket;
  class QuietWebSocket {
    readyState = 0;
    addEventListener(): void {}
    send(): void {}
    close(): void {}
  }
  globalThis.WebSocket = QuietWebSocket as unknown as typeof WebSocket;
  globalThis.fetch = async (input, init) => {
    const url = new URL(String(input));
    if (url.pathname === "/.well-known/candy-sync") return Response.json({
      protocol: "candy-sync", versions: [1, 2], allowHttp: false,
      features: ["e2ee", "tab-mutations-v2", "realtime"], limits: { payloadBytes: 1_048_576 },
    });
    if (url.pathname === "/v2/sync/pull") return Response.json({
      changes: [{ ...envelope, revision: "1" }], nextCursor: "epoch-v2.1", hasMore: false,
    });
    if (url.pathname === "/v2/sync/push") {
      const body = JSON.parse(String(init?.body)) as { changes: Array<{ changeId: string }> };
      pushedChangeId = body.changes[0]!.changeId;
      return Response.json({ cursor: "epoch-v2.2", results: [{ changeId: pushedChangeId, revision: "2" }] });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-1", expiresAt: "2026-09-02T15:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };
  try {
    const { synchronizeTabsOnce } = await import("../src/background/background.js");
    await synchronizeTabsOnce();
    await new Promise((resolve) => setTimeout(resolve, 0));
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }

  assert.equal(pushedChangeId, pendingEnvelope.changeId);
  assert.deepEqual((local.get("candySyncTabDeltaOutboxV2") as TabDeltaOutbox).items, []);
  const stored = local.get("candySyncSettingsV1") as StoredSettings;
  assert.equal(stored.v2Cursor, "epoch-v2.2");
  assert.equal(stored.v2TabRevision, "2");
  assert.ok(writes.some((keys) => keys.join(",") === "candySyncSettingsV1,candySyncTabDeltaOutboxV2"));
});

test("v2 advances pull and drains outbox when a remote mutation targets a stale browser tab ID", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://stale-tab.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.0", tabRevision: "0", protocolVersion: 2,
    v2Cursor: "epoch-v2.0", v2TabRevision: "0", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "device-token", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const remoteMutation = {
    schemaVersion: 2 as const, mutationId: "remote-navigation", targetDeviceId: settings.deviceId,
    type: "navigate" as const, candyId: "stale-tab", title: "Remote", url: "https://example.com/remote",
  };
  const remoteEnvelope = await encryptTabMutation(workspaceKey, {
    changeId: "remote-change", mutationId: remoteMutation.mutationId, workspaceId: settings.workspaceId,
    deviceId: "phone-1", entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "0", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, remoteMutation);
  const pendingMutation = {
    schemaVersion: 2 as const, mutationId: "pending-navigation", targetDeviceId: settings.deviceId,
    type: "navigate" as const, candyId: "another-tab", title: "Local", url: "https://example.com/local",
  };
  const pendingEnvelope = await encryptTabMutation(workspaceKey, {
    changeId: "pending-change", mutationId: pendingMutation.mutationId, workspaceId: settings.workspaceId,
    deviceId: settings.deviceId, entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "0", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, pendingMutation);
  const outbox: TabDeltaOutbox = {
    schemaVersion: 2,
    items: [{
      envelope: pendingEnvelope, mutationType: pendingMutation.type,
      candyId: pendingMutation.candyId, createdAt: new Date(0).toISOString(),
    }],
  };
  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabDeltaOutboxV2", outbox],
    ["candySyncTabIdentitiesV1", { "1002688013": "stale-tab" }],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => {
      for (const [key, value] of Object.entries(items)) values.set(key, value);
    },
    remove: async (key: string) => { values.delete(key); },
  });
  const event = { addListener: () => undefined };
  const fakeChrome = {
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    tabs: {
      get: async () => { throw new Error("No tab with id: 1002688013."); },
      update: async () => { throw new Error("No tab with id: 1002688013."); },
      onCreated: event, onRemoved: event, onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = fakeChrome;

  let pushed = false;
  const originalFetch = globalThis.fetch;
  const originalWebSocket = globalThis.WebSocket;
  class QuietWebSocket {
    readyState = 0;
    addEventListener(): void {}
    send(): void {}
    close(): void {}
  }
  globalThis.WebSocket = QuietWebSocket as unknown as typeof WebSocket;
  globalThis.fetch = async (input, init) => {
    const url = new URL(String(input));
    if (url.pathname === "/.well-known/candy-sync") return Response.json({
      protocol: "candy-sync", versions: [1, 2], allowHttp: false,
      features: ["e2ee", "tab-mutations-v2", "realtime"], limits: { payloadBytes: 1_048_576 },
    });
    if (url.pathname === "/v2/sync/pull") return Response.json({
      changes: [{ ...remoteEnvelope, revision: "1" }], nextCursor: "epoch-v2.1", hasMore: false,
    });
    if (url.pathname === "/v2/sync/push") {
      pushed = true;
      const body = JSON.parse(String(init?.body)) as { changes: Array<{ changeId: string; baseRevision: string }> };
      assert.equal(body.changes[0]!.baseRevision, "1");
      return Response.json({ cursor: "epoch-v2.2", results: [{ changeId: body.changes[0]!.changeId, revision: "2" }] });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-1", expiresAt: "2026-09-02T15:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };
  try {
    const { synchronizeTabsOnce } = await import("../src/background/background.js");
    await synchronizeTabsOnce();
    await new Promise((resolve) => setTimeout(resolve, 0));
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }

  assert.equal(pushed, true);
  assert.deepEqual(local.get("candySyncTabIdentitiesV1"), {});
  assert.deepEqual((local.get("candySyncTabDeltaOutboxV2") as TabDeltaOutbox).items, []);
  assert.equal((local.get("candySyncStatusV1") as { code: string }).code, "current");
  const stored = local.get("candySyncSettingsV1") as StoredSettings;
  assert.equal(stored.v2Cursor, "epoch-v2.2");
  assert.equal(stored.v2TabRevision, "2");
});

test("v2 recovers from 410 cursor_reset by hydrating checkpoint, rebasing outbox, and continuing pull", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://reset410.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.3", tabRevision: "3", protocolVersion: 2,
    v2Cursor: "epoch-v2.3", v2TabRevision: "3", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "device-token", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const checkpointTabs = [{
    candyId: "tab-kept", windowId: 1, index: 0, groupId: null,
    active: true, pinned: false, title: "Kept", url: "https://example.com/kept",
  }];
  const checkpoint = await encryptTabCheckpoint(workspaceKey, {
    workspaceId: settings.workspaceId, targetDeviceId: settings.deviceId, revision: "4",
    schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, checkpointTabs);
  const delta5Mutation = {
    schemaVersion: 2 as const, mutationId: "remote-delta-5", targetDeviceId: settings.deviceId,
    type: "navigate" as const, candyId: "tab-kept", title: "Updated", url: "https://example.com/updated",
  };
  const delta5 = await encryptTabMutation(workspaceKey, {
    changeId: "remote-change-5", mutationId: delta5Mutation.mutationId, workspaceId: settings.workspaceId,
    deviceId: "phone-1", entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "4", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, delta5Mutation);
  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabIdentitiesV1", { "11": "tab-kept" }],
    ["candySyncTabMutationStateV2", { schemaVersion: 2, tabs: {}, tombstones: { "old-tombstone": true }, appliedMutationIds: ["old-mut"] }],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => {
      for (const k of Array.isArray(key) ? key : [key]) values.delete(k);
    },
  });
  const event = { addListener: () => undefined };
  const fakeChrome = {
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    tabs: {
      query: async () => [{
        id: 11, windowId: 1, index: 0, groupId: -1, active: true, pinned: false,
        incognito: false, url: "https://example.com/kept", title: "Kept",
      }],
      get: async () => ({ id: 11, url: "https://example.com/kept", pendingUrl: undefined }),
      update: async () => ({ id: 11 }),
      onCreated: event, onRemoved: event, onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = fakeChrome;

  let pullCount = 0;
  let uploadedCheckpointRevision = "";
  const originalFetch = globalThis.fetch;
  const originalWebSocket = globalThis.WebSocket;
  class QuietWebSocket {
    readyState = 0;
    addEventListener(): void {}
    send(): void {}
    close(): void {}
  }
  globalThis.WebSocket = QuietWebSocket as unknown as typeof WebSocket;
  globalThis.fetch = async (input, init) => {
    const url = new URL(String(input));
    if (url.pathname === "/.well-known/candy-sync") return Response.json({
      protocol: "candy-sync", versions: [1, 2], allowHttp: false,
      features: ["e2ee", "tab-mutations-v2", "v2-checkpoints", "realtime"], limits: { payloadBytes: 1_048_576 },
    });
    if (url.pathname === "/v2/sync/pull") {
      pullCount += 1;
      if (url.searchParams.get("after") === "epoch-v2.3") {
        return Response.json({ code: "cursor_reset" }, { status: 410 });
      }
      return Response.json({
        changes: [{ ...delta5, revision: "5" }],
        nextCursor: "epoch-v2.5",
        hasMore: false,
        compactedBeforeSequence: "4",
      });
    }
    if (url.pathname === "/v2/sync/checkpoint" && (!init?.method || init.method === "GET")) {
      return Response.json({ ...checkpoint, updatedAt: "2026-12-02T07:00:00Z" });
    }
    if (url.pathname === "/v2/sync/checkpoint" && init?.method === "PUT") {
      const body = JSON.parse(String(init.body)) as { revision: string };
      uploadedCheckpointRevision = body.revision;
      return Response.json({
        workspaceId: settings.workspaceId, targetDeviceId: settings.deviceId,
        revision: body.revision, compactedBeforeSequence: "4", cursor: "epoch-v2.8",
      });
    }
    if (url.pathname === "/v2/sync/push") {
      const body = JSON.parse(String(init?.body)) as { changes: Array<{ changeId: string; baseRevision: string }> };
      const rev = String(BigInt(body.changes[0]!.baseRevision) + 1n);
      return Response.json({ cursor: `epoch-v2.${rev}`, results: [{ changeId: body.changes[0]!.changeId, revision: rev }] });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-1", expiresAt: "2026-12-02T08:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };
  try {
    const { synchronizeTabs } = await import("../src/background/background.js");
    await synchronizeTabs();
    await new Promise((resolve) => setTimeout(resolve, 0));
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }

  assert.equal(pullCount, 2);
  const stored = local.get("candySyncSettingsV1") as StoredSettings;
  assert.equal(stored.v2Cursor, "epoch-v2.8");
  assert.equal(stored.v2TabRevision, "8");
  assert.equal(uploadedCheckpointRevision, "8");
  assert.equal((local.get("candySyncStatusV1") as { code: string }).code, "current");
  assert.deepEqual(local.get("candySyncSyncedTabIdsV1"), ["tab-kept"]);
});

test("persisted syncedTabCandyIds prevents zombie tabs closed while locked and DISCONNECT clears state", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://unlock-close.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.0", tabRevision: "0", protocolVersion: 2,
    v2Cursor: "epoch-v2.2", v2TabRevision: "2", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "device-token", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabIdentitiesV1", { "1": "tab-open" }],
    ["candySyncSyncedTabIdsV1", ["tab-open", "tab-closed-while-locked"]],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => {
      for (const k of Array.isArray(key) ? key : [key]) values.delete(k);
    },
  });
  let runtimeListener: ((message: unknown, sender: unknown, respond: (value: unknown) => void) => boolean) | undefined;
  const event = { addListener: () => undefined };
  const fakeChrome = {
    alarms: { get: async () => ({ name: "candy-sync-periodic" }), create: async () => undefined, onAlarm: event },
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    runtime: {
      onInstalled: event, onStartup: event,
      onMessage: { addListener: (listener: typeof runtimeListener) => { runtimeListener = listener; } },
    },
    tabs: {
      query: async () => [{
        id: 1, windowId: 1, index: 0, groupId: -1, active: true, pinned: false,
        incognito: false, url: "https://example.com/open", title: "Open",
      }],
      onCreated: event, onRemoved: event, onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = fakeChrome;

  const pushedTypes: Array<{ type: string; candyId?: string }> = [];
  const originalFetch = globalThis.fetch;
  const originalWebSocket = globalThis.WebSocket;
  class QuietWebSocket {
    readyState = 0;
    addEventListener(): void {}
    send(): void {}
    close(): void {}
  }
  globalThis.WebSocket = QuietWebSocket as unknown as typeof WebSocket;
  globalThis.fetch = async (input, init) => {
    const url = new URL(String(input));
    if (url.pathname === "/.well-known/candy-sync") return Response.json({
      protocol: "candy-sync", versions: [1, 2], allowHttp: false,
      features: ["e2ee", "tab-mutations-v2", "realtime"], limits: { payloadBytes: 1_048_576 },
    });
    if (url.pathname === "/v2/sync/pull") return Response.json({ changes: [], nextCursor: "epoch-v2.2", hasMore: false });
    if (url.pathname === "/v2/sync/push") {
      const body = JSON.parse(String(init?.body)) as { changes: Array<Parameters<typeof decryptTabMutation>[1]> };
      const mut = await decryptTabMutation(workspaceKey, body.changes[0]!);
      pushedTypes.push({ type: mut.type, ...(mut.type === "close" ? { candyId: mut.candyId } : {}) });
      const rev = String(BigInt(body.changes[0]!.baseRevision) + 1n);
      return Response.json({ cursor: `epoch-v2.${rev}`, results: [{ changeId: body.changes[0]!.changeId, revision: rev }] });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-1", expiresAt: "2026-12-02T08:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };
  try {
    const { startBackground } = await import("../src/background/background.js");
    startBackground();
    await new Promise((resolve) => setTimeout(resolve, 20));
    await new Promise((resolve) => {
      assert.equal(runtimeListener?.({ type: "UNLOCK" }, {}, resolve), true);
    });
    assert.ok(pushedTypes.some((m) => m.type === "close" && m.candyId === "tab-closed-while-locked"));
    assert.deepEqual(local.get("candySyncSyncedTabIdsV1"), ["tab-open"]);

    await new Promise((resolve) => {
      assert.equal(runtimeListener?.({ type: "DISCONNECT" }, {}, resolve), true);
    });
    assert.equal(local.has("candySyncSettingsV1"), false);
    assert.equal(local.has("candySyncSyncedTabIdsV1"), false);
    assert.equal(session.has("candySyncSessionSecretsV1"), false);
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }
});

test("v2 410 cursor_reset clears tabMutationState, rebases pending outbox, and hydrates checkpoint without revision gap", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://reset410-outbox.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.3", tabRevision: "3", protocolVersion: 2,
    v2Cursor: "epoch-v2.3", v2TabRevision: "3", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "device-token", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const pendingMutation = {
    schemaVersion: 2 as const, mutationId: "pending-local-open", targetDeviceId: settings.deviceId,
    type: "open" as const,
    tab: { candyId: "tab-new-local", windowId: 1, index: 1, groupId: null, active: false, pinned: false, title: "New", url: "https://example.com/new" },
  };
  const pendingEnvelope = await encryptTabMutation(workspaceKey, {
    changeId: "pending-local-change", mutationId: pendingMutation.mutationId, workspaceId: settings.workspaceId,
    deviceId: settings.deviceId, entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "3", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, pendingMutation);
  const outbox: TabDeltaOutbox = {
    schemaVersion: 2,
    items: [{
      envelope: pendingEnvelope, mutationType: pendingMutation.type,
      candyId: pendingMutation.tab.candyId, createdAt: new Date(0).toISOString(),
    }],
  };
  const checkpointTabs = [{
    candyId: "tab-kept", windowId: 1, index: 0, groupId: null,
    active: true, pinned: false, title: "Kept", url: "https://example.com/kept",
  }];
  const checkpoint = await encryptTabCheckpoint(workspaceKey, {
    workspaceId: settings.workspaceId, targetDeviceId: settings.deviceId, revision: "4",
    schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, checkpointTabs);
  const delta5Mutation = {
    schemaVersion: 2 as const, mutationId: "remote-delta-5", targetDeviceId: settings.deviceId,
    type: "navigate" as const, candyId: "tab-kept", title: "Updated", url: "https://example.com/updated",
  };
  const delta5 = await encryptTabMutation(workspaceKey, {
    changeId: "remote-change-5", mutationId: delta5Mutation.mutationId, workspaceId: settings.workspaceId,
    deviceId: "phone-1", entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "4", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, delta5Mutation);
  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabDeltaOutboxV2", outbox],
    ["candySyncTabIdentitiesV1", { "11": "tab-kept", "12": "tab-new-local" }],
    ["candySyncTabMutationStateV2", {
      schemaVersion: 2, tabs: {}, tombstones: { "stale-tombstone": true }, appliedMutationIds: ["stale-applied-mut"],
    }],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => {
      for (const k of Array.isArray(key) ? key : [key]) values.delete(k);
    },
  });
  const event = { addListener: () => undefined };
  const fakeChrome = {
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    tabs: {
      query: async () => [
        { id: 11, windowId: 1, index: 0, groupId: -1, active: true, pinned: false, incognito: false, url: "https://example.com/kept", title: "Kept" },
        { id: 12, windowId: 1, index: 1, groupId: -1, active: false, pinned: false, incognito: false, url: "https://example.com/new", title: "New" },
      ],
      get: async () => ({ id: 11, url: "https://example.com/kept", pendingUrl: undefined }),
      update: async () => ({ id: 11 }),
      onCreated: event, onRemoved: event, onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = fakeChrome;

  const pushedRevisions: Array<{ mutationId: string; baseRevision: string }> = [];
  const originalFetch = globalThis.fetch;
  const originalWebSocket = globalThis.WebSocket;
  class QuietWebSocket {
    readyState = 0;
    addEventListener(): void {}
    send(): void {}
    close(): void {}
  }
  globalThis.WebSocket = QuietWebSocket as unknown as typeof WebSocket;
  globalThis.fetch = async (input, init) => {
    const url = new URL(String(input));
    if (url.pathname === "/.well-known/candy-sync") return Response.json({
      protocol: "candy-sync", versions: [1, 2], allowHttp: false,
      features: ["e2ee", "tab-mutations-v2", "v2-checkpoints", "realtime"], limits: { payloadBytes: 1_048_576 },
    });
    if (url.pathname === "/v2/sync/pull") {
      if (url.searchParams.get("after") === "epoch-v2.3") {
        return Response.json({ code: "cursor_reset" }, { status: 410 });
      }
      return Response.json({
        changes: [{ ...delta5, revision: "5" }],
        nextCursor: "epoch-v2.5",
        hasMore: false,
        compactedBeforeSequence: "4",
      });
    }
    if (url.pathname === "/v2/sync/checkpoint" && (!init?.method || init.method === "GET")) {
      return Response.json({ ...checkpoint, updatedAt: "2026-12-02T07:00:00Z" });
    }
    if (url.pathname === "/v2/sync/checkpoint" && init?.method === "PUT") {
      const body = JSON.parse(String(init.body)) as { revision: string };
      return Response.json({
        workspaceId: settings.workspaceId, targetDeviceId: settings.deviceId,
        revision: body.revision, compactedBeforeSequence: "4", cursor: "epoch-v2.6",
      });
    }
    if (url.pathname === "/v2/sync/push") {
      const body = JSON.parse(String(init?.body)) as { changes: Array<{ changeId: string; mutationId: string; baseRevision: string }> };
      const ch = body.changes[0]!;
      pushedRevisions.push({ mutationId: ch.mutationId, baseRevision: ch.baseRevision });
      const rev = String(BigInt(ch.baseRevision) + 1n);
      return Response.json({ cursor: `epoch-v2.${rev}`, results: [{ changeId: ch.changeId, revision: rev }] });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-1", expiresAt: "2026-12-02T08:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };
  try {
    const { synchronizeTabs } = await import("../src/background/background.js");
    await synchronizeTabs();
    await new Promise((resolve) => setTimeout(resolve, 0));
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }

  assert.equal((local.get("candySyncStatusV1") as { code: string }).code, "current");
  assert.deepEqual((local.get("candySyncTabDeltaOutboxV2") as TabDeltaOutbox).items, []);
  const mutationStateAfter = local.get("candySyncTabMutationStateV2") as TabMutationState;
  assert.equal("stale-tombstone" in mutationStateAfter.tombstones, false);
  assert.equal(mutationStateAfter.appliedMutationIds.includes("stale-applied-mut"), false);
  assert.ok(pushedRevisions.some((item) => item.mutationId === "pending-local-open" && item.baseRevision === "5"));
});

test("v2 401 unauthorized response clears session secrets and transitions status to auth-error", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://auth401.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.0", tabRevision: "0", protocolVersion: 2,
    v2Cursor: "epoch-v2.0", v2TabRevision: "0", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "revoked-device-token", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const local = new Map<string, unknown>([["candySyncSettingsV1", settings]]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => {
      for (const k of Array.isArray(key) ? key : [key]) values.delete(k);
    },
  });
  const event = { addListener: () => undefined };
  const fakeChrome = {
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    tabs: { onCreated: event, onRemoved: event, onMoved: event, onUpdated: event },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = fakeChrome;

  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (input) => {
    const url = new URL(String(input));
    if (url.pathname === "/.well-known/candy-sync") return Response.json({
      protocol: "candy-sync", versions: [1, 2], allowHttp: false,
      features: ["e2ee", "tab-mutations-v2", "realtime"], limits: { payloadBytes: 1_048_576 },
    });
    if (url.pathname === "/v2/sync/pull") {
      return Response.json({ code: "invalid_token", detail: "valid device token required" }, { status: 401 });
    }
    throw new Error(`Unexpected ${url.pathname}`);
  };
  try {
    const { synchronizeTabsOnce } = await import("../src/background/background.js");
    await synchronizeTabsOnce();
  } finally {
    globalThis.fetch = originalFetch;
    workspaceKey.fill(0);
  }

  assert.equal(session.has("candySyncSessionSecretsV1"), false);
  assert.equal((local.get("candySyncStatusV1") as { code: string }).code, "auth-error");
});

test("v2 410 cursor_reset when server compacted at rev 5 with post-checkpoint delta 6 hydrates, pulls 6, and pushes rebased outbox", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://compacted5.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.3", tabRevision: "3", protocolVersion: 2,
    v2Cursor: "epoch-v2.3", v2TabRevision: "3", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "device-token", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const pendingMutation = {
    schemaVersion: 2 as const, mutationId: "pending-nav-after-410", targetDeviceId: settings.deviceId,
    type: "navigate" as const, candyId: "tab-kept", title: "Local Nav", url: "https://example.com/local-nav",
  };
  const pendingEnvelope = await encryptTabMutation(workspaceKey, {
    changeId: "pending-nav-change", mutationId: pendingMutation.mutationId, workspaceId: settings.workspaceId,
    deviceId: settings.deviceId, entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "3", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, pendingMutation);
  const outbox: TabDeltaOutbox = {
    schemaVersion: 2,
    items: [{
      envelope: pendingEnvelope, mutationType: pendingMutation.type,
      candyId: pendingMutation.candyId, createdAt: new Date(0).toISOString(),
    }],
  };
  const checkpointTabs = [{
    candyId: "tab-kept", windowId: 1, index: 0, groupId: null,
    active: true, pinned: false, title: "Kept", url: "https://example.com/kept",
  }];
  const checkpoint = await encryptTabCheckpoint(workspaceKey, {
    workspaceId: settings.workspaceId, targetDeviceId: settings.deviceId, revision: "5",
    schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, checkpointTabs);
  const delta6Mutation = {
    schemaVersion: 2 as const, mutationId: "remote-delta-6", targetDeviceId: settings.deviceId,
    type: "navigate" as const, candyId: "tab-kept", title: "Remote 6", url: "https://example.com/remote-6",
  };
  const delta6 = await encryptTabMutation(workspaceKey, {
    changeId: "remote-change-6", mutationId: delta6Mutation.mutationId, workspaceId: settings.workspaceId,
    deviceId: "phone-1", entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "5", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, delta6Mutation);

  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabDeltaOutboxV2", outbox],
    ["candySyncTabIdentitiesV1", { "11": "tab-kept" }],
    ["candySyncTabMutationStateV2", {
      schemaVersion: 2, tabs: {}, tombstones: { "stale-tomb": true }, appliedMutationIds: ["stale-mut"],
    }],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => { for (const k of Array.isArray(key) ? key : [key]) values.delete(k); },
  });
  const event = { addListener: () => undefined };
  const updatedUrls: string[] = [];
  const fakeChrome = {
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    tabs: {
      query: async () => [
        { id: 11, windowId: 1, index: 0, groupId: -1, active: true, pinned: false, incognito: false, url: "https://example.com/kept", title: "Kept" },
      ],
      get: async () => ({ id: 11, url: "https://example.com/kept", pendingUrl: undefined }),
      update: async (_id: number, props: { url?: string }) => { if (props.url) updatedUrls.push(props.url); return { id: 11 }; },
      onCreated: event, onRemoved: event, onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = fakeChrome;

  const pushedRevisions: Array<{ mutationId: string; baseRevision: string; type: string }> = [];
  const originalFetch = globalThis.fetch;
  const originalWebSocket = globalThis.WebSocket;
  class QuietWebSocket {
    readyState = 0;
    addEventListener(): void {}
    send(): void {}
    close(): void {}
  }
  globalThis.WebSocket = QuietWebSocket as unknown as typeof WebSocket;
  globalThis.fetch = async (input, init) => {
    const url = new URL(String(input));
    if (url.pathname === "/.well-known/candy-sync") return Response.json({
      protocol: "candy-sync", versions: [1, 2], allowHttp: false,
      features: ["e2ee", "tab-mutations-v2", "v2-checkpoints", "realtime"], limits: { payloadBytes: 1_048_576 },
    });
    if (url.pathname === "/v2/sync/pull") {
      if (url.searchParams.get("after") === "epoch-v2.3") {
        return Response.json({ code: "cursor_reset" }, { status: 410 });
      }
      return Response.json({
        changes: [{ ...delta6, revision: "6" }],
        nextCursor: "epoch-v2.6",
        hasMore: false,
        compactedBeforeSequence: "5",
      });
    }
    if (url.pathname === "/v2/sync/checkpoint" && (!init?.method || init.method === "GET")) {
      return Response.json({ ...checkpoint, updatedAt: "2026-12-02T07:00:00Z" });
    }
    if (url.pathname === "/v2/sync/checkpoint" && init?.method === "PUT") {
      const body = JSON.parse(String(init.body)) as { revision: string };
      return Response.json({
        workspaceId: settings.workspaceId, targetDeviceId: settings.deviceId,
        revision: body.revision, compactedBeforeSequence: "5", cursor: `epoch-v2.${body.revision}`,
      });
    }
    if (url.pathname === "/v2/sync/push") {
      const body = JSON.parse(String(init?.body)) as { changes: Array<Parameters<typeof decryptTabMutation>[1]> };
      const ch = body.changes[0]!;
      const mut = await decryptTabMutation(workspaceKey, ch);
      pushedRevisions.push({ mutationId: ch.mutationId, baseRevision: ch.baseRevision, type: mut.type });
      const rev = String(BigInt(ch.baseRevision) + 1n);
      return Response.json({ cursor: `epoch-v2.${rev}`, results: [{ changeId: ch.changeId, revision: rev }] });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-1", expiresAt: "2026-12-02T08:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };
  try {
    const { synchronizeTabs } = await import("../src/background/background.js");
    await synchronizeTabs();
    await new Promise((resolve) => setTimeout(resolve, 0));
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }

  assert.equal((local.get("candySyncStatusV1") as { code: string }).code, "current");
  assert.ok(updatedUrls.includes("https://example.com/remote-6"));
  assert.ok(pushedRevisions.some((p) => p.type === "navigate" && p.baseRevision === "6"));
  const mutState = local.get("candySyncTabMutationStateV2") as TabMutationState;
  assert.equal("stale-tomb" in mutState.tombstones, false);
  assert.equal(mutState.appliedMutationIds.includes("stale-mut"), false);
});

test("syncedTabCandyIds stores zero URLs or titles when tabs close while locked and emits close on unlock", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://locked-close.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.0", tabRevision: "0", protocolVersion: 2,
    v2Cursor: "epoch-v2.2", v2TabRevision: "2", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "device-token", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  let browserTabs = [
    { id: 1, windowId: 1, index: 0, groupId: -1, active: true, pinned: false, incognito: false, url: "https://secret.example/keep", title: "Secret Keep Title" },
    { id: 2, windowId: 1, index: 1, groupId: -1, active: false, pinned: false, incognito: false, url: "https://secret.example/closed", title: "Secret Closed Title" },
  ];
  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabIdentitiesV1", { "1": "uuid-keep-1", "2": "uuid-closed-2" }],
    ["candySyncSyncedTabIdsV1", ["uuid-keep-1", "uuid-closed-2"]],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => { for (const k of Array.isArray(key) ? key : [key]) values.delete(k); },
  });
  let runtimeListener: ((message: unknown, sender: unknown, respond: (value: unknown) => void) => boolean) | undefined;
  let removedListener: ((tabId: number) => void) | undefined;
  const event = { addListener: () => undefined };
  const fakeChrome = {
    alarms: { get: async () => ({ name: "candy-sync-periodic" }), create: async () => undefined, onAlarm: event },
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    runtime: {
      onInstalled: event, onStartup: event,
      onMessage: { addListener: (listener: typeof runtimeListener) => { runtimeListener = listener; } },
    },
    tabs: {
      query: async () => browserTabs,
      onCreated: event,
      onRemoved: { addListener: (listener: typeof removedListener) => { removedListener = listener; } },
      onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = fakeChrome;

  const pushed: Array<{ type: string; candyId?: string }> = [];
  const originalFetch = globalThis.fetch;
  const originalWebSocket = globalThis.WebSocket;
  class QuietWebSocket {
    readyState = 0;
    addEventListener(): void {}
    send(): void {}
    close(): void {}
  }
  globalThis.WebSocket = QuietWebSocket as unknown as typeof WebSocket;
  globalThis.fetch = async (input, init) => {
    const url = new URL(String(input));
    if (url.pathname === "/.well-known/candy-sync") return Response.json({
      protocol: "candy-sync", versions: [1, 2], allowHttp: false,
      features: ["e2ee", "tab-mutations-v2", "realtime"], limits: { payloadBytes: 1_048_576 },
    });
    if (url.pathname === "/v2/sync/pull") return Response.json({ changes: [], nextCursor: "epoch-v2.2", hasMore: false });
    if (url.pathname === "/v2/sync/push") {
      const body = JSON.parse(String(init?.body)) as { changes: Array<Parameters<typeof decryptTabMutation>[1]> };
      const mut = await decryptTabMutation(workspaceKey, body.changes[0]!);
      pushed.push({ type: mut.type, ...(mut.type === "close" ? { candyId: mut.candyId } : {}) });
      const rev = String(BigInt(body.changes[0]!.baseRevision) + 1n);
      return Response.json({ cursor: `epoch-v2.${rev}`, results: [{ changeId: body.changes[0]!.changeId, revision: rev }] });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-1", expiresAt: "2026-12-02T08:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };
  try {
    const { startBackground } = await import("../src/background/background.js");
    startBackground();
    await new Promise((resolve) => setTimeout(resolve, 20));

    await new Promise((resolve) => {
      assert.equal(runtimeListener?.({ type: "LOCK" }, {}, resolve), true);
    });
    assert.equal(session.has("candySyncSessionSecretsV1"), false);

    browserTabs = [browserTabs[0]!];
    removedListener?.(2);
    await new Promise((resolve) => setTimeout(resolve, 20));

    session.set("candySyncSessionSecretsV1", secrets);
    await new Promise((resolve) => {
      assert.equal(runtimeListener?.({ type: "UNLOCK" }, {}, resolve), true);
    });

    assert.ok(pushed.some((m) => m.type === "close" && m.candyId === "uuid-closed-2"));
    const persistedIds = local.get("candySyncSyncedTabIdsV1") as string[];
    assert.deepEqual(persistedIds, ["uuid-keep-1"]);
    const serialized = JSON.stringify(persistedIds);
    assert.equal(serialized.includes("secret.example"), false);
    assert.equal(serialized.includes("Secret"), false);
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }
});
