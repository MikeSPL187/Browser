import { hasSyncPermissions } from "../browser-adapters/permissions.js";
import {
  applyTabMutation, applyTabSnapshot, clearPendingRemoteNavigations, collectTabSnapshot, mutationForCreatedTab,
  mutationForMovedTab, mutationForRemovedTab, mutationsForUpdatedTab,
} from "../browser-adapters/tabs.js";
import type {
  CommittedTabDelta, EncryptedChange, StoredSettings, SyncSelection, SyncStatus,
  TabDeltaOutbox, TabMutation, TabMutationDraft, VaultSecrets,
} from "../core/models.js";
import { parseDeviceTabSnapshot } from "../core/snapshot-rules.js";
import {
  classifyDeltaRevision, classifyRealtimeCursor, emptyTabMutationState, monotonicCursor, mutationCandyId,
  nextOutboxAction, PullCursorGuard, reconciliationDrafts, reduceTabMutation, shouldApplyMutationToBrowser,
} from "../core/tab-mutation-rules.js";
import {
  decryptTabCheckpoint, decryptTabMutation, decryptTabSnapshot,
  encryptTabCheckpoint, encryptTabMutation, encryptTabSnapshot,
} from "../crypto/crypto.js";
import { base64UrlToBytes } from "../crypto/encoding.js";
import { extensionApi } from "../platform/webextension.js";
import { ApiError, CandySyncApiClient, type DiscoveryResponse, type PulledChange } from "../protocol/api-client.js";
import { CandySyncRealtimeClient, type RealtimeChangeFrame } from "../realtime/realtime-client.js";
import {
  clearAllSyncData, clearSessionSecrets, loadSessionSecrets, loadSettings, loadSyncedTabCandyIds,
  loadTabDeltaOutbox, loadTabMutationState, MAX_SYNCED_TAB_IDS, MAX_TAB_DELTA_OUTBOX_ITEMS, saveSettings,
  saveSettingsAndTabDeltaOutbox, saveStatus, saveSyncedTabCandyIds, saveTabDeltaOutbox, saveTabMutationState,
} from "../storage/stores.js";

const PERIODIC_ALARM = "candy-sync-periodic";
const MAX_IMMEDIATE_SYNC_PASSES = 3;
let syncPromise: Promise<void> | null = null;
let syncRequested = false;
let localTabsDirty = true;
let applyingRemoteChange = false;
let operationTail: Promise<void> = Promise.resolve();
let realtime: CandySyncRealtimeClient | null = null;
let realtimeIdentity = "";
let sessionGeneration = 0;

function isSessionActive(generation: number): boolean {
  return generation === sessionGeneration;
}

function applyGroupSelection(draft: TabMutationDraft, includeGroups: boolean): TabMutationDraft {
  if (includeGroups || draft.type !== "open" || draft.tab.groupId === null) return draft;
  return { ...draft, tab: { ...draft.tab, groupId: null } };
}

async function retireConfirmedOutboxPrefix(
  settings: StoredSettings,
  confirmedMutationIds: ReadonlySet<string>,
): Promise<void> {
  let outbox = await loadTabDeltaOutbox();
  let confirmedPrefix = 0;
  while (
    confirmedPrefix < outbox.items.length &&
    confirmedMutationIds.has(outbox.items[confirmedPrefix]!.envelope.mutationId)
  ) {
    confirmedPrefix += 1;
  }
  if (confirmedPrefix > 0) {
    outbox = { schemaVersion: 2, items: outbox.items.slice(confirmedPrefix) };
  }
  await saveSettingsAndTabDeltaOutbox(settings, outbox);
}

function enqueueOperation<T>(operation: () => Promise<T>): Promise<T> {
  const result = operationTail.then(operation, operation);
  operationTail = result.then(() => undefined, () => undefined);
  return result;
}

function status(code: SyncStatus["code"], message: string, extra: Partial<SyncStatus> = {}): SyncStatus {
  return { code, message, updatedAt: new Date().toISOString(), ...extra };
}

function revision(value: string): bigint {
  if (!/^(0|[1-9][0-9]{0,18})$/u.test(value)) throw new Error("Server returned an invalid revision.");
  const parsed = BigInt(value);
  if (parsed > 9_223_372_036_854_775_807n) throw new Error("Server returned an invalid revision.");
  return parsed;
}

function supportsV2(discovery: DiscoveryResponse): boolean {
  return discovery.versions.includes(2) && discovery.features.includes("tab-mutations-v2") && discovery.features.includes("realtime");
}

function supportsCheckpoints(discovery: DiscoveryResponse): boolean {
  return discovery.features.includes("v2-checkpoints");
}

function supportsSnapshot(discovery: DiscoveryResponse): boolean {
  return discovery.features.includes("encrypted-snapshot");
}

async function applyMutationsToSyncedTabIds(mutations: readonly TabMutation[]): Promise<void> {
  if (mutations.length === 0) return;
  let ids = new Set(await loadSyncedTabCandyIds());
  for (const mutation of mutations) {
    if (mutation.type === "open") ids.add(mutation.tab.candyId);
    else if (mutation.type === "close") ids.delete(mutation.candyId);
    else if (mutation.type === "reorder" && mutation.orderedCandyIds.length > 0) {
      ids = new Set(mutation.orderedCandyIds);
    }
  }
  await saveSyncedTabCandyIds([...ids]);
}

function deltaMetadata(settings: StoredSettings, baseRevision: string, mutationId: string) {
  return {
    changeId: crypto.randomUUID(), mutationId, workspaceId: settings.workspaceId, deviceId: settings.deviceId,
    entity: "tabs" as const, entityId: settings.deviceId, operation: "delta" as const, baseRevision,
    schemaVersion: 2 as const, cryptoVersion: 1 as const, keyVersion: 1 as const,
  };
}

