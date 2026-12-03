import assert from "node:assert/strict";
import test from "node:test";

import type { StoredSettings, TabDeltaOutbox, TabMutation, TabMutationState, VaultSecrets } from "../src/core/models.js";
import { decryptTabMutation, encryptTabCheckpoint, encryptTabMutation, encryptTabSnapshot, randomBytes } from "../src/crypto/crypto.js";
import { bytesToBase64Url } from "../src/crypto/encoding.js";
import { MAX_SYNCED_TAB_IDS, MAX_TAB_DELTA_OUTBOX_ITEMS } from "../src/storage/stores.js";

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
  const pushedMutations: Array<{ type: string; url?: string }> = [];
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
        revision: body.revision, compactedBeforeSequence: "4", cursor: `epoch-v2.${body.revision}`,
      });
    }
    if (url.pathname === "/v2/sync/push") {
      const body = JSON.parse(String(init?.body)) as { changes: Array<Parameters<typeof decryptTabMutation>[1]> };
      const mut = await decryptTabMutation(workspaceKey, body.changes[0]!);
      pushedMutations.push({ type: mut.type, ...(mut.type === "navigate" ? { url: mut.url } : {}) });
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
  assert.equal(stored.v2Cursor, "epoch-v2.7");
  assert.equal(stored.v2TabRevision, "7");
  assert.equal(uploadedCheckpointRevision, "7");
  assert.equal(pushedMutations.some((m) => m.type === "navigate" && m.url === "https://example.com/kept"), false);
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

test("handleRealtimeChange retires confirmed own-device mutation from outbox atomically with v2Cursor", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://rt-retire.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.0", tabRevision: "0", protocolVersion: 2,
    v2Cursor: "epoch-v2.1", v2TabRevision: "1", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "device-token-rt", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const ownMutation = {
    schemaVersion: 2 as const, mutationId: "own-mut-2", targetDeviceId: settings.deviceId,
    type: "navigate" as const, candyId: "tab-1", title: "Own", url: "https://own.example/",
  };
  const ownEnvelope = await encryptTabMutation(workspaceKey, {
    changeId: "own-change-2", mutationId: ownMutation.mutationId, workspaceId: settings.workspaceId,
    deviceId: settings.deviceId, entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "1", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, ownMutation);
  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabDeltaOutboxV2", {
      schemaVersion: 2,
      items: [{ envelope: ownEnvelope, mutationType: "navigate", candyId: "tab-1", createdAt: new Date(0).toISOString() }],
    }],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => { for (const k of Array.isArray(key) ? key : [key]) values.delete(k); },
  });
  const event = { addListener: () => undefined };
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = {
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    tabs: { query: async () => [], onCreated: event, onRemoved: event, onMoved: event, onUpdated: event },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;

  let wsListeners = new Map<string, Array<(e: unknown) => void>>();
  class CapturingWebSocket {
    readyState = 1;
    addEventListener(type: string, fn: (e: unknown) => void): void {
      wsListeners.set(type, [...(wsListeners.get(type) ?? []), fn]);
    }
    send(): void {}
    close(): void {}
  }
  const originalFetch = globalThis.fetch;
  const originalWebSocket = globalThis.WebSocket;
  globalThis.WebSocket = CapturingWebSocket as unknown as typeof WebSocket;
  globalThis.fetch = async (input) => {
    const url = new URL(String(input));
    if (url.pathname === "/.well-known/candy-sync") return Response.json({
      protocol: "candy-sync", versions: [1, 2], allowHttp: false,
      features: ["e2ee", "tab-mutations-v2", "realtime"], limits: { payloadBytes: 1_048_576 },
    });
    if (url.pathname === "/v2/sync/pull") {
      return Response.json({ changes: [], nextCursor: "epoch-v2.1", hasMore: false });
    }
    if (url.pathname === "/v2/sync/push") {
      return Response.json({ code: "timeout" }, { status: 504 });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-rt", expiresAt: "2026-12-02T08:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${url.pathname}`);
  };
  try {
    // First start realtime via a clean sync with empty outbox, then place pending item and deliver realtime echo.
    const savedOutbox = local.get("candySyncTabDeltaOutboxV2");
    local.set("candySyncTabDeltaOutboxV2", { schemaVersion: 2, items: [] });
    const { synchronizeTabsOnce } = await import("../src/background/background.js");
    await synchronizeTabsOnce();
    await new Promise((resolve) => setTimeout(resolve, 10));

    local.set("candySyncTabDeltaOutboxV2", savedOutbox);
    const frame = JSON.stringify({ type: "change", cursor: "epoch-v2.2", change: { ...ownEnvelope, revision: "2" } });
    for (const fn of wsListeners.get("message") ?? []) fn({ data: frame });
    await new Promise((resolve) => setTimeout(resolve, 20));
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }

  assert.equal((local.get("candySyncSettingsV1") as StoredSettings).v2Cursor, "epoch-v2.2");
  assert.deepEqual((local.get("candySyncTabDeltaOutboxV2") as TabDeltaOutbox).items, []);
});

test("v2 scrubs groupId to null when selection.groups is false and clears v2ReconciliationPending on checkpointless 410", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://no-groups.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.0", tabRevision: "0", protocolVersion: 2,
    v2Cursor: "epoch-v2.1", v2TabRevision: "1", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "device-token-ng", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabIdentitiesV1", { "1": "tab-grp-1" }],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => { for (const k of Array.isArray(key) ? key : [key]) values.delete(k); },
  });
  const event = { addListener: () => undefined };
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = {
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    tabs: {
      query: async () => [{
        id: 1, windowId: 1, index: 0, groupId: 7, active: true, pinned: false,
        incognito: false, url: "https://grouped.example/", title: "Grouped",
      }],
      onCreated: event, onRemoved: event, onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;

  const pushedGroupIds: Array<number | null> = [];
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
      if (url.searchParams.get("after") === "epoch-v2.1") return Response.json({ code: "cursor_reset" }, { status: 410 });
      return Response.json({ changes: [], nextCursor: "epoch-v2.0", hasMore: false, compactedBeforeSequence: "0" });
    }
    if (url.pathname === "/v2/sync/checkpoint" && (!init?.method || init.method === "GET")) {
      return Response.json({ code: "checkpoint_not_found" }, { status: 404 });
    }
    if (url.pathname === "/v2/sync/checkpoint" && init?.method === "PUT") {
      const body = JSON.parse(String(init.body)) as { revision: string };
      return Response.json({
        workspaceId: settings.workspaceId, targetDeviceId: settings.deviceId,
        revision: body.revision, compactedBeforeSequence: "0", cursor: `epoch-v2.${body.revision}`,
      });
    }
    if (url.pathname === "/v2/sync/push") {
      const body = JSON.parse(String(init?.body)) as { changes: Array<Parameters<typeof decryptTabMutation>[1]> };
      const mut = await decryptTabMutation(workspaceKey, body.changes[0]!);
      if (mut.type === "open") pushedGroupIds.push(mut.tab.groupId);
      const rev = String(BigInt(body.changes[0]!.baseRevision) + 1n);
      return Response.json({ cursor: `epoch-v2.${rev}`, results: [{ changeId: body.changes[0]!.changeId, revision: rev }] });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-ng", expiresAt: "2026-12-02T08:00:00Z" }, { status: 201 });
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

  assert.deepEqual(pushedGroupIds, [null]);
  const stored = local.get("candySyncSettingsV1") as StoredSettings;
  assert.equal(stored.v2Initialized, true);
  assert.equal(stored.v2ReconciliationPending, undefined);
});

test("LOCK during in-flight sync aborts tab mutations and preserves locked status", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://lock-race.sync.example/", username: "alice",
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
    deviceToken: "device-token-lock", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const local = new Map<string, unknown>([["candySyncSettingsV1", settings]]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => { for (const k of Array.isArray(key) ? key : [key]) values.delete(k); },
  });
  let runtimeListener: ((message: unknown, sender: unknown, respond: (value: unknown) => void) => boolean) | undefined;
  let releasePull!: () => void;
  let markPullStarted!: () => void;
  const pullReached = new Promise<void>((resolve) => { markPullStarted = resolve; });
  const pullBlocked = new Promise<void>((resolve) => { releasePull = resolve; });
  let mutatedTabs = false;
  const event = { addListener: () => undefined };
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = {
    alarms: { get: async () => ({ name: "candy-sync-periodic" }), create: async () => undefined, onAlarm: event },
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    runtime: {
      onInstalled: event, onStartup: event,
      onMessage: { addListener: (listener: typeof runtimeListener) => { runtimeListener = listener; } },
    },
    tabs: {
      query: async () => [],
      create: async () => { mutatedTabs = true; return { id: 99, incognito: false }; },
      onCreated: event, onRemoved: event, onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;

  const remoteOpen = await encryptTabMutation(workspaceKey, {
    changeId: "rem-open-1", mutationId: "rem-mut-1", workspaceId: settings.workspaceId,
    deviceId: "phone-1", entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "0", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, {
    schemaVersion: 2, mutationId: "rem-mut-1", targetDeviceId: settings.deviceId,
    type: "open", tab: {
      candyId: "tab-after-lock", windowId: 1, index: 0, groupId: null,
      active: false, pinned: false, title: "After Lock", url: "https://after-lock.example/",
    },
  });

  const originalFetch = globalThis.fetch;
  globalThis.fetch = async (input) => {
    const url = new URL(String(input));
    if (url.pathname === "/.well-known/candy-sync") return Response.json({
      protocol: "candy-sync", versions: [1, 2], allowHttp: false,
      features: ["e2ee", "tab-mutations-v2", "realtime"], limits: { payloadBytes: 1_048_576 },
    });
    if (url.pathname === "/v2/sync/pull") {
      markPullStarted();
      await pullBlocked;
      return Response.json({ changes: [{ ...remoteOpen, revision: "1" }], nextCursor: "epoch-v2.1", hasMore: false });
    }
    throw new Error(`Unexpected ${url.pathname}`);
  };
  try {
    const { startBackground, synchronizeTabs } = await import("../src/background/background.js");
    startBackground();
    const syncRun = synchronizeTabs();
    await pullReached;

    const lockDone = new Promise<void>((resolve) => {
      assert.equal(runtimeListener?.({ type: "LOCK" }, {}, () => resolve()), true);
    });
    releasePull();
    await Promise.all([syncRun, lockDone]);
  } finally {
    globalThis.fetch = originalFetch;
    workspaceKey.fill(0);
  }

  assert.equal(mutatedTabs, false);
  assert.equal((local.get("candySyncStatusV1") as { code: string }).code, "locked");
});

test("v2 outbox overflow preserves v2ReconciliationPending until outbox drains and reconciles overflowed tab on follow-up pass", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://overflow.sync.example/", username: "alice",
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
    deviceToken: "device-token-overflow", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };

  const fullOutboxItems: TabDeltaOutbox["items"] = [];
  for (let i = 0; i < MAX_TAB_DELTA_OUTBOX_ITEMS; i += 1) {
    const candyId = i % 2 === 0 ? "tab-a" : "tab-b";
    const mutation: TabMutation = {
      schemaVersion: 2,
      mutationId: `pre-mut-${i}`,
      targetDeviceId: settings.deviceId,
      type: "navigate",
      candyId,
      title: `Step ${i}`,
      url: `https://example.com/${candyId}/${i}`,
    };
    const envelope = await encryptTabMutation(workspaceKey, {
      changeId: `pre-chg-${i}`,
      mutationId: mutation.mutationId,
      workspaceId: settings.workspaceId,
      deviceId: settings.deviceId,
      entity: "tabs",
      entityId: settings.deviceId,
      operation: "delta",
      baseRevision: String(i),
      schemaVersion: 2,
      cryptoVersion: 1,
      keyVersion: 1,
    }, mutation);
    fullOutboxItems.push({
      envelope,
      mutationType: "navigate",
      candyId,
      createdAt: "2026-12-03T00:00:00Z",
    });
  }

  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabDeltaOutboxV2", { schemaVersion: 2, items: fullOutboxItems } satisfies TabDeltaOutbox],
    ["candySyncSyncedTabIdsV1", ["tab-a", "tab-b"]],
    ["candySyncTabIdentitiesV1", { "1": "tab-a", "2": "tab-b", "3": "tab-overflow" }],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => { for (const k of Array.isArray(key) ? key : [key]) values.delete(k); },
  });

  let onCreatedListener: ((tab: chrome.tabs.Tab) => void) | undefined;
  const event = { addListener: () => undefined };
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = {
    alarms: { get: async () => ({ name: "candy-sync-periodic" }), create: async () => undefined, onAlarm: event },
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    runtime: { onInstalled: event, onStartup: event, onMessage: event },
    tabs: {
      query: async () => [
        { id: 1, windowId: 1, index: 0, groupId: -1, active: true, pinned: false, incognito: false, url: "https://example.com/tab-a/final", title: "Tab A" },
        { id: 2, windowId: 1, index: 1, groupId: -1, active: false, pinned: false, incognito: false, url: "https://example.com/tab-b/final", title: "Tab B" },
        { id: 3, windowId: 1, index: 2, groupId: -1, active: false, pinned: false, incognito: false, url: "https://overflow.example/", title: "Overflow Tab" },
      ],
      onCreated: { addListener: (listener: (tab: chrome.tabs.Tab) => void) => { onCreatedListener = listener; } },
      onRemoved: event, onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;

  let online = false;
  let pullCount = 0;
  let serverRevision = 0n;
  const pushedMutations: TabMutation[] = [];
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
    if (!online) throw new Error("network offline");
    const url = new URL(String(input));
    if (url.pathname === "/.well-known/candy-sync") {
      return Response.json({
        protocol: "candy-sync", versions: [1, 2], allowHttp: false,
        // Intentionally omit v2-checkpoints to prove overflow recovery does not depend on checkpoints.
        features: ["e2ee", "tab-mutations-v2", "realtime"], limits: { payloadBytes: 1_048_576 },
      });
    }
    if (url.pathname === "/v2/sync/pull") {
      pullCount += 1;
      return Response.json({ changes: [], nextCursor: `epoch-v2.${serverRevision}`, hasMore: false });
    }
    if (url.pathname === "/v2/sync/push") {
      const body = JSON.parse(String(init?.body)) as { changes: Array<Parameters<typeof decryptTabMutation>[1]> };
      const change = body.changes[0]!;
      assert.equal(BigInt(change.baseRevision), serverRevision);
      const mutation = await decryptTabMutation(workspaceKey, change);
      pushedMutations.push(mutation);
      serverRevision += 1n;
      return Response.json({
        cursor: `epoch-v2.${serverRevision}`,
        results: [{ changeId: change.changeId, revision: serverRevision.toString() }],
      });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-overflow", expiresAt: "2026-12-03T08:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };

  try {
    const { startBackground, synchronizeTabs } = await import("../src/background/background.js");
    startBackground();
    assert.ok(onCreatedListener);

    // Local tab creation hits the full outbox cap while offline and flags v2ReconciliationPending.
    onCreatedListener({
      id: 3, windowId: 1, index: 2, groupId: -1, active: false, pinned: false,
      incognito: false, url: "https://overflow.example/", title: "Overflow Tab",
    } as chrome.tabs.Tab);
    await synchronizeTabs();

    assert.equal((local.get("candySyncTabDeltaOutboxV2") as TabDeltaOutbox).items.length, MAX_TAB_DELTA_OUTBOX_ITEMS);
    assert.equal((local.get("candySyncSettingsV1") as StoredSettings).v2ReconciliationPending, true);
    assert.deepEqual(local.get("candySyncSyncedTabIdsV1"), ["tab-a", "tab-b"]);

    // Coming online drains the 2,001-item outbox on pass 1 while preserving v2ReconciliationPending,
    // then immediately reconciles and pushes the overflowed tab on pass 2.
    online = true;
    await synchronizeTabs();
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }

  assert.ok(pullCount >= 2, `expected follow-up sync pass after outbox drain, got ${pullCount} pull(s)`);
  assert.ok(
    pushedMutations.some((mutation) => mutation.type === "open" && mutation.tab.candyId === "tab-overflow" && mutation.tab.url === "https://overflow.example/"),
    "expected overflowed tab open delta to be reconciled and pushed after outbox drain",
  );
  assert.deepEqual((local.get("candySyncTabDeltaOutboxV2") as TabDeltaOutbox).items, []);
  const stored = local.get("candySyncSettingsV1") as StoredSettings;
  assert.equal(stored.v2ReconciliationPending, undefined);
  assert.ok((local.get("candySyncSyncedTabIdsV1") as string[]).includes("tab-overflow"));
});

