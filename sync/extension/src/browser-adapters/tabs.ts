import type { DeviceTabSnapshot, TabMutation, TabMutationDraft } from "../core/models.js";
import { parseDeviceTabSnapshot, snapshotFromTabs, syncableTabUrl } from "../core/snapshot-rules.js";
import { extensionApi } from "../platform/webextension.js";
import { loadTabIdentities, saveTabIdentities } from "../storage/stores.js";

const PENDING_REMOTE_NAV_TTL_MS = 15_000;
const pendingRemoteNavigations = new Map<number, { url: string; expiresAt: number }>();

function recordPendingRemoteNavigation(tabId: number, url: string): void {
  try {
    pendingRemoteNavigations.set(tabId, {
      url: new URL(url).href,
      expiresAt: Date.now() + PENDING_REMOTE_NAV_TTL_MS,
    });
  } catch {
    pendingRemoteNavigations.delete(tabId);
  }
}

export function clearPendingRemoteNavigations(): void {
  pendingRemoteNavigations.clear();
}

async function resolveNormalWindowId(
  api: typeof chrome,
  preferredWindowId?: number,
  existingTabs?: readonly chrome.tabs.Tab[],
): Promise<number | undefined> {
  if (typeof api.windows?.getAll === "function") {
    try {
      const windows = await api.windows.getAll({ windowTypes: ["normal"] });
      const normal = windows.filter((win) => !win.incognito && win.id != null);
      if (normal.length > 0) {
        if (preferredWindowId !== undefined) {
          const preferred = normal.find((win) => win.id === preferredWindowId);
          if (preferred?.id != null) return preferred.id;
        }
        const focused = normal.find((win) => win.focused);
        return (focused ?? normal[0])?.id;
      }
    } catch {
      // Fall back to tab-based normal window discovery below.
    }
  }
  let tabs = existingTabs;
  if (!tabs && typeof api.tabs?.query === "function") {
    tabs = await api.tabs.query({});
  }
  if (tabs) {
    const normalTabs = tabs.filter((tab) => !tab.incognito && tab.windowId != null);
    if (normalTabs.length > 0) {
      if (preferredWindowId !== undefined) {
        const preferred = normalTabs.find((tab) => tab.windowId === preferredWindowId);
        if (preferred) return preferred.windowId;
      }
      return normalTabs[0]!.windowId;
    }
  }
  return undefined;
}

async function createNormalTab(
  api: typeof chrome,
  properties: chrome.tabs.CreateProperties,
): Promise<chrome.tabs.Tab & { id: number }> {
  const created = await api.tabs.create(properties);
  if (created.id == null || created.incognito) {
    if (created.id != null && typeof api.tabs.remove === "function") {
      await api.tabs.remove(created.id).catch(() => undefined);
    }
    throw new Error("Browser did not create a normal tab");
  }
  return { ...created, id: created.id };
}

export async function collectTabSnapshot(now = new Date(), includeGroups = true): Promise<ReturnType<typeof snapshotFromTabs>> {
  const tabs = await extensionApi().tabs.query({});
  const storedIdentities = await loadTabIdentities();
  const liveIdentities: Record<string, string> = {};
  for (const tab of tabs) {
    if (tab.id == null || tab.incognito) continue;
    const key = String(tab.id);
    const existing = storedIdentities[key];
    if (!syncableTabUrl(tab) && !existing) continue;
    liveIdentities[key] = existing ?? crypto.randomUUID();
  }
  await saveTabIdentities(liveIdentities);
  return snapshotFromTabs(tabs.map((tab) => ({
    id: tab.id,
    windowId: tab.windowId,
    index: tab.index,
    groupId: includeGroups ? tab.groupId : undefined,
    active: tab.active,
    pinned: tab.pinned,
    incognito: tab.incognito,
    title: tab.title,
    url: tab.url,
    pendingUrl: tab.pendingUrl,
  })), now.toISOString(), liveIdentities);
}

