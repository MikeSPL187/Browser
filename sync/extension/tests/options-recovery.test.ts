import assert from "node:assert/strict";
import test from "node:test";

import type { StoredSettings, VaultSecrets } from "../src/core/models.js";
import { encryptDeviceIcon, encryptDeviceName, generateDeviceIdentity, randomBytes } from "../src/crypto/crypto.js";
import { bytesToBase64Url } from "../src/crypto/encoding.js";

test("options UI shows 401 auth recovery, revokes device via DELETE, and disconnect clears all local keys and host permission", async () => {
  const workspaceKey = randomBytes(32);
  const idSelf = await generateDeviceIdentity();
  const idOther = await generateDeviceIdentity();
  const workspaceId = "wsp_1";
  const settings: StoredSettings = {
    schemaVersion: 1, endpoint: "https://options.sync.example/", username: "alice",
    deviceName: "This Browser", deviceIconId: "computer", workspaceId,
    deviceId: "dev-self", cursor: "epoch.1", tabRevision: "1", protocolVersion: 2,
    v2Cursor: "epoch.1", v2TabRevision: "1", v2Initialized: true,
    selection: { tabs: true, bookmarks: false, groups: false },
    vault: {
      cryptoVersion: 1,
      kdf: { name: "argon2id", salt: "AAAAAAAAAAAAAAAAAAAAAA", memoryKiB: 65_536, iterations: 3, parallelism: 1 },
      nonce: "AAAAAAAAAAAAAAAA", ciphertext: "AAAAAAAAAAAAAAAAAAAAAA",
    },
  };
  const secrets: VaultSecrets = {
    workspaceKey: bytesToBase64Url(workspaceKey),
    devicePrivateKeyPkcs8: bytesToBase64Url(idSelf.privateKeyPkcs8),
    deviceToken: "tok-self", workspaceId, deviceId: "dev-self",
  };
  const encNameSelf = await encryptDeviceName(workspaceKey, workspaceId, idSelf.fingerprint, "This Browser");
  const encIconSelf = await encryptDeviceIcon(workspaceKey, workspaceId, idSelf.fingerprint, { schemaVersion: 1, catalogId: "computer", accentHue: 10 });
  const encNameOther = await encryptDeviceName(workspaceKey, workspaceId, idOther.fingerprint, "Phone Peer");
  const encIconOther = await encryptDeviceIcon(workspaceKey, workspaceId, idOther.fingerprint, { schemaVersion: 1, catalogId: "phone", accentHue: 20 });

  const local = new Map<string, unknown>([
    ["candySyncSettingsV1", settings],
    ["candySyncStatusV1", { code: "auth-error", message: "Device auth failed", updatedAt: "2026-12-02T07:00:00Z" }],
    ["candySyncTabIdentitiesV1", { "1": "uuid-1" }],
    ["candySyncTabDeltaOutboxV2", { schemaVersion: 2, items: [] }],
    ["candySyncTabMutationStateV2", { schemaVersion: 2, tabs: {}, tombstones: {}, appliedMutationIds: [] }],
    ["candySyncSyncedTabIdsV1", ["uuid-1"]],
  ]);
  const session = new Map<string, unknown>([["candySyncSessionSecretsV1", secrets]]);
  const area = (values: Map<string, unknown>) => ({
    get: async (key: string) => ({ [key]: values.get(key) }),
    set: async (items: Record<string, unknown>) => { for (const [k, v] of Object.entries(items)) values.set(k, v); },
    remove: async (key: string | string[]) => { for (const k of Array.isArray(key) ? key : [key]) values.delete(k); },
  });

  type Listener = (event?: unknown) => unknown;
  class FakeElement {
    id = "";
    value = "";
    checked = false;
    disabled = false;
    hidden = false;
    required = false;
    textContent = "";
    className = "";
    title = "";
    autocomplete = "";
    dataset: Record<string, string> = {};
    children: FakeElement[] = [];
    listeners = new Map<string, Listener[]>();
    constructor(readonly tagName = "DIV") {}
    addEventListener(type: string, fn: Listener): void {
      const list = this.listeners.get(type) ?? [];
      list.push(fn);
      this.listeners.set(type, list);
    }
    async trigger(type: string, event: unknown = { preventDefault() {} }): Promise<void> {
      for (const fn of this.listeners.get(type) ?? []) await fn(event);
    }
    attrs = new Map<string, string>();
    setAttribute(name: string, value: string): void { this.attrs.set(name, value); }
    getAttribute(name: string): string | null { return this.attrs.get(name) ?? null; }
    focus(): void {}
    append(...nodes: FakeElement[]): void { this.children.push(...nodes); }
    replaceChildren(...nodes: FakeElement[]): void { this.children = [...nodes]; }
  }
  const elements = new Map<string, FakeElement>();
  for (const id of [
    "setup-form", "endpoint", "username", "password", "device-name", "device-icon",
    "passphrase", "passphrase-confirmation", "confirmation-field", "acknowledge-row", "acknowledge",
    "sync-tabs", "sync-bookmarks", "sync-groups", "connect", "unlock", "save-selection",
    "sync-now", "lock", "disconnect", "disconnect-confirm", "confirm-disconnect", "cancel-disconnect",
    "auth-recovery-banner", "feedback", "status-card", "status-code", "status-message",
    "transport-warning", "devices", "devices-nav-link", "refresh-devices", "devices-locked-hint", "devices-list",
    "revoke-box", "revoke-target-label", "revoke-password", "confirm-revoke", "cancel-revoke", "devices-feedback",
  ]) {
    const el = new FakeElement();
    el.id = id;
    elements.set(id, el);
  }
  const removedOrigins: string[] = [];
  const deletedDevices: string[] = [];
  let otherStatus: "active" | "revoked" = "active";

  const { clearAllSyncData } = await import("../src/storage/stores.js");
  const fakeChrome = {
    permissions: {
      remove: async (opts: { origins?: string[] }) => {
        removedOrigins.push(...(opts.origins ?? []));
        return true;
      },
    },
    runtime: {
      sendMessage: async (msg: { type: string }) => {
        if (msg.type === "DISCONNECT") {
          await clearAllSyncData();
          return { ok: true };
        }
        return { ok: true };
      },
    },
    storage: {
      local: area(local),
      session: area(session),
      onChanged: { addListener: () => undefined },
    },
  } as unknown as typeof chrome;

  const originalChrome = (globalThis as typeof globalThis & { chrome?: typeof chrome }).chrome;
  const originalDocument = (globalThis as typeof globalThis & { document?: Document }).document;
  const originalFetch = globalThis.fetch;

  (globalThis as typeof globalThis & { chrome: typeof chrome }).chrome = fakeChrome;
  (globalThis as typeof globalThis & { document: Document }).document = {
    getElementById: (id: string) => elements.get(id) ?? null,
    createElement: (tag: string) => new FakeElement(tag.toUpperCase()),
  } as unknown as Document;
  globalThis.fetch = async (input, init) => {
    const url = new URL(String(input));
    if (url.pathname === "/.well-known/candy-sync") return Response.json({
      protocol: "candy-sync", versions: [1, 2], allowHttp: false,
      features: ["e2ee", "tab-mutations-v2", "realtime", "encrypted-device-icons"], limits: { payloadBytes: 1_048_576 },
    });
    if (url.pathname === "/v1/devices" && (!init?.method || init.method === "GET")) {
      return Response.json({
        devices: [
          {
            deviceId: "dev-self", publicKeyAlgorithm: "ECDH-P256-SPKI",
            publicKey: bytesToBase64Url(idSelf.publicKeySpki),
            encryptedName: encNameSelf, encryptedIcon: encIconSelf,
            capabilities: ["tabs"], status: "active",
            createdAt: "2026-12-02T07:00:00Z", lastSeenAt: "2026-12-02T07:00:00Z",
          },
          {
            deviceId: "dev-other", publicKeyAlgorithm: "ECDH-P256-SPKI",
            publicKey: bytesToBase64Url(idOther.publicKeySpki),
            encryptedName: encNameOther, encryptedIcon: encIconOther,
            capabilities: ["tabs"], status: otherStatus,
            createdAt: "2026-12-02T07:00:00Z", lastSeenAt: "2026-12-02T07:00:00Z",
          },
        ],
      });
    }
    if (url.pathname === "/v1/devices/dev-other" && init?.method === "DELETE") {
      assert.match(String(new Headers(init.headers).get("Authorization")), /^Basic /u);
      deletedDevices.push("dev-other");
      otherStatus = "revoked";
      return new Response(null, { status: 204 });
    }
    throw new Error(`Unexpected ${init?.method} ${url.pathname}`);
  };

  try {
    await import("../src/entrypoints/options.js");
    await new Promise((resolve) => setTimeout(resolve, 40));
    await elements.get("refresh-devices")!.trigger("click");

    assert.equal(elements.get("auth-recovery-banner")!.hidden, false);
    assert.equal(elements.get("disconnect")!.hidden, false);

    const listItems = elements.get("devices-list")!.children;
    assert.equal(listItems.length, 2);
    assert.equal(elements.get("devices-nav-link")!.hidden, false);
    const otherActions = listItems[1]!.children[1]!;
    const revokeBtn = otherActions.children[1]!;
    assert.equal(revokeBtn.getAttribute("aria-label"), "Revoke Phone Peer");
    await revokeBtn.trigger("click");
    assert.equal(elements.get("revoke-box")!.hidden, false);
    elements.get("revoke-password")!.value = "server-password-16plus";
    await elements.get("confirm-revoke")!.trigger("click");
    assert.deepEqual(deletedDevices, ["dev-other"]);

    await elements.get("disconnect")!.trigger("click");
    assert.equal(elements.get("disconnect-confirm")!.hidden, false);
    await elements.get("confirm-disconnect")!.trigger("click");

    assert.equal(local.size, 0, `Expected all local keys cleared, remaining: ${[...local.keys()]}`);
    assert.equal(session.size, 0);
    assert.deepEqual(removedOrigins, ["https://options.sync.example/*"]);
    assert.equal(elements.get("connect")!.hidden, false);
    assert.equal(elements.get("devices-nav-link")!.hidden, true);

    // Clicking Lock while unconfigured must NOT overwrite status with 'locked'.
    await elements.get("lock")!.trigger("click");
    assert.equal(local.has("candySyncStatusV1"), false);

    // Submitting setup with empty capabilities must be rejected before permission request.
    elements.get("sync-tabs")!.checked = false;
    elements.get("sync-groups")!.checked = false;
    await elements.get("setup-form")!.trigger("submit");
    assert.match(elements.get("feedback")!.textContent, /at least one data type/u);
  } finally {
    globalThis.fetch = originalFetch;
    (globalThis as typeof globalThis & { chrome?: typeof chrome }).chrome = originalChrome;
    if (originalDocument === undefined) {
      delete (globalThis as typeof globalThis & { document?: Document }).document;
    } else {
      (globalThis as typeof globalThis & { document?: Document }).document = originalDocument;
    }
    workspaceKey.fill(0);
  }
});
