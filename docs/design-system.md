# Brimdrop Design System & Engineering Craft Standard

Every UI surface across **macOS (`macos/Brimdrop/`)**, **Android (`android/`)**, and **Web (`landing/`)** adheres strictly to this specification.

## 1. Aesthetic Archetype: Precision Industrial / Swiss Tooling
Inspired by **Raycast, Linear, Things 3, and Tailscale** — calm, dense where helpful, tactile, fast, and unmistakably native on every platform.

### Hard Anti-AI-Slop Veto List (Zero Tolerance)
- **NO** generic purple/indigo/magenta glowing backgrounds, gradients, or Demo pills (replace purple Demo badges with warm precision amber `#D97706` / `#F59E0B` or crisp slate-cobalt!).
- **NO** default bland Inter/Roboto stacks without intentional typographic hierarchy or optical tracking.
- **NO** uniform lifeless 3-card bento grids, marketing buzzword filler ("revolutionary", "seamless AI-powered"), or decorative badges that carry no real state.
- **NO** `transition: all` in CSS or rigid linear timers — use physics springs and specific transform/opacity transitions only.
- **NO** cluttered inline text inputs visible on every single card simultaneously — use clean expandable on-demand reply drawers and crisp hover/press micro-interactions.

## 2. Brand Identity & Cohesive Palette

### Logo System: Device Bridge (Option B + M1 Cutout Bridge)
- **App Icon (`assets/brimdrop-icon-1024.png`, `assets/brimdrop-mark.svg`):** Braun / Dieter Rams industrial mark on a matte anodized-graphite squircle (`#24272E` → `#0F1115`): crisp white Android phone pill on the left, framed Mac display on the right, bridged by an International Orange (`#FF4D1A`) tactile span bar.
- **Monochrome Status / Menu-Bar Icon (`M1 Cutout Bridge`):** 1-bit `18×18pt` macOS template (`NSImage.isTemplate = true`) and Android `ic_stat_brimdrop.xml` / `ic_launcher_monochrome.xml` using negative-space knockouts around the span bar so adjacent shapes stay crisp at 1× and Retina scales.

| Token | Hex (Dark) | Hex (Light) | Role |
|---|---|---|---|
| `Canvas` | `#0B0F17` | `#F7F9FC` | Primary obsidian-slate / cool alabaster surface |
| `Surface Elevated` | `#121926` | `#FFFFFF` | Cards, popovers, drawers (use native `.regularMaterial`/`.ultraThinMaterial` on macOS) |
| `Hairline Border` | `rgba(248,250,252,0.09)` | `rgba(15,23,42,0.09)` | Crisp 1px / 0.5pt structural separation |
| `Ink Primary` | `#F8FAFC` | `#0B1220` | High-contrast primary copy & headlines |
| `Ink Secondary` | `#94A3B8` | `#475569` | Metadata, timestamps, secondary descriptions |
| `Brand Span Orange` | `#FF4D1A` | `#E53E0E` | Signature hardware bridge bar in app icons & brand mark |
| `Signal Cobalt` | `#3B82F6` | `#2563EB` | Primary interactive action, active route highlight |
| `Span Cyan` | `#06B6D4` | `#0891B2` | Peer link accent, direct QUIC path indicator, active transfer stream |
| `Status Emerald` | `#10B981` | `#059669` | Connected / SHA-256 verified / battery healthy |
| `Status Amber` | `#F59E0B` | `#D97706` | Demo Mode badge, OTP-redacted privacy shield, skipped LAN fallback |
| `Status Crimson` | `#EF4444` | `#DC2626` | Error, revoke session, Stop Ringing alert |

## 3. Motion & Tactile Craft
- **macOS (SwiftUI HIG):**
  - Standard interactive spring: `.spring(response: 0.28, dampingFraction: 0.84)`
  - Snappy button/pill feedback: `.spring(response: 0.20, dampingFraction: 0.78)`
  - Numeric telemetry (battery %, RTT ms, throughput MB/s): `.monospacedDigit()` + `.contentTransition(.numericText())`
  - Accessibility: respect `@Environment(\.accessibilityReduceMotion)` — swap springs for instant or subtle opacity crossfades when reduced motion is enabled.
- **Android (Material 3 Expressive Compose):**
  - Spatial spring: `spring(dampingRatio = Spring.DampingRatioLowBouncy, stiffness = Spring.StiffnessMediumLow)`
  - Stateful transitions: `AnimatedContent`, `AnimatedVisibility`, `animateContentSize(animationSpec = spring(...))`
  - Tactile haptics: `LocalHapticFeedback.current.performHapticFeedback(...)` on route reorder, ring toggle, and pairing confirmation.
- **Web (`landing/`):**
  - Easing curve: `cubic-bezier(0.22, 1, 0.36, 1)` on explicit `transform`, `opacity`, `border-color` only (never `transition: all`).
  - Full `@media (prefers-reduced-motion: reduce)` support.

## 4. Karpathy Engineering Guidelines (Mandatory on Every Diff)
1. **Think Before Coding:** Inspect existing code and state assumptions clearly before editing.
2. **Simplicity First:** Minimum clean code that solves the exact requirement; delete dead code and unused boilerplate.
3. **Surgical Changes:** Every touched line must trace directly to the goal; zero gratuitous churn.
4. **Goal-Driven Execution:** Every task closes with passing automated builds, tests, lint/clippy, and visual/hygiene checks.
