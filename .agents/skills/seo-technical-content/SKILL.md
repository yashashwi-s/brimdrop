---
name: seo-technical-content
description: >-
  Use this skill when implementing technical SEO, metadata, sitemaps, robots.txt,
  JSON-LD structured data graphs, and search-intent content architecture for any website.
---

# Technical & Content SEO Skill

Build websites that index cleanly, earn rich SERP enhancements, and rank for high-intent product, comparison, and setup queries.

## 1. Document Head & Metadata Checklist (Every Page)
Every public HTML page must define:
- Unique `<title>` (`50–60 chars`, front-loading product name + primary search intent: `Product for Mac | Core Job`).
- Unique `<meta name="description">` (`140–160 chars`, concrete value prop + download/store options).
- `<link rel="canonical" href="https://<domain><clean-path>">` (exact self-referencing canonical).
- `<meta name="robots" content="index, follow">` and `<meta name="googlebot" content="index, follow, max-video-preview:-1, max-image-preview:large, max-snippet:-1">`.
- Complete Open Graph (`og:type`, `og:site_name`, `og:locale`, `og:url`, `og:title`, `og:description`, `og:image`, `og:image:width`, `og:image:height`, `og:image:alt`) and Twitter Card (`twitter:card=summary_large_image`, `twitter:title`, `twitter:description`, `twitter:image`, `twitter:image:alt`).
- Optional `<meta name="apple-itunes-app" content="app-id=<APPLE_ID>">` once an App Store ID is live, plus `<link rel="manifest" href="/site.webmanifest">`.

## 2. Clean URL & Crawlability Architecture
- Use short, semantic, lowercase paths (`/`, `/android/`, `/compare/`, `/docs/`) with clean internal anchor links (`#features`, `#benchmarks`, `#compare`, `#install`, `#faq`).
- Ship `robots.txt` at site root allowing all search engines and declaring `Sitemap: https://<domain>/sitemap.xml`.
- Ship `sitemap.xml` listing every indexable URL with `<lastmod>`, `<changefreq>`, `<priority>`, and `<image:image><image:loc>...</image:loc></image:image>` entries for primary brand/product visuals.

## 3. Connected JSON-LD `@graph` Structured Data
Prefer a single unified `<script type="application/ld+json">` `@graph` per page linking entities via `@id`:
- **Homepage `@graph`:**
  - `WebSite` (`@id: .../#website`, `name`, `url`, `publisher`)
  - `Organization` or `Person` (`@id: .../#publisher`, `name`, `url`, `sameAs`)
  - `WebPage` (`@id: .../#page`, `isPartOf`, `mainEntity`, `dateModified`)
  - `SoftwareApplication` (`@id: .../#software`, `name`, `applicationCategory`, `operatingSystem`, `softwareVersion`, `downloadUrl`, `installUrl`, `offers` with exact pricing/currency, `featureList`, `screenshot`/`image`)
  - `FAQPage` (`mainEntity`: exact array of `Question` + `acceptedAnswer` matching visible on-page FAQs 1:1!)
- **Download / Install Guide Subpage `@graph`:**
  - `WebPage` + `BreadcrumbList` (`Home -> Download`) + `SoftwareApplication` (companion platform) + `HowTo` (`name`, `description`, `totalTime`, `step[]` with exact `HowToStep` instructions).

## 4. Search-Intent Content & Internal Linking
- Map one clear primary keyword cluster to `<h1>`, supporting intent clusters to `<h2>` sections (e.g., *Best X for Mac*, *X vs Competitor A/B/C*, *How to install X*, *X Privacy & Security*), and natural question phrasing to FAQ `<summary>` items.
- Cross-link homepage and subpages with descriptive anchor text (never bare "click here").

## 5. Technical SEO Verification Gate
Validate automatically in `verify.mjs`:
1. Every HTML page has exactly 1 `<h1>`, valid canonical URL, `<meta name="description">`, OG/Twitter tags, and parseable JSON-LD (`JSON.parse` succeeds with expected `@type` nodes).
2. Every visible FAQ question matches a `Question` in the `FAQPage` JSON-LD block.
3. `robots.txt` references `sitemap.xml`, and `sitemap.xml` is valid XML listing every HTML page.
