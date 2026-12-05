---
name: web-motion-perf-a11y
description: >-
  Use this skill when engineering static site performance, Core Web Vitals,
  refined micro-interactions, responsive layouts, and WCAG 2.2 AA accessibility.
---

# Web Motion, Performance & Accessibility Skill

Ship sub-second static websites with tactile, native-feeling motion and zero runtime bloat.

## 1. Zero-Dependency Static Performance (Core Web Vitals)
- **Zero third-party CDN render-blockers:** Inline critical SVG marks, serve local self-contained CSS/JS/images, and omit heavy JS frameworks for marketing and download pages.
- **LCP (`< 1.2s`):** Preload the primary hero mark/image, keep total HTML+CSS+JS under `100 KB` uncompressed where practical, and defer non-critical scripts (`<script src="app.js" defer>`).
- **CLS (`0.00`):** Always set explicit `width` and `height` attributes on every `<img>` and `<svg>`, reserve vertical heights for dynamic banners, and avoid late-loading webfont shifts (use calibrated system-UI stacks or `font-display: swap` with metric-matched fallbacks).
- **INP (`< 50ms`):** Use lightweight vanilla event delegation, avoid layout-thrashing reads inside scroll/input handlers, and keep interactive widgets synchronous and crisp.

## 2. Refined Tactile Motion Rules
- **NEVER use `transition: all`.** Animate only explicit composited/cheap properties (`transform`, `opacity`, `border-color`, `background-color`).
- **Calibrated deceleration curve:** Use `cubic-bezier(0.22, 1, 0.36, 1)` at `160ms–260ms` for interactive feedback (`translateY(-1px)` hover lift, `scale(0.985)` press feedback, smooth `<details>` disclosure).
- **Respect reduced motion globally:** Include `@media (prefers-reduced-motion: reduce)` disabling non-essential transitions and scroll animations.

## 3. WCAG 2.2 AA Accessibility Baseline
- Include a visible-on-focus `<a class="skip-link" href="#main">Skip to main content</a>`.
- Maintain strict semantic landmarks: `<header>`, `<nav aria-label="...">`, `<main id="main">`, `<section aria-labelledby="...">`, `<footer>`.
- Every interactive control must be a native `<button>`, `<a href>`, `<input>`, or `<details>/<summary>` with high-contrast `:focus-visible` outlines (`2px solid` + `2px` offset).
- Provide `aria-live="polite"` regions for interactive status changes (copy checksum, form submit, interactive route/demo state).
- Wrap comparison tables in horizontally scrollable containers with `tabindex="0"` and clear `<caption>` / `<th scope="col|row">` headers.

## 4. Automated Verification Gate
Run an automated Node verification script (`verify.mjs`) on every change asserting:
1. Zero external `http://`/`https://` `<script>` or `<link rel="stylesheet">` CDN dependencies.
2. Zero `transition: all` declarations in CSS.
3. Valid JS syntax (`node --check`), unique DOM `id`s, single `<h1>`, and all referenced local assets exist and are non-empty.
4. Interactive JS logic (route demos, calculators, validators, copy/export helpers) passes deterministic unit assertions.
