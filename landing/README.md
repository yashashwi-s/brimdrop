# Brimdrop — Day 1–2 Landing Page & Waitlist Validation Package

Zero-dependency static landing page, interactive menu-bar preview, route priority & scope workbench, measured benchmark showcase, verified competitor comparison matrix, waitlist capture form, and Node verification suite for **Brimdrop** (*"Your Android, native in the Mac menu bar. Direct QUIC sync, zero cloud tax."*).

## Files

- `index.html` — Minimal Swiss editorial static landing page integrating the studio Brimdrop Option B icons (`assets/brimdrop-*.png`) and inline Device Bridge SVG mark, interactive hero menu-bar popover (live battery pill, expandable inline reply + two-way dismiss, recent photos strip, ring/media/safe-URL controls, auto-accept dropzone), measured `brimdrop-bench` comparison bars, interactive Route Priority & Scope Demo, 7-competitor matrix, privacy & Mac App Store / free direct Android APK install columns (`com.brimdrop.app` / `com.brimdrop.android`), audited `<details>` FAQs matching `FAQPage` JSON-LD 1:1, and waitlist form.
- `android/index.html` — Dedicated mobile-first direct Android APK download page (`https://brimdrop.app/android/`) with scannable QR (`assets/android-apk-qr.png`), 4-step external APK install guide (`HowTo` JSON-LD), and OEM-specific sideload notes for Samsung One UI (Auto Blocker), Pixel/Android 15 (restricted settings), Xiaomi HyperOS, OnePlus OxygenOS, and Play Protect.
- `styles.css` — Minimal Swiss hardware & editorial stylesheet using Brimdrop's graphite paper/carbon + International Orange (`#F7F7F5` / `#111113` / `#0E0F12` / `#FF4D1A` / `#FF5C2B`) palette, 1px hairline architecture, `cubic-bezier(0.22, 1, 0.36, 1)` motion on explicit properties (zero `transition: all`, zero radial hero blobs), `tabular-nums`, dark/light mode (`prefers-color-scheme` + `[data-theme]`), and `prefers-reduced-motion`.
- `app.js` — Zero-dependency client logic syncing the hero popover with the drag-to-reorder & keyboard-accessible route demo (skip-then-retry-last for unreachable LAN + per-route scope enforcement), strict `https://`/`http://` URL handoff validation, waitlist validation, honeypot spam rejection, configurable `window.BRIMDROP_WAITLIST_ENDPOINT` dispatch, `localStorage` queue fallback (`brimdrop_waitlist_queue_v1`), and JSON/CSV export.
- `robots.txt`, `sitemap.xml`, `llms.txt`, `llms-full.txt`, `site.webmanifest` — Complete technical SEO and AEO/GEO discovery manifests with explicit AI search crawler allowlists (`OAI-SearchBot`, `GPTBot`, `ClaudeBot`, `PerplexityBot`, `Google-Extended`, `Applebot`).
- `assets/` — Pre-generated verified studio app icons (`brimdrop-favicon-64.png`, `brimdrop-icon-192.png`, `brimdrop-icon-512.png`), Open Graph preview card (`social-og.png`), and scannable Android APK QR (`android-apk-qr.png`).
- `verify.mjs` — Local zero-dependency 16-check Node verification suite validating files, bespoke assets, HTML structure, zero forbidden/legacy strings, CSS design-system tokens & anti-slop hygiene, JS syntax, route demo, safe URL handoff, waitlist validation, honeypot blocking, endpoint dispatch/fallback, RFC 4180 CSV export, SEO JSON-LD + FAQ parity, AEO manifests, and the `/android/` sideload page.

---

## Day 1–2 Validation Protocol

### 1. Conversion Benchmarks

Run targeted outreach in macOS + Android communities (e.g., r/macapps, r/androidapps, Tailscale/self-hosted forums, Indie Hackers, X/Mastodon) over Days 1–2. Evaluate results after reaching **at least 250 unique landing visits** (minimum sample size to avoid noise):

