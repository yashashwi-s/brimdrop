#!/usr/bin/env node
/**
 * Local zero-dependency Node verification suite for Brimdrop landing page & waitlist package.
 * Run: node landing/verify.mjs
 */

import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import fs from "node:fs";
import { createRequire } from "node:module";
import path from "node:path";
import { fileURLToPath } from "node:url";

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);
const require = createRequire(import.meta.url);

const paths = {
  html: path.join(__dirname, "index.html"),
  androidHtml: path.join(__dirname, "android", "index.html"),
  supportHtml: path.join(__dirname, "support", "index.html"),
  privacyHtml: path.join(__dirname, "privacy", "index.html"),
  css: path.join(__dirname, "styles.css"),
  js: path.join(__dirname, "app.js"),
  readme: path.join(__dirname, "README.md"),
  robots: path.join(__dirname, "robots.txt"),
  sitemap: path.join(__dirname, "sitemap.xml"),
  llms: path.join(__dirname, "llms.txt"),
  llmsFull: path.join(__dirname, "llms-full.txt"),
  manifest: path.join(__dirname, "site.webmanifest"),
};

const requiredAssets = [
  "assets/brimdrop-favicon-64.png",
  "assets/brimdrop-icon-192.png",
  "assets/brimdrop-icon-512.png",
  "assets/social-og.png",
  "assets/android-apk-qr.png",
];

function createMemoryStorage() {
  const store = new Map();
  return {
    getItem(key) {
      return store.has(key) ? store.get(key) : null;
    },
    setItem(key, value) {
      store.set(String(key), String(value));
    },
    removeItem(key) {
      store.delete(key);
    },
    size() {
      return store.size;
    },
  };
}

/**
 * Minimal RFC 4180 CSV parser for round-trip verification.
 */
function parseCsv(text) {
  const rows = [];
  let row = [];
  let cell = "";
  let inQuotes = false;

  for (let i = 0; i < text.length; i += 1) {
    const ch = text[i];
    if (inQuotes) {
      if (ch === '"') {
        if (text[i + 1] === '"') {
          cell += '"';
          i += 1;
        } else {
          inQuotes = false;
        }
      } else {
        cell += ch;
      }
    } else if (ch === '"') {
      inQuotes = true;
    } else if (ch === ",") {
      row.push(cell);
      cell = "";
    } else if (ch === "\r" && text[i + 1] === "\n") {
      row.push(cell);
      rows.push(row);
      row = [];
      cell = "";
      i += 1;
    } else if (ch === "\n") {
      row.push(cell);
      rows.push(row);
      row = [];
      cell = "";
    } else {
      cell += ch;
    }
  }

  if (cell.length > 0 || row.length > 0) {
    row.push(cell);
    rows.push(row);
  }

  return rows;
}

const results = [];

async function runCheck(name, fn) {
  try {
    await fn();
    results.push({ name, passed: true });
    console.log(`PASS  ${name}`);
  } catch (err) {
    results.push({ name, passed: false, error: err });
    console.error(`FAIL  ${name}`);
    console.error(`      ${err && err.message ? err.message : String(err)}`);
  }
}

await runCheck("1. Required files and bespoke Brimdrop PNG assets exist", () => {
  for (const [label, filePath] of Object.entries(paths)) {
    assert.ok(fs.existsSync(filePath), `Missing ${label} at ${filePath}`);
    assert.ok(fs.statSync(filePath).size > 0, `Empty ${label} at ${filePath}`);
  }

  const pngMagic = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  for (const relAsset of requiredAssets) {
    const assetPath = path.join(__dirname, relAsset);
    assert.ok(fs.existsSync(assetPath), `Missing bespoke logo asset ${relAsset}`);
    const bytes = fs.readFileSync(assetPath);
    assert.ok(bytes.length > 1024, `Asset ${relAsset} unexpectedly small (${bytes.length} bytes)`);
    assert.ok(
      bytes.subarray(0, 8).equals(pngMagic),
      `Asset ${relAsset} does not start with valid PNG header`
    );
  }
});