test("v2 recovers v1->v2 migrated head revision from /v1/sync/snapshot after 410 + 404 checkpoint without 409 loop", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://v1v2-410.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.5", tabRevision: "5", protocolVersion: 2,
    v2Cursor: "epoch-v2.1", v2TabRevision: "5", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "device-token-v1v2", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const v1Snapshot = await encryptTabSnapshot(workspaceKey, {
    changeId: "v1-snap-5", deviceId: settings.deviceId, entity: "tabs", entityId: settings.deviceId,
    operation: "snapshot", baseRevision: "4", schemaVersion: 1, cryptoVersion: 1, keyVersion: 1,
  }, {
    schemaVersion: 1,
    capturedAt: "2026-12-03T10:00:00Z",
    tabs: [{
      candyId: "tab-v1", windowId: 1, index: 0, groupId: null,
      active: true, pinned: false, title: "Old V1", url: "https://v1.example/",
    }],
  });

  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabIdentitiesV1", { "1": "tab-v1", "2": "tab-new" }],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => { for (const k of Array.isArray(key) ? key : [key]) values.delete(k); },
  });
  const event = { addListener: () => undefined };
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = {
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    tabs: {
      query: async () => [
        { id: 1, windowId: 1, index: 0, groupId: -1, active: true, pinned: false, incognito: false, url: "https://v1.example/", title: "Old V1" },
        { id: 2, windowId: 1, index: 1, groupId: -1, active: false, pinned: false, incognito: false, url: "https://new.example/", title: "New Tab" },
      ],
      onCreated: event, onRemoved: event, onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;

  let serverRevision = 5n;
  let conflictCount = 0;
  const pushedBaseRevisions: string[] = [];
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
    if (url.pathname === "/.well-known/candy-sync") {
      return Response.json({
        protocol: "candy-sync", versions: [1, 2], allowHttp: false,
        features: ["e2ee", "encrypted-snapshot", "tab-mutations-v2", "v2-checkpoints", "realtime"],
        limits: { payloadBytes: 1_048_576 },
      });
    }
    if (url.pathname === "/v2/sync/pull") {
      if (url.searchParams.get("after") === "epoch-v2.1") {
        return Response.json({ code: "cursor_reset" }, { status: 410 });
      }
      return Response.json({ changes: [], nextCursor: "epoch-v2.2", hasMore: false, compactedBeforeSequence: "2" });
    }
    if (url.pathname === "/v2/sync/checkpoint" && (!init?.method || init.method === "GET")) {
      return Response.json({ code: "checkpoint_not_found" }, { status: 404 });
    }
    if (url.pathname === "/v1/sync/snapshot") {
      return Response.json({
        cursor: "epoch-v1.5",
        changes: [],
        tabSnapshots: [{ ...v1Snapshot, revision: "5" }],
      });
    }
    if (url.pathname === "/v2/sync/push") {
      const body = JSON.parse(String(init?.body)) as { changes: Array<{ changeId: string; baseRevision: string }> };
      const change = body.changes[0]!;
      pushedBaseRevisions.push(change.baseRevision);
      if (BigInt(change.baseRevision) !== serverRevision) {
        conflictCount += 1;
        return Response.json({ code: "revision_conflict" }, { status: 409 });
      }
      serverRevision += 1n;
      return Response.json({
        cursor: `epoch-v2.${serverRevision}`,
        results: [{ changeId: change.changeId, revision: serverRevision.toString() }],
      });
    }
    if (url.pathname === "/v2/sync/checkpoint" && init?.method === "PUT") {
      const body = JSON.parse(String(init.body)) as { revision: string };
      return Response.json({
        workspaceId: settings.workspaceId, targetDeviceId: settings.deviceId,
        revision: body.revision, compactedBeforeSequence: "0", cursor: `epoch-v2.${serverRevision}`,
      });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-v1v2", expiresAt: "2026-12-03T12:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };
  try {
    const { synchronizeTabs } = await import("../src/background/background.js");
    await synchronizeTabs();
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }

  assert.equal(conflictCount, 0, "expected zero 409 conflicts after hydrating v1 snapshot revision");
  assert.equal(pushedBaseRevisions[0], "5");
  const stored = local.get("candySyncSettingsV1") as StoredSettings;
  assert.ok(BigInt(stored.v2TabRevision ?? "0") > 5n);
  assert.equal(stored.v2ReconciliationPending, undefined);
});