async function queueTabMutation(settings: StoredSettings, workspaceKey: Uint8Array, rawDraft: TabMutationDraft): Promise<boolean> {
  const draft = applyGroupSelection(rawDraft, settings.selection.groups);
  const outbox = await loadTabDeltaOutbox();
  const action = nextOutboxAction(outbox.items, draft);
  const retained = outbox.items.slice(0, action.keep);
  const mutationId = crypto.randomUUID();
  const mutation = { schemaVersion: 2, mutationId, targetDeviceId: settings.deviceId, ...draft } as TabMutation;
  if (action.skipIncoming) {
    await saveTabDeltaOutbox({ schemaVersion: 2, items: retained });
    const state = await loadTabMutationState();
    await saveTabMutationState(reduceTabMutation(state, mutation).state);
    return true;
  }
  if (retained.length >= MAX_TAB_DELTA_OUTBOX_ITEMS) {
    const latest = await loadSettings();
    if (latest && latest.deviceId === settings.deviceId && !latest.v2ReconciliationPending) {
      await saveSettings({ ...latest, v2ReconciliationPending: true });
    }
    return false;
  }
  const baseRevision = retained.length > 0
    ? (revision(retained.at(-1)!.envelope.baseRevision) + 1n).toString()
    : (outbox.items[action.keep]?.envelope.baseRevision ?? settings.v2TabRevision ?? "0");
  const envelope = await encryptTabMutation(workspaceKey, deltaMetadata(settings, baseRevision, mutationId), mutation);
  const candyId = mutationCandyId(mutation);
  await saveTabDeltaOutbox({
    schemaVersion: 2,
    items: [...retained, { envelope, mutationType: mutation.type, ...(candyId ? { candyId } : {}), createdAt: new Date().toISOString() }],
  });
  const state = await loadTabMutationState();
  await saveTabMutationState(reduceTabMutation(state, mutation).state);
  return true;
}

async function rebaseOutbox(settings: StoredSettings, workspaceKey: Uint8Array, outbox: TabDeltaOutbox): Promise<TabDeltaOutbox> {
  let baseRevision = settings.v2TabRevision ?? "0";
  const items: TabDeltaOutbox["items"] = [];
  for (const item of outbox.items) {
    if (item.envelope.baseRevision === baseRevision) {
      items.push(item);
    } else {
      const mutation = await decryptTabMutation(workspaceKey, item.envelope);
      const envelope = await encryptTabMutation(workspaceKey, deltaMetadata(settings, baseRevision, item.envelope.mutationId), mutation);
      items.push({ ...item, envelope });
    }
    baseRevision = (revision(baseRevision) + 1n).toString();
  }
  const rebased = { schemaVersion: 2 as const, items };
  await saveTabDeltaOutbox(rebased);
  return rebased;
}

async function applyCommittedDelta(
  settings: StoredSettings,
  workspaceKey: Uint8Array,
  change: CommittedTabDelta,
  cursor: string,
  isActive: () => boolean = () => true,
): Promise<{ settings: StoredSettings; gap: boolean; applied: boolean; mutation?: TabMutation }> {
  if (change.workspaceId !== settings.workspaceId) throw new Error("Server returned a delta for another workspace.");
  if (change.entityId !== settings.deviceId) return { settings: { ...settings, v2Cursor: cursor }, gap: false, applied: false };
  const classification = classifyDeltaRevision(settings.v2TabRevision ?? "0", change.baseRevision, change.revision);
  if (classification === "replay") return { settings: { ...settings, v2Cursor: cursor }, gap: false, applied: false };
  if (classification === "gap") {
    return { settings, gap: true, applied: false };
  }
  const mutation = await decryptTabMutation(workspaceKey, change);
  if (!isActive()) return { settings, gap: false, applied: false };
  const state = await loadTabMutationState();
  const applyToBrowser = shouldApplyMutationToBrowser(mutation, state, change.deviceId, settings.deviceId);
  const reduced = reduceTabMutation(state, mutation);
  if (applyToBrowser) {
    if (!isActive()) return { settings, gap: false, applied: false };
    applyingRemoteChange = true;
    try { await applyTabMutation(mutation); } finally { applyingRemoteChange = false; }
  }
  if (!isActive()) return { settings, gap: false, applied: false };
  await saveTabMutationState(reduced.state);
  await applyMutationsToSyncedTabIds([mutation]);
  let nextSettings: StoredSettings = { ...settings, v2Cursor: cursor, v2TabRevision: change.revision };
  if (nextSettings.v2DisabledTabIds) {
    let baseline = new Set(nextSettings.v2DisabledTabIds);
    if (mutation.type === "open") baseline.add(mutation.tab.candyId);
    else if (mutation.type === "close") baseline.delete(mutation.candyId);
    else if (mutation.type === "reorder" && mutation.orderedCandyIds.length > 0) baseline = new Set(mutation.orderedCandyIds);
    nextSettings = { ...nextSettings, v2DisabledTabIds: [...baseline] };
  }
  return { settings: nextSettings, gap: false, applied: applyToBrowser, mutation };
}

