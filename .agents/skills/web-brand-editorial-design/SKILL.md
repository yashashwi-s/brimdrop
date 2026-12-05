---
name: web-brand-editorial-design
description: >-
  Use this skill when designing the visual system, typography, color palette,
  layout rhythm, and anti-AI-slop aesthetic of any product website or landing page.
---

# Web Brand & Editorial Design Skill

Design product websites that read like bespoke Apple, Braun, Linear, or Swiss editorial software — never generic SaaS templates.

## 1. Visual Architecture Principles
- **Neutral-dominant surfaces, one earned accent:** Spend 90%+ of visual real estate on calibrated architectural neutrals (warm-neutral studio paper or matte carbon, crisp ink, razor-thin 1px hairlines). Derive the single brand accent directly from the product mark — never fall back to generic Tailwind blue/cyan (`#2563EB`/`#06B6D4`) or SaaS purple.
- **Hairline-first layout over boxed cards:** Build rhythm with open whitespace, `1px` hairline top/bottom dividers (`border-top: 1px solid var(--line)`), and one high-contrast inverted band (e.g., matte carbon for benchmarks & comparison tables) instead of wrapping every section in rounded cards-inside-cards with heavy drop shadows.
- **Native light and dark parity:** Support both `light` and `dark` appearances via CSS custom properties (`:root` + `@media (prefers-color-scheme: ...)` + explicit `[data-theme]` toggle). Tune ink, hairline opacity, and elevation separately per mode.
- **Monumental editorial typography:**
  - Display `<h1>`: `clamp(2.85rem, 6.8vw, 5.5rem)`, tight tracking (`-0.048em`), `line-height: 0.97–1.02`, medium-semibold (`540–580`), with a single non-italic `<em>` accent phrase.
  - Section `<h2>`: `clamp(2rem, 3.8vw, 3.1rem)`, tracking `-0.04em`, `line-height: 1.06`.
  - Body copy: `0.95rem–1.05rem`, line-height `1.6–1.68`, max measure `48–62ch`.
  - Numeric telemetry, benchmarks, prices, and checksums: always `font-variant-numeric: tabular-nums` and crisp monospace micro-labels (`0.7rem`, uppercase, `0.12em` tracking).
- **Asymmetric editorial pacing:** Pair an asymmetric hero header (`1.3fr 1fr`, baseline-aligned) with a framed product stage right underneath, followed by hairline numbered columns, a dark data/comparison band, a clean 2-column install/pricing split, and minimal hairline `<details>` FAQs.

## 2. Hard Anti-AI-Slop Veto Checklist
Reject any draft containing:
- Generic purple/indigo/magenta glows, default Tailwind blue/cyan themes, radial-gradient hero blobs, or gradient-text buzzword headlines.
- Pulsing green status-dot eyebrow pills or rounded badge/pill clutter repeated on every card and table cell.
- Rounded card-in-card boxes everywhere instead of crisp `1px` hairlines and generous breathing room.
- Stock 3-column icon-in-a-circle feature grids with filler adjectives ("revolutionary", "seamless AI-powered", "next-generation", "unleash").
- Fake testimonial avatars, invented user counts, fabricated "As seen in" logo bars, or visible developer/QA debug boxes cluttering consumer forms (tuck local smoke-test helpers inside a collapsed `<details>`).
- Diffusion-generated blurry UI mockups instead of crisp native-fidelity HTML/SVG product stages or real screenshots.

## 3. Brand Mark & Icon Integration
- Render vector marks as clean inline SVG (`viewBox` locked to integer grid) and pre-rasterize crisp PNG favicons (`64px`, `192px`, `512px`) + `1200×630` social share image.
- Keep header chrome single-row, translucent (`backdrop-filter: blur(14px)`), height `<= 64px`, with brand mark on left, 4–6 navigation links centered, and primary CTA + theme toggle on right.

## 4. Visual Verification Gate
Before shipping, render and visually inspect BOTH desktop (`~1280px` / `728px`) and mobile (`~390px`) views in both dark and light themes:
1. Above-the-fold headline, value prop, primary CTA, and product visual fit cleanly with zero horizontal overflow.
2. Text contrast meets `>= 4.5:1` for body copy and `>= 3:1` for large headlines/UI controls.
3. Spacing rhythm stays even across all breakpoints with zero orphaned buttons or clipped tables.
