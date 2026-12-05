# Reusable Website, SEO & AEO Launch Playbook (Brand-Neutral SOP)

A product-agnostic, repeatable engineering playbook for shipping fast, high-converting, search- and AI-answer-engine-optimized websites for any new software product.

---

## Skill Stack (5 Modular Skills)

All 5 neutral skills live in `.agents/skills/` and can be copied into `~/.gemini/config/skills/` to make them available automatically across every project on your machine:

```bash
mkdir -p ~/.gemini/config/skills
cp -R .agents/skills/web-* .agents/skills/seo-* .agents/skills/aeo-* ~/.gemini/config/skills/
```

| # | Skill | Responsibility |
|---|---|---|
| 1 | `web-brand-editorial-design` | Visual system, Swiss/Apple editorial craft, neutral + single-accent palette, dark/light parity, anti-AI-slop veto list |
| 2 | `web-conversion-ux-copy` | Above-the-fold clarity, App Store + direct download CTAs, live product proof, competitor matrix, audited FAQs |
| 3 | `web-motion-perf-a11y` | Zero-dependency static speed, Core Web Vitals (LCP/CLS/INP), explicit-property motion (zero `transition: all`), WCAG 2.2 AA |
| 4 | `seo-technical-content` | Metadata, canonicals, OG/Twitter, `robots.txt`, `sitemap.xml`, connected JSON-LD `@graph` (`SoftwareApplication`, `HowTo`, `FAQPage`, `BreadcrumbList`) |
| 5 | `aeo-geo-answer-engine` | AI crawler allowlist, `llms.txt` + `llms-full.txt`, 40–60 word quotable answer capsules, entity consistency across HTML + JSON-LD + docs |

---

## 7-Stage Repeatable Build Process

### Stage 1 — Audit & Truth Table (Before Writing HTML)
1. **Product Truth Table:** Record verified facts only — product name, tagline, platforms/min OS, distribution channels (e.g., Mac App Store, direct APK/DMG), exact bundle/package IDs, pricing, privacy guarantees, and measured benchmarks.
2. **Competitor Audit:** Audit the 5–7 alternatives users actually search for across relevant OSes. Record real architectural weaknesses (cloud caps, LAN-only limits, missing features, account gates) without misrepresenting rivals.
3. **Buyer Objection Audit:** List the 8–12 toughest questions skeptical users ask before installing (security, permissions, sideloading, pricing, offline behavior, OS quirks). These become your audited FAQs.

### Stage 2 — Visual System & Assets (`web-brand-editorial-design`)
1. Lock the brand icon and monochrome mark first as crisp hand-crafted SVG.
2. Pre-rasterize PNG icons (`64px` favicon, `192px` apple-touch-icon, `512px` display mark) and a `1200×630` Open Graph social card (`assets/social-og.png`).
3. Define CSS custom properties for both light and dark appearances with verified `>= 4.5:1` contrast and zero generic purple/neon AI-slop styling.

### Stage 3 — Information Architecture & Copy (`web-conversion-ux-copy`)
1. Structure the homepage spine:
   - Single-row sticky header + primary download CTA + theme toggle
   - Hero (`<h1>`, 1–2 sentence differentiator, primary App Store / download CTAs, interactive product preview)
   - Core workflow sections (concrete jobs, not vague adjectives)
   - Measured benchmark / architecture proof
   - Verified competitor comparison matrix
   - Transparent install & pricing section (plus QR code for companion mobile downloads where relevant)
   - Audited `<details>` FAQ accordion
   - Clean footer linking canonical pages, `llms.txt`, privacy, and GitHub/support
2. Create dedicated subpages for high-intent flows (e.g., `/android/` for direct APK download + OEM-specific sideload steps, `/compare/` or `#compare` for comparison intent).

### Stage 4 — Engineering Motion, Speed & Accessibility (`web-motion-perf-a11y`)
1. Keep the site zero-dependency static HTML + CSS + deferred vanilla JS (sub-second LCP, zero CLS, zero CDN trackers).
2. Animate only explicit properties (`transform`, `opacity`, `border-color`, `background-color`) with `cubic-bezier(0.22, 1, 0.36, 1)` and full `@media (prefers-reduced-motion: reduce)` support.
3. Verify keyboard navigation, skip link, semantic landmarks, `<th scope>` table headers, `aria-live` status updates, and `>= 44×44px` mobile tap targets.

### Stage 5 — Technical SEO (`seo-technical-content`)
1. Add unique `<title>`, `<meta name="description">`, `<link rel="canonical">`, full Open Graph + Twitter tags, `site.webmanifest`, and `<meta name="googlebot" ...>` on every page.
2. Embed a connected JSON-LD `@graph` on every page (`WebSite`, `Organization`, `WebPage`, `SoftwareApplication`, `FAQPage` on homepage; `WebPage`, `BreadcrumbList`, `SoftwareApplication`, `HowTo` on install subpages).
3. Generate `robots.txt` and `sitemap.xml` (including `<image:image>` tags) referencing every public route.

### Stage 6 — AEO / GEO Layer (`aeo-geo-answer-engine`)
1. Explicitly allow major search + AI answer crawlers in `robots.txt` (`OAI-SearchBot`, `GPTBot`, `ChatGPT-User`, `ClaudeBot`, `Claude-SearchBot`, `PerplexityBot`, `Google-Extended`, `Applebot`).
2. Author `/llms.txt` (concise canonical index) and `/llms-full.txt` (complete citation-ready facts, benchmarks, competitor table, install steps, and FAQ capsules).
3. Cross-check that every fact (version, price, OS support, permissions, benchmarks) matches 100% identically across HTML, JSON-LD, `llms.txt`, and `llms-full.txt`.

### Stage 7 — Automated & Visual Verification Gate
1. Run `node verify.mjs` validating:
   - Required files & assets (HTML, CSS, JS, PNGs, OG image, `robots.txt`, `sitemap.xml`, `llms.txt`, `llms-full.txt`, `site.webmanifest`)
   - Single `<h1>`, unique IDs, zero external CDN dependencies, zero `transition: all`
   - Valid `JSON.parse()` on every JSON-LD `<script>` + 1:1 parity between visible FAQs and `FAQPage` JSON-LD
   - Valid XML on `sitemap.xml`, AI crawler rules in `robots.txt`, and entity parity in `llms.txt`/`llms-full.txt`
   - Deterministic unit tests for all interactive widgets/forms
2. Visually inspect rendered desktop (`1280px`/`728px`) and mobile (`390px`) screenshots in both dark and light modes before deploying to Cloudflare Pages, Vercel, or GitHub Pages.
