import { removeEndpointPermission, requestSetupPermissions, requestSyncPermissions } from "../browser-adapters/permissions.js";
import { SYNC_TYPES, type StoredSettings, type SyncSelection, type SyncStatus, type VaultSecrets } from "../core/models.js";
import { defaultDeviceIconId, DEVICE_ICON_CATALOG, DEVICE_ICON_IDS } from "../core/device-icon-catalog.js";
import { endpointPermissionOrigin, endpointTransportWarning, normalizeEndpoint } from "../core/endpoint-rules.js";
import {
  createRecoveryEnvelope,
  createVault,
  decryptDeviceIcon,
  decryptDeviceName,
  deriveDeviceIconDescriptor,
  encryptDeviceIcon,
  encryptDeviceName,
  fingerprintDeviceKey,
  generateDeviceIdentity,
  randomBytes,
  unlockRecoveryEnvelope,
  unlockVault,
} from "../crypto/crypto.js";
import { base64UrlToBytes, bytesToBase64Url, utf8 } from "../crypto/encoding.js";
import { extensionApi } from "../platform/webextension.js";
import { CandySyncApiClient } from "../protocol/api-client.js";
import {
  clearAllSyncData,
  clearSessionSecrets,
  loadSessionSecrets,
  loadSettings,
  loadStatus,
  saveSessionSecrets,
  saveSettings,
  saveStatus,
} from "../storage/stores.js";

const element = <T extends HTMLElement>(id: string): T => {
  const value = document.getElementById(id);
  if (!value) throw new Error(`Missing options element: ${id}`);
  return value as T;
};

const setupForm = element<HTMLFormElement>("setup-form");
const endpointInput = element<HTMLInputElement>("endpoint");
const usernameInput = element<HTMLInputElement>("username");
const passwordInput = element<HTMLInputElement>("password");
const deviceNameInput = element<HTMLInputElement>("device-name");
const deviceIconInput = element<HTMLSelectElement>("device-icon");
const passphraseInput = element<HTMLInputElement>("passphrase");
const confirmationInput = element<HTMLInputElement>("passphrase-confirmation");
const confirmationField = element<HTMLElement>("confirmation-field");
const acknowledgeRow = element<HTMLElement>("acknowledge-row");
const acknowledgeInput = element<HTMLInputElement>("acknowledge");
const tabsInput = element<HTMLInputElement>("sync-tabs");
const bookmarksInput = element<HTMLInputElement>("sync-bookmarks");
const groupsInput = element<HTMLInputElement>("sync-groups");
const connectButton = element<HTMLButtonElement>("connect");
const unlockButton = element<HTMLButtonElement>("unlock");
const saveSelectionButton = element<HTMLButtonElement>("save-selection");
const syncNowButton = element<HTMLButtonElement>("sync-now");
const lockButton = element<HTMLButtonElement>("lock");
const disconnectButton = element<HTMLButtonElement>("disconnect");
const disconnectConfirm = element<HTMLElement>("disconnect-confirm");
const confirmDisconnectButton = element<HTMLButtonElement>("confirm-disconnect");
const cancelDisconnectButton = element<HTMLButtonElement>("cancel-disconnect");
const authRecoveryBanner = element<HTMLElement>("auth-recovery-banner");
const feedback = element<HTMLElement>("feedback");
const statusCard = element<HTMLElement>("status-card");
const statusCode = element<HTMLElement>("status-code");
const statusMessage = element<HTMLElement>("status-message");
const transportWarning = element<HTMLElement>("transport-warning");
const devicesSection = element<HTMLElement>("devices");
const devicesNavLink = document.getElementById("devices-nav-link");
const refreshDevicesButton = element<HTMLButtonElement>("refresh-devices");
const devicesLockedHint = element<HTMLElement>("devices-locked-hint");
const devicesList = element<HTMLUListElement>("devices-list");
const revokeBox = element<HTMLElement>("revoke-box");
const revokeTargetLabel = element<HTMLElement>("revoke-target-label");
const revokePasswordInput = element<HTMLInputElement>("revoke-password");
const confirmRevokeButton = element<HTMLButtonElement>("confirm-revoke");
const cancelRevokeButton = element<HTMLButtonElement>("cancel-revoke");
const devicesFeedback = element<HTMLElement>("devices-feedback");