await runCheck("2. HTML structure, studio logo, benchmarks, comparison matrix & accessibility", () => {
  const html = fs.readFileSync(paths.html, "utf8");

  assert.match(html, /^<!DOCTYPE html>/i, "Missing <!DOCTYPE html>");
  assert.match(html, /<html\s+lang="en">/i, "Missing <html lang=\"en\">");
  assert.match(html, /<meta\s+name="viewport"/i, "Missing responsive viewport meta");
  assert.match(html, /<title>Brimdrop\b[^<]*<\/title>/i, "Missing Brimdrop <title>");
  assert.match(html, /<a\s+class="skip-link"\s+href="#main">/i, "Missing skip link");
  assert.match(html, /<header\b/i, "Missing <header> landmark");
  assert.match(html, /<nav\b[^>]*aria-label="Primary"/i, "Missing primary <nav> landmark");
  assert.match(html, /<main\s+id="main">/i, "Missing <main id=\"main\"> landmark");
  assert.match(html, /<footer\b/i, "Missing <footer> landmark");

  const h1Matches = html.match(/<h1\b/gi) || [];
  assert.equal(h1Matches.length, 1, `Expected exactly 1 <h1>, found ${h1Matches.length}`);

  // Zero external CDN scripts/stylesheets (canonical <link rel="canonical"> is allowed)
  assert.doesNotMatch(
    html,
    /<script\b[^>]*\bsrc=["']https?:\/\/|<link\b[^>]*\brel=["'](?:stylesheet|preload|modulepreload|preconnect|dns-prefetch)["'][^>]*\bhref=["']https?:\/\//i,
    "Found external HTTP/HTTPS CDN dependency in index.html"
  );

  // Local relative assets referenced exist
  assert.match(html, /<link\s+rel="stylesheet"\s+href="styles\.css">/i);
  assert.match(html, /<script\s+src="app\.js"\s+defer><\/script>/i);
  for (const relAsset of requiredAssets) {
    assert.ok(html.includes(relAsset), `index.html must reference bespoke icon ${relAsset}`);
  }
  // Device Bridge (Option B) mark geometry from assets/brimdrop-mark.svg
  assert.ok(html.includes('viewBox="0 0 64 64"'), "Missing Device Bridge SVG logo mark");
  assert.ok(html.includes('id="ws-hdr-orange"'), "Missing Device Bridge span gradient in SVG mark");

  // Unique IDs across the document
  const idRegex = /\bid="([^"]+)"/g;
  const seenIds = new Set();
  for (const match of html.matchAll(idRegex)) {
    const id = match[1];
    assert.ok(!seenIds.has(id), `Duplicate HTML id="${id}"`);
    seenIds.add(id);
  }

  // Required interactive controls (hero popover, benchmarks, route demo, matrix)
  for (const requiredId of [
    "theme-toggle",
    "hero-popover",
    "hero-battery-pill",
    "hero-reply-toggle",
    "hero-reply-drawer",
    "hero-dismiss-btn",
    "hero-photo-strip",
    "hero-ring-btn",
    "hero-clipboard-btn",
    "hero-url-toggle",
    "hero-url-form",
    "hero-dropzone",
    "hero-auto-accept",
    "benchmarks",
    "route-demo",
    "route-list",
    "demo-active-name",
    "demo-attempt-order",
    "demo-decision-result",
    "compare",
    "compare-matrix",
    "mac-appstore-cta",
    "android-apk-cta",
  ]) {
    assert.ok(seenIds.has(requiredId), `Missing expected id="${requiredId}"`);
  }

  // Zero unfilled placeholders & waitlist removed from homepage
  assert.doesNotMatch(html, /MATRIX_ROWS|MATRIX_NOTES|TODO|FIXME/);
  assert.ok(!seenIds.has("waitlist-form"), "Waitlist section should be removed from homepage");

  // Honest loopback self-test figures (and zero simulated 22.6x / 21.44 ms claims)
  for (const metric of ["63.7 MB/s", "67.25 MB/s", "58.70 MB/s", "31.4 ms", "scripts/bench-compare.sh"]) {
    assert.ok(html.includes(metric), `Missing honest benchmark figure "${metric}"`);
  }
  assert.doesNotMatch(html, /22\.6&times;|21\.44 ms|0\.95 ms/, "Simulated TCP sleep metrics must not appear on landing page");

  // Competitor comparison matrix columns (including closest Android↔Mac rivals)
  for (const rival of [
    "AndroMeld",
    "AirSync",
    "LinkMyMac",
    "EasyJoin",
    "Synqed",
    "LocalSend",
    "Blip",
    "KDE Connect",
  ]) {
    assert.ok(html.includes(rival), `Missing competitor column "${rival}"`);
  }

  // Core positioning & Brimdrop identifiers
  assert.match(html, /Your Android, native in the Mac menu bar/i);
  assert.match(html, /Direct QUIC sync, zero cloud tax/i);
  assert.match(html, /brimdrop:\/\/pair/);
  assert.match(html, /relay\.brimdrop\.app/);
  assert.match(html, /com\.brimdrop\.app/);
  assert.match(html, /com\.brimdrop\.android/);
  assert.match(html, /No OTP scraping/i);

  // Balanced structural container tags
  for (const tag of [
    "header",
    "nav",
    "main",
    "footer",
    "section",
    "article",
    "form",
    "table",
    "ol",
    "ul",
  ]) {
    const opens = (html.match(new RegExp(`<${tag}\\b`, "gi")) || []).length;
    const closes = (html.match(new RegExp(`</${tag}>`, "gi")) || []).length;
    assert.equal(opens, closes, `Mismatched <${tag}> tags: ${opens} open vs ${closes} close`);
  }
});