async function hydrateV1SnapshotRevision(
  api: CandySyncApiClient,
  settings: StoredSettings,
  secrets: VaultSecrets,
  workspaceKey: Uint8Array,
  isActive: () => boolean = () => true,
  options: { applyRemoteTabs?: boolean } = {},
): Promise<{ settings: StoredSettings; recovered: boolean }> {
  let ownSnapshot: PulledChange | undefined;
  try {
    const snapshot = await api.snapshot(secrets.deviceToken);
    if (!isActive()) return { settings, recovered: false };
    ownSnapshot = snapshot.tabSnapshots.find((item) => item.entityId === settings.deviceId);
  } catch (error) {
    if (error instanceof ApiError && error.status === 401) throw error;
    if (error instanceof ApiError && error.status === 413) {
      const pagination = new PullCursorGuard();
      let cursor = "";
      while (true) {
        if (!isActive()) return { settings, recovered: false };
        const page = await api.pull(secrets.deviceToken, cursor);
        if (!isActive()) return { settings, recovered: false };
        pagination.accept(cursor, page.nextCursor, page.hasMore);
        for (const change of page.changes) {
          if (
            change.entityId === settings.deviceId &&
            (!ownSnapshot || revision(change.revision) > revision(ownSnapshot.revision))
          ) {
            ownSnapshot = change;
          }
        }
        cursor = page.nextCursor;
        if (!page.hasMore) break;
      }
    } else {
      return { settings, recovered: false };
    }
  }
  if (!ownSnapshot || revision(ownSnapshot.revision) <= revision(settings.v2TabRevision ?? "0")) {
    return { settings, recovered: false };
  }
  const plaintext = parseDeviceTabSnapshot(await decryptTabSnapshot(workspaceKey, ownSnapshot));
  if (!isActive()) return { settings, recovered: false };
  const snapshotCandyIds = plaintext.tabs.map((tab) => tab.candyId).slice(0, MAX_SYNCED_TAB_IDS);
  await saveSyncedTabCandyIds(snapshotCandyIds);
  const reconcileOwnSnapshot =
    options.applyRemoteTabs === true &&
    !settings.v2ReconciliationPending &&
    ownSnapshot.deviceId === settings.deviceId;
  if (
    options.applyRemoteTabs === true &&
    !settings.v2ReconciliationPending &&
    ownSnapshot.deviceId !== settings.deviceId &&
    typeof extensionApi().tabs?.query === "function"
  ) {
    applyingRemoteChange = true;
    try {
      await applyTabSnapshot(plaintext);
    } finally {
      applyingRemoteChange = false;
    }
  }
  if (!isActive()) return { settings, recovered: false };
  const needsReconciliation = Boolean(settings.v2ReconciliationPending || reconcileOwnSnapshot);
  const next: StoredSettings = {
    ...settings,
    tabRevision: ownSnapshot.revision,
    v2TabRevision: ownSnapshot.revision,
    v2Initialized: true,
    ...(needsReconciliation ? { v2ReconciliationPending: true, v2DisabledTabIds: snapshotCandyIds } : {}),
  };
  await saveSettings(next);
  return { settings: next, recovered: true };
}

async function hydrateCheckpointIfNeeded(
  api: CandySyncApiClient,
  settings: StoredSettings,
  secrets: VaultSecrets,
  workspaceKey: Uint8Array,
  discovery: DiscoveryResponse,
  isActive: () => boolean = () => true,
): Promise<StoredSettings> {
  if (!supportsCheckpoints(discovery) || (settings.v2Cursor ?? "") !== "" || (settings.v2TabRevision ?? "0") !== "0") {
    return settings;
  }
  const checkpoint = await api.getCheckpoint(secrets.deviceToken, settings.deviceId);
  if (!isActive()) return settings;
  if (!checkpoint) {
    if (!supportsSnapshot(discovery)) return settings;
    const v1 = await hydrateV1SnapshotRevision(api, settings, secrets, workspaceKey, isActive, { applyRemoteTabs: true });
    return v1.settings;
  }
  if (checkpoint.workspaceId !== settings.workspaceId || checkpoint.targetDeviceId !== settings.deviceId) {
    throw new Error("Server returned a checkpoint for another workspace or device.");
  }
  if (revision(checkpoint.revision) <= revision(settings.v2TabRevision ?? "0")) return settings;
  const payload = await decryptTabCheckpoint(workspaceKey, checkpoint);
  if (!isActive()) return settings;
  const checkpointCandyIds = payload.tabs.map((tab) => tab.candyId).slice(0, MAX_SYNCED_TAB_IDS);
  await saveSyncedTabCandyIds(checkpointCandyIds);
  if (!settings.v2ReconciliationPending && typeof extensionApi().tabs.query === "function") {
    if (!isActive()) return settings;
    applyingRemoteChange = true;
    try {
      await applyTabSnapshot({
        schemaVersion: 1,
        capturedAt: checkpoint.updatedAt ?? new Date().toISOString(),
        tabs: payload.tabs,
      });
    } finally {
      applyingRemoteChange = false;
    }
  }
  if (!isActive()) return settings;
  const next: StoredSettings = {
    ...settings,
    v2TabRevision: checkpoint.revision,
    v2Initialized: true,
    lastCheckpointRevision: checkpoint.revision,
    ...(settings.v2ReconciliationPending ? { v2DisabledTabIds: checkpointCandyIds } : {}),
  };
  await saveSettings(next);
  return next;
}

async function recoverFromV2RevisionConflict(
  api: CandySyncApiClient,
  settings: StoredSettings,
  secrets: VaultSecrets,
  workspaceKey: Uint8Array,
  discovery: DiscoveryResponse,
  isActive: () => boolean,
): Promise<boolean> {
  const initialRevision = revision(settings.v2TabRevision ?? "0");
  let current = settings;

  // Step 1: pull any newly committed v2 deltas for this device.
  const pulled = await pullV2(api, current, secrets, workspaceKey, isActive);
  if (!isActive()) return false;
  current = { ...pulled.settings, protocolVersion: 2 };

  // Step 2: if no v2 deltas advanced own revision, check server checkpoint.
  if (revision(current.v2TabRevision ?? "0") <= initialRevision && supportsCheckpoints(discovery)) {
    const checkpoint = await api.getCheckpoint(secrets.deviceToken, current.deviceId);
    if (!isActive()) return false;
    if (checkpoint) {
      if (checkpoint.workspaceId !== current.workspaceId || checkpoint.targetDeviceId !== current.deviceId) {
        throw new Error("Server returned a checkpoint for another workspace or device.");
      }
      if (revision(checkpoint.revision) > revision(current.v2TabRevision ?? "0")) {
        const payload = await decryptTabCheckpoint(workspaceKey, checkpoint);
        if (!isActive()) return false;
        const checkpointCandyIds = payload.tabs.map((tab) => tab.candyId).slice(0, MAX_SYNCED_TAB_IDS);
        await saveSyncedTabCandyIds(checkpointCandyIds);
        current = {
          ...current,
          v2TabRevision: checkpoint.revision,
          v2Initialized: true,
          lastCheckpointRevision: checkpoint.revision,
          ...(current.v2ReconciliationPending ? { v2DisabledTabIds: checkpointCandyIds } : {}),
        };
      }
    }
  }

  // Step 3: if still not advanced (e.g. v1->v2 migrated v2_tab_heads without v2_checkpoints),
  // recover own server tab revision from /v1/sync/snapshot.
  if (revision(current.v2TabRevision ?? "0") <= initialRevision && supportsSnapshot(discovery)) {
    const v1 = await hydrateV1SnapshotRevision(api, current, secrets, workspaceKey, isActive, { applyRemoteTabs: false });
    if (!isActive()) return false;
    current = v1.settings;
  }

  if (revision(current.v2TabRevision ?? "0") <= initialRevision) {
    return false;
  }
  const latestOutbox = await loadTabDeltaOutbox();
  const rebased = latestOutbox.items.length > 0
    ? await rebaseOutbox(current, workspaceKey, latestOutbox)
    : latestOutbox;
  await saveSettingsAndTabDeltaOutbox(current, rebased);
  return true;
}