let settings: StoredSettings | null = null;
let pendingRevokeDeviceId: string | null = null;
let setupInFlight = false;

const ICON_BY_ID = new Map(DEVICE_ICON_CATALOG.map((icon) => [icon.id, icon]));

const permissionOrigin = (endpoint: string): string => endpointPermissionOrigin(endpoint);

function selection(): SyncSelection {
  return { tabs: tabsInput.checked, bookmarks: false, groups: groupsInput.checked };
}

function setBusy(busy: boolean): void {
  for (const button of [
    connectButton,
    unlockButton,
    saveSelectionButton,
    syncNowButton,
    lockButton,
    disconnectButton,
    confirmDisconnectButton,
    refreshDevicesButton,
    confirmRevokeButton,
  ]) {
    button.disabled = busy;
  }
}

function showFeedback(message: string, kind: "error" | "success" | "neutral" = "neutral"): void {
  feedback.textContent = message;
  feedback.className = kind === "neutral" ? "feedback" : `feedback ${kind}`;
}

function showDevicesFeedback(message: string, kind: "error" | "success" | "neutral" = "neutral"): void {
  devicesFeedback.textContent = message;
  devicesFeedback.className = kind === "neutral" ? "feedback" : `feedback ${kind}`;
}

function renderTransportWarning(): void {
  const message = endpointTransportWarning(endpointInput.value);
  const nextText = message ?? "";
  if (transportWarning.textContent !== nextText) transportWarning.textContent = nextText;
  transportWarning.hidden = message === null;
}

function statusLabel(code: SyncStatus["code"]): string {
  return ({
    unconfigured: "Not configured",
    locked: "Locked",
    ready: "Ready",
    syncing: "Synchronizing …",
    current: "Current",
    offline: "Offline",
    "auth-error": "Authentication failed",
    "crypto-error": "Decryption failed",
    "permission-required": "Permission required",
    incompatible: "Server incompatible",
  })[code];
}

async function renderStatus(): Promise<void> {
  const current = await loadStatus();
  statusCard.dataset.state = current.code;
  statusCode.textContent = statusLabel(current.code);
  statusMessage.textContent = `${current.message} · ${new Date(current.updatedAt).toLocaleString()}`;
  authRecoveryBanner.hidden = current.code !== "auth-error";
}

function defaultDeviceName(): string {
  return `${navigator.userAgent.includes("Firefox") ? "Firefox" : "Chromium"} on this device`;
}

function renderConfigured(config: StoredSettings): void {
  endpointInput.value = config.endpoint;
  usernameInput.value = config.username;
  deviceNameInput.value = config.deviceName;
  deviceIconInput.value = DEVICE_ICON_IDS.has(config.deviceIconId)
    ? config.deviceIconId
    : defaultDeviceIconId(navigator.userAgent, navigator.maxTouchPoints);
  tabsInput.checked = config.selection.tabs;
  bookmarksInput.checked = false;
  groupsInput.checked = config.selection.groups;
  for (const input of [endpointInput, usernameInput, deviceNameInput, deviceIconInput, passwordInput]) input.disabled = true;
  passwordInput.required = false;
  confirmationInput.required = false;
  acknowledgeInput.required = false;
  confirmationField.hidden = true;
  acknowledgeRow.hidden = true;
  connectButton.hidden = true;
  unlockButton.hidden = false;
  saveSelectionButton.hidden = false;
  disconnectButton.hidden = false;
  disconnectConfirm.hidden = true;
  devicesSection.hidden = false;
  if (devicesNavLink) devicesNavLink.hidden = false;
  passphraseInput.autocomplete = "off";
}