test("v2 409 revision_conflict recovers server revision from /v1/sync/snapshot and stops cleanly if unrecoverable", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://v1v2-409.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.1", tabRevision: "1", protocolVersion: 2,
    v2Cursor: "epoch-v2.0", v2TabRevision: "1", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "device-token-409", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const pendingMutation = {
    schemaVersion: 2 as const, mutationId: "mut-409-nav", targetDeviceId: settings.deviceId,
    type: "navigate" as const, candyId: "tab-1", title: "Updated", url: "https://updated.example/",
  };
  const staleEnvelope = await encryptTabMutation(workspaceKey, {
    changeId: "ch-409-stale", mutationId: pendingMutation.mutationId,
    workspaceId: settings.workspaceId, deviceId: settings.deviceId,
    entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "1", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, pendingMutation);
  const v1Snapshot = await encryptTabSnapshot(workspaceKey, {
    changeId: "v1-snap-5-conflict", deviceId: "other-device", entity: "tabs", entityId: settings.deviceId,
    operation: "snapshot", baseRevision: "4", schemaVersion: 1, cryptoVersion: 1, keyVersion: 1,
  }, {
    schemaVersion: 1,
    capturedAt: "2026-12-03T10:00:00Z",
    tabs: [{
      candyId: "tab-1", windowId: 1, index: 0, groupId: null,
      active: true, pinned: false, title: "Remote V1", url: "https://remote-v1.example/",
    }],
  });

  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabDeltaOutboxV2", {
      schemaVersion: 2,
      items: [{ envelope: staleEnvelope, mutationType: "navigate", candyId: "tab-1", createdAt: "2026-12-03T10:00:00Z" }],
    } satisfies TabDeltaOutbox],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => { for (const k of Array.isArray(key) ? key : [key]) values.delete(k); },
  });
  const event = { addListener: () => undefined };
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = {
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    tabs: {
      query: async () => [{ id: 1, windowId: 1, index: 0, groupId: -1, active: true, pinned: false, incognito: false, url: "https://updated.example/", title: "Updated" }],
      onCreated: event, onRemoved: event, onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;

  let serverRevision = 5n;
  let pushAttempts = 0;
  let mode: "recoverable" | "unrecoverable" = "recoverable";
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
    if (url.pathname === "/.well-known/candy-sync") {
      return Response.json({
        protocol: "candy-sync", versions: [1, 2], allowHttp: false,
        features: ["e2ee", "encrypted-snapshot", "tab-mutations-v2", "v2-checkpoints", "realtime"],
        limits: { payloadBytes: 1_048_576 },
      });
    }
    if (url.pathname === "/v2/sync/pull") {
      return Response.json({ changes: [], nextCursor: `epoch-v2.${serverRevision}`, hasMore: false, compactedBeforeSequence: "0" });
    }
    if (url.pathname === "/v2/sync/checkpoint" && (!init?.method || init.method === "GET")) {
      return Response.json({ code: "checkpoint_not_found" }, { status: 404 });
    }
    if (url.pathname === "/v1/sync/snapshot") {
      return Response.json({
        cursor: "epoch-v1.5",
        changes: [],
        tabSnapshots: mode === "recoverable" ? [{ ...v1Snapshot, revision: "5" }] : [],
      });
    }
    if (url.pathname === "/v2/sync/push") {
      pushAttempts += 1;
      const body = JSON.parse(String(init?.body)) as { changes: Array<{ changeId: string; baseRevision: string }> };
      const change = body.changes[0]!;
      if (mode === "unrecoverable" || BigInt(change.baseRevision) !== serverRevision) {
        return Response.json({ code: "revision_conflict" }, { status: 409 });
      }
      serverRevision += 1n;
      return Response.json({
        cursor: `epoch-v2.${serverRevision}`,
        results: [{ changeId: change.changeId, revision: serverRevision.toString() }],
      });
    }
    if (url.pathname === "/v2/sync/checkpoint" && init?.method === "PUT") {
      const body = JSON.parse(String(init.body)) as { revision: string };
      return Response.json({
        workspaceId: settings.workspaceId, targetDeviceId: settings.deviceId,
        revision: body.revision, compactedBeforeSequence: "0", cursor: `epoch-v2.${serverRevision}`,
      });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-409", expiresAt: "2026-12-03T12:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };
  try {
    const { synchronizeTabs } = await import("../src/background/background.js");
    // Part 1: recoverable 409 -> recovers rev 5 from /v1/sync/snapshot, rebases, pushes rev 6.
    await synchronizeTabs();
    assert.equal(pushAttempts, 2);
    const recoveredSettings = local.get("candySyncSettingsV1") as StoredSettings;
    assert.equal(recoveredSettings.v2TabRevision, "6");
    assert.deepEqual((local.get("candySyncTabDeltaOutboxV2") as TabDeltaOutbox).items, []);

    // Part 2: unrecoverable 409 -> fails cleanly in a single push attempt without spinning.
    mode = "unrecoverable";
    pushAttempts = 0;
    const stuckEnvelope = await encryptTabMutation(workspaceKey, {
      changeId: "ch-409-stuck", mutationId: "mut-409-stuck",
      workspaceId: settings.workspaceId, deviceId: settings.deviceId,
      entity: "tabs", entityId: settings.deviceId, operation: "delta",
      baseRevision: "6", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
    }, { ...pendingMutation, mutationId: "mut-409-stuck" });
    local.set("candySyncTabDeltaOutboxV2", {
      schemaVersion: 2,
      items: [{ envelope: stuckEnvelope, mutationType: "navigate", candyId: "tab-1", createdAt: "2026-12-03T10:01:00Z" }],
    } satisfies TabDeltaOutbox);
    await synchronizeTabs();
    assert.equal(pushAttempts, 1, "unrecoverable 409 must not spin in repeated sync passes");
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }
});