interface RemoteAppliedSummary {
  navigated: Set<string>;
  pinned: Set<string>;
}

async function pullV2(
  api: CandySyncApiClient,
  settings: StoredSettings,
  secrets: VaultSecrets,
  workspaceKey: Uint8Array,
  isActive: () => boolean = () => true,
): Promise<{ settings: StoredSettings; applied: number; remoteApplied: RemoteAppliedSummary }> {
  let current = settings;
  let applied = 0;
  const remoteApplied: RemoteAppliedSummary = { navigated: new Set(), pinned: new Set() };
  const pagination = new PullCursorGuard();
  while (true) {
    if (!isActive()) return { settings: current, applied, remoteApplied };
    const requestedCursor = current.v2Cursor ?? "";
    const page = await api.pullDeltas(secrets.deviceToken, current.v2Cursor ?? "");
    if (!isActive()) return { settings: current, applied, remoteApplied };
    pagination.accept(requestedCursor, page.nextCursor, page.hasMore);
    const confirmedMutationIds = new Set<string>();
    for (const change of page.changes) {
      if (!isActive()) return { settings: current, applied, remoteApplied };
      const result = await applyCommittedDelta(current, workspaceKey, change, page.nextCursor, isActive);
      if (!isActive()) return { settings: current, applied, remoteApplied };
      if (result.gap) throw new Error("Server returned a non-contiguous tab delta revision.");
      current = result.settings;
      if (result.applied) {
        applied += 1;
        if (result.mutation?.type === "navigate") remoteApplied.navigated.add(result.mutation.candyId);
        else if (result.mutation?.type === "set-pinned") remoteApplied.pinned.add(result.mutation.candyId);
        else if (result.mutation?.type === "open") {
          remoteApplied.navigated.add(result.mutation.tab.candyId);
          remoteApplied.pinned.add(result.mutation.tab.candyId);
        }
      }
      if (change.deviceId === settings.deviceId && change.entityId === settings.deviceId) {
        confirmedMutationIds.add(change.mutationId);
      }
    }
    if (!isActive()) return { settings: current, applied, remoteApplied };
    current = { ...current, v2Cursor: page.nextCursor };
    await retireConfirmedOutboxPrefix(current, confirmedMutationIds);
    if (!page.hasMore) return { settings: current, applied, remoteApplied };
  }
}

async function reconcileV2AfterOptIn(
  settings: StoredSettings,
  workspaceKey: Uint8Array,
  remoteApplied?: RemoteAppliedSummary,
): Promise<StoredSettings> {
  if (!settings.v2Initialized || !settings.v2ReconciliationPending) return settings;
  const snapshot = await collectTabSnapshot(new Date(), settings.selection.groups);
  const previousIds = settings.v2DisabledTabIds ?? await loadSyncedTabCandyIds();
  const existingOutbox = await loadTabDeltaOutbox();
  const queuedOpens = new Set<string>();
  const queuedCloses = new Set<string>();
  const queuedNavigates = new Set<string>();
  const queuedPins = new Set<string>();
  for (const item of existingOutbox.items) {
    if (!item.candyId) continue;
    if (item.mutationType === "open") queuedOpens.add(item.candyId);
    else if (item.mutationType === "close") queuedCloses.add(item.candyId);
    else if (item.mutationType === "navigate") queuedNavigates.add(item.candyId);
    else if (item.mutationType === "set-pinned") queuedPins.add(item.candyId);
  }
  const progressedIds = new Set(previousIds.slice(0, MAX_SYNCED_TAB_IDS));
  let overflowed = false;
  for (const draft of reconciliationDrafts(previousIds.slice(0, MAX_SYNCED_TAB_IDS), snapshot.tabs)) {
    if (draft.type === "open" && queuedOpens.has(draft.tab.candyId)) {
      progressedIds.add(draft.tab.candyId);
      continue;
    }
    if (draft.type === "close" && queuedCloses.has(draft.candyId)) {
      progressedIds.delete(draft.candyId);
      continue;
    }
    if (
      draft.type === "navigate" &&
      (queuedNavigates.has(draft.candyId) || queuedOpens.has(draft.candyId) || queuedCloses.has(draft.candyId) ||
        remoteApplied?.navigated.has(draft.candyId))
    ) continue;
    if (
      draft.type === "set-pinned" &&
      (queuedPins.has(draft.candyId) || queuedOpens.has(draft.candyId) || queuedCloses.has(draft.candyId) ||
        remoteApplied?.pinned.has(draft.candyId))
    ) continue;
    if (!await queueTabMutation(settings, workspaceKey, draft)) {
      overflowed = true;
      break;
    }
    if (draft.type === "open") progressedIds.add(draft.tab.candyId);
    else if (draft.type === "close") progressedIds.delete(draft.candyId);
  }
  const latest = await loadSettings();
  if (!latest || latest.deviceId !== settings.deviceId) throw new Error("Sync configuration changed during tab reconciliation.");
  if (overflowed) {
    const nextLatest: StoredSettings = {
      ...latest,
      v2DisabledTabIds: [...progressedIds].slice(0, MAX_SYNCED_TAB_IDS),
      v2ReconciliationPending: true,
    };
    await saveSettings(nextLatest);
    syncRequested = true;
    return nextLatest;
  }
  await saveSyncedTabCandyIds(snapshot.tabs.map((tab) => tab.candyId));
  const { v2DisabledTabIds: _baseline, v2ReconciliationPending: _pending, ...reconciled } = latest;
  const next = reconciled as StoredSettings;
  await saveSettings(next);
  localTabsDirty = false;
  return next;
}