function renderUnconfigured(): void {
  endpointInput.value = "";
  usernameInput.value = "";
  passwordInput.value = "";
  deviceNameInput.value = defaultDeviceName();
  deviceIconInput.value = defaultDeviceIconId(navigator.userAgent, navigator.maxTouchPoints);
  passphraseInput.value = "";
  confirmationInput.value = "";
  acknowledgeInput.checked = false;
  tabsInput.checked = true;
  bookmarksInput.checked = false;
  groupsInput.checked = true;
  for (const input of [endpointInput, usernameInput, deviceNameInput, deviceIconInput, passwordInput]) input.disabled = false;
  passwordInput.required = true;
  confirmationInput.required = true;
  acknowledgeInput.required = true;
  confirmationField.hidden = false;
  acknowledgeRow.hidden = false;
  connectButton.hidden = false;
  unlockButton.hidden = true;
  unlockButton.textContent = "Unlock this session";
  saveSelectionButton.hidden = true;
  disconnectButton.hidden = true;
  disconnectConfirm.hidden = true;
  authRecoveryBanner.hidden = true;
  devicesSection.hidden = true;
  if (devicesNavLink) devicesNavLink.hidden = true;
  devicesList.replaceChildren();
  revokeBox.hidden = true;
  pendingRevokeDeviceId = null;
  revokePasswordInput.value = "";
  showDevicesFeedback("");
  passphraseInput.autocomplete = "new-password";
  renderTransportWarning();
}

async function renderDevices(): Promise<void> {
  const currentSettings = settings;
  if (!currentSettings) {
    devicesSection.hidden = true;
    return;
  }
  devicesSection.hidden = false;
  const secrets = await loadSessionSecrets();
  if (!secrets) {
    devicesLockedHint.hidden = false;
    devicesList.replaceChildren();
    revokeBox.hidden = true;
    pendingRevokeDeviceId = null;
    return;
  }
  devicesLockedHint.hidden = true;
  const workspaceKey = base64UrlToBytes(secrets.workspaceKey);
  try {
    const api = new CandySyncApiClient(currentSettings.endpoint);
    await api.discover();
    const records = await api.listDevices(secrets.deviceToken);
    const items: HTMLLIElement[] = [];
    for (const record of records) {
      let name = record.deviceId;
      let iconEmoji = "💻";
      let iconLabel = "Device";
      try {
        const fingerprint = await fingerprintDeviceKey(base64UrlToBytes(record.publicKey));
        name = await decryptDeviceName(workspaceKey, currentSettings.workspaceId, fingerprint, record.encryptedName);
        if (record.encryptedIcon) {
          const descriptor = await decryptDeviceIcon(workspaceKey, currentSettings.workspaceId, fingerprint, record.encryptedIcon);
          const catalogEntry = ICON_BY_ID.get(descriptor.catalogId);
          if (catalogEntry) {
            iconEmoji = catalogEntry.emoji;
            iconLabel = catalogEntry.label;
          }
        }
      } catch {
        // Fall back to safe opaque identifier if decryption fails for a legacy/corrupted record.
      }
      const li = document.createElement("li");
      li.className = "device-item";

      const meta = document.createElement("div");
      meta.className = "device-meta";

      const iconEl = document.createElement("span");
      iconEl.className = "device-icon";
      iconEl.textContent = iconEmoji;
      iconEl.title = iconLabel;
      iconEl.setAttribute("aria-hidden", "true");

      const info = document.createElement("div");
      info.className = "device-info";
      const title = document.createElement("strong");
      title.textContent = record.deviceId === currentSettings.deviceId ? `${name} (This device)` : name;
      const seen = document.createElement("small");
      seen.textContent = `Last seen: ${new Date(record.lastSeenAt).toLocaleString()}`;
      info.append(title, seen);
      meta.append(iconEl, info);

      const actions = document.createElement("div");
      actions.className = "device-actions";
      const badge = document.createElement("span");
      badge.className = "device-status";
      badge.dataset.status = record.status;
      badge.textContent = record.status;
      actions.append(badge);

      if (record.status === "active") {
        const revokeBtn = document.createElement("button");
        revokeBtn.type = "button";
        revokeBtn.className = "danger";
        revokeBtn.textContent = "Revoke";
        revokeBtn.setAttribute("aria-label", `Revoke ${name}`);
        revokeBtn.addEventListener("click", () => {
          pendingRevokeDeviceId = record.deviceId;
          revokeTargetLabel.textContent = `Revoke access for "${name}"?`;
          revokePasswordInput.value = "";
          revokeBox.hidden = false;
          showDevicesFeedback("");
          revokePasswordInput.focus();
        });
        actions.append(revokeBtn);
      }

      li.append(meta, actions);
      items.push(li);
    }
    devicesList.replaceChildren(...items);
  } catch (error) {
    showDevicesFeedback(error instanceof Error ? error.message : "Failed to load devices.", "error");
  } finally {
    workspaceKey.fill(0);
  }
}