test("reconcileV2AfterOptIn caps MAX_SYNCED_TAB_IDS to 1000 and persists partial close/open progress on outbox overflow", async () => {
  assert.equal(MAX_SYNCED_TAB_IDS, 1_000);
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://partial-overflow.sync.example/", username: "alice",
    deviceName: "Desktop", deviceIconId: "computer", workspaceId: "workspace-1",
    deviceId: "desktop-1", cursor: "epoch-v1.0", tabRevision: "0", protocolVersion: 2,
    v2Cursor: "epoch-v2.0", v2TabRevision: "0", v2Initialized: true,
    v2ReconciliationPending: true,
    v2DisabledTabIds: ["old-1", "old-2", "old-3"],
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey), devicePrivateKeyPkcs8: bytesToBase64Url(randomBytes(64)),
    deviceToken: "device-token-partial", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };

  // Pre-fill outbox so exactly 2 reconciliation drafts (close old-1, close old-2) fit before overflow on close old-3.
  const prefillCount = MAX_TAB_DELTA_OUTBOX_ITEMS - 2;
  const existingItems: TabDeltaOutbox["items"] = [];
  for (let i = 0; i < prefillCount; i += 1) {
    const candyId = i % 2 === 0 ? "existing-a" : "existing-b";
    const mutation = {
      schemaVersion: 2 as const, mutationId: `prefill-${i}`, targetDeviceId: settings.deviceId,
      type: "navigate" as const, candyId, title: `Prefill ${i}`, url: `https://example.com/p/${i}`,
    };
    const envelope = await encryptTabMutation(workspaceKey, {
      changeId: `ch-prefill-${i}`, mutationId: mutation.mutationId,
      workspaceId: settings.workspaceId, deviceId: settings.deviceId,
      entity: "tabs", entityId: settings.deviceId, operation: "delta",
      baseRevision: String(i), schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
    }, mutation);
    existingItems.push({ envelope, mutationType: "navigate", candyId, createdAt: "2026-12-03T00:00:00Z" });
  }

  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabDeltaOutboxV2", { schemaVersion: 2, items: existingItems } satisfies TabDeltaOutbox],
    ["candySyncTabIdentitiesV1", { "1": "new-1" }],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => { for (const k of Array.isArray(key) ? key : [key]) values.delete(k); },
  });
  const event = { addListener: () => undefined };
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = {
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    tabs: {
      query: async () => [{
        id: 1, windowId: 1, index: 0, groupId: -1, active: true, pinned: false,
        incognito: false, url: "https://new-1.example/", title: "New 1",
      }],
      onCreated: event, onRemoved: event, onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;

  let serverRevision = 0n;
  const pushedCloses: string[] = [];
  const pushedOpens: string[] = [];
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
    if (url.pathname === "/.well-known/candy-sync") {
      return Response.json({
        protocol: "candy-sync", versions: [1, 2], allowHttp: false,
        features: ["e2ee", "tab-mutations-v2", "realtime"], limits: { payloadBytes: 1_048_576 },
      });
    }
    if (url.pathname === "/v2/sync/pull") {
      return Response.json({ changes: [], nextCursor: `epoch-v2.${serverRevision}`, hasMore: false });
    }
    if (url.pathname === "/v2/sync/push") {
      const body = JSON.parse(String(init?.body)) as { changes: Array<Parameters<typeof decryptTabMutation>[1]> };
      const change = body.changes[0]!;
      const mut = await decryptTabMutation(workspaceKey, change);
      if (mut.type === "close") pushedCloses.push(mut.candyId);
      if (mut.type === "open") pushedOpens.push(mut.tab.candyId);
      serverRevision += 1n;
      return Response.json({
        cursor: `epoch-v2.${serverRevision}`,
        results: [{ changeId: change.changeId, revision: serverRevision.toString() }],
      });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-partial", expiresAt: "2026-12-03T12:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };
  try {
    const { synchronizeTabs } = await import("../src/background/background.js");
    await synchronizeTabs();
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }

  // old-1 and old-2 were closed on pass 1 and removed from v2DisabledTabIds, so they must NOT be resent on pass 2!
  assert.deepEqual(pushedCloses, ["old-1", "old-2", "old-3"]);
  assert.deepEqual(pushedOpens, ["new-1"]);
  const stored = local.get("candySyncSettingsV1") as StoredSettings;
  assert.equal(stored.v2ReconciliationPending, undefined);
  assert.equal(stored.v2DisabledTabIds, undefined);
});