async function bootstrapV2Outbox(settings: StoredSettings, workspaceKey: Uint8Array): Promise<void> {
  const outbox = await loadTabDeltaOutbox();
  if (settings.v2Initialized) return;
  let overflowed = false;
  if (outbox.items.length === 0) {
    const snapshot = await collectTabSnapshot(new Date(), settings.selection.groups);
    const queuedTabIds: string[] = [];
    for (const tab of snapshot.tabs) {
      if (await queueTabMutation(settings, workspaceKey, {
        type: "open", tab,
      })) {
        queuedTabIds.push(tab.candyId);
      } else {
        overflowed = true;
        break;
      }
    }
    await saveSyncedTabCandyIds(queuedTabIds);
  }
  const latest = await loadSettings();
  if (!latest || latest.deviceId !== settings.deviceId) throw new Error("Sync configuration changed during v2 initialization.");
  if (overflowed) {
    const { v2DisabledTabIds: _disabled, ...cleanLatest } = latest;
    await saveSettings({ ...cleanLatest, protocolVersion: 2, v2Initialized: true, v2ReconciliationPending: true });
    syncRequested = true;
    return;
  }
  const { v2DisabledTabIds: _disabled, v2ReconciliationPending: _pending, ...cleanLatest } = latest;
  await saveSettings({ ...cleanLatest, protocolVersion: 2, v2Initialized: true });
  localTabsDirty = false;
}

async function synchronizeV2(
  api: CandySyncApiClient,
  settings: StoredSettings,
  secrets: VaultSecrets,
  workspaceKey: Uint8Array,
  discovery: DiscoveryResponse,
  isActive: () => boolean = () => true,
): Promise<void> {
  settings = {
    ...settings,
    protocolVersion: 2,
    v2TabRevision: settings.v2TabRevision ?? settings.tabRevision ?? "0",
  };
  settings = await hydrateCheckpointIfNeeded(api, settings, secrets, workspaceKey, discovery, isActive);
  if (!isActive()) { stopRealtime(); return; }
  const pulled = await pullV2(api, settings, secrets, workspaceKey, isActive);
  if (!isActive()) { stopRealtime(); return; }
  settings = { ...pulled.settings, protocolVersion: 2 };
  await saveSettings(settings);
  let outbox = await loadTabDeltaOutbox();
  if (outbox.items.length > 0 && outbox.items[0]!.envelope.baseRevision !== (settings.v2TabRevision ?? "0")) {
    outbox = await rebaseOutbox(settings, workspaceKey, outbox);
  }
  if (!isActive()) { stopRealtime(); return; }
  settings = await reconcileV2AfterOptIn(settings, workspaceKey, pulled.remoteApplied);
  if (!isActive()) { stopRealtime(); return; }
  await bootstrapV2Outbox(settings, workspaceKey);
  if (!isActive()) { stopRealtime(); return; }
  settings = (await loadSettings()) ?? settings;
  outbox = await loadTabDeltaOutbox();
  let pushed = 0;
  const pushedMutations: TabMutation[] = [];
  while (outbox.items.length > 0) {
    if (!isActive()) { stopRealtime(); return; }
    const item = outbox.items[0]!;
    if (item.envelope.workspaceId !== settings.workspaceId || item.envelope.deviceId !== settings.deviceId ||
        item.envelope.entityId !== settings.deviceId) throw new Error("Stored tab delta has invalid routing metadata.");
    const verifiedMutation = await decryptTabMutation(workspaceKey, item.envelope);
    if (verifiedMutation.type !== item.mutationType || mutationCandyId(verifiedMutation) !== item.candyId) {
      throw new Error("Stored tab delta metadata does not match its ciphertext.");
    }
    let response;
    try {
      response = await api.pushDelta(secrets.deviceToken, item.envelope);
    } catch (error) {
      if (error instanceof ApiError && error.status === 409) {
        const recovered = await recoverFromV2RevisionConflict(
          api, settings, secrets, workspaceKey, discovery, isActive,
        );
        if (recovered) {
          await applyMutationsToSyncedTabIds(pushedMutations);
          syncRequested = true;
          return;
        }
        throw new Error(error.message || "Server rejected tab delta due to revision conflict.");
      }
      throw error;
    }
    const confirmedRevision = response.results.find((result) => result.changeId === item.envelope.changeId)?.revision;
    if (!confirmedRevision) throw new Error("Server response contains no confirmed delta revision.");
    settings = { ...settings, v2Cursor: monotonicCursor(settings.v2Cursor ?? "", response.cursor), v2TabRevision: confirmedRevision };
    outbox = { schemaVersion: 2, items: outbox.items.slice(1) };
    await saveSettingsAndTabDeltaOutbox(settings, outbox);
    pushedMutations.push(verifiedMutation);
    pushed += 1;
  }
  await applyMutationsToSyncedTabIds(pushedMutations);
  if (!isActive()) { stopRealtime(); return; }
  if (
    supportsCheckpoints(discovery) &&
    !settings.v2ReconciliationPending &&
    (pushed > 0 || pulled.applied > 0) &&
    (settings.v2TabRevision ?? "0") !== "0" &&
    settings.v2TabRevision !== settings.lastCheckpointRevision &&
    typeof extensionApi().tabs?.query === "function"
  ) {
    try {
      const snapshot = await collectTabSnapshot(new Date(), settings.selection.groups);
      if (!isActive()) { stopRealtime(); return; }
      const checkpoint = await encryptTabCheckpoint(workspaceKey, {
        workspaceId: settings.workspaceId,
        targetDeviceId: settings.deviceId,
        revision: settings.v2TabRevision!,
        schemaVersion: 2,
        cryptoVersion: 1,
        keyVersion: 1,
      }, settings.selection.groups ? snapshot.tabs : snapshot.tabs.map((tab) => ({ ...tab, groupId: null })));
      await api.putCheckpoint(secrets.deviceToken, checkpoint);
      if (!isActive()) { stopRealtime(); return; }
      settings = { ...settings, lastCheckpointRevision: settings.v2TabRevision! };
      await saveSettings(settings);
      await saveSyncedTabCandyIds(snapshot.tabs.map((tab) => tab.candyId));
    } catch (error) {
      if (error instanceof ApiError && (error.status === 401 || error.status === 410)) throw error;
    }
  }
  const activeSecrets = await loadSessionSecrets();
  if (!isActive() || !activeSecrets || activeSecrets.deviceToken !== secrets.deviceToken) {
    stopRealtime();
    return;
  }
  await saveStatus(status("current", pushed > 0
    ? `${pushed} encrypted tab changes synchronized.`
    : pulled.applied > 0 ? `${pulled.applied} remote tab changes applied.` : "Tabs are current.",
  { ...(settings.v2Cursor ? { lastCursor: settings.v2Cursor } : {}), pendingChanges: 0 }));
  ensureRealtime(api, settings, secrets);
}