async function performLocalDisconnect(statusFeedback?: string): Promise<void> {
  const endpoint = settings?.endpoint;
  try {
    const result = await extensionApi().runtime.sendMessage({ type: "DISCONNECT" }) as { ok?: boolean } | undefined;
    if (!result?.ok) await clearAllSyncData();
  } catch {
    await clearAllSyncData();
  }
  if (endpoint) {
    await removeEndpointPermission(permissionOrigin(endpoint)).catch(() => undefined);
  }
  settings = null;
  renderUnconfigured();
  await renderStatus();
  if (statusFeedback) showFeedback(statusFeedback, "success");
}

async function initialize(): Promise<void> {
  for (const icon of DEVICE_ICON_CATALOG) {
    const option = document.createElement("option");
    option.value = icon.id;
    option.textContent = `${icon.emoji} ${icon.label}`;
    deviceIconInput.append(option);
  }
  deviceIconInput.value = defaultDeviceIconId(navigator.userAgent, navigator.maxTouchPoints);
  settings = await loadSettings();
  if (settings) {
    renderConfigured(settings);
    if (await loadSessionSecrets()) unlockButton.textContent = "Session is unlocked";
  } else {
    deviceNameInput.value = defaultDeviceName();
  }
  renderTransportWarning();
  await renderStatus();
  await renderDevices();
}

endpointInput.addEventListener("input", renderTransportWarning);

async function handleUnlock(): Promise<void> {
  if (!settings) return;
  if (!passphraseInput.value) {
    showFeedback("Enter passphrase to unlock.", "error");
    return;
  }
  setBusy(true);
  const passphrase = utf8(passphraseInput.value);
  passphraseInput.value = "";
  try {
    const secrets = await unlockVault(passphrase, settings.vault);
    await saveSessionSecrets(secrets);
    await saveStatus({ code: "ready", message: "Keys unlocked for this browser session.", updatedAt: new Date().toISOString() });
    unlockButton.textContent = "Session is unlocked";
    showFeedback("Session unlocked. The passphrase was discarded.", "success");
    await extensionApi().runtime.sendMessage({ type: "UNLOCK" });
    await renderDevices();
  } catch {
    await saveStatus({ code: "crypto-error", message: "Passphrase is incorrect or the vault is damaged.", updatedAt: new Date().toISOString() });
    showFeedback("Passphrase is incorrect or the local vault is damaged.", "error");
  } finally {
    passphrase.fill(0);
    setBusy(false);
    await renderStatus();
  }
}