export async function applyTabSnapshot(rawSnapshot: unknown): Promise<DeviceTabSnapshot> {
  const snapshot = parseDeviceTabSnapshot(rawSnapshot);
  const api = extensionApi();
  const allTabs = await api.tabs.query({});
  const identities = await loadTabIdentities();
  const eligible = allTabs.filter((tab): tab is chrome.tabs.Tab & { id: number } =>
    tab.id != null && !tab.incognito && syncableTabUrl(tab) != null);
  const byCandyId = new Map<string, chrome.tabs.Tab & { id: number }>();
  for (const tab of eligible) {
    const candyId = identities[String(tab.id)];
    if (candyId) byCandyId.set(candyId, tab);
  }
  const unclaimed = eligible.filter((tab) => !byCandyId.has(identities[String(tab.id)] ?? ""));
  const claimedTabIds = new Set<number>();
  const nextIdentities: Record<string, string> = {};
  const ordered = [...snapshot.tabs].sort((left, right) => Number(right.pinned) - Number(left.pinned) || left.index - right.index);
  let activeTabId: number | undefined;
  let defaultNormalWindowId: number | undefined;
  let resolvedDefaultWindow = false;
  for (let index = 0; index < ordered.length; index += 1) {
    const desired = ordered[index]!;
    let tab = byCandyId.get(desired.candyId) ?? unclaimed.shift();
    if (tab) {
      const properties: chrome.tabs.UpdateProperties = {
        pinned: desired.pinned,
        active: false,
      };
      if (!tabAlreadyTargetsUrl(tab, desired.url)) properties.url = desired.url;
      const updated = await api.tabs.update(tab.id, properties);
      if (properties.url !== undefined) recordPendingRemoteNavigation(tab.id, properties.url);
      tab = { ...tab, ...updated, id: tab.id };
    } else {
      if (!resolvedDefaultWindow) {
        defaultNormalWindowId = await resolveNormalWindowId(api, undefined, allTabs);
        resolvedDefaultWindow = true;
      }
      const created = await createNormalTab(api, {
        ...(defaultNormalWindowId !== undefined ? { windowId: defaultNormalWindowId } : {}),
        url: desired.url,
        pinned: desired.pinned,
        active: false,
      });
      recordPendingRemoteNavigation(created.id, desired.url);
      tab = created;
    }
    await api.tabs.move(tab.id, { index });
    claimedTabIds.add(tab.id);
    nextIdentities[String(tab.id)] = desired.candyId;
    if (desired.active && activeTabId === undefined) activeTabId = tab.id;
  }
  const removeIds = eligible.map((tab) => tab.id).filter((id) => !claimedTabIds.has(id));
  if (removeIds.length > 0) {
    for (const id of removeIds) pendingRemoteNavigations.delete(id);
    await api.tabs.remove(removeIds);
  }
  if (activeTabId !== undefined) await api.tabs.update(activeTabId, { active: true });
  await saveTabIdentities(nextIdentities);
  return snapshot;
}

function tabUrl(tab: Pick<chrome.tabs.Tab, "url" | "pendingUrl">): string | undefined {
  return syncableTabUrl(tab);
}

function tabAlreadyTargetsUrl(
  tab: Pick<chrome.tabs.Tab, "url" | "pendingUrl">,
  desiredUrl: string,
): boolean {
  const currentUrl = tabUrl(tab);
  return currentUrl !== undefined && new URL(currentUrl).href === new URL(desiredUrl).href;
}

function isTransientNavigation(changeInfo: chrome.tabs.OnUpdatedInfo, tab: chrome.tabs.Tab): boolean {
  return changeInfo.status === "loading" || tab.status === "loading" || tab.pendingUrl !== undefined;
}

async function identityFor(tabId: number, create: boolean): Promise<string | undefined> {
  const identities = await loadTabIdentities();
  const key = String(tabId);
  const existing = identities[key];
  if (existing || !create) return existing;
  const candyId = crypto.randomUUID();
  await saveTabIdentities({ ...identities, [key]: candyId });
  return candyId;
}