async function pullAndApplyV1(
  api: CandySyncApiClient,
  settings: StoredSettings,
  token: string,
  workspaceKey: Uint8Array,
  isActive: () => boolean = () => true,
): Promise<{ settings: StoredSettings; applied: number }> {
  let current = settings;
  let applied = 0;
  const pagination = new PullCursorGuard();
  while (true) {
    if (!isActive()) return { settings: current, applied };
    const requestedCursor = current.cursor ?? "";
    const page = await api.pull(token, requestedCursor);
    if (!isActive()) return { settings: current, applied };
    pagination.accept(requestedCursor, page.nextCursor, page.hasMore);
    for (const change of page.changes) {
      if (!isActive()) return { settings: current, applied };
      if (change.entityId !== current.deviceId || revision(change.revision) <= revision(current.tabRevision)) continue;
      if (revision(change.baseRevision) + 1n !== revision(change.revision)) throw new Error("Server returned a non-contiguous tab revision.");
      if (change.deviceId !== current.deviceId) {
        const plaintext = await decryptTabSnapshot(workspaceKey, change);
        if (!isActive()) return { settings: current, applied };
        applyingRemoteChange = true;
        try { await applyTabSnapshot(plaintext); } finally { applyingRemoteChange = false; }
        localTabsDirty = false;
        applied += 1;
      }
      const pending = current.pendingTabChange;
      if (pending && revision(pending.baseRevision) < revision(change.revision)) {
        const { pendingTabChange: _discarded, ...withoutPending } = current;
        current = { ...withoutPending, tabRevision: change.revision };
      } else current = { ...current, tabRevision: change.revision };
    }
    if (!isActive()) return { settings: current, applied };
    current = { ...current, cursor: page.nextCursor };
    await saveSettings(current);
    if (!page.hasMore) return { settings: current, applied };
  }
}

async function synchronizeV1(
  api: CandySyncApiClient,
  settings: StoredSettings,
  secrets: VaultSecrets,
  workspaceKey: Uint8Array,
  isActive: () => boolean = () => true,
): Promise<void> {
  stopRealtime();
  const pulled = await pullAndApplyV1(api, settings, secrets.deviceToken, workspaceKey, isActive);
  if (!isActive()) return;
  settings = { ...pulled.settings, protocolVersion: 1 };
  let change: EncryptedChange | undefined = settings.pendingTabChange;
  let tabCount = 0;
  if (!change && localTabsDirty) {
    const snapshot = await collectTabSnapshot(new Date(), settings.selection.groups);
    if (!isActive()) return;
    tabCount = snapshot.tabs.length;
    change = await encryptTabSnapshot(workspaceKey, {
      changeId: crypto.randomUUID(), deviceId: settings.deviceId, entity: "tabs", entityId: settings.deviceId,
      operation: "snapshot", baseRevision: settings.tabRevision || "0", schemaVersion: 1, cryptoVersion: 1, keyVersion: 1,
    }, settings.selection.groups ? snapshot : { ...snapshot, tabs: snapshot.tabs.map((tab) => ({ ...tab, groupId: null })) });
    const latest = await loadSettings();
    if (!isActive()) return;
    if (!latest || latest.deviceId !== settings.deviceId) throw new Error("Sync configuration changed while tabs were captured.");
    await saveSettings({ ...latest, protocolVersion: 1, pendingTabChange: change });
    localTabsDirty = false;
  }
  if (!isActive()) return;
  if (change) {
    const pushed = await api.push(secrets.deviceToken, change);
    const confirmedRevision = pushed.revisions[change.changeId];
    if (!confirmedRevision) throw new Error("Server response contains no confirmed revision.");
    const latest = await loadSettings();
    if (!latest || latest.pendingTabChange?.changeId !== change.changeId) throw new Error("Pending change was replaced during synchronization.");
    const { pendingTabChange: _pending, ...confirmed } = latest;
    await saveSettings({ ...confirmed, protocolVersion: 1, tabRevision: confirmedRevision });
    if (!isActive() || !await loadSessionSecrets()) return;
    await saveStatus(status("current", tabCount > 0 ? `${tabCount} tabs synchronized with encryption.` : "Pending tab snapshot confirmed idempotently.", {
      lastCursor: pushed.cursor, pendingChanges: 0,
    }));
  } else {
    await saveSettings(settings);
    if (!isActive() || !await loadSessionSecrets()) return;
    await saveStatus(status("current", pulled.applied > 0 ? `${pulled.applied} remote snapshots applied.` : "Tabs are current.", {
      lastCursor: settings.cursor, pendingChanges: 0,
    }));
  }
}

function stopRealtime(): void {
  realtime?.stop();
  realtime = null;
  realtimeIdentity = "";
}

function ensureRealtime(api: CandySyncApiClient, settings: StoredSettings, secrets: VaultSecrets): void {
  const identity = `${settings.endpoint}\n${settings.workspaceId}\n${settings.deviceId}\n${secrets.deviceToken}`;
  if (realtime && realtimeIdentity === identity) return;
  stopRealtime(); realtimeIdentity = identity;
  realtime = new CandySyncRealtimeClient(api, secrets.deviceToken, handleRealtimeChange);
  realtime.start();
}