setupForm.addEventListener("submit", async (event) => {
  event.preventDefault();
  if (settings) {
    await handleUnlock();
    return;
  }
  if (setupInFlight) return;
  let password = passwordInput.value;
  const passphraseText = passphraseInput.value;
  const confirmationText = confirmationInput.value;
  const currentSelection = selection();
  const capabilities = SYNC_TYPES.filter((type) => currentSelection[type]);
  if (capabilities.length === 0) {
    showFeedback("Select at least one data type to synchronize.", "error");
    return;
  }
  let endpoint: string;
  try {
    endpoint = normalizeEndpoint(endpointInput.value);
  } catch (error) {
    showFeedback(error instanceof Error ? error.message : "Endpoint is invalid.", "error");
    return;
  }
  if (passphraseText !== confirmationText) {
    showFeedback("Passphrase confirmation does not match.", "error");
    return;
  }
  if (passphraseText.length < 16 || !acknowledgeInput.checked) {
    showFeedback("Use at least 16 characters and acknowledge the loss warning.", "error");
    return;
  }
  if (passphraseText === password) {
    showFeedback("Use different values for the server password and E2EE passphrase.", "error");
    return;
  }

  setupInFlight = true;
  setBusy(true);
  let granted = false;
  try {
    // Permission request must remain the first asynchronous call in this user gesture.
    granted = await requestSetupPermissions(currentSelection, permissionOrigin(endpoint));
  } catch (error) {
    setupInFlight = false;
    setBusy(false);
    showFeedback(error instanceof Error ? error.message : "Permission request failed.", "error");
    return;
  }
  if (!granted) {
    setupInFlight = false;
    setBusy(false);
    showFeedback("The required browser or endpoint permission was not granted.", "error");
    return;
  }

  showFeedback("Checking the server and generating local keys …");
  const passphrase = utf8(passphraseText);
  let devicePrivateKey: Uint8Array | null = null;
  let workspaceKey: Uint8Array | null = null;
  let committed = false;
  passphraseInput.value = "";
  confirmationInput.value = "";
  passwordInput.value = "";
  try {
    const api = new CandySyncApiClient(endpoint);
    const discovery = await api.discover();
    if (!discovery.features.includes("encrypted-device-icons")) throw new Error("Server does not support encrypted device icons.");
    if (!discovery.features.includes("editable-tab-profiles")) throw new Error("Server does not support editable synced tab profiles.");
    const bootstrap = await api.bootstrap(usernameInput.value.trim(), password);
    const deviceIdentity = await generateDeviceIdentity();
    devicePrivateKey = deviceIdentity.privateKeyPkcs8;
    if (bootstrap.initialized) {
      if (!bootstrap.recoveryEnvelope) throw new Error("Initialized workspace has no recovery envelope.");
      workspaceKey = await unlockRecoveryEnvelope(passphrase, bootstrap.recoveryEnvelope, bootstrap.workspaceId, bootstrap.kdf);
    } else {
      workspaceKey = randomBytes(32);
    }
    const encryptedName = await encryptDeviceName(
      workspaceKey,
      bootstrap.workspaceId,
      deviceIdentity.fingerprint,
      deviceNameInput.value.trim(),
    );
    const iconDescriptor = deriveDeviceIconDescriptor(
      navigator.userAgent,
      deviceIdentity.fingerprint,
      navigator.maxTouchPoints,
      deviceIconInput.value,
    );
    const encryptedIcon = await encryptDeviceIcon(workspaceKey, bootstrap.workspaceId, deviceIdentity.fingerprint, iconDescriptor);
    const recoveryEnvelope = bootstrap.initialized
      ? undefined
      : await createRecoveryEnvelope(passphrase, workspaceKey, bootstrap.workspaceId, bootstrap.kdf);
    const enrolled = await api.enroll(usernameInput.value.trim(), password, {
      deviceName: encryptedName,
      deviceIcon: encryptedIcon,
      deviceKeyFingerprint: deviceIdentity.fingerprint,
      publicKey: bytesToBase64Url(deviceIdentity.publicKeySpki),
      capabilities,
      ...(recoveryEnvelope ? { recoveryEnvelope } : {}),
    });
    deviceIdentity.publicKeySpki.fill(0);
    if (enrolled.workspaceId !== bootstrap.workspaceId) throw new Error("Server changed the workspace during setup.");
    const secrets: VaultSecrets = {
      workspaceKey: bytesToBase64Url(workspaceKey),
      devicePrivateKeyPkcs8: bytesToBase64Url(devicePrivateKey),
      deviceToken: enrolled.token,
      workspaceId: enrolled.workspaceId,
      deviceId: enrolled.deviceId,
    };
    const vault = await createVault(passphrase, secrets);
    const nextSettings: StoredSettings = {
      schemaVersion: 1,
      endpoint,
      username: usernameInput.value.trim(),
      deviceName: deviceNameInput.value.trim(),
      deviceIconId: deviceIconInput.value,
      workspaceId: enrolled.workspaceId,
      deviceId: enrolled.deviceId,
      cursor: enrolled.cursor,
      tabRevision: "0",
      selection: currentSelection,
      vault,
    };
    await saveSettings(nextSettings);
    committed = true;
    await saveSessionSecrets(secrets);
    await saveStatus({ code: "ready", message: "Device enrolled; the first encrypted sync is starting.", updatedAt: new Date().toISOString() });
    settings = nextSettings;
    renderConfigured(nextSettings);
    unlockButton.textContent = "Session is unlocked";
    showFeedback("Device enrolled securely. Password and passphrase were not stored.", "success");
    await extensionApi().runtime.sendMessage({ type: "SYNC_NOW" });
    await renderDevices();
  } catch (error) {
    if (committed) {
      settings = await loadSettings();
      if (settings) renderConfigured(settings);
      await saveStatus({ code: "offline", message: "Setup is saved; unlock again to continue.", updatedAt: new Date().toISOString() });
    } else {
      await removeEndpointPermission(permissionOrigin(endpoint)).catch(() => undefined);
    }
    showFeedback(error instanceof Error ? error.message : "Setup failed.", "error");
  } finally {
    password = "";
    devicePrivateKey?.fill(0);
    workspaceKey?.fill(0);
    passphrase.fill(0);
    setupInFlight = false;
    setBusy(false);
    await renderStatus();
  }
});

