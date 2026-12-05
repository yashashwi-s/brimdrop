# Wayspan — Day 1–2 Landing Page & Waitlist Validation Package

Zero-dependency static landing page, interactive route priority & scope demo, waitlist capture form, and Node verification suite for **Wayspan** (*"Native Mac menu-bar companion for Android. Direct QUIC sync, zero monthly server tax."*).

## Files

- `index.html` — Semantic, accessible static landing page with hero menu-bar preview, interactive Route Priority & Scope Demo, architecture & privacy comparison, pricing overview, and waitlist form.
- `styles.css` — Responsive stylesheet with `prefers-color-scheme` support, manual light/dark override, `prefers-reduced-motion` support, and zero external CDN fonts or frameworks.
- `app.js` — Zero-dependency client logic for theme switching, drag-to-reorder + keyboard-accessible route demo (with unreachable-LAN skip-then-retry simulation and per-route permission enforcement), strict waitlist validation, honeypot spam rejection, configurable webhook submission (`window.WAYSPAN_WAITLIST_ENDPOINT`), `localStorage` queue fallback, and JSON/CSV export.
- `verify.mjs` — Local Node verification suite validating HTML structure, CSS/JS syntax, route policy behavior, waitlist validation, honeypot blocking, endpoint dispatch/fallback, and RFC 4180 CSV export.

---

## Day 1–2 Validation Protocol

### 1. Conversion Benchmarks

Run targeted outreach in macOS + Android communities (e.g., r/macapps, r/androidapps, Tailscale/self-hosted forums, Indie Hackers, X/Mastodon) over Days 1–2. Evaluate results after reaching **at least 250 unique landing visits** (minimum sample size to avoid noise):

| Metric | Go (Strong Signal) | Iterate Messaging | Re-scope / Pivot |
| --- | --- | --- | --- |
| Unique visitor → waitlist signup rate | **>= 12%** | 6% – 11.9% | < 6% |
| Total validated signups (48 h) | **>= 40 signups** | 15 – 39 signups | < 15 signups |
| High-intent multi-use-case share (2+ boxes checked) | **>= 65%** | 40% – 64% | < 40% |
| Direct route demo interaction rate (optional check) | Engaged testers reference LAN/Tailscale or per-route scopes in feedback | Clarify value of skip-then-retry & zero server tax | Revisit positioning |

**Decision rules:**
- **Go:** Proceed directly into Week 2 Google Play Closed Testing invites and TestFlight onboarding using the captured OEM/macOS cohorts.
- **Iterate:** A/B test headline clarity (e.g., lead with 200-photo / 1 GB LAN transfers vs notification mirroring) and audit drop-off between hero and waitlist form.
- **Re-scope:** Interview early responders to identify whether pricing, Android OEM support, or specific workflows (e.g., Tailscale HTTPS vs direct QUIC) caused hesitation.

### 2. Android OEM & macOS Distribution Goals

Android OEM background battery/Doze policies vary drastically. Before launching Google Play's **14-day closed test** (minimum 12+ opted-in testers), aim for a balanced real-device waitlist cohort:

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
- **macOS 26/27:** >= 20% of testers (current/next-gen AppKit/SwiftUI menu-bar & Network.framework verification)

Use the local smoke-test panel (or exported CSV) to monitor OEM distribution in real time and direct recruitment toward any underrepresented OEM before Week 2.

### 3. Primary Use-Case Signal Tracking

Each signup selects one or more primary use cases (`notifications`, `clipboard`, `file-transfers`, `tailscale-lan`, `replace-cloud`). Track which two capabilities rank highest so onboarding defaults, App Store screenshots, and Demo Mode walkthroughs emphasize the workflows users care about most.

---

## Waitlist Privacy Copy & Data Handling

### User-Facing Privacy Copy (Displayed on Page)

> We collect only your email, Android OEM, macOS version, and primary use cases to prioritize beta builds and notify you at launch. Zero ad trackers, zero resale, and one-click removal anytime.

### Product Privacy Claims Checked Against Architecture

- **End-to-end encrypted peer-to-peer QUIC (`wayspan/sync/1`):** Paired devices talk directly over LAN, Tailscale HTTPS, or iroh direct QUIC with mutual device authentication and replay protection.
- **Zero cloud account & zero message/file storage:** No login server and no developer database storing notifications, clipboard contents, or transferred files.
- **No OTP scraping:** Android 13+/15 blocks sensitive OTP notifications for non-companion apps; Wayspan respects OS redaction and explicitly drops sensitive OTP notifications rather than abusing Accessibility permissions.
- **Blind relay fallback only:** When strict NAT requires relaying, the self-hosted `iroh-relay` forwards encrypted packets and public NodeIds only, with zero payload inspection or payload logging.
- **Landing page hygiene:** Zero third-party analytics scripts, zero external CDN requests, and an off-screen honeypot field (`company_website`) that rejects automated form spam before queueing or posting.

### Waitlist Data Retention & Deletion

- Store waitlist exports only in an access-controlled local file or chosen form processor (e.g., Formspree).
- Purge waitlist emails within 30 days of general launch (or immediately upon user unsubscribe/deletion request).
- Never include the honeypot field in outbound payloads or CSV exports.

---

## Wiring a Live Endpoint & Local Smoke Testing

### Default Mode (Day 1–2 Offline / Local Smoke Test)

When `window.WAYSPAN_WAITLIST_ENDPOINT` is unset, submissions validate strictly on the client, reject honeypot spam, deduplicate by normalized email, and save to `localStorage` under `wayspan_waitlist_queue_v1`. Use the **Export JSON** and **Export CSV** buttons in the **Local Smoke-Test Queue** panel to inspect captured records.

### Connecting Formspree or a Custom JSON Webhook

Set `window.WAYSPAN_WAITLIST_ENDPOINT` before `app.js` loads (for example via an inline config tag in `index.html` at deploy time or a small `config.js` loaded ahead of `app.js`):

```html
<script>
  window.WAYSPAN_WAITLIST_ENDPOINT = "https://formspree.io/f/YOUR_FORM_ID";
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
  "useCases": ["notifications", "file-transfers"],
  "source": "wayspan-landing",
  "submittedAt": "2026-12-05T09:15:00.000Z"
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

> Note: Run these commands only when you are ready to publish publicly after reviewing diffs and setting `window.WAYSPAN_WAITLIST_ENDPOINT`.

### Option A: Cloudflare Pages (Recommended)

```bash
# 1. Authenticate Wrangler (one-time)
npx wrangler login

# 2. Create the Pages project (one-time)
npx wrangler pages project create wayspan-landing --production-branch main

# 3. Deploy the static landing/ directory
npx wrangler pages deploy landing --project-name wayspan-landing
```

### Option B: GitHub Pages

Using a static branch publish from `landing/` via a temporary git worktree (keeps `main` clean and publishes only the static files):

```bash
# 1. Verify before publishing
node landing/verify.mjs

# 2. Push the landing/ subtree to the gh-pages branch
git subtree push --prefix landing origin gh-pages
```

Then enable **Settings → Pages → Source: Deploy from a branch (`gh-pages`, `/ (root)`)** in your GitHub repository, or use the official `actions/upload-pages-artifact` + `actions/deploy-pages` GitHub Actions workflow pointed at `path: ./landing`.