async function handleRealtimeChange(frame: RealtimeChangeFrame): Promise<void> {
  let catchUp = false;
  await enqueueOperation(async () => {
    const generation = sessionGeneration;
    const isActive = () => isSessionActive(generation);
    const settings = await loadSettings();
    const secrets = await loadSessionSecrets();
    if (!isActive() || !settings || !secrets || settings.protocolVersion !== 2 || !settings.selection.tabs) {
      stopRealtime();
      return;
    }
    const cursorState = classifyRealtimeCursor(settings.v2Cursor ?? "", frame.cursor);
    if (cursorState === "gap") { catchUp = true; return; }
    if (cursorState === "replay") return;
    const workspaceKey = base64UrlToBytes(secrets.workspaceKey);
    try {
      const result = await applyCommittedDelta(settings, workspaceKey, frame.change, frame.cursor, isActive);
      if (!isActive()) { stopRealtime(); return; }
      if (result.gap) catchUp = true;
      else if (frame.change.deviceId === settings.deviceId && frame.change.entityId === settings.deviceId) {
        await retireConfirmedOutboxPrefix(result.settings, new Set([frame.change.mutationId]));
      } else {
        await saveSettings(result.settings);
      }
    } finally { workspaceKey.fill(0); }
  });
  if (catchUp) void synchronizeTabs();
}

export async function synchronizeTabsOnce(): Promise<void> {
  const generation = sessionGeneration;
  const isActive = () => isSessionActive(generation);
  let settings = await loadSettings();
  if (!settings) { stopRealtime(); await saveStatus(status("unconfigured", "Vola Sync is not configured yet.")); return; }
  const secrets = await loadSessionSecrets();
  if (!secrets || !isActive()) { stopRealtime(); await saveStatus(status("locked", "Passphrase required to unlock sync.")); return; }
  if (!settings.selection.tabs) {
    stopRealtime();
    await saveStatus(status("ready", "Tab sync is disabled."));
    return;
  }
  if (!await hasSyncPermissions(settings.selection)) {
    stopRealtime();
    if (!isActive()) return;
    await saveStatus(status("permission-required", "Browser permission for the selected data types is missing.")); return;
  }
  if (!isActive()) return;
  await saveStatus(status("syncing", "Synchronizing encrypted tab changes …"));
  const workspaceKey = base64UrlToBytes(secrets.workspaceKey);
  try {
    const api = new CandySyncApiClient(settings.endpoint);
    const discovery = await api.discover();
    if (!isActive()) { stopRealtime(); return; }
    settings = (await loadSettings()) ?? settings;
    if (supportsV2(discovery)) await synchronizeV2(api, settings, secrets, workspaceKey, discovery, isActive);
    else await synchronizeV1(api, settings, secrets, workspaceKey, isActive);
  } catch (error) {
    if (!isActive()) { stopRealtime(); return; }
    if (error instanceof ApiError && error.status === 401) {
      stopRealtime();
      await clearSessionSecrets();
      await saveStatus(status("auth-error", error.message || "Device authentication failed."));
      return;
    }
    if (error instanceof ApiError && error.status === 410) {
      await saveTabMutationState(emptyTabMutationState());
      const latest = await loadSettings();
      if (latest && latest.deviceId === settings.deviceId) {
        const {
          lastCheckpointRevision: _lastCp,
          v2DisabledTabIds: _disabledIds,
          pendingTabChange: _pendingV1,
          ...base
        } = latest;
        const reset: StoredSettings = {
          ...base,
          cursor: "",
          v2Cursor: "",
          tabRevision: "0",
          v2TabRevision: "0",
          v2Initialized: false,
          ...(latest.protocolVersion === 2 ? { v2ReconciliationPending: true } : {}),
        };
        const outbox = await loadTabDeltaOutbox();
        const rebased = outbox.items.length > 0
          ? await rebaseOutbox(reset, workspaceKey, outbox)
          : outbox;
        await saveSettingsAndTabDeltaOutbox(reset, rebased);
      }
      syncRequested = true;
    } else if (error instanceof ApiError && error.status === 409) {
      syncRequested = true;
    }
    if (!isActive() || !await loadSessionSecrets()) { stopRealtime(); return; }
    const message = error instanceof Error ? error.message : "Unknown sync error";
    const outbox = await loadTabDeltaOutbox();
    await saveStatus(status("offline", message, { pendingChanges: outbox.items.length || (settings.pendingTabChange ? 1 : 0) }));
  } finally { workspaceKey.fill(0); }
}

export async function synchronizeTabs(): Promise<void> {
  syncRequested = true;
  if (syncPromise) return syncPromise;
  syncPromise = enqueueOperation(async () => {
    let passes = 0;
    do {
      syncRequested = false;
      await synchronizeTabsOnce();
      passes += 1;
    } while (syncRequested && passes < MAX_IMMEDIATE_SYNC_PASSES);
    syncRequested = false;
  }).finally(() => { syncPromise = null; });
  return syncPromise;
}

async function handleLocalMutations(mutations: readonly TabMutationDraft[]): Promise<void> {
  if (applyingRemoteChange || mutations.length === 0) return;
  const settings = await loadSettings();
  if (!settings || !settings.selection.tabs) {
    stopRealtime();
    return;
  }
  const secrets = await loadSessionSecrets();
  if (!secrets) {
    stopRealtime();
    if (settings.protocolVersion === 2 && !settings.v2ReconciliationPending) {
      await saveSettings({ ...settings, v2ReconciliationPending: true });
    } else if (settings.protocolVersion !== 2) {
      localTabsDirty = true;
    }
    return;
  }
  if (settings.protocolVersion !== 2) {
    localTabsDirty = true;
    void synchronizeTabs();
    return;
  }
  const workspaceKey = base64UrlToBytes(secrets.workspaceKey);
  try { for (const mutation of mutations) await queueTabMutation(settings, workspaceKey, mutation); }
  finally { workspaceKey.fill(0); }
  void synchronizeTabs();
}