unlockButton.addEventListener("click", handleUnlock);

saveSelectionButton.addEventListener("click", async () => {
  if (!settings) return;
  const nextSelection = selection();
  setBusy(true);
  try {
    const granted = await requestSyncPermissions(nextSelection);
    if (!granted) {
      showFeedback("Selection was not changed because a permission is missing.", "error");
      const current = await loadSettings();
      if (current) renderConfigured(current);
      return;
    }
    const result = await extensionApi().runtime.sendMessage({ type: "UPDATE_SELECTION", selection: nextSelection }) as { ok?: boolean; error?: string };
    if (!result?.ok) {
      showFeedback(result?.error ?? "Selection could not be saved.", "error");
      return;
    }
    settings = await loadSettings();
    showFeedback("Selection saved.", "success");
  } catch (error) {
    showFeedback(error instanceof Error ? error.message : "Selection could not be saved.", "error");
  } finally {
    setBusy(false);
    await renderStatus();
  }
});

syncNowButton.addEventListener("click", async () => {
  setBusy(true);
  try {
    await extensionApi().runtime.sendMessage({ type: "SYNC_NOW" });
    await renderDevices();
  } finally {
    setBusy(false);
    await renderStatus();
  }
});

lockButton.addEventListener("click", async () => {
  if (!settings) return;
  setBusy(true);
  try {
    await clearSessionSecrets();
    await extensionApi().runtime.sendMessage({ type: "LOCK" }).catch(() => undefined);
    unlockButton.textContent = "Unlock this session";
    await saveStatus({ code: "locked", message: "Local keys were removed from session storage.", updatedAt: new Date().toISOString() });
    showFeedback("Session locked.", "success");
    await renderDevices();
  } finally {
    setBusy(false);
    await renderStatus();
  }
});

disconnectButton.addEventListener("click", () => {
  disconnectConfirm.hidden = false;
});

cancelDisconnectButton.addEventListener("click", () => {
  disconnectConfirm.hidden = true;
});

confirmDisconnectButton.addEventListener("click", async () => {
  if (!settings) return;
  setBusy(true);
  try {
    await performLocalDisconnect("Local sync configuration cleared.");
  } finally {
    setBusy(false);
  }
});

refreshDevicesButton.addEventListener("click", async () => {
  showDevicesFeedback("");
  await renderDevices();
});

cancelRevokeButton.addEventListener("click", () => {
  revokeBox.hidden = true;
  pendingRevokeDeviceId = null;
  revokePasswordInput.value = "";
});

confirmRevokeButton.addEventListener("click", async () => {
  if (!settings || !pendingRevokeDeviceId) return;
  let password = revokePasswordInput.value;
  revokePasswordInput.value = "";
  if (!password) {
    showDevicesFeedback("Enter the server password to revoke a device.", "error");
    return;
  }
  const targetDeviceId = pendingRevokeDeviceId;
  setBusy(true);
  try {
    const api = new CandySyncApiClient(settings.endpoint);
    await api.discover();
    await api.revokeDevice(settings.username, password, targetDeviceId);
    revokeBox.hidden = true;
    pendingRevokeDeviceId = null;
    if (targetDeviceId === settings.deviceId) {
      await performLocalDisconnect("This device was revoked and local sync data was cleared.");
    } else {
      showDevicesFeedback("Device revoked.", "success");
      await renderDevices();
    }
  } catch (error) {
    showDevicesFeedback(error instanceof Error ? error.message : "Failed to revoke device.", "error");
  } finally {
    password = "";
    setBusy(false);
  }
});

extensionApi().storage.onChanged.addListener((_changes, area) => {
  if (area === "local") void renderStatus();
});

void initialize();
