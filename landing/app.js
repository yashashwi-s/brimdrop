(function (root) {
  "use strict";

  const STORAGE_KEY_WAITLIST = "brimdrop_waitlist_queue_v1";
  const STORAGE_KEY_THEME = "brimdrop_theme_preference_v1";

  const ALLOWED_ANDROID_OEMS = Object.freeze({
    pixel: "Pixel",
    samsung: "Samsung",
    xiaomi: "Xiaomi",
    "oneplus-realme": "OnePlus/Realme",
    other: "Other",
  });

  const ALLOWED_MACOS_VERSIONS = Object.freeze({
    "macos-14-sonoma": "14 Sonoma",
    "macos-15-sequoia": "15 Sequoia",
    "macos-26-27": "26/27",
  });

  const ALLOWED_USE_CASES = Object.freeze({
    notifications: "Notifications + inline reply",
    clipboard: "Universal clipboard",
    "file-transfers": "200-photo & 1 GB transfers",
    "phone-status": "Live battery & recent photos",
    "remote-actions": "Ring, open URL & media remote",
    "tailscale-lan": "Private LAN / Tailscale sync",
    "replace-cloud": "Replace cloud sync fees",
  });

  const SCOPE_LABELS = Object.freeze({
    notifications: "Notifications",
    clipboard: "Clipboard",
    files: "Files",
  });

  const ACTION_DESCRIPTIONS = Object.freeze({
    notifications: "Notification mirror event",
    clipboard: "Shared clipboard payload",
    files: "1 GB resumable file transfer",
  });

  const MEDIA_ACTION_LABELS = Object.freeze({
    previous: "Previous track",
    "play-pause": "Play / Pause",
    next: "Next track",
  });

  const CSV_COLUMNS = Object.freeze([
    "submittedAt",
    "email",
    "androidOem",
    "macosVersion",
    "useCases",
    "delivery",
    "source",
  ]);

  /* --------------------------------------------------------------------------
   * Route Priority & Per-Route Scope Engine
   * ------------------------------------------------------------------------ */

  function createDefaultRoutes() {
    return [
      {
        id: "lan",
        kind: "lan",
        label: "LAN Direct",
        endpoint: "192.168.1.42:4433",
        transport: "Local Wi-Fi QUIC direct",
        reachable: true,
        skipped: false,
        scopes: { notifications: true, clipboard: true, files: true },
      },
      {
        id: "tailscale",
        kind: "tailscale",
        label: "Tailscale HTTPS",
        endpoint: "pixel.tailnet.ts.net",
        transport: "Encrypted Tailnet HTTPS",
        reachable: true,
        skipped: false,
        scopes: { notifications: true, clipboard: true, files: true },
      },
      {
        id: "iroh-direct",
        kind: "iroh-direct",
        label: "iroh Direct QUIC",
        endpoint: "brimdrop/sync/1 (direct)",
        transport: "NAT-traversed peer-to-peer QUIC",
        reachable: true,
        skipped: false,
        scopes: { notifications: true, clipboard: true, files: true },
      },
      {
        id: "iroh-relay",
        kind: "iroh-relay",
        label: "Self-Hosted Relay",
        endpoint: "relay.brimdrop.app",
        transport: "Blind encrypted iroh-relay fallback",
        reachable: true,
        skipped: false,
        scopes: { notifications: true, clipboard: false, files: false },
      },
    ];
  }

  function cloneRoutes(routes) {
    return routes.map((r) => ({
      ...r,
      scopes: { ...r.scopes },
    }));
  }

  function reorderRoutes(routes, fromIndex, toIndex) {
    const next = cloneRoutes(routes);
    if (
      !Number.isInteger(fromIndex) ||
      !Number.isInteger(toIndex) ||
      fromIndex < 0 ||
      fromIndex >= next.length ||
      toIndex < 0 ||
      toIndex >= next.length ||
      fromIndex === toIndex
    ) {
      return next;
    }
    const [moved] = next.splice(fromIndex, 1);
    next.splice(toIndex, 0, moved);
    return next;
  }

  function toggleRoutePermission(routes, routeId, scopeKey) {
    if (!Object.prototype.hasOwnProperty.call(SCOPE_LABELS, scopeKey)) {
      return cloneRoutes(routes);
    }
    return routes.map((route) => {
      if (route.id !== routeId) {
        return { ...route, scopes: { ...route.scopes } };
      }
      return {
        ...route,
        scopes: {
          ...route.scopes,
          [scopeKey]: !route.scopes[scopeKey],
        },
      };
    });
  }

  function setRouteReachability(routes, routeId, reachable) {
    return routes.map((route) => {
      if (route.id !== routeId) {
        return { ...route, scopes: { ...route.scopes } };
      }
      const isReachable = Boolean(reachable);
      return {
        ...route,
        reachable: isReachable,
        skipped: route.kind === "lan" ? !isReachable : false,
        scopes: { ...route.scopes },
      };
    });
  }

  function applyNetworkScenario(routes, scenarioId) {
    const next = cloneRoutes(routes);
    for (const route of next) {
      if (scenarioId === "normal") {
        route.reachable = true;
        route.skipped = false;
      } else if (scenarioId === "lan-down") {
        if (route.kind === "lan") {
          route.reachable = false;
          route.skipped = true;
        } else {
          route.reachable = true;
          route.skipped = false;
        }
      } else if (scenarioId === "strict-nat") {
        if (route.kind === "lan") {
          route.reachable = false;
          route.skipped = true;
        } else if (route.kind === "iroh-relay") {
          route.reachable = true;
          route.skipped = false;
        } else {
          route.reachable = false;
          route.skipped = false;
        }
      } else if (scenarioId === "retry-lan-last") {
        if (route.kind === "lan") {
          route.reachable = true;
          route.skipped = true;
        } else {
          route.reachable = false;
          route.skipped = false;
        }
      }
    }
    return next;
  }

  function resolveRouteState(routes) {
    const list = cloneRoutes(routes);
    const primaryCandidates = [];
    const deferredLanRoutes = [];

    for (const route of list) {
      if (route.kind === "lan" && (route.skipped || !route.reachable)) {
        route.skipped = true;
        deferredLanRoutes.push(route);
      } else {
        primaryCandidates.push(route);
      }
    }

    const effectiveOrder = [...primaryCandidates, ...deferredLanRoutes];
    let activeRoute = null;
    let mode = "offline";
    let lanRetriedLast = false;
    let reason = "No route is currently reachable.";

    for (const candidate of primaryCandidates) {
      if (candidate.reachable) {
        activeRoute = candidate;
        mode = deferredLanRoutes.length > 0 ? "fallback-after-lan-skip" : "primary";
        reason =
          deferredLanRoutes.length > 0
            ? `Unreachable LAN marked Skipped (retry last); connected via ${candidate.label}.`
            : `Connected on highest-priority reachable route (${candidate.label}).`;
        break;
      }
    }

    if (!activeRoute && deferredLanRoutes.length > 0) {
      lanRetriedLast = true;
      const recoveredLan = deferredLanRoutes.find((r) => r.reachable) || null;
      if (recoveredLan) {
        activeRoute = recoveredLan;
        mode = "lan-retried-last";
        reason = `All non-LAN routes failed; retried skipped ${recoveredLan.label} last and reconnected.`;
      } else {
        mode = "offline-after-lan-retry";
        reason =
          "All primary routes failed; retried skipped LAN route last, but no path responded.";
      }
    }

    return {
      activeRoute,
      mode,
      lanRetriedLast,
      skippedLanIds: deferredLanRoutes.map((r) => r.id),
      effectiveOrder,
      reason,
    };
  }

  function evaluateActionOnRoute(resolution, actionKey) {
    const actionLabel = ACTION_DESCRIPTIONS[actionKey] || actionKey;
    const scopeLabel = SCOPE_LABELS[actionKey] || actionKey;

    if (!resolution || !resolution.activeRoute) {
      return {
        allowed: false,
        code: "no-active-route",
        action: actionKey,
        routeId: null,
        routeLabel: null,
        message: `${actionLabel} paused: no reachable route is active.`,
      };
    }

    const route = resolution.activeRoute;
    if (route.scopes && route.scopes[actionKey] === true) {
      const skipNote =
        resolution.mode === "fallback-after-lan-skip"
          ? " (LAN skipped — unreachable)"
          : resolution.mode === "lan-retried-last"
            ? " (recovered on LAN retry-last)"
            : "";
      return {
        allowed: true,
        code: "allowed",
        action: actionKey,
        routeId: route.id,
        routeLabel: route.label,
        message: `Allowed: ${actionLabel} routed over ${route.label}${skipNote}.`,
      };
    }

    return {
      allowed: false,
      code: "scope-blocked",
      action: actionKey,
      routeId: route.id,
      routeLabel: route.label,
      message: `Blocked by per-route policy: "${scopeLabel}" is disabled on ${route.label}. Enable it or switch to a permitted route.`,
    };
  }

  function validateSafeHandoffUrl(raw) {
    if (typeof raw !== "string") {
      return { valid: false, normalized: null, error: "Enter a URL starting with https:// or http://." };
    }
    const trimmed = raw.trim();
    if (!trimmed) {
      return { valid: false, normalized: null, error: "Enter a URL starting with https:// or http://." };
    }
    try {
      const parsed = new URL(trimmed);
      if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
        return {
          valid: false,
          normalized: null,
          error: `Blocked scheme "${parsed.protocol}" — Brimdrop only allows https:// and http:// links.`,
        };
      }
      if (!parsed.hostname) {
        return { valid: false, normalized: null, error: "Enter a valid host name." };
      }
      return { valid: true, normalized: parsed.toString(), error: null };
    } catch {
      return { valid: false, normalized: null, error: "Enter a valid https:// or http:// URL." };
    }
  }

  function formatByteSize(bytes) {
    const n = Number(bytes);
    if (!Number.isFinite(n) || n < 0) return "0 B";
    if (n < 1024) return `${Math.round(n)} B`;
    if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
    if (n < 1024 * 1024 * 1024) return `${(n / (1024 * 1024)).toFixed(1)} MB`;
    return `${(n / (1024 * 1024 * 1024)).toFixed(2)} GB`;
  }

  /* --------------------------------------------------------------------------
   * Waitlist Validation, Honeypot, Queue & Export Engine
   * ------------------------------------------------------------------------ */

  function isValidEmail(raw) {
    if (typeof raw !== "string") {
      return false;
    }
    const email = raw.trim();
    if (email.length < 5 || email.length > 254 || /\s/.test(email)) {
      return false;
    }

    const parts = email.split("@");
    if (parts.length !== 2) {
      return false;
    }

    const [local, domain] = parts;
    if (!local || local.length > 64 || !domain || domain.length > 253) {
      return false;
    }
    if (local.startsWith(".") || local.endsWith(".") || local.includes("..")) {
      return false;
    }
    if (!/^[A-Za-z0-9.!#$%&'*+/=?^_`{|}~-]+$/.test(local)) {
      return false;
    }

    const labels = domain.split(".");
    if (labels.length < 2) {
      return false;
    }

    for (const label of labels) {
      if (
        !label ||
        label.length > 63 ||
        label.startsWith("-") ||
        label.endsWith("-") ||
        !/^[A-Za-z0-9-]+$/.test(label)
      ) {
        return false;
      }
    }

    const tld = labels[labels.length - 1];
    if (!/^[A-Za-z]{2,63}$/.test(tld)) {
      return false;
    }

    return true;
  }

  function validateWaitlistInput(input) {
    const raw = input && typeof input === "object" ? input : {};
    const honeypotVal =
      typeof raw.companyWebsite === "string"
        ? raw.companyWebsite
        : typeof raw.company_website === "string"
          ? raw.company_website
          : "";

    if (honeypotVal.trim().length > 0) {
      return {
        valid: false,
        isSpam: true,
        errors: { honeypot: "Automated spam submission rejected." },
        normalized: null,
      };
    }

    const errors = {};
    const email = typeof raw.email === "string" ? raw.email.trim().toLowerCase() : "";
    const androidOem = typeof raw.androidOem === "string" ? raw.androidOem.trim() : "";
    const macosVersion = typeof raw.macosVersion === "string" ? raw.macosVersion.trim() : "";
    const rawUseCases = Array.isArray(raw.useCases) ? raw.useCases : [];

    if (!email) {
      errors.email = "Enter your email address.";
    } else if (!isValidEmail(email)) {
      errors.email = "Enter a valid email address (for example, alex@domain.com).";
    }

    if (!androidOem) {
      errors.androidOem = "Select your Android OEM.";
    } else if (!Object.prototype.hasOwnProperty.call(ALLOWED_ANDROID_OEMS, androidOem)) {
      errors.androidOem = "Choose a supported Android OEM option.";
    }

    if (!macosVersion) {
      errors.macosVersion = "Select your macOS version.";
    } else if (!Object.prototype.hasOwnProperty.call(ALLOWED_MACOS_VERSIONS, macosVersion)) {
      errors.macosVersion = "Choose a supported macOS version.";
    }

    const validUseCases = [];
    const invalidUseCases = [];
    for (const item of rawUseCases) {
      const key = typeof item === "string" ? item.trim() : "";
      if (!key) continue;
      if (Object.prototype.hasOwnProperty.call(ALLOWED_USE_CASES, key)) {
        if (!validUseCases.includes(key)) {
          validUseCases.push(key);
        }
      } else {
        invalidUseCases.push(key);
      }
    }

    if (invalidUseCases.length > 0) {
      errors.useCases = "One or more selected use cases are unrecognized.";
    } else if (validUseCases.length === 0) {
      errors.useCases = "Select at least one primary use case.";
    }

    const valid = Object.keys(errors).length === 0;
    return {
      valid,
      isSpam: false,
      errors,
      normalized: valid
        ? {
            email,
            androidOem,
            macosVersion,
            useCases: validUseCases,
          }
        : null,
    };
  }

  function buildWaitlistPayload(normalized, meta) {
    const info = meta && typeof meta === "object" ? meta : {};
    return {
      schemaVersion: 1,
      email: normalized.email,
      androidOem: normalized.androidOem,
      androidOemLabel: ALLOWED_ANDROID_OEMS[normalized.androidOem],
      macosVersion: normalized.macosVersion,
      macosVersionLabel: ALLOWED_MACOS_VERSIONS[normalized.macosVersion],
      useCases: [...normalized.useCases],
      source: info.source || "brimdrop-landing",
      submittedAt: info.submittedAt || new Date().toISOString(),
    };
  }

  function normalizeEndpointUrl(raw) {
    if (typeof raw !== "string") {
      return null;
    }
    const trimmed = raw.trim();
    if (!trimmed) {
      return null;
    }
    try {
      const parsed = new URL(trimmed);
      if (parsed.protocol !== "http:" && parsed.protocol !== "https:") {
        return null;
      }
      return parsed.toString();
    } catch {
      return null;
    }
  }

  function readWaitlistQueue(storage) {
    if (!storage || typeof storage.getItem !== "function") {
      return [];
    }
    try {
      const raw = storage.getItem(STORAGE_KEY_WAITLIST);
      if (!raw) {
        return [];
      }
      const parsed = JSON.parse(raw);
      return Array.isArray(parsed) ? parsed : [];
    } catch {
      return [];
    }
  }

  function writeWaitlistQueue(storage, entries) {
    if (!storage || typeof storage.setItem !== "function") {
      return false;
    }
    try {
      storage.setItem(STORAGE_KEY_WAITLIST, JSON.stringify(entries));
      return true;
    } catch {
      return false;
    }
  }

  function upsertWaitlistQueue(storage, record) {
    const queue = readWaitlistQueue(storage);
    const emailLower = record.email.toLowerCase();
    const existingIndex = queue.findIndex(
      (item) => item && typeof item.email === "string" && item.email.toLowerCase() === emailLower
    );

    let updatedExisting = false;
    if (existingIndex >= 0) {
      queue[existingIndex] = record;
      updatedExisting = true;
    } else {
      queue.push(record);
    }

    const persisted = writeWaitlistQueue(storage, queue);
    return { queue, updatedExisting, persisted };
  }

  function clearWaitlistQueue(storage) {
    if (!storage) {
      return true;
    }
    try {
      if (typeof storage.removeItem === "function") {
        storage.removeItem(STORAGE_KEY_WAITLIST);
      } else if (typeof storage.setItem === "function") {
        storage.setItem(STORAGE_KEY_WAITLIST, "[]");
      }
      return true;
    } catch {
      return false;
    }
  }

  async function processWaitlistSubmission(input, options) {
    const opts = options && typeof options === "object" ? options : {};
    const validation = validateWaitlistInput(input);

    if (validation.isSpam) {
      return {
        ok: false,
        status: "spam-rejected",
        errors: validation.errors,
        payload: null,
        queue: readWaitlistQueue(opts.storage),
        message: "Submission could not be processed.",
      };
    }

    if (!validation.valid) {
      return {
        ok: false,
        status: "validation-error",
        errors: validation.errors,
        payload: null,
        queue: readWaitlistQueue(opts.storage),
        message: "Please fix the highlighted fields and try again.",
      };
    }

    const payload = buildWaitlistPayload(validation.normalized, {
      source: opts.source || "brimdrop-landing",
      submittedAt: opts.submittedAt,
    });

    const endpoint = normalizeEndpointUrl(opts.endpoint);
    const fetchImpl = typeof opts.fetchImpl === "function" ? opts.fetchImpl : null;

    if (endpoint && fetchImpl) {
      try {
        const response = await fetchImpl(endpoint, {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            Accept: "application/json",
          },
          body: JSON.stringify(payload),
        });

        if (response && response.ok) {
          const record = { ...payload, delivery: "remote-sent" };
          const saved = upsertWaitlistQueue(opts.storage, record);
          return {
            ok: true,
            status: "remote-sent",
            updatedExisting: saved.updatedExisting,
            payload: record,
            queue: saved.queue,
            message: saved.updatedExisting
              ? "Waitlist entry updated and submitted successfully."
              : "You are on the Brimdrop early access waitlist.",
          };
        }

        const remoteStatus = response ? response.status : "unknown";
        const fallbackRecord = { ...payload, delivery: "local-fallback" };
        const saved = upsertWaitlistQueue(opts.storage, fallbackRecord);
        return {
          ok: true,
          status: "local-fallback",
          updatedExisting: saved.updatedExisting,
          remoteError: `HTTP ${remoteStatus}`,
          payload: fallbackRecord,
          queue: saved.queue,
          message:
            "Waitlist endpoint returned an error, so your signup was saved safely in the local queue for export or retry.",
        };
      } catch (err) {
        const fallbackRecord = { ...payload, delivery: "local-fallback" };
        const saved = upsertWaitlistQueue(opts.storage, fallbackRecord);
        return {
          ok: true,
          status: "local-fallback",
          updatedExisting: saved.updatedExisting,
          remoteError: err && err.message ? err.message : "Network error",
          payload: fallbackRecord,
          queue: saved.queue,
          message:
            "Could not reach the waitlist endpoint right now. Your signup was saved safely in the local queue.",
        };
      }
    }

    const localRecord = { ...payload, delivery: "local-queue" };
    const saved = upsertWaitlistQueue(opts.storage, localRecord);
    return {
      ok: true,
      status: "local-queue",
      updatedExisting: saved.updatedExisting,
      payload: localRecord,
      queue: saved.queue,
      message: saved.updatedExisting
        ? "Updated your existing local smoke-test waitlist entry. Use Export JSON/CSV below."
        : "Saved to the local smoke-test queue. Configure window.BRIMDROP_WAITLIST_ENDPOINT for live submissions, or export JSON/CSV below.",
    };
  }

  function escapeCsvCell(value) {
    let text = value === null || value === undefined ? "" : String(value);
    if (/^[=+\-@\t\r]/.test(text)) {
      text = `'${text}`;
    }
    if (/[",\r\n]/.test(text) || /^\s|\s$/.test(text)) {
      return `"${text.replace(/"/g, '""')}"`;
    }
    return text;
  }

  function exportWaitlistToJson(entries) {
    const safeList = Array.isArray(entries) ? entries : [];
    return JSON.stringify(safeList, null, 2);
  }

  function exportWaitlistToCsv(entries) {
    const safeList = Array.isArray(entries) ? entries : [];
    const header = CSV_COLUMNS.map(escapeCsvCell).join(",");
    const rows = safeList.map((entry) => {
      const item = entry && typeof entry === "object" ? entry : {};
      const useCasesText = Array.isArray(item.useCases) ? item.useCases.join("; ") : "";
      const cells = [
        item.submittedAt || "",
        item.email || "",
        item.androidOem || "",
        item.macosVersion || "",
        useCasesText,
        item.delivery || "",
        item.source || "",
      ];
      return cells.map(escapeCsvCell).join(",");
    });
    return `${[header, ...rows].join("\r\n")}\r\n`;
  }

  function summarizeQueueByOem(entries) {
    const safeList = Array.isArray(entries) ? entries : [];
    const counts = {};
    for (const entry of safeList) {
      if (!entry || !entry.androidOem) continue;
      const label = ALLOWED_ANDROID_OEMS[entry.androidOem] || entry.androidOem;
      counts[label] = (counts[label] || 0) + 1;
    }
    return counts;
  }

  /* --------------------------------------------------------------------------
   * Theme Resolution
   * ------------------------------------------------------------------------ */

  function resolveTheme(storedPreference, systemPrefersDark) {
    if (storedPreference === "dark" || storedPreference === "light") {
      return storedPreference;
    }
    return systemPrefersDark ? "dark" : "light";
  }

  /* --------------------------------------------------------------------------
   * Browser DOM Controller
   * ------------------------------------------------------------------------ */

  function getBrowserStorage() {
    try {
      if (typeof window !== "undefined" && window.localStorage) {
        return window.localStorage;
      }
    } catch {
      return null;
    }
    return null;
  }

  function triggerFileDownload(filename, content, mimeType) {
    if (typeof document === "undefined" || typeof Blob === "undefined" || typeof URL === "undefined") {
      return false;
    }
    const blob = new Blob([content], { type: mimeType });
    const url = URL.createObjectURL(blob);
    const anchor = document.createElement("a");
    anchor.href = url;
    anchor.download = filename;
    document.body.appendChild(anchor);
    anchor.click();
    anchor.remove();
    setTimeout(() => URL.revokeObjectURL(url), 1000);
    return true;
  }

  function initThemeToggle(storage) {
    const toggleBtn = document.getElementById("theme-toggle");
    const themeLabel = document.getElementById("theme-label");
    if (!toggleBtn) return;

    const mediaQuery =
      typeof window.matchMedia === "function"
        ? window.matchMedia("(prefers-color-scheme: dark)")
        : null;

    function getStored() {
      try {
        return storage ? storage.getItem(STORAGE_KEY_THEME) : null;
      } catch {
        return null;
      }
    }

    function applyTheme(theme, persist) {
      document.documentElement.dataset.theme = theme;
      const isDark = theme === "dark";
      toggleBtn.setAttribute("aria-pressed", String(isDark));
      toggleBtn.setAttribute(
        "aria-label",
        isDark ? "Switch to light color theme" : "Switch to dark color theme"
      );
      if (themeLabel) {
        themeLabel.textContent = isDark ? "Light" : "Dark";
      }
      if (persist && storage) {
        try {
          storage.setItem(STORAGE_KEY_THEME, theme);
        } catch {
          // Ignore storage write failures in private browsing modes.
        }
      }
    }

    const stored = getStored();
    const systemDark = Boolean(mediaQuery && mediaQuery.matches);
    const initial = resolveTheme(stored, systemDark);
    if (stored === "dark" || stored === "light") {
      applyTheme(initial, false);
    } else {
      const isDark = initial === "dark";
      toggleBtn.setAttribute("aria-pressed", String(isDark));
      toggleBtn.setAttribute(
        "aria-label",
        isDark ? "Switch to light color theme" : "Switch to dark color theme"
      );
      if (themeLabel) {
        themeLabel.textContent = isDark ? "Light" : "Dark";
      }
    }

    toggleBtn.addEventListener("click", () => {
      const current = resolveTheme(
        document.documentElement.dataset.theme || getStored(),
        Boolean(mediaQuery && mediaQuery.matches)
      );
      applyTheme(current === "dark" ? "light" : "dark", true);
    });

    if (mediaQuery && typeof mediaQuery.addEventListener === "function") {
      mediaQuery.addEventListener("change", (ev) => {
        if (!getStored()) {
          const next = ev.matches ? "dark" : "light";
          toggleBtn.setAttribute("aria-pressed", String(ev.matches));
          toggleBtn.setAttribute(
            "aria-label",
            ev.matches ? "Switch to light color theme" : "Switch to dark color theme"
          );
          if (themeLabel) {
            themeLabel.textContent = next === "dark" ? "Light" : "Dark";
          }
        }
      });
    }
  }

  function initRouteDemoAndPopover() {
    const routeListEl = document.getElementById("route-list");
    const activeNameEl = document.getElementById("demo-active-name");
    const activeReasonEl = document.getElementById("demo-active-reason");
    const attemptOrderEl = document.getElementById("demo-attempt-order");
    const decisionEl = document.getElementById("demo-decision-result");
    const logEl = document.getElementById("demo-log");
    const resetBtn = document.getElementById("demo-reset-btn");
    const heroActiveRouteEl = document.getElementById("hero-active-route-label");
    const heroConnBadgeEl = document.getElementById("hero-connection-badge");
    const heroStatusEl = document.getElementById("hero-action-status");
    const activeEndpointEl = document.getElementById("demo-active-endpoint");
    const mobileRouteEl = document.getElementById("demo-mobile-route");
    const reducedMotion = window.matchMedia("(prefers-reduced-motion: reduce)");
    const scenarioBtns = Array.from(document.querySelectorAll(".scenario-btn"));
    const actionBtns = Array.from(document.querySelectorAll("[data-test-action]"));

    if (!routeListEl || !activeNameEl || !activeReasonEl || !attemptOrderEl) {
      return;
    }

    let routes = createDefaultRoutes();
    let currentScenario = "normal";
    let draggedIndex = null;
    let isRinging = false;
    let previousRouteId;
    let lastTestAction;
    const traceLog = [
      "Initialized default priority: LAN > Tailscale HTTPS > iroh Direct QUIC > Self-Hosted Relay.",
    ];

    function pushLog(entry) {
      traceLog.unshift(entry);
      if (traceLog.length > 8) {
        traceLog.pop();
      }
    }

    function setHeroStatus(kind, message) {
      if (!heroStatusEl) return;
      heroStatusEl.className = kind ? `popover-status is-${kind}` : "popover-status";
      heroStatusEl.textContent = message;
    }

    function syncScenarioButtons() {
      for (const btn of scenarioBtns) {
        const isActive = btn.dataset.scenario === currentScenario;
        btn.classList.toggle("is-active", isActive);
        btn.setAttribute("aria-pressed", String(isActive));
      }
    }

    function syncHeroPreview(resolution) {
      if (heroActiveRouteEl) {
        heroActiveRouteEl.textContent = resolution.activeRoute
          ? resolution.activeRoute.label
          : "No route";
      }
      if (heroConnBadgeEl) {
        if (resolution.activeRoute) {
          heroConnBadgeEl.className = "badge badge-success";
          heroConnBadgeEl.textContent = "Connected";
        } else {
          heroConnBadgeEl.className = "badge badge-danger";
          heroConnBadgeEl.textContent = "Offline";
        }
      }
    }

    function render(focusTarget) {
      const focused = document.activeElement;
      const focusedRoute = focused?.closest("[data-route-id]")?.dataset.routeId;
      const focusedControl = focused?.dataset.routeControl;
      const resolution = resolveRouteState(routes);
      const activeRouteId = resolution.activeRoute?.id ?? null;
      const routeChanged = previousRouteId !== undefined && previousRouteId !== activeRouteId;
      previousRouteId = activeRouteId;
      syncScenarioButtons();
      syncHeroPreview(resolution);

      const routeItems = document.createDocumentFragment();
      routes.forEach((route, index) => {
        const isActive = resolution.activeRoute && resolution.activeRoute.id === route.id;
        const isSkippedLan = route.kind === "lan" && route.skipped;

        const li = document.createElement("li");
        li.className = "route-item";
        li.draggable = true;
        li.dataset.routeId = route.id;
        li.dataset.index = String(index);

        if (isActive) li.classList.add("is-active-route");
        if (isSkippedLan && !isActive) li.classList.add("is-skipped-route");
        if (!route.reachable) li.classList.add("is-unreachable-route");

        li.addEventListener("dragstart", (ev) => {
          draggedIndex = index;
          li.classList.add("is-dragging");
          if (ev.dataTransfer) {
            ev.dataTransfer.effectAllowed = "move";
            ev.dataTransfer.setData("text/plain", String(index));
          }
        });

        li.addEventListener("dragover", (ev) => {
          ev.preventDefault();
          li.classList.add("is-drag-over");
        });

        li.addEventListener("dragleave", () => {
          li.classList.remove("is-drag-over");
        });

        li.addEventListener("drop", (ev) => {
          ev.preventDefault();
          li.classList.remove("is-drag-over");
          const from = draggedIndex;
          draggedIndex = null;
          if (Number.isInteger(from) && from !== index) {
            const movedLabel = routes[from]?.label || "Route";
            routes = reorderRoutes(routes, from, index);
            pushLog(`Reordered ${movedLabel} to priority #${index + 1}.`);
            render();
          }
        });

        li.addEventListener("dragend", () => {
          draggedIndex = null;
          li.classList.remove("is-dragging");
        });

        const topRow = document.createElement("div");
        topRow.className = "route-row-top";

        const titleGroup = document.createElement("div");
        titleGroup.className = "route-title-group";

        const handle = document.createElement("span");
        handle.className = "drag-handle";
        handle.setAttribute("aria-hidden", "true");
        handle.title = "Drag to reorder";
        handle.textContent = "⠿";

        const textWrap = document.createElement("div");
        const titleLine = document.createElement("div");

        const rankSpan = document.createElement("span");
        rankSpan.className = "route-rank";
        rankSpan.textContent = `#${index + 1}`;

        const nameSpan = document.createElement("span");
        nameSpan.className = "route-name";
        nameSpan.textContent = route.label;

        titleLine.append(rankSpan, nameSpan);

        const metaP = document.createElement("p");
        metaP.className = "route-meta";
        metaP.textContent = `${route.transport} • ${route.endpoint}`;

        textWrap.append(titleLine, metaP);
        titleGroup.append(handle, textWrap);

        const controls = document.createElement("div");
        controls.className = "route-controls";

        const statusBadge = document.createElement("span");
        if (isActive && resolution.mode === "lan-retried-last") {
          statusBadge.className = "badge badge-warning";
          statusBadge.textContent = "Retried Last • Active";
        } else if (isActive) {
          statusBadge.className = "badge badge-success";
          statusBadge.textContent = "Active";
        } else if (isSkippedLan) {
          statusBadge.className = "badge badge-warning";
          statusBadge.textContent = "Skipped (Retry Last)";
        } else if (!route.reachable) {
          statusBadge.className = "badge badge-danger";
          statusBadge.textContent = "Unreachable";
        } else {
          statusBadge.className = "badge badge-neutral";
          statusBadge.textContent = "Standby";
        }

        const upBtn = document.createElement("button");
        upBtn.type = "button";
        upBtn.className = "move-btn";
        upBtn.dataset.routeControl = "up";
        upBtn.textContent = "↑";
        upBtn.disabled = index === 0;
        upBtn.setAttribute("aria-label", `Move ${route.label} up in priority`);
        upBtn.addEventListener("click", () => {
          const nextIdx = index - 1;
          routes = reorderRoutes(routes, index, nextIdx);
          pushLog(`Moved ${route.label} up to priority #${nextIdx + 1}.`);
          render({ routeId: route.id, dir: nextIdx === 0 ? "down" : "up" });
        });

        const downBtn = document.createElement("button");
        downBtn.type = "button";
        downBtn.className = "move-btn";
        downBtn.dataset.routeControl = "down";
        downBtn.textContent = "↓";
        downBtn.disabled = index === routes.length - 1;
        downBtn.setAttribute("aria-label", `Move ${route.label} down in priority`);
        downBtn.addEventListener("click", () => {
          const nextIdx = index + 1;
          routes = reorderRoutes(routes, index, nextIdx);
          pushLog(`Moved ${route.label} down to priority #${nextIdx + 1}.`);
          render({ routeId: route.id, dir: nextIdx === routes.length - 1 ? "up" : "down" });
        });

        controls.append(statusBadge, upBtn, downBtn);
        topRow.append(titleGroup, controls);

        const bottomRow = document.createElement("div");
        bottomRow.className = "route-row-bottom";

        const scopesWrap = document.createElement("div");
        scopesWrap.className = "scope-toggles";
        scopesWrap.setAttribute("role", "group");
        scopesWrap.setAttribute("aria-label", `${route.label} permission scopes`);

        for (const scopeKey of Object.keys(SCOPE_LABELS)) {
          const enabled = Boolean(route.scopes[scopeKey]);
          const btn = document.createElement("button");
          btn.type = "button";
          btn.className = "scope-pill";
          btn.dataset.routeControl = scopeKey;
          btn.setAttribute("aria-pressed", String(enabled));
          btn.textContent = `${enabled ? "✓" : "✕"} ${SCOPE_LABELS[scopeKey]}`;
          btn.addEventListener("click", () => {
            routes = toggleRoutePermission(routes, route.id, scopeKey);
            const nextState = !enabled ? "enabled" : "disabled";
            pushLog(`${SCOPE_LABELS[scopeKey]} ${nextState} on ${route.label}.`);
            render();
          });
          scopesWrap.appendChild(btn);
        }

        const reachBtn = document.createElement("button");
        reachBtn.type = "button";
        reachBtn.className = "reach-toggle";
        reachBtn.dataset.routeControl = "reach";
        reachBtn.setAttribute("aria-pressed", String(route.reachable));
        reachBtn.textContent = route.reachable ? "Reachable" : "Unreachable";
        reachBtn.setAttribute(
          "aria-label",
          `Toggle reachability for ${route.label} (currently ${route.reachable ? "reachable" : "unreachable"})`
        );
        reachBtn.addEventListener("click", () => {
          currentScenario = "custom";
          routes = setRouteReachability(routes, route.id, !route.reachable);
          pushLog(`Marked ${route.label} as ${!route.reachable ? "reachable" : "unreachable"}.`);
          render();
        });

        bottomRow.append(scopesWrap, reachBtn);
        li.append(topRow, bottomRow);
        routeItems.appendChild(li);
      });
      routeListEl.replaceChildren(routeItems);

      const routeName = resolution.activeRoute?.label ?? "Offline";
      if (activeNameEl.textContent !== routeName) activeNameEl.textContent = routeName;
      if (mobileRouteEl && mobileRouteEl.textContent !== routeName) mobileRouteEl.textContent = routeName;
      if (activeEndpointEl) {
        const endpoint = resolution.activeRoute?.endpoint ?? "";
        if (activeEndpointEl.textContent !== endpoint) activeEndpointEl.textContent = endpoint;
        activeEndpointEl.hidden = !endpoint;
      }
      if (activeReasonEl.textContent !== resolution.reason) activeReasonEl.textContent = resolution.reason;

      if (routeChanged) {
        setHeroStatus("", resolution.activeRoute ? `Route changed to ${routeName}.` : "No route is reachable.");
        if (!reducedMotion.matches) {
          const frames = [{ opacity: 0.5, transform: "translateY(3px)" }, { opacity: 1, transform: "translateY(0)" }];
          const timing = { duration: 180, easing: "cubic-bezier(0.22, 1, 0.36, 1)" };
          activeNameEl.animate?.(frames, timing);
          heroActiveRouteEl?.animate?.(frames, timing);
          mobileRouteEl?.animate?.(frames, timing);
        }
      }

      if (lastTestAction && decisionEl) {
        const verdict = evaluateActionOnRoute(resolution, lastTestAction);
        decisionEl.className = `decision-output ${verdict.allowed ? "is-allowed" : "is-blocked"}`;
        if (decisionEl.textContent !== verdict.message) decisionEl.textContent = verdict.message;
      }

      attemptOrderEl.textContent = "";
      resolution.effectiveOrder.forEach((route, idx) => {
        const chip = document.createElement("li");
        const isActive = resolution.activeRoute && resolution.activeRoute.id === route.id;
        const isDeferredLan = resolution.skippedLanIds.includes(route.id);
        if (isActive) chip.classList.add("chip-active");
        else if (isDeferredLan) chip.classList.add("chip-retry-last");

        const suffix = isDeferredLan ? " (retry last)" : "";
        chip.textContent = `${idx + 1}. ${route.label}${suffix}`;
        attemptOrderEl.appendChild(chip);
      });

      if (logEl) {
        logEl.textContent = "";
        for (const msg of traceLog) {
          const item = document.createElement("li");
          item.textContent = msg;
          logEl.appendChild(item);
        }
      }

      const routeId = focusTarget?.routeId ?? focusedRoute;
      const control = focusTarget?.dir ?? focusedControl;
      if (routeId && control) {
        const nextFocus = routeListEl.querySelector(`[data-route-id="${routeId}"] [data-route-control="${control}"]`);
        if (nextFocus && !nextFocus.disabled) nextFocus.focus({ preventScroll: true });
      }
    }

    // Route Demo controls
    for (const btn of scenarioBtns) {
      btn.addEventListener("click", () => {
        const scenario = btn.dataset.scenario || "normal";
        currentScenario = scenario;
        routes = applyNetworkScenario(routes, scenario);
        const label = btn.textContent ? btn.textContent.trim() : scenario;
        pushLog(`Scenario applied: ${label}.`);
        render();
      });
    }

    if (resetBtn) {
      resetBtn.addEventListener("click", () => {
        routes = createDefaultRoutes();
        currentScenario = "normal";
        lastTestAction = null;
        pushLog("Reset routes and per-route scopes to defaults.");
        if (decisionEl) {
          decisionEl.className = "decision-output";
          decisionEl.textContent = "Pick an action to see if this route allows it.";
        }
        render();
        setHeroStatus("", "Ready on LAN Direct.");
      });
    }

    for (const btn of actionBtns) {
      btn.addEventListener("click", () => {
        lastTestAction = btn.dataset.testAction;
        const resolution = resolveRouteState(routes);
        const verdict = evaluateActionOnRoute(resolution, lastTestAction);
        pushLog(verdict.message);
        render();
      });
    }

    // Hero Interactive Popover wiring (synced live with route state)
    const replyToggleBtn = document.getElementById("hero-reply-toggle");
    const replyDrawer = document.getElementById("hero-reply-drawer");
    const replyInput = document.getElementById("hero-reply-input");
    const dismissBtn = document.getElementById("hero-dismiss-btn");
    const notifCard = document.getElementById("hero-notif-card");
    const notifDismissed = document.getElementById("hero-notif-dismissed");
    const notifRestoreBtn = document.getElementById("hero-notif-restore");
    const photoBtns = Array.from(document.querySelectorAll("#hero-photo-strip .photo-thumb"));
    const ringBtn = document.getElementById("hero-ring-btn");
    const mediaBtns = Array.from(document.querySelectorAll("[data-media-action]"));
    const clipboardBtn = document.getElementById("hero-clipboard-btn");
    const urlToggleBtn = document.getElementById("hero-url-toggle");
    const urlForm = document.getElementById("hero-url-form");
    const urlInput = document.getElementById("hero-url-input");
    const dropzone = document.getElementById("hero-dropzone");
    const autoAcceptBox = document.getElementById("hero-auto-accept");
    const sampleDropBtn = document.getElementById("hero-sample-drop-btn");
    const fileInput = document.getElementById("hero-file-input");

    replyToggleBtn?.addEventListener("click", () => {
      if (!replyDrawer) return;
      const opening = replyDrawer.hidden;
      replyDrawer.hidden = !opening;
      replyToggleBtn.setAttribute("aria-expanded", String(opening));
      if (opening && replyInput) {
        replyInput.focus();
      }
    });

    replyDrawer?.addEventListener("submit", (ev) => {
      ev.preventDefault();
      const text = replyInput ? replyInput.value.trim() : "";
      if (!text) {
        setHeroStatus("blocked", "Type a reply message before sending.");
        replyInput?.focus();
        return;
      }
      const resolution = resolveRouteState(routes);
      const verdict = evaluateActionOnRoute(resolution, "notifications");
      if (!verdict.allowed) {
        setHeroStatus("blocked", verdict.message);
        return;
      }
      setHeroStatus("allowed", `Sample reply sent over ${verdict.routeLabel}.`);
      if (replyInput) replyInput.value = "";
      replyDrawer.hidden = true;
      replyToggleBtn?.setAttribute("aria-expanded", "false");
      replyToggleBtn?.focus({ preventScroll: true });
    });

    dismissBtn?.addEventListener("click", () => {
      const resolution = resolveRouteState(routes);
      const verdict = evaluateActionOnRoute(resolution, "notifications");
      if (!verdict.allowed) {
        setHeroStatus("blocked", verdict.message);
        return;
      }
      if (notifCard) notifCard.hidden = true;
      if (notifDismissed) notifDismissed.hidden = false;
      if (replyDrawer) replyDrawer.hidden = true;
      replyToggleBtn?.setAttribute("aria-expanded", "false");
      notifRestoreBtn?.focus({ preventScroll: true });
      setHeroStatus("allowed", `Dismissed on both devices over ${verdict.routeLabel}.`);
    });

    notifRestoreBtn?.addEventListener("click", () => {
      if (notifCard) notifCard.hidden = false;
      if (notifDismissed) notifDismissed.hidden = true;
      dismissBtn?.focus({ preventScroll: true });
      setHeroStatus("", "Sample notification restored.");
    });

    for (const thumb of photoBtns) {
      thumb.addEventListener("click", () => {
        const resolution = resolveRouteState(routes);
        const verdict = evaluateActionOnRoute(resolution, "files");
        if (!verdict.allowed) {
          setHeroStatus("blocked", verdict.message);
          return;
        }
        const name = thumb.dataset.photoName || "photo.jpg";
        const size = formatByteSize(Number(thumb.dataset.photoSize || 0));
        thumb.classList.add("is-pulled");
        setHeroStatus(
          "allowed",
          `Pulled ${name} (${size}) over ${verdict.routeLabel} — SHA-256 verified.`
        );
      });
    }

    ringBtn?.addEventListener("click", () => {
      const resolution = resolveRouteState(routes);
      if (!resolution.activeRoute) {
        setHeroStatus("blocked", "Cannot ring Pixel 9 Pro: no reachable route is active.");
        return;
      }
      isRinging = !isRinging;
      ringBtn.setAttribute("aria-pressed", String(isRinging));
      ringBtn.textContent = isRinging ? "Stop ringing" : "Ring phone";
      setHeroStatus(
        "allowed",
        isRinging
          ? `Alarm-override ring active on Pixel 9 Pro via ${resolution.activeRoute.label}.`
          : `Stopped ringing on Pixel 9 Pro via ${resolution.activeRoute.label}.`
      );
    });

    for (const mBtn of mediaBtns) {
      mBtn.addEventListener("click", () => {
        const resolution = resolveRouteState(routes);
        if (!resolution.activeRoute) {
          setHeroStatus("blocked", "Media control unavailable: no reachable route is active.");
          return;
        }
        const action = mBtn.dataset.mediaAction || "play-pause";
        const label = MEDIA_ACTION_LABELS[action] || action;
      setHeroStatus("allowed", `${label} command sent over ${resolution.activeRoute.label}.`);
      });
    }

    clipboardBtn?.addEventListener("click", () => {
      const resolution = resolveRouteState(routes);
      const verdict = evaluateActionOnRoute(resolution, "clipboard");
      if (!verdict.allowed) {
        setHeroStatus("blocked", verdict.message);
        return;
      }
      setHeroStatus("allowed", `Sample clipboard synced over ${verdict.routeLabel}.`);
    });

    urlToggleBtn?.addEventListener("click", () => {
      if (!urlForm) return;
      const opening = urlForm.hidden;
      urlForm.hidden = !opening;
      urlToggleBtn.setAttribute("aria-expanded", String(opening));
      if (opening && urlInput) {
        urlInput.focus();
      }
    });

    urlForm?.addEventListener("submit", (ev) => {
      ev.preventDefault();
      const rawUrl = urlInput ? urlInput.value : "";
      const checked = validateSafeHandoffUrl(rawUrl);
      if (!checked.valid) {
        urlInput?.setAttribute("aria-invalid", "true");
        setHeroStatus("blocked", checked.error);
        return;
      }
      urlInput?.setAttribute("aria-invalid", "false");
      const resolution = resolveRouteState(routes);
      if (!resolution.activeRoute) {
        setHeroStatus("blocked", "Cannot hand off link: no reachable route is active.");
        return;
      }
      setHeroStatus("allowed", `Link sent over ${resolution.activeRoute.label}.`);
    });

    for (const [panel, toggle] of [[replyDrawer, replyToggleBtn], [urlForm, urlToggleBtn]]) {
      panel?.addEventListener("keydown", (event) => {
        if (event.key !== "Escape") return;
        panel.hidden = true;
        toggle?.setAttribute("aria-expanded", "false");
        toggle?.focus({ preventScroll: true });
      });
    }

    function handleFileDrop(fileCount, totalBytes, labelOverride) {
      const resolution = resolveRouteState(routes);
      const verdict = evaluateActionOnRoute(resolution, "files");
      if (!verdict.allowed) {
        setHeroStatus("blocked", verdict.message);
        return;
      }
      const autoAccept = Boolean(autoAcceptBox && autoAcceptBox.checked);
      const summary = labelOverride || `${fileCount} file(s) (${formatByteSize(totalBytes)})`;
      const modeText = autoAccept
        ? "trusted auto-accept started immediately"
        : "awaiting 1-tap accept on Pixel 9 Pro";
      setHeroStatus(
        "allowed",
        `Sending ${summary} over ${verdict.routeLabel} — ${modeText}, SHA-256 resumable.`
      );
    }

    sampleDropBtn?.addEventListener("click", () => {
      handleFileDrop(200, 250 * 1024 * 1024, "200-photo batch (250.0 MB, 8 QUIC streams)");
    });

    fileInput?.addEventListener("change", () => {
      const files = Array.from(fileInput.files || []);
      if (files.length === 0) return;
      const totalBytes = files.reduce((acc, f) => acc + (f.size || 0), 0);
      handleFileDrop(files.length, totalBytes);
      fileInput.value = "";
    });

    if (dropzone) {
      dropzone.addEventListener("dragover", (ev) => {
        ev.preventDefault();
        dropzone.classList.add("is-drag-over");
      });
      dropzone.addEventListener("dragleave", () => {
        dropzone.classList.remove("is-drag-over");
      });
      dropzone.addEventListener("drop", (ev) => {
        ev.preventDefault();
        dropzone.classList.remove("is-drag-over");
        const files = Array.from(ev.dataTransfer?.files || []);
        if (files.length > 0) {
          const totalBytes = files.reduce((acc, f) => acc + (f.size || 0), 0);
          handleFileDrop(files.length, totalBytes);
        } else {
          handleFileDrop(1, 1024 * 1024 * 1024, "1.00 GB resumable archive");
        }
      });
    }

    render();
  }

  function initWaitlistForm(storage) {
    const form = document.getElementById("waitlist-form");
    if (!form) return;

    const emailInput = document.getElementById("waitlist-email");
    const oemSelect = document.getElementById("waitlist-oem");
    const macosSelect = document.getElementById("waitlist-macos");
    const honeypotInput = document.getElementById("waitlist-company-website");
    const submitBtn = document.getElementById("waitlist-submit");
    const statusBox = document.getElementById("waitlist-status");
    const availability = document.getElementById("waitlist-availability");

    const errorEls = {
      email: document.getElementById("waitlist-email-error"),
      androidOem: document.getElementById("waitlist-oem-error"),
      macosVersion: document.getElementById("waitlist-macos-error"),
      useCases: document.getElementById("waitlist-usecases-error"),
    };

    const endpointLabelEl = document.getElementById("endpoint-mode-label");
    const queueCountEl = document.getElementById("queue-count");
    const queueSummaryEl = document.getElementById("queue-oem-summary");
    const exportJsonBtn = document.getElementById("export-json-btn");
    const exportCsvBtn = document.getElementById("export-csv-btn");
    const clearQueueBtn = document.getElementById("clear-queue-btn");

    function getConfiguredEndpoint() {
      return normalizeEndpointUrl(
        typeof window !== "undefined" ? window.BRIMDROP_WAITLIST_ENDPOINT : null
      );
    }

    function setFieldError(key, message) {
      const el = errorEls[key];
      if (el) {
        el.textContent = message || "";
      }
      if (key === "email" && emailInput) {
        emailInput.setAttribute("aria-invalid", message ? "true" : "false");
      } else if (key === "androidOem" && oemSelect) {
        oemSelect.setAttribute("aria-invalid", message ? "true" : "false");
      } else if (key === "macosVersion" && macosSelect) {
        macosSelect.setAttribute("aria-invalid", message ? "true" : "false");
      }
    }

    function clearErrors() {
      for (const key of Object.keys(errorEls)) {
        setFieldError(key, "");
      }
    }

    function setStatus(kind, text) {
      if (!statusBox) return;
      statusBox.className = kind ? `form-status is-${kind}` : "form-status";
      statusBox.textContent = text || "";
    }

    function renderQueuePanel() {
      const endpoint = getConfiguredEndpoint();
      if (availability) {
        availability.textContent = endpoint
          ? "We’ll use these details for Brimdrop release updates."
          : "Sign-ups are currently saved on this device only.";
      }
      if (submitBtn) submitBtn.textContent = endpoint ? "Join the waitlist" : "Save interest";
      if (endpointLabelEl) {
        endpointLabelEl.textContent = endpoint
          ? `POST ${new URL(endpoint).host}`
          : "localStorage queue";
      }

      const entries = readWaitlistQueue(storage);
      if (queueCountEl) {
        queueCountEl.textContent = String(entries.length);
      }

      if (queueSummaryEl) {
        if (entries.length === 0) {
          queueSummaryEl.textContent = "No local signups queued yet.";
        } else {
          const breakdown = summarizeQueueByOem(entries);
          const parts = Object.entries(breakdown).map(([oem, count]) => `${oem}: ${count}`);
          queueSummaryEl.textContent = `Queued OEM breakdown — ${parts.join(" • ")}`;
        }
      }
    }

    emailInput?.addEventListener("input", () => setFieldError("email", ""));
    oemSelect?.addEventListener("change", () => setFieldError("androidOem", ""));
    macosSelect?.addEventListener("change", () => setFieldError("macosVersion", ""));
    form.querySelectorAll('input[name="useCases"]').forEach((box) => {
      box.addEventListener("change", () => setFieldError("useCases", ""));
    });

    form.addEventListener("submit", async (ev) => {
      ev.preventDefault();
      clearErrors();
      setStatus("", "");

      const checkedUseCases = Array.from(
        form.querySelectorAll('input[name="useCases"]:checked')
      ).map((box) => box.value);

      const input = {
        email: emailInput ? emailInput.value : "",
        androidOem: oemSelect ? oemSelect.value : "",
        macosVersion: macosSelect ? macosSelect.value : "",
        useCases: checkedUseCases,
        companyWebsite: honeypotInput ? honeypotInput.value : "",
      };

      if (submitBtn) {
        submitBtn.disabled = true;
      }

      try {
        const result = await processWaitlistSubmission(input, {
          endpoint: getConfiguredEndpoint(),
          storage,
          fetchImpl: typeof fetch === "function" ? fetch.bind(window) : null,
          source: "brimdrop-landing",
        });

        if (result.status === "validation-error") {
          for (const [key, msg] of Object.entries(result.errors)) {
            setFieldError(key, msg);
          }
          setStatus("error", result.message);
          if (result.errors.email && emailInput) emailInput.focus();
          else if (result.errors.androidOem && oemSelect) oemSelect.focus();
          else if (result.errors.macosVersion && macosSelect) macosSelect.focus();
          else if (result.errors.useCases) {
            const firstBox = form.querySelector('input[name="useCases"]');
            if (firstBox) firstBox.focus();
          }
          return;
        }

        if (result.status === "spam-rejected") {
          setStatus("warning", result.message);
          return;
        }

        if (result.status === "remote-sent") {
          setStatus("success", result.message);
          form.reset();
        } else {
          const savedLocally = readWaitlistQueue(storage).some((entry) =>
            entry?.email === result.payload.email && entry?.submittedAt === result.payload.submittedAt &&
            entry?.delivery === result.payload.delivery
          );
          if (!savedLocally) {
            setStatus("error", "Your entry couldn’t be saved on this device.");
            return;
          }
          const fallback = result.status === "local-fallback";
          setStatus(fallback ? "warning" : "success", fallback
            ? "Signup couldn’t be sent. Your entry was saved on this device."
            : "Interest saved on this device.");
          form.reset();
        }
      } finally {
        if (submitBtn) {
          submitBtn.disabled = false;
        }
        renderQueuePanel();
      }
    });

    exportJsonBtn?.addEventListener("click", () => {
      const entries = readWaitlistQueue(storage);
      if (entries.length === 0) {
        setStatus("warning", "Local queue is empty — submit a test entry before exporting JSON.");
        return;
      }
      const json = exportWaitlistToJson(entries);
      triggerFileDownload("brimdrop-waitlist-queue.json", json, "application/json;charset=utf-8");
      setStatus("success", `Exported ${entries.length} waitlist record(s) as JSON.`);
    });

    exportCsvBtn?.addEventListener("click", () => {
      const entries = readWaitlistQueue(storage);
      if (entries.length === 0) {
        setStatus("warning", "Local queue is empty — submit a test entry before exporting CSV.");
        return;
      }
      const csv = exportWaitlistToCsv(entries);
      triggerFileDownload("brimdrop-waitlist-queue.csv", csv, "text/csv;charset=utf-8");
      setStatus("success", `Exported ${entries.length} waitlist record(s) as CSV.`);
    });

    clearQueueBtn?.addEventListener("click", () => {
      clearWaitlistQueue(storage);
      renderQueuePanel();
      setStatus("warning", "Cleared the local smoke-test waitlist queue.");
    });

    renderQueuePanel();
  }

  function initSectionReveals() {
    if (!window.IntersectionObserver || window.matchMedia("(prefers-reduced-motion: reduce)").matches) return;
    const observer = new IntersectionObserver((entries) => {
      for (const entry of entries) {
        if (!entry.isIntersecting) continue;
        entry.target.classList.add("is-revealed");
        observer.unobserve(entry.target);
      }
    }, { rootMargin: "0px 0px -32px" });
    document.querySelectorAll("[data-reveal]").forEach((section) => observer.observe(section));
  }

  function initApp() {
    const storage = getBrowserStorage();
    initThemeToggle(storage);
    initRouteDemoAndPopover();
    initWaitlistForm(storage);
    initSectionReveals();
  }

  const api = {
    STORAGE_KEY_WAITLIST,
    STORAGE_KEY_THEME,
    ALLOWED_ANDROID_OEMS,
    ALLOWED_MACOS_VERSIONS,
    ALLOWED_USE_CASES,
    CSV_COLUMNS,
    createDefaultRoutes,
    reorderRoutes,
    toggleRoutePermission,
    setRouteReachability,
    applyNetworkScenario,
    resolveRouteState,
    evaluateActionOnRoute,
    validateSafeHandoffUrl,
    formatByteSize,
    isValidEmail,
    validateWaitlistInput,
    buildWaitlistPayload,
    normalizeEndpointUrl,
    readWaitlistQueue,
    writeWaitlistQueue,
    upsertWaitlistQueue,
    clearWaitlistQueue,
    processWaitlistSubmission,
    escapeCsvCell,
    exportWaitlistToJson,
    exportWaitlistToCsv,
    summarizeQueueByOem,
    resolveTheme,
    initApp,
  };

  if (typeof module !== "undefined" && module.exports) {
    module.exports = api;
  }
  if (root) {
    root.BrimdropLanding = api;
  }

  if (typeof document !== "undefined") {
    if (document.readyState === "loading") {
      document.addEventListener("DOMContentLoaded", initApp);
    } else {
      initApp();
    }
  }
})(typeof globalThis !== "undefined" ? globalThis : window);