async function updateSelection(nextSelection: SyncSelection): Promise<void> {
  await enqueueOperation(async () => {
    const latest = await loadSettings();
    if (!latest) throw new Error("Vola Sync is not configured yet.");
    let next: StoredSettings = { ...latest, selection: nextSelection };
    if (latest.selection.tabs && !nextSelection.tabs && latest.protocolVersion === 2) {
      const snapshot = await collectTabSnapshot();
      next = { ...next, v2DisabledTabIds: snapshot.tabs.map((tab) => tab.candyId), v2ReconciliationPending: false };
    } else if (!latest.selection.tabs && nextSelection.tabs && latest.protocolVersion === 2) {
      next = { ...next, v2ReconciliationPending: true };
    }
    await saveSettings(next);
    localTabsDirty = true;
    await synchronizeTabsOnce();
  });
  if (syncRequested) await synchronizeTabs();
}

async function ensureAlarm(): Promise<void> {
  const api = extensionApi();
  if (!await api.alarms.get(PERIODIC_ALARM)) await api.alarms.create(PERIODIC_ALARM, { delayInMinutes: 1, periodInMinutes: 1 });
}

export function startBackground(): void {
  const api = extensionApi();
  let startupMessageReceived = false;
  api.runtime.onInstalled.addListener(() => { void ensureAlarm(); });
  api.runtime.onStartup.addListener(() => { void ensureAlarm().then(synchronizeTabs); });
  api.alarms.onAlarm.addListener((alarm) => { if (alarm.name === PERIODIC_ALARM) void synchronizeTabs(); });
  api.tabs.onCreated.addListener((tab) => {
    if (applyingRemoteChange) return;
    void enqueueOperation(async () => {
      const mutation = await mutationForCreatedTab(tab);
      await handleLocalMutations(mutation ? [mutation] : []);
    }).catch(() => undefined);
  });
  api.tabs.onRemoved.addListener((tabId) => {
    if (applyingRemoteChange) return;
    void enqueueOperation(async () => {
      const mutation = await mutationForRemovedTab(tabId);
      await handleLocalMutations(mutation ? [mutation] : []);
    }).catch(() => undefined);
  });
  api.tabs.onMoved.addListener((tabId, info) => {
    if (applyingRemoteChange) return;
    void enqueueOperation(async () => {
      const mutation = await mutationForMovedTab(tabId, info.toIndex);
      await handleLocalMutations(mutation ? [mutation] : []);
    }).catch(() => undefined);
  });
  api.tabs.onUpdated.addListener((tabId, info, tab) => {
    if (applyingRemoteChange) return;
    void enqueueOperation(async () => handleLocalMutations(await mutationsForUpdatedTab(tabId, info, tab))).catch(() => undefined);
  });
  const permissionChanged = () => { localTabsDirty = true; void synchronizeTabs(); };
  api.permissions.onAdded.addListener(permissionChanged);
  api.permissions.onRemoved.addListener(permissionChanged);
  api.storage.onChanged?.addListener((changes, area) => {
    if (area === "session" && "candySyncSessionSecretsV1" in changes && !changes.candySyncSessionSecretsV1?.newValue) {
      sessionGeneration += 1;
      stopRealtime();
      clearPendingRemoteNavigations();
    }
  });
  api.runtime.onMessage.addListener((message: unknown, _sender, sendResponse) => {
    startupMessageReceived = true;
    const typed = message && typeof message === "object" ? message as { type?: unknown; selection?: unknown } : null;
    if (typed?.type === "LOCK") {
      sessionGeneration += 1;
      stopRealtime();
      syncRequested = false;
      clearPendingRemoteNavigations();
      void clearSessionSecrets()
        .then(() => enqueueOperation(async () => {
          const latest = await loadSettings();
          if (latest) {
            await saveStatus(status("locked", "Local keys were removed from session storage."));
          } else {
            await saveStatus(status("unconfigured", "Vola Sync is not configured yet."));
          }
        }))
        .then(() => sendResponse({ ok: true }), (error: unknown) => sendResponse({ ok: false, error: error instanceof Error ? error.message : "Lock failed" }));
      return true;
    }
    if (typed?.type === "UNLOCK") {
      void enqueueOperation(async () => {
        const latest = await loadSettings();
        if (latest && latest.protocolVersion === 2 && latest.v2Initialized && !latest.v2ReconciliationPending) {
          await saveSettings({ ...latest, v2ReconciliationPending: true });
        }
      })
        .then(() => synchronizeTabs())
        .then(() => sendResponse({ ok: true }), (error: unknown) => sendResponse({ ok: false, error: error instanceof Error ? error.message : "Unlock failed" }));
      return true;
    }
    if (typed?.type === "DISCONNECT") {
      sessionGeneration += 1;
      stopRealtime();
      syncRequested = false;
      localTabsDirty = true;
      clearPendingRemoteNavigations();
      void enqueueOperation(async () => {
        await clearAllSyncData();
      }).then(() => sendResponse({ ok: true }), (error: unknown) => sendResponse({ ok: false, error: error instanceof Error ? error.message : "Disconnect failed" }));
      return true;
    }
    if (typed?.type === "SYNC_NOW") {
      void synchronizeTabs().then(() => sendResponse({ ok: true }), (error: unknown) => sendResponse({ ok: false, error: error instanceof Error ? error.message : "Sync failed" }));
      return true;
    }
    if (typed?.type === "UPDATE_SELECTION") {
      const value = typed.selection as Partial<SyncSelection> | undefined;
      if (!value || typeof value.tabs !== "boolean" || typeof value.bookmarks !== "boolean" || typeof value.groups !== "boolean") {
        sendResponse({ ok: false, error: "Invalid sync selection." }); return false;
      }
      void updateSelection({ tabs: value.tabs, bookmarks: false, groups: value.groups }).then(
        () => sendResponse({ ok: true }),
        (error: unknown) => sendResponse({ ok: false, error: error instanceof Error ? error.message : "Selection could not be saved." }),
      );
      return true;
    }
    return false;
  });
  void ensureAlarm();
  setTimeout(() => {
    if (!startupMessageReceived) void synchronizeTabs();
  }, 0);
}