await runCheck("3. Zero leftover legacy brand or forbidden helper/trademark strings", () => {
  // Dynamically joined tokens so this verification script itself never triggers repo grep scans.
  const forbiddenTokens = [
    ["and", "mac"].join(""),
    ["t3", "code"].join(""),
    ["t3 ", "code"].join(""),
    ["cloud", "flared"].join(""),
  ];
  const forbiddenRegex = new RegExp(forbiddenTokens.join("|"), "i");

  for (const [label, filePath] of Object.entries(paths)) {
    const content = fs.readFileSync(filePath, "utf8");
    const match = content.match(forbiddenRegex);
    assert.equal(
      match,
      null,
      `Found forbidden or legacy string "${match?.[0]}" in landing/${path.basename(filePath)} (${label})`
    );
  }
});

await runCheck("4. CSS syntax, design-system tokens, spring motion & zero transition:all slop", () => {
  const css = fs.readFileSync(paths.css, "utf8");

  assert.doesNotMatch(
    css,
    /@import\s+url\(["']?https?:\/\//i,
    "Found external CDN @import in styles.css"
  );

  // Zero transition: all slop
  assert.doesNotMatch(
    css,
    /\btransition\s*:[^;]*\ball\b/i,
    "Found forbidden `transition: all` in styles.css; use explicit GPU-composited properties"
  );

  // Zero generic purple/magenta AI gradients or dual radial hero blobs
  assert.doesNotMatch(
    css,
    /#(?:6366f1|a855f7|c084fc|f0abfc|ec4899|d946ef)\b/i,
    "Found forbidden purple/magenta gradient hex in styles.css"
  );
  assert.doesNotMatch(
    css,
    /radial-gradient\(/i,
    "Found radial-gradient hero blob slop in styles.css"
  );

  // Brimdrop Swiss Hardware + International Orange design-system tokens & motion checks
  for (const requiredToken of [
    "#F7F7F5",
    "#111113",
    "#0E0F12",
    "#FF4D1A",
    "#FF5C2B",
    "#FF6B3D",
    "cubic-bezier(0.22, 1, 0.36, 1)",
    "tabular-nums",
  ]) {
    assert.ok(css.includes(requiredToken), `Missing design-system token "${requiredToken}" in styles.css`);
  }

  // Verify comments are properly closed
  let openComments = 0;
  for (let i = 0; i < css.length - 1; i += 1) {
    if (css[i] === "/" && css[i + 1] === "*") {
      openComments += 1;
      i += 1;
    } else if (css[i] === "*" && css[i + 1] === "/") {
      openComments -= 1;
      assert.ok(openComments >= 0, "Unexpected closing CSS comment */");
      i += 1;
    }
  }
  assert.equal(openComments, 0, "Unclosed CSS comment /*");

  // Strip comments and strings before verifying brace/paren balance
  const stripped = css
    .replace(/\/\*[\s\S]*?\*\//g, "")
    .replace(/"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'/g, "");

  let braceDepth = 0;
  let parenDepth = 0;
  for (const ch of stripped) {
    if (ch === "{") braceDepth += 1;
    else if (ch === "}") braceDepth -= 1;
    else if (ch === "(") parenDepth += 1;
    else if (ch === ")") parenDepth -= 1;
    assert.ok(braceDepth >= 0, "Unbalanced closing } in styles.css");
    assert.ok(parenDepth >= 0, "Unbalanced closing ) in styles.css");
  }
  assert.equal(braceDepth, 0, `Unclosed { in styles.css (depth=${braceDepth})`);
  assert.equal(parenDepth, 0, `Unclosed ( in styles.css (depth=${parenDepth})`);

  assert.match(css, /@media\s*\(prefers-color-scheme:\s*dark\)/);
  assert.match(css, /:root\[data-theme="dark"\]/);
  assert.match(css, /:root\[data-theme="light"\]/);
  assert.match(css, /@media\s*\(prefers-reduced-motion:\s*reduce\)/);
  assert.match(css, /:focus-visible/);
  assert.match(css, /\.hp-field\s*\{/);
});

await runCheck("5. JS syntax check (`node --check landing/app.js`) & Brimdrop hooks", () => {
  execFileSync(process.execPath, ["--check", paths.js], { stdio: "pipe" });
  const jsSource = fs.readFileSync(paths.js, "utf8");
  assert.match(
    jsSource,
    /window\.BRIMDROP_WAITLIST_ENDPOINT/,
    "app.js must support configurable window.BRIMDROP_WAITLIST_ENDPOINT"
  );
  assert.match(jsSource, /brimdrop_waitlist_queue_v1/);
  assert.match(jsSource, /brimdrop_theme_preference_v1/);
});

const app = require(paths.js);

await runCheck("6. Interactive Route Priority & Scope Demo policy logic", () => {
  const defaults = app.createDefaultRoutes();
  assert.deepEqual(
    defaults.map((r) => r.id),
    ["lan", "tailscale", "iroh-direct", "iroh-relay"]
  );
  assert.equal(defaults[2].endpoint, "brimdrop/sync/1 (direct)");
  assert.equal(defaults[3].endpoint, "relay.brimdrop.app");

  const normalRes = app.resolveRouteState(defaults);
  assert.equal(normalRes.activeRoute.id, "lan");
  assert.equal(normalRes.mode, "primary");

  const reordered = app.reorderRoutes(defaults, 1, 0);
  assert.deepEqual(
    reordered.map((r) => r.id),
    ["tailscale", "lan", "iroh-direct", "iroh-relay"]
  );
  assert.equal(app.resolveRouteState(reordered).activeRoute.id, "tailscale");

  const unchanged = app.reorderRoutes(defaults, -1, 99);
  assert.deepEqual(
    unchanged.map((r) => r.id),
    ["lan", "tailscale", "iroh-direct", "iroh-relay"]
  );

  // Unreachable LAN marks LAN Skipped (retry last) and falls back to Tailscale HTTPS
  const lanDown = app.applyNetworkScenario(defaults, "lan-down");
  const lanDownRes = app.resolveRouteState(lanDown);
  assert.equal(lanDownRes.activeRoute.id, "tailscale");
  assert.equal(lanDownRes.mode, "fallback-after-lan-skip");
  assert.deepEqual(lanDownRes.skippedLanIds, ["lan"]);
  assert.equal(lanDownRes.effectiveOrder[lanDownRes.effectiveOrder.length - 1].id, "lan");

  // Strict NAT falls back to Self-Hosted Relay where notifications=true, clipboard=false, files=false
  const strictNat = app.applyNetworkScenario(defaults, "strict-nat");
  const strictRes = app.resolveRouteState(strictNat);
  assert.equal(strictRes.activeRoute.id, "iroh-relay");
  assert.equal(app.evaluateActionOnRoute(strictRes, "notifications").allowed, true);
  assert.equal(app.evaluateActionOnRoute(strictRes, "clipboard").allowed, false);
  assert.equal(app.evaluateActionOnRoute(strictRes, "files").allowed, false);

  const relayFilesOn = app.toggleRoutePermission(strictNat, "iroh-relay", "files");
  assert.equal(app.evaluateActionOnRoute(app.resolveRouteState(relayFilesOn), "files").allowed, true);

  // Retry-LAN-last recovers via LAN only after every other route is unreachable
  const retryLan = app.applyNetworkScenario(defaults, "retry-lan-last");
  const retryRes = app.resolveRouteState(retryLan);
  assert.equal(retryRes.lanRetriedLast, true);
  assert.equal(retryRes.mode, "lan-retried-last");
  assert.equal(retryRes.activeRoute.id, "lan");

  const allOffline = app.setRouteReachability(retryLan, "lan", false);
  const offlineRes = app.resolveRouteState(allOffline);
  assert.equal(offlineRes.activeRoute, null);
  assert.equal(offlineRes.mode, "offline-after-lan-retry");
  assert.equal(app.evaluateActionOnRoute(offlineRes, "notifications").code, "no-active-route");
});

await runCheck("7. Hero popover safe OpenUrl allowlist & byte formatter", () => {
  assert.equal(app.validateSafeHandoffUrl("https://maps.example.com/gate-b12").valid, true);
  assert.equal(app.validateSafeHandoffUrl("http://localhost:8080/test").valid, true);

  for (const unsafe of [
    "",
    "javascript:alert(1)",
    "file:///etc/passwd",
    "data:text/html,<script>alert(1)</script>",
    "intent://scan/#Intent;end",
    "not a url",
  ]) {
    const res = app.validateSafeHandoffUrl(unsafe);
    assert.equal(res.valid, false, `Expected "${unsafe}" to be blocked by OpenUrl allowlist`);
  }

  assert.equal(app.formatByteSize(512), "512 B");
  assert.equal(app.formatByteSize(3460000), "3.3 MB");
  assert.equal(app.formatByteSize(1024 * 1024 * 1024), "1.00 GB");
});

await runCheck("8. Waitlist form validation logic (strict client-side checks)", () => {
  const valid = app.validateWaitlistInput({
    email: "  Alex.Test+brimdrop@Example.COM ",
    androidOem: "pixel",
    macosVersion: "macos-15-sequoia",
    useCases: ["notifications", "file-transfers", "phone-status", "remote-actions", "notifications"],
    companyWebsite: "",
  });
  assert.equal(valid.valid, true);
  assert.equal(valid.isSpam, false);
  assert.equal(valid.normalized.email, "alex.test+brimdrop@example.com");
  assert.deepEqual(valid.normalized.useCases, [
    "notifications",
    "file-transfers",
    "phone-status",
    "remote-actions",
  ]);

  for (const badEmail of [
    "",
    "not-an-email",
    "a@b",
    "a@b.",
    "user name@example.com",
    ".leadingdot@example.com",
    "double..dot@example.com",
    "user@-badhost.com",
    "user@example.123",
  ]) {
    const res = app.validateWaitlistInput({
      email: badEmail,
      androidOem: "samsung",
      macosVersion: "macos-14-sonoma",
      useCases: ["clipboard"],
    });
    assert.equal(res.valid, false, `Expected "${badEmail}" to fail email validation`);
    assert.ok(res.errors.email, `Expected email error for "${badEmail}"`);
  }

  const badSelections = app.validateWaitlistInput({
    email: "dev@example.com",
    androidOem: "unknown-oem",
    macosVersion: "macos-12-monterey",
    useCases: [],
  });
  assert.equal(badSelections.valid, false);
  assert.ok(badSelections.errors.androidOem);
  assert.ok(badSelections.errors.macosVersion);
  assert.ok(badSelections.errors.useCases);

  const badUseCase = app.validateWaitlistInput({
    email: "dev@example.com",
    androidOem: "xiaomi",
    macosVersion: "macos-26-27",
    useCases: ["not-a-real-case"],
  });
  assert.equal(badUseCase.valid, false);
  assert.ok(badUseCase.errors.useCases);
});

await runCheck("9. Waitlist payload building excludes honeypot and uses Brimdrop schema", () => {
  const checked = app.validateWaitlistInput({
    email: "Tester@Domain.org",
    androidOem: "oneplus-realme",
    macosVersion: "macos-26-27",
    useCases: ["tailscale-lan", "replace-cloud"],
    companyWebsite: "",
  });
  assert.equal(checked.valid, true);

  const payload = app.buildWaitlistPayload(checked.normalized, {
    submittedAt: "2026-12-05T14:20:00.000Z",
    source: "brimdrop-landing",
  });

  assert.deepEqual(payload, {
    schemaVersion: 1,
    email: "tester@domain.org",
    androidOem: "oneplus-realme",
    androidOemLabel: "OnePlus/Realme",
    macosVersion: "macos-26-27",
    macosVersionLabel: "26/27",
    useCases: ["tailscale-lan", "replace-cloud"],
    source: "brimdrop-landing",
    submittedAt: "2026-12-05T14:20:00.000Z",
  });
  assert.equal("companyWebsite" in payload, false);
  assert.equal("company_website" in payload, false);
});

await runCheck("10. Honeypot spam rejection blocks fetch and localStorage queue", async () => {
  const storage = createMemoryStorage();
  let fetchCalled = false;

  const spamResult = await app.processWaitlistSubmission(
    {
      email: "bot@spammer.example",
      androidOem: "pixel",
      macosVersion: "macos-15-sequoia",
      useCases: ["notifications"],
      companyWebsite: "https://spam-site.invalid",
    },
    {
      endpoint: "https://formspree.io/f/test123",
      storage,
      fetchImpl: async () => {
        fetchCalled = true;
        return { ok: true, status: 200 };
      },
    }
  );

  assert.equal(spamResult.ok, false);
  assert.equal(spamResult.status, "spam-rejected");
  assert.equal(fetchCalled, false, "Honeypot submission must never call remote endpoint");
  assert.equal(app.readWaitlistQueue(storage).length, 0, "Honeypot must never queue locally");

  const snakeSpam = app.validateWaitlistInput({
    email: "bot2@spammer.example",
    androidOem: "samsung",
    macosVersion: "macos-14-sonoma",
    useCases: ["clipboard"],
    company_website: "filled-by-bot",
  });
  assert.equal(snakeSpam.isSpam, true);
  assert.equal(snakeSpam.valid, false);
});

await runCheck("11. Configurable endpoint dispatch, fallback queue & deduplication", async () => {
  const storage = createMemoryStorage();

  assert.equal(app.normalizeEndpointUrl("javascript:alert(1)"), null);
  assert.equal(app.normalizeEndpointUrl(""), null);
  assert.equal(
    app.normalizeEndpointUrl("https://formspree.io/f/abc123"),
    "https://formspree.io/f/abc123"
  );

  const localRes = await app.processWaitlistSubmission(
    {
      email: "first@example.com",
      androidOem: "pixel",
      macosVersion: "macos-15-sequoia",
      useCases: ["notifications", "clipboard"],
    },
    {
      endpoint: "",
      storage,
      submittedAt: "2026-12-05T14:21:00.000Z",
    }
  );
  assert.equal(localRes.ok, true);
  assert.equal(localRes.status, "local-queue");
  assert.equal(localRes.queue.length, 1);

  let capturedReq = null;
  const remoteRes = await app.processWaitlistSubmission(
    {
      email: "second@example.com",
      androidOem: "samsung",
      macosVersion: "macos-14-sonoma",
      useCases: ["file-transfers"],
    },
    {
      endpoint: "https://formspree.io/f/mock-endpoint",
      storage,
      submittedAt: "2026-12-05T14:22:00.000Z",
      fetchImpl: async (url, init) => {
        capturedReq = { url, init, body: JSON.parse(init.body) };
        return { ok: true, status: 200 };
      },
    }
  );
  assert.equal(remoteRes.ok, true);
  assert.equal(remoteRes.status, "remote-sent");
  assert.equal(capturedReq.url, "https://formspree.io/f/mock-endpoint");
  assert.equal(capturedReq.init.method, "POST");
  assert.equal(capturedReq.body.email, "second@example.com");
  assert.equal(capturedReq.body.source, "brimdrop-landing");
  assert.equal(remoteRes.queue.length, 2);

  const fallbackRes = await app.processWaitlistSubmission(
    {
      email: "third@example.com",
      androidOem: "xiaomi",
      macosVersion: "macos-26-27",
      useCases: ["tailscale-lan"],
    },
    {
      endpoint: "https://formspree.io/f/offline-endpoint",
      storage,
      submittedAt: "2026-12-05T14:23:00.000Z",
      fetchImpl: async () => {
        throw new Error("Simulated offline error");
      },
    }
  );
  assert.equal(fallbackRes.ok, true);
  assert.equal(fallbackRes.status, "local-fallback");
  assert.equal(fallbackRes.payload.delivery, "local-fallback");
  assert.equal(fallbackRes.queue.length, 3);

  const dedupRes = await app.processWaitlistSubmission(
    {
      email: "FIRST@EXAMPLE.COM",
      androidOem: "other",
      macosVersion: "macos-26-27",
      useCases: ["replace-cloud"],
    },
    {
      endpoint: "",
      storage,
      submittedAt: "2026-12-05T14:24:00.000Z",
    }
  );
  assert.equal(dedupRes.ok, true);
  assert.equal(dedupRes.updatedExisting, true);
  assert.equal(dedupRes.queue.length, 3);
  assert.equal(dedupRes.queue[0].androidOem, "other");
});

await runCheck("12. JSON & CSV export (RFC 4180 escaping & formula neutralization)", () => {
  const sampleEntries = [
    {
      submittedAt: "2026-12-05T14:21:00.000Z",
      email: "alice@example.com",
      androidOem: "pixel",
      macosVersion: "macos-15-sequoia",
      useCases: ["notifications", "file-transfers"],
      delivery: "local-queue",
      source: "brimdrop-landing",
    },
    {
      submittedAt: "2026-12-05T14:22:00.000Z",
      email: "bob@example.com",
      androidOem: "samsung",
      macosVersion: "macos-14-sonoma",
      useCases: ["clipboard"],
      delivery: "local-fallback",
      source: 'campaign,"mac,android"\nline2',
    },
    {
      submittedAt: "2026-12-05T14:23:00.000Z",
      email: "carol@example.com",
      androidOem: "xiaomi",
      macosVersion: "macos-26-27",
      useCases: ["tailscale-lan"],
      delivery: "remote-sent",
      source: '=HYPERLINK("http://evil.invalid")',
    },
  ];

  const jsonText = app.exportWaitlistToJson(sampleEntries);
  assert.deepEqual(JSON.parse(jsonText), sampleEntries);

  const csvText = app.exportWaitlistToCsv(sampleEntries);
  assert.ok(csvText.endsWith("\r\n"), "CSV must end with CRLF");
  const rows = parseCsv(csvText);
  assert.equal(rows.length, 4, `Expected header + 3 rows, got ${rows.length}`);
  assert.deepEqual(rows[0], [...app.CSV_COLUMNS]);
  assert.deepEqual(rows[1], [
    "2026-12-05T14:21:00.000Z",
    "alice@example.com",
    "pixel",
    "macos-15-sequoia",
    "notifications; file-transfers",
    "local-queue",
    "brimdrop-landing",
  ]);
  assert.equal(rows[2][6], 'campaign,"mac,android"\nline2');
  assert.equal(
    rows[3][6],
    '\'=HYPERLINK("http://evil.invalid")',
    "Leading = must be neutralized against spreadsheet CSV formula injection"
  );

  assert.equal(app.resolveTheme("dark", false), "dark");
  assert.equal(app.resolveTheme("light", true), "light");
  assert.equal(app.resolveTheme(null, true), "dark");
  assert.equal(app.resolveTheme(null, false), "light");
});

await runCheck("13. README covers Day 1-2 protocol, OEM goals, privacy & static deploy", () => {
  const readme = fs.readFileSync(paths.readme, "utf8");
  assert.match(readme, /Brimdrop/);
  assert.match(readme, /Conversion Benchmarks/i);
  assert.match(readme, /OEM/i);
  assert.match(readme, /Pixel/);
  assert.match(readme, /Samsung/);
  assert.match(readme, /Xiaomi/);
  assert.match(readme, /OnePlus/);
  assert.match(readme, /Privacy/i);
  assert.match(readme, /window\.BRIMDROP_WAITLIST_ENDPOINT/);
  assert.match(readme, /wrangler pages deploy/i);
  assert.match(readme, /GitHub Pages/i);
});

await runCheck("14. Technical SEO metadata, connected JSON-LD @graph & 1:1 FAQPage parity", () => {
  const html = fs.readFileSync(paths.html, "utf8");
  assert.ok(html.includes('<link rel="canonical" href="https://brimdrop.app/">'), "Missing homepage canonical");
  assert.ok(html.includes('property="og:image" content="https://brimdrop.app/assets/social-og.png"'), "Missing OG image");
  assert.ok(html.includes('name="twitter:card" content="summary_large_image"'), "Missing Twitter card");
  assert.ok(html.includes('id="mac-appstore-cta"'), "Missing Mac App Store hero CTA");
  assert.ok(html.includes('id="android-apk-cta"'), "Missing direct Android APK hero CTA");

  const ldMatch = html.match(/<script type="application\/ld\+json">([\s\S]*?)<\/script>/);
  assert.ok(ldMatch, "Missing JSON-LD script in index.html");
  const ld = JSON.parse(ldMatch[1]);
  assert.ok(Array.isArray(ld["@graph"]), "JSON-LD must contain @graph array");
  const types = new Set(ld["@graph"].map((n) => n["@type"]));
  for (const t of ["WebSite", "Person", "WebPage", "SoftwareApplication", "FAQPage"]) {
    assert.ok(types.has(t), `Homepage JSON-LD @graph missing @type ${t}`);
  }
  const faqNode = ld["@graph"].find((n) => n["@type"] === "FAQPage");
  assert.ok(faqNode.mainEntity.length >= 8, "FAQPage should have at least 8 audited FAQs");
  for (const q of faqNode.mainEntity) {
    assert.ok(html.includes(`<summary>${q.name}</summary>`), `Visible FAQ missing JSON-LD question: ${q.name}`);
  }
});

await runCheck("15. AEO / GEO manifests (robots.txt AI bots, sitemap.xml, llms.txt & llms-full.txt)", () => {
  const robots = fs.readFileSync(paths.robots, "utf8");
  for (const bot of ["OAI-SearchBot", "GPTBot", "ClaudeBot", "PerplexityBot", "Google-Extended", "Applebot"]) {
    assert.ok(robots.includes(`User-agent: ${bot}`), `robots.txt must explicitly allow ${bot}`);
  }
  assert.ok(robots.includes("Sitemap: https://brimdrop.app/sitemap.xml"), "robots.txt missing sitemap");

  const sitemap = fs.readFileSync(paths.sitemap, "utf8");
  assert.ok(sitemap.includes("<loc>https://brimdrop.app/</loc>"), "sitemap missing homepage");
  assert.ok(sitemap.includes("<loc>https://brimdrop.app/android/</loc>"), "sitemap missing /android/");
  assert.ok(sitemap.includes("<loc>https://brimdrop.app/support/</loc>"), "sitemap missing /support/");
  assert.ok(sitemap.includes("<loc>https://brimdrop.app/privacy/</loc>"), "sitemap missing /privacy/");
  assert.ok(sitemap.includes("<image:image>"), "sitemap missing image entries");

  const llms = fs.readFileSync(paths.llms, "utf8");
  assert.ok(llms.includes("https://brimdrop.app/llms-full.txt"), "llms.txt missing llms-full.txt link");
  assert.ok(llms.includes("https://brimdrop.app/android/"), "llms.txt missing Android APK guide");

  const llmsFull = fs.readFileSync(paths.llmsFull, "utf8");
  assert.ok(llmsFull.length > 4000, "llms-full.txt should be comprehensive");
  assert.ok(
    llmsFull.includes("63.7 MB/s") &&
      llmsFull.includes("AndroMeld") &&
      llmsFull.includes("EasyJoin") &&
      llmsFull.includes("com.brimdrop.app") &&
      llmsFull.includes("com.brimdrop.android"),
  );
  assert.doesNotMatch(llmsFull, /22\.6×|21\.44 ms|0\.95 ms/, "llms-full.txt must not contain simulated TCP sleep metrics");

  const manifest = JSON.parse(fs.readFileSync(paths.manifest, "utf8"));
  assert.equal(manifest.name, "Brimdrop");
});

await runCheck("16. Dedicated Android direct APK download & OEM sideload page (landing/android/index.html)", () => {
  const apkHtml = fs.readFileSync(paths.androidHtml, "utf8");
  assert.ok(apkHtml.includes('<link rel="canonical" href="https://brimdrop.app/android/">'), "Missing Android page canonical");
  assert.ok(apkHtml.includes('id="apk-download-btn"'), "Missing primary APK download button");
  assert.ok(apkHtml.includes('href="../downloads/brimdrop-android.apk'), "APK download button must link directly to hosted APK, not GitHub");
  assert.ok(!apkHtml.includes("github.com/yashashwi-s/brimdrop/releases"), "Android page must not redirect download button to GitHub Releases");
  const hostedApkPath = path.join(__dirname, "downloads", "brimdrop-android.apk");
  assert.ok(fs.existsSync(hostedApkPath) && fs.statSync(hostedApkPath).size > 1_000_000, "Hosted signed APK missing at landing/downloads/brimdrop-android.apk");
  assert.ok(apkHtml.includes("Install unknown apps"), "Missing sideload install instructions");
  assert.ok(apkHtml.includes("Auto Blocker"), "Missing Samsung One UI Auto Blocker note");
  assert.ok(apkHtml.includes("../assets/android-apk-qr.png"), "Missing scannable QR image on Android page");
  assert.equal((apkHtml.match(/<h1\b/gi) || []).length, 1, "Android page must have exactly 1 <h1>");

  const ldMatch = apkHtml.match(/<script type="application\/ld\+json">([\s\S]*?)<\/script>/);
  assert.ok(ldMatch, "Missing JSON-LD script in android/index.html");
  const ld = JSON.parse(ldMatch[1]);
  const types = new Set(ld["@graph"].map((n) => n["@type"]));
  for (const t of ["WebPage", "BreadcrumbList", "SoftwareApplication", "HowTo"]) {
    assert.ok(types.has(t), `Android page JSON-LD @graph missing @type ${t}`);
  }
});

await runCheck("17. Support & Privacy Policy pages + clean attribution footers (no crawler links)", () => {
  const supportHtml = fs.readFileSync(paths.supportHtml, "utf8");
  const privacyHtml = fs.readFileSync(paths.privacyHtml, "utf8");
  const homeHtml = fs.readFileSync(paths.html, "utf8");
  const apkHtml = fs.readFileSync(paths.androidHtml, "utf8");

  assert.ok(supportHtml.includes('<link rel="canonical" href="https://brimdrop.app/support/">'), "Missing support canonical");
  assert.ok(privacyHtml.includes('<link rel="canonical" href="https://brimdrop.app/privacy/">'), "Missing privacy canonical");
  assert.equal((supportHtml.match(/<h1\b/gi) || []).length, 1, "Support page must have exactly 1 <h1>");
  assert.equal((privacyHtml.match(/<h1\b/gi) || []).length, 1, "Privacy page must have exactly 1 <h1>");

  const supportLd = JSON.parse(supportHtml.match(/<script type="application\/ld\+json">([\s\S]*?)<\/script>/)[1]);
  const supportTypes = new Set(supportLd["@graph"].map((n) => n["@type"]));
  assert.ok(supportTypes.has("ContactPage") && supportTypes.has("BreadcrumbList"), "Support JSON-LD missing ContactPage/BreadcrumbList");

  const privacyLd = JSON.parse(privacyHtml.match(/<script type="application\/ld\+json">([\s\S]*?)<\/script>/)[1]);
  const privacyTypes = new Set(privacyLd["@graph"].map((n) => n["@type"]));
  assert.ok(privacyTypes.has("WebPage") && privacyTypes.has("BreadcrumbList"), "Privacy JSON-LD missing WebPage/BreadcrumbList");

  for (const [name, doc] of [
    ["index.html", homeHtml],
    ["android/index.html", apkHtml],
    ["support/index.html", supportHtml],
    ["privacy/index.html", privacyHtml],
  ]) {
    const footerMatch = doc.match(/<footer\b[\s\S]*?<\/footer>/i);
    assert.ok(footerMatch, `Missing <footer> in ${name}`);
    const footer = footerMatch[0];
    assert.ok(footer.includes("Yashashwi Singhania"), `Footer missing attribution in ${name}`);
    assert.doesNotMatch(footer, /llms\.txt|robots\.txt|sitemap\.xml/i, `Footer must not list crawler files in ${name}`);
  }
});

const failed = results.filter((r) => !r.passed);
console.log(`\nSummary: ${results.length - failed.length}/${results.length} checks passed.`);
if (failed.length > 0) {
  process.exitCode = 1;
}
