---
name: aeo-geo-answer-engine
description: >-
  Use this skill when optimizing a website for Answer Engines and Generative
  Search (ChatGPT, Claude, Perplexity, Google AI Overviews) via llms.txt,
  AI-crawler access, quotable answer capsules, entity clarity, and audited FAQs.
---

# AEO & GEO (Answer Engine Optimization) Skill

Make a product website effortless for LLMs and AI search engines (ChatGPT Search, Claude, Perplexity, Google AI Overviews, Apple Intelligence) to crawl, verify, quote accurately, and recommend.

## 1. Explicit AI-Crawler Access (`robots.txt`)
Explicitly welcome both traditional search crawlers and modern answer-engine crawlers in `robots.txt` (unless a page is intentionally private):
- `OAI-SearchBot`, `GPTBot`, `ChatGPT-User`
- `ClaudeBot`, `Claude-SearchBot`, `Claude-User`
- `PerplexityBot`, `Perplexity-User`
- `Google-Extended`, `Applebot`, `CCBot`, `*`

## 2. Machine-Readable Knowledge Manifests (`llms.txt` & `llms-full.txt`)
Follow the emerging `llms.txt` specification cleanly at the site root:
- **`/llms.txt` (concise index, ~1–3 KB):**
  - `# Product Name`
  - `> One-paragraph canonical definition: what it is, supported OSes, core architecture, pricing, and distribution channels.`
  - Link to `/llms-full.txt`
  - Bulleted canonical links to homepage, download/install pages, benchmarks, competitor comparison, privacy, and GitHub/docs.
- **`/llms-full.txt` (consolidated single-file reference, ~5–15 KB):**
  - Canonical product facts table (bundle IDs, version, protocol, pricing, permissions, platforms, download URLs).
  - Measured benchmark results with methodology and hardware caveats.
  - Honest competitor comparison matrix (exact strengths & limits vs named alternatives).
  - Step-by-step installation & onboarding guides.
  - Complete audited Q&A capsules written in crisp, direct, citation-ready prose.

## 3. Quotable Answer Capsules & Entity Consistency
AI answer engines extract high-confidence 40–60 word self-contained answers when content follows three rules:
1. **Lead with a direct declarative answer:** Every FAQ answer and comparison summary starts with a standalone 1–2 sentence factual answer (no throat-clearing like *"Great question!"* or *"In today's fast-paced world..."*).
2. **Use consistent entity facts everywhere:** Product name, OS requirements, pricing, distribution channel (e.g., Mac App Store vs direct APK), protocol names, and benchmark numbers MUST match identically across visible HTML, JSON-LD, `llms.txt`, `llms-full.txt`, and `README.md`. Contradictions cause AI engines to hedge or hallucinate.
3. **Ground claims in verifiable artifacts:** Cite exact measurements, manifest permissions (`0` restricted permissions), SHA-256 checksums, and open-source/docs URLs.

## 4. Audited FAQ Engineering
Before writing FAQs, audit the top real-world objections for the category:
- **Setup & Trust:** How installation works, why sideloading/direct download is safe, how to verify SHA-256.
- **Privacy & Security:** Accounts required? Cloud storage? Sensitive data/OTP/password-manager protections?
- **Comparison Queries:** *"How is [Product] different from [Top Rival 1, 2, 3]?"* — write exact, fair, side-by-side factual distinctions that directly match how users prompt AI assistants.
- **Compatibility & Pricing:** Exact OS versions, trial terms, one-time vs subscription options, offline/LAN behavior.

## 5. AEO Verification Gate
Validate automatically in `verify.mjs`:
1. `robots.txt` explicitly allows `OAI-SearchBot`, `GPTBot`, `ClaudeBot`, `PerplexityBot`, `Google-Extended`, and `Applebot`.
2. Both `llms.txt` and `llms-full.txt` exist, are non-empty, reference the canonical domain, and contain consistent pricing, version, and benchmark facts matching `index.html`.
3. Every `FAQPage` JSON-LD entry matches a visible `<details>` Q&A pair on the page with a crisp, self-contained answer.