function isMissingTabError(error: unknown, tabId: number): boolean {
  if (!(error instanceof Error)) return false;
  return [
    `No tab with id: ${tabId}.`,
    `No tab with id: ${tabId}`,
    `Invalid tab ID: ${tabId}.`,
    `Invalid tab ID: ${tabId}`,
  ].includes(error.message);
}

async function applyToExistingTab(tabId: number, operation: () => Promise<unknown>): Promise<boolean> {
  try {
    await operation();
    return true;
  } catch (error) {
    if (!isMissingTabError(error, tabId)) throw error;
    return false;
  }
}

async function forgetTabIdentity(tabId: number, expectedCandyId: string): Promise<void> {
  const identities = await loadTabIdentities();
  const key = String(tabId);
  if (identities[key] !== expectedCandyId) return;
  const { [key]: _removed, ...next } = identities;
  await saveTabIdentities(next);
}

async function rememberTabIdentity(tabId: number, candyId: string): Promise<void> {
  const identities = await loadTabIdentities();
  await saveTabIdentities({ ...identities, [String(tabId)]: candyId });
}

export async function mutationForCreatedTab(tab: chrome.tabs.Tab, includeGroups = true): Promise<TabMutationDraft | null> {
  const candidate = tabUrl(tab);
  if (tab.id == null || tab.incognito || !candidate) return null;
  const candyId = await identityFor(tab.id, true);
  return candyId ? { type: "open", tab: {
    candyId, windowId: tab.windowId, index: tab.index,
    groupId: includeGroups && tab.groupId != null && tab.groupId >= 0 ? tab.groupId : null,
    active: tab.active, pinned: tab.pinned, title: (tab.title ?? "").slice(0, 4_096), url: new URL(candidate).href,
  } } : null;
}

export async function mutationsForUpdatedTab(
  tabId: number,
  changeInfo: chrome.tabs.OnUpdatedInfo,
  tab: chrome.tabs.Tab,
  includeGroups = true,
): Promise<TabMutationDraft[]> {
  const identities = await loadTabIdentities();
  const existing = identities[String(tabId)];
  const candidate = tabUrl(tab);
  if (tab.incognito || !candidate) {
    pendingRemoteNavigations.delete(tabId);
    if (!existing) return [];
    if (!tab.incognito && isTransientNavigation(changeInfo, tab)) return [];
    const { [String(tabId)]: _removed, ...next } = identities;
    await saveTabIdentities(next);
    return [{ type: "close", candyId: existing }];
  }
  if (!existing) {
    const opened = await mutationForCreatedTab(tab, includeGroups);
    return opened ? [opened] : [];
  }
  const normalizedHref = new URL(candidate).href;
  let suppressNavigate = false;
  const pendingRemote = pendingRemoteNavigations.get(tabId);
  if (pendingRemote) {
    if (Date.now() > pendingRemote.expiresAt) {
      pendingRemoteNavigations.delete(tabId);
    } else if (changeInfo.url !== undefined && normalizedHref !== pendingRemote.url) {
      pendingRemoteNavigations.delete(tabId);
    } else if (normalizedHref === pendingRemote.url) {
      suppressNavigate = true;
      if (changeInfo.status === "complete") {
        pendingRemoteNavigations.delete(tabId);
      }
    }
  }
  const mutations: TabMutationDraft[] = [];
  if (!suppressNavigate && (changeInfo.url !== undefined || changeInfo.title !== undefined)) {
    mutations.push({
      type: "navigate",
      candyId: existing,
      url: normalizedHref,
      title: (tab.title ?? "").slice(0, 4_096),
    });
  }
  if (changeInfo.pinned !== undefined) {
    mutations.push({ type: "set-pinned", candyId: existing, pinned: tab.pinned });
  }
  return mutations;
}