| Metric | Go (Strong Signal) | Iterate Messaging | Re-scope / Pivot |
| --- | --- | --- | --- |
| Unique visitor → waitlist signup rate | **>= 12%** | 6% – 11.9% | < 6% |
| Total validated signups (48 h) | **>= 40 signups** | 15 – 39 signups | < 15 signups |
| High-intent multi-use-case share (2+ boxes checked) | **>= 65%** | 40% – 64% | < 40% |
| Interactive popover / route demo feedback | Testers cite inline reply, recent photos, LAN/Tailscale priority, or zero cloud tax | Clarify differentiators vs Phone Link / Blip / LocalSend | Revisit positioning |

**Decision rules:**
- **Go:** Proceed directly into Week 2 Google Play 14-day closed testing invites and macOS TestFlight onboarding using the captured OEM/macOS cohorts.
- **Iterate:** Test headline emphasis (e.g., lead with Phone Link-for-Mac workflow vs 51.8 MB/s direct QUIC transfers) and audit drop-off between hero and waitlist form.
- **Re-scope:** Interview early responders to identify whether pricing ($19.99/yr or $39.99 lifetime after 7-day trial), OEM coverage, or specific workflows caused hesitation.

### 2. Android OEM & macOS Distribution Goals

Android OEM background battery/Doze policies vary drastically. Before launching Google Play's **14-day closed test** (minimum 12+ continuously opted-in testers), target a balanced real-device waitlist cohort:

| Android OEM | Waitlist Target Share | Minimum Closed-Test Cohort | Why It Matters |
| --- | --- | --- | --- |
| **Pixel** | 25% – 35% | >= 4 testers | Baseline AOSP Doze, Android 14/15/16 OTP redaction behavior |
| **Samsung (One UI)** | 25% – 35% | >= 4 testers | Sleeping / Deep Sleeping apps battery manager & foreground service persistence |
| **Xiaomi (HyperOS / MIUI)** | 15% – 25% | >= 2 testers | Aggressive autostart & background memory killer edge cases |
| **OnePlus / Realme (OxygenOS / ColorOS)** | 15% – 20% | >= 2 testers | Background freeze / foreground notification channel quirks |
| **Other** | 5% – 10% | >= 1 tester | Long-tail device compatibility (Sony, Motorola, Nothing, Asus) |

**macOS Version Coverage Goals:**
- **macOS 14 Sonoma:** >= 15% of testers (minimum baseline compatibility)
- **macOS 15 Sequoia:** >= 50% of testers (primary install base)
- **macOS 26/27:** >= 20% of testers (current/next-gen SwiftUI menu-bar & Network.framework verification)

Use the local smoke-test panel (or exported CSV) to monitor OEM distribution in real time and direct recruitment toward any underrepresented OEM before Week 2.

### 3. Primary Use-Case Signal Tracking

Each signup selects one or more primary use cases (`notifications`, `clipboard`, `file-transfers`, `phone-status`, `remote-actions`, `tailscale-lan`, `replace-cloud`). Track which capabilities rank highest so onboarding defaults, App Store screenshots, and Demo Mode walkthroughs emphasize top user demand.

---

## Waitlist Privacy Copy & Data Handling

### User-Facing Privacy Copy (Displayed on Page)

> We collect only your email, Android OEM, macOS version, and primary use cases to prioritize beta builds and notify you at launch. Zero ad trackers, zero resale, and one-click removal anytime.

### Product Privacy Claims Checked Against Architecture