test("409 recovery does not resurrect a single-item outbox entry retired by pullV2", async () => {
  const workspaceKey = randomBytes(32);
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://retire-409.sync.example/", username: "alice",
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
    deviceToken: "device-token-retire-409", workspaceId: settings.workspaceId, deviceId: settings.deviceId,
  };
  const mutation = {
    schemaVersion: 2 as const, mutationId: "mut-already-committed", targetDeviceId: settings.deviceId,
    type: "navigate" as const, candyId: "tab-1", title: "Committed", url: "https://committed.example/",
  };
  const envelope = await encryptTabMutation(workspaceKey, {
    changeId: "ch-retry-new-id", mutationId: mutation.mutationId,
    workspaceId: settings.workspaceId, deviceId: settings.deviceId,
    entity: "tabs", entityId: settings.deviceId, operation: "delta",
    baseRevision: "0", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
  }, mutation);
  const committedDelta = {
    ...await encryptTabMutation(workspaceKey, {
      changeId: "ch-original-committed", mutationId: mutation.mutationId,
      workspaceId: settings.workspaceId, deviceId: settings.deviceId,
      entity: "tabs", entityId: settings.deviceId, operation: "delta",
      baseRevision: "0", schemaVersion: 2, cryptoVersion: 1, keyVersion: 1,
    }, mutation),
    revision: "1",
  };

  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncTabDeltaOutboxV2", {
      schemaVersion: 2,
      items: [{ envelope, mutationType: "navigate", candyId: "tab-1", createdAt: "2026-12-03T10:00:00Z" }],
    } satisfies TabDeltaOutbox],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => { for (const k of Array.isArray(key) ? key : [key]) values.delete(k); },
  });
  const event = { addListener: () => undefined };
  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = {
    permissions: { contains: async () => true, onAdded: event, onRemoved: event },
    tabs: {
      query: async () => [{
        id: 1, windowId: 1, index: 0, groupId: -1, active: true, pinned: false,
        incognito: false, url: "https://committed.example/", title: "Committed",
      }],
      onCreated: event, onRemoved: event, onMoved: event, onUpdated: event,
    },
    storage: { local: area(local), session: area(session) },
  } as unknown as typeof chrome;

  let pullCount = 0;
  const pushedMutationIds: string[] = [];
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
    if (url.pathname === "/.well-known/candy-sync") {
      return Response.json({
        protocol: "candy-sync", versions: [1, 2], allowHttp: false,
        features: ["e2ee", "tab-mutations-v2", "realtime"], limits: { payloadBytes: 1_048_576 },
      });
    }
    if (url.pathname === "/v2/sync/pull") {
      pullCount += 1;
      // Pass 1 initial pull sees nothing yet; pull inside 409 recovery sees the committed own-device delta.
      if (pullCount === 1) {
        return Response.json({ changes: [], nextCursor: "epoch-v2.0", hasMore: false });
      }
      if (url.searchParams.get("after") === "epoch-v2.0") {
        return Response.json({ changes: [committedDelta], nextCursor: "epoch-v2.1", hasMore: false });
      }
      return Response.json({ changes: [], nextCursor: "epoch-v2.1", hasMore: false });
    }
    if (url.pathname === "/v2/sync/push") {
      const body = JSON.parse(String(init?.body)) as { changes: Array<{ mutationId: string }> };
      pushedMutationIds.push(body.changes[0]!.mutationId);
      // First push hits 409 because the mutation was already committed under rev 1.
      return Response.json({ code: "revision_conflict" }, { status: 409 });
    }
    if (url.pathname === "/v2/realtime/tickets") {
      return Response.json({ ticket: "ticket-retire-409", expiresAt: "2026-12-03T12:00:00Z" }, { status: 201 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };
  try {
    const { synchronizeTabs } = await import("../src/background/background.js");
    await synchronizeTabs();
  } finally {
    globalThis.fetch = originalFetch;
    globalThis.WebSocket = originalWebSocket;
    workspaceKey.fill(0);
  }

  // Push attempted only once (the initial 409); after pullV2 retired the 1-item outbox, it must stay empty and never re-push!
  assert.deepEqual(pushedMutationIds, ["mut-already-committed"]);
  assert.deepEqual((local.get("candySyncTabDeltaOutboxV2") as TabDeltaOutbox).items, []);
  const stored = local.get("candySyncSettingsV1") as StoredSettings;
  assert.equal(stored.v2TabRevision, "1");
  assert.equal(stored.v2Cursor, "epoch-v2.1");
});