export async function mutationForRemovedTab(tabId: number): Promise<TabMutationDraft | null> {
  pendingRemoteNavigations.delete(tabId);
  const identities = await loadTabIdentities();
  const candyId = identities[String(tabId)];
  if (!candyId) return null;
  const { [String(tabId)]: _removed, ...next } = identities;
  await saveTabIdentities(next);
  return { type: "close", candyId };
}

export async function mutationForMovedTab(tabId: number, _toIndex: number): Promise<TabMutationDraft | null> {
  const candyId = await identityFor(tabId, false);
  if (!candyId) return null;
  const snapshot = await collectTabSnapshot();
  return { type: "reorder", orderedCandyIds: snapshot.tabs.map((tab) => tab.candyId) };
}

export async function applyTabMutation(mutation: TabMutation): Promise<number | null> {
  const api = extensionApi();
  const identities = await loadTabIdentities();
  const candyId = mutation.type === "open" ? mutation.tab.candyId : mutation.type === "reorder" ? undefined : mutation.candyId;
  const entry = candyId ? Object.entries(identities).find(([, identity]) => identity === candyId) : undefined;
  const tabId = entry ? Number(entry[0]) : undefined;
  switch (mutation.type) {
    case "open": {
      const desired = mutation.tab;
      if (tabId !== undefined) {
        const applied = await applyToExistingTab(tabId, async () => {
          await api.tabs.update(tabId, { url: desired.url, pinned: desired.pinned });
          await api.tabs.move(tabId, { index: desired.index });
        });
        if (applied) {
          recordPendingRemoteNavigation(tabId, desired.url);
          return tabId;
        }
        await forgetTabIdentity(tabId, desired.candyId);
      }
      const normalWindowId = await resolveNormalWindowId(api, desired.windowId);
      const created = await createNormalTab(api, {
        ...(normalWindowId !== undefined ? { windowId: normalWindowId } : {}),
        url: desired.url,
        pinned: desired.pinned,
        active: false,
        index: desired.index,
      });
      recordPendingRemoteNavigation(created.id, desired.url);
      await rememberTabIdentity(created.id, desired.candyId);
      return created.id;
    }
    case "navigate": {
      if (tabId === undefined) return null;
      let tab: chrome.tabs.Tab | undefined;
      const found = await applyToExistingTab(tabId, async () => { tab = await api.tabs.get(tabId); });
      if (!found) {
        await forgetTabIdentity(tabId, mutation.candyId);
        return null;
      }
      if (tabAlreadyTargetsUrl(tab!, mutation.url)) return tabId;
      const applied = await applyToExistingTab(tabId, () =>
        api.tabs.update(tabId, { url: mutation.url }));
      if (!applied) await forgetTabIdentity(tabId, mutation.candyId);
      else recordPendingRemoteNavigation(tabId, mutation.url);
      return applied ? tabId : null;
    }
    case "close":
      if (tabId !== undefined) {
        pendingRemoteNavigations.delete(tabId);
        const applied = await applyToExistingTab(tabId, () => api.tabs.remove(tabId));
        await forgetTabIdentity(tabId, mutation.candyId);
        return applied ? tabId : null;
      }
      return null;
    case "reorder":
      for (let index = 0; index < mutation.orderedCandyIds.length; index += 1) {
        const desiredId = mutation.orderedCandyIds[index]!;
        const browserEntry = Object.entries(identities).find(([, id]) => id === desiredId);
        if (browserEntry) {
          const browserTabId = Number(browserEntry[0]);
          const applied = await applyToExistingTab(browserTabId, () => api.tabs.move(browserTabId, { index }));
          if (!applied) await forgetTabIdentity(browserTabId, desiredId);
        }
      }
      return null;
    case "set-pinned": {
      if (tabId === undefined) return null;
      const applied = await applyToExistingTab(tabId, () => api.tabs.update(tabId, { pinned: mutation.pinned }));
      if (!applied) await forgetTabIdentity(tabId, mutation.candyId);
      return applied ? tabId : null;
    }
  }
}