- **End-to-end encrypted peer-to-peer QUIC (`brimdrop/sync/1`):** Paired devices authenticate mutually via one-time `brimdrop://pair` QR keys with 128-bit sliding-window replay protection and `±300s` clock-skew guards.
- **Zero cloud account & zero message/file storage:** No login server and no developer database storing notifications, clipboard history, or photos.
- **No OTP scraping:** Android 13+/15 blocks sensitive OTP notifications for non-companion apps; Brimdrop respects OS redaction and explicitly drops sensitive OTP notifications rather than requesting invasive Accessibility workarounds.
- **Blind relay fallback only:** When strict NAT requires relaying, `relay.brimdrop.app` (`iroh-relay v1.6.0`) forwards encrypted packets and public NodeIds only — zero payload decryption and zero payload logging.
- **Landing page hygiene:** Zero third-party analytics scripts, zero external CDN requests, and an off-screen honeypot field (`company_website`) that rejects automated form spam before queueing or posting.

### Waitlist Data Retention & Deletion

- Store waitlist exports only in an access-controlled local file or chosen form processor (e.g., Formspree).
- Purge waitlist emails within 30 days of general launch (or immediately upon user unsubscribe/deletion request).
- Never include the honeypot field in outbound payloads or CSV exports.

---

## Wiring a Live Endpoint & Local Smoke Testing

### Default Mode (Day 1–2 Offline / Local Smoke Test)

When `window.BRIMDROP_WAITLIST_ENDPOINT` is unset, submissions validate strictly on the client, reject honeypot spam, deduplicate by normalized email, and save to `localStorage` under `brimdrop_waitlist_queue_v1`. Use the **Export JSON** and **Export CSV** buttons in the **Local Smoke-Test Queue** panel to inspect captured records.

### Connecting Formspree or a Custom JSON Webhook

Set `window.BRIMDROP_WAITLIST_ENDPOINT` before `app.js` loads:

```html
<script>
  window.BRIMDROP_WAITLIST_ENDPOINT = "https://formspree.io/f/YOUR_FORM_ID";
</script>
<script src="app.js" defer></script>
```

**Outbound Request Contract (`POST`, `Content-Type: application/json`, `Accept: application/json`):**

```json
{
  "schemaVersion": 1,
  "email": "tester@example.com",
  "androidOem": "samsung",
  "androidOemLabel": "Samsung",
  "macosVersion": "macos-15-sequoia",
  "macosVersionLabel": "15 Sequoia",
  "useCases": ["notifications", "file-transfers", "phone-status"],
  "source": "brimdrop-landing",
  "submittedAt": "2026-12-05T14:20:00.000Z"
}
```

If the remote endpoint is unreachable or returns a non-2xx HTTP status, `app.js` preserves the signup in `localStorage` with `"delivery": "local-fallback"` so no tester signup is dropped.

---

## Local Preview & Automated Verification

### Run Automated Verification (Node >= 18)

```bash
node landing/verify.mjs
```

### Preview Locally (Static File Server)

```bash
python3 -m http.server -d landing 8080
# Open http://localhost:8080
```

Or with Node:

```bash
npx --yes serve landing -l 8080
```

---

## Static Deployment Commands

> Note: Run these commands only when you are ready to publish publicly after reviewing diffs and setting `window.BRIMDROP_WAITLIST_ENDPOINT`.

### Option A: Cloudflare Pages (Recommended)

```bash
# 1. Authenticate Wrangler (one-time)
npx wrangler login

# 2. Create the Pages project (one-time)
npx wrangler pages project create brimdrop-landing --production-branch main

# 3. Deploy the static landing/ directory
npx wrangler pages deploy landing --project-name brimdrop-landing
```

### Option B: GitHub Pages

Publish the static `landing/` directory to `gh-pages` while keeping `main` clean:

```bash
# 1. Verify before publishing
node landing/verify.mjs

# 2. Push the landing/ subtree to the gh-pages branch
git subtree push --prefix landing origin gh-pages
```

Then enable **Settings → Pages → Source: Deploy from a branch (`gh-pages`, `/ (root)`)** in your GitHub repository, or use the official `actions/upload-pages-artifact` + `actions/deploy-pages` GitHub Actions workflow pointed at `path: ./landing`.
