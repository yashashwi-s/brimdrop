# Free & Open-Source Android↔Mac Connectivity Tools (as of 2026-12-08)

Method note: GitHub numbers (stars, forks, contributors, releases, last push) were pulled live from the GitHub REST API via `gh` on **2026-12-08**. Contributor counts are the `anon=1` paginated total (includes anonymous committers), so treat them as approximate. Play Store numbers were scraped from the public en_US listing on 2026-12-08. App Store numbers come from the iTunes Lookup API on 2026-12-08. Reddit could not be fetched (the domain blocks the research crawler), so "community consensus" relies on Hacker News threads plus secondary articles. That is a known gap.

## Tool-by-tool profiles (objective: dense profile per tool)

### Takeaway
The free landscape splits four ways. **LocalSend** (103k★, 10M+ Play installs, on the Mac App Store) wins one-off LAN file sending. **KDE Connect plus Mac clients** (the official App Store build, or the newly stable Soduto v4) cover the "phone integration" features: notifications, SMS, clipboard, media. **scrcpy** dominates mirroring and remote input. **Syncthing-Fork** handles folder sync. Off-LAN transfer goes to Tailscale/Taildrop, croc, or magic-wormhole, all of them technical. A new iroh-based app, **DashBeam** (10.5k★, created Oct 2025, about 320k downloads of a single release), is the closest open-source analogue to Brimdrop's "works anywhere" pitch. The OS-level shift of 2026 is **Quick Share ↔ AirDrop interop**: Pixel and Galaxy phones can now send straight to a Mac's AirDrop, with no Mac app at all.

### Cited Findings

#### LocalSend (Flutter; LAN-only file/text send)
- GitHub: **102,697★**, 5,973 forks, ~263 contributors, 1,072 open issues; latest release **v1.19.0 on 2026-11-24** (prior v1.18.2 on 2026-08-21, v1.18.1 on 2026-08-12), so cadence is about one release a quarter — [GitHub localsend/localsend](https://github.com/localsend/localsend)
- v1.19.0 asset downloads within about 2 weeks: Windows .exe 370,906; **macOS .dmg 164,491**; Android arm64 APK 109,517; Linux .deb 36,996 (GitHub API asset counts, 2026-12-08). The App Store, Homebrew, and Play installs are not included — [GitHub releases](https://github.com/localsend/localsend/releases)
- Play Store: **10M+ installs, 4.6★, 17.2K reviews**, updated Nov 24, 2026 — [Google Play](https://play.google.com/store/apps/details?id=org.localsend.localsend_app)
- Mac App Store: yes. v1.19.0 (2026-11-24), 4.53★ from 800 ratings (the ID is shared with iOS as a universal listing, so ratings may be mostly iOS), minimum macOS 13.0 — [App Store](https://apps.apple.com/us/app/localsend/id1661733229)
- Also on F-Droid (v1.19.0), Homebrew cask, Winget, Flathub. The README says the GitHub build "does not have an auto-update," so it recommends stores or package managers — [LocalSend README](https://github.com/localsend/localsend)
- The README's own troubleshooting table lists "Speed too slow / Android – Known issue" linked to a Flutter SAF stream bug, and advises "Use 5 Ghz; Disable encryption on both devices" — [LocalSend README](https://github.com/localsend/localsend); [saf_stream#4](https://github.com/flutter-cavalry/saf_stream/issues/4)
- HN, April 2026 (923 points, 275 comments): complaints include discovery taking "upwards of 10 minutes" behind a firewall, failure with Tailscale enabled ("It works if I disable Tailscale"), and interrupted transfers leaving "the half written file" (no resume) — [HN 47933208](https://news.ycombinator.com/item?id=47933208)
- Secondary or SEO blogs consistently name LocalSend "the closest thing to AirDrop for Android and Mac," and blame slow transfers on 2.4 GHz Wi-Fi — [bestforandroid](https://bestforandroid.com/transfer-files-between-android-and-mac/); [riekapps](https://riekapps.com/blog/android-file-transfer-mac) (promotional sources, low weight)

#### KDE Connect (Qt/C++ desktop; Kotlin Android; Swift iOS/macOS app)
- kdeconnect-kde GitHub mirror: **4,234★**, ~271 contributors, latest tag v26.11.90 (tracks KDE Gear), pushed 2026-12-07. Development happens on KDE Invent, so mirror stars understate usage — [GitHub KDE/kdeconnect-kde](https://github.com/KDE/kdeconnect-kde)
- The desktop repo still says "there has yet to be an official release of KDE Connect for MacOS" for the Qt build — [GitHub KDE/kdeconnect-kde](https://github.com/kde/kdeconnect-kde)
- **Mac App Store: yes**, via the Swift iOS/macOS port published by KDE e.V. Current listing is v0.5.9 (2026-11-28), 4.19★ from 281 ratings (shared iOS/Mac listing), minimum OS reported as 15.0 by the lookup API — [App Store id1580245991](https://apps.apple.com/us/app/kde-connect/id1580245991); [KDE/kdeconnect-ios](https://github.com/KDE/kdeconnect-ios)
- Android: **1M+ Play installs, 4.0★, 28.6K reviews**, updated Dec 3, 2026; F-Droid v1.37.5 — [Google Play](https://play.google.com/store/apps/details?id=org.kde.kdeconnect_tp); [F-Droid](https://f-droid.org/packages/org.kde.kdeconnect_tp)
- Network model: LAN discovery via multicast/broadcast/mDNS plus TCP. HN commenters cite Wi-Fi drivers breaking mDNS, **AP client isolation**, VPNs, and Tailscale not supporting multicast as blockers. Workarounds are manual IP entry or a restart-watcher script — [HN 45557599 (Oct 2025)](https://news.ycombinator.com/item?id=45557599)
- Pain points from HN: the Android app must be manually reopened to reconnect; it shows "disconnected" even while open; one user "couldn't get a shared clipboard working between Android and Mac"; it "randomly breaks every month or so" — [HN 45557599](https://news.ycombinator.com/item?id=45557599); [HN 47933208](https://news.ycombinator.com/item?id=47933208)
- History: removed from Play in 2019 over the SMS policy; in 2023 Play Protect uninstalled the F-Droid build — [HN 19429193](https://news.ycombinator.com/item?id=19429193); [HN 37879935](https://news.ycombinator.com/item?id=37879935)

#### Soduto (native Swift KDE Connect client for macOS, revived)
- GitHub sannidhyaroy/Soduto: **283★**, ~9 contributors. **v4.0.0 released 2026-12-06, the "first stable release ever."** It requires macOS 14+ (v3.1.1 is the last build for macOS 11–13) — [Soduto v4.0.0 release](https://github.com/sannidhyaroy/Soduto/releases/tag/v4.0.0)
- v4 adds a Messages window (read/send SMS and MMS, dual-SIM), a device dashboard, two-way media control, auto-copy of OTP codes, a live transfer panel with speed and ETA, six new services (SMS, Contacts, Volume, Lock, Digitizer, experimental Webcam), and a menu-bar UI. The rewrite moved to SwiftNIO networking, KDE Connect protocol v8, and mDNS discovery, replacing OpenSSL/libssh2. It ships "an important security fix." A companion "Soduto for Android" KDE Connect fork launched in April 2026, with its first release on Dec 7 — [Soduto v4.0.0 notes](https://github.com/sannidhyaroy/Soduto/releases/tag/v4.0.0)
- Maintenance: one maintainer revived the original Giedrius Stanevičius codebase and logged 430 commits in 2026 — [Soduto v4.0.0 notes](https://github.com/sannidhyaroy/Soduto/releases/tag/v4.0.0)

#### GSConnect (context: the GNOME KDE Connect implementation; Linux only)
- **3,767★**, ~126 contributors, v74 on 2026-10-18 (v73 on 2026-09-23). There is no Mac relevance beyond proving the protocol has strong Linux desktop clients — [GitHub GSConnect](https://github.com/GSConnect/gnome-shell-extension-gsconnect)

#### NearDrop (Swift, menu bar, unofficial Quick Share client for macOS)
- **6,370★**, 249 forks, ~27 contributors; v2.2.2 on 2026-09-19 (v2.2.1 on 2026-09-15, v2.2.0 on 2025-08-07), so roughly one release a year — [GitHub grishka/NearDrop](https://github.com/grishka/NearDrop)
- **Sending is supported now** through the Finder Share menu, a menu-bar link share, or Safari share. The Android side must be made visible by scanning a QR code that NearDrop generates (v2.2.0 added a QR code to the share extension). Samsung devices support only the QR or intent path — [NearDrop README](https://github.com/grishka/NearDrop); [v2.2.0 notes](https://github.com/grishka/NearDrop/releases/tag/v2.2.0)
- Limits: Wi-Fi LAN only. No Wi-Fi Direct, because macOS lacks it and AWDL is incompatible. No Bluetooth. The Mac is visible to everyone on the network. The Mac cannot send the BLE advertisements that trigger Android auto-visibility. **Not notarized** (the developer objects to Apple's program), not on the Mac App Store, and needs a Gatekeeper bypass or `xattr` after a Homebrew install — [NearDrop README](https://github.com/grishka/NearDrop)

#### rquickshare / Packet (other unofficial Quick Share clients)
- rquickshare (Rust/Tauri, Linux plus macOS): **3,684★**, ~15 contributors, last release **v0.11.5 on 2025-02-23**, last push 2026-05-01. It is **stale (no release in about 21 months)** and has an open issue requesting AirDrop compatibility — [GitHub Martichou/rquickshare](https://github.com/Martichou/rquickshare); [issue #434](https://github.com/Martichou/rquickshare/issues/434)
- Packet (nozwock/packet) is a **Linux-only** GNOME Quick Share client: 1,194★, release 0.7.3 on 2026-10-02. It is not a Mac option — [GitHub nozwock/packet](https://github.com/nozwock/packet)
- GitHub searches for new 2025–26 Mac Quick Share ports found only 0-star repos (e.g., tarbum/quickshare-mac, "Native macOS Quick Share client," pushed 2026-10-22). No serious new contender was found — [tarbum/quickshare-mac](https://github.com/tarbum/quickshare-mac)

#### Quick Share ↔ AirDrop interoperability (proprietary, but free and built in; it changes the baseline)
- Google announced Quick Share–AirDrop interop in **Nov 2025**, starting with the Pixel 10 family. It works only in "Everyone for 10 Minutes" mode on both sides; Google wants "Contacts Only" later. It shipped as a Play-distributed Quick Share extension APK to ease OEM rollout — [MacRumors, 2026-02-11](https://www.macrumors.com/2026/02/11/airdrop-quick-share-interoperability-more-phones/)
- Samsung Galaxy S26 rollout began in March 2026. A May 2026 report says other high-end S and Z devices would get it with One UI 8.5, and that older S22–S25 support was "not fully functional yet." Budget A, M, and F lines are unconfirmed — [MacRumors 2026-03-23](https://macrumors.com/2026/03/23/samsung-galaxy-s26-airdrop-support-rollout); [SamMobile May 2026](https://www.sammobile.com/news/one-ui-8-5-your-galaxy-phone-now-supports-airdrop/); [SamMobile Mar 2026](https://www.sammobile.com/news/samsung-expands-airdrop-support-older-galaxy-phones-theres-catch/)
- An April 2026 list of supported devices exists. Pixel support reportedly extends to the Pixel 8a, 9 series, 9a, and 10a. Device lists conflict between sources — [9to5Google 2026-04-11](https://9to5google.com/2026/04/11/android-airdrop-list-of-supported-devices/)
- There is no Google Quick Share app for Mac; the path is AirDrop itself set to Everyone — [usefwd.io](https://usefwd.io/blog/quick-share-for-mac/); [altersend](https://altersend.com/quick-share-for-mac)
- HN, Nov 2025: the Pixel 10 announcement thread drew 886 points and 558 comments; "EU made Apple adopt new Wi-Fi standards…" drew 597 points — [HN 45994854](https://news.ycombinator.com/item?id=45994854); [HN 46062504](https://news.ycombinator.com/item?id=46062504)

#### PairDrop / Snapdrop (browser, WebRTC)
- PairDrop: **11,987★**, ~94 contributors, **v1.11.3 on 2026-11-26** after a 21-month gap since v1.11.2 (2025-02-24). It adds pairing, "public rooms," and "Internet transfers" over a TURN relay on top of Snapdrop — [GitHub PairDrop](https://github.com/schlagmichdoch/PairDrop)
- Snapdrop: 19,708★ but **last push 2025-02-10** and no GitHub releases, so it is effectively dormant (it was acquired by LimeWire in 2023; background knowledge, not re-verified) — [GitHub SnapDrop/snapdrop](https://github.com/SnapDrop/snapdrop)
- An HN commenter measured a browser WebRTC tool at "3-4MB/s instead of local network speed of 30MB/s," with a ceiling near 6–7 MB/s (the tool was not necessarily PairDrop) — [HN 47933208](https://news.ycombinator.com/item?id=47933208)

#### Warpinator (Linux Mint)
- **1,606★**, ~28 contributors, active (Mint build tags 2026-12-07). There is no official macOS client, so it is irrelevant for Mac users except through third-party ports (not verified) — [GitHub linuxmint/warpinator](https://github.com/linuxmint/warpinator)

#### Syncthing and the Android client situation
- Syncthing core: **91,455★**, ~398 contributors, v2.1.7 (2026-10-21), **v2.2.0-rc.1 on 2026-12-06**. It is very healthy — [GitHub syncthing/syncthing](https://github.com/syncthing/syncthing)
- The official syncthing-android was **archived**, with its last push on 2024-12-03. The maintainer said the last release would accompany the December 2024 Syncthing version, citing Google Play publishing being "between hard and impossible" and no active maintenance — [GitHub syncthing/syncthing-android](https://github.com/syncthing/syncthing-android); [Syncthing forum](https://forum.syncthing.net/t/discontinuing-syncthing-android/23002)
- Syncthing-Fork now lives at **researchxxl/syncthing-android** (catfriend1's repo redirects there): 3,537★, ~150 contributors, v2.1.7.1 on 2026-11-24 and v2.2.0.0-rc.1 on 2026-12-06. It tracks core within days. Forum posts say signing material was handed over, and Play publishing has had takedown problems (the "all files access" permission) — [GitHub researchxxl/syncthing-android](https://github.com/researchxxl/syncthing-android); [Syncthing forum thread](https://forum.syncthing.net/t/does-anyone-know-why-syncthing-fork-is-no-longer-available-on-github/25661/263)
- Play listing `com.github.catfriend1.syncthingandroid`: **500K+ installs, 4.3★, 2.33K reviews, last updated Aug 14, 2026**, which lags GitHub — [Google Play](https://play.google.com/store/apps/details?id=com.github.catfriend1.syncthingandroid)
- On the Mac, Syncthing typically runs through the core binary or the Syncthing for macOS menu-bar wrapper (background knowledge; that repo was not checked)

#### Tailscale / Taildrop
- tailscale/tailscale: **40,481★**, ~459 contributors, v1.106.4 on 2026-12-04. It releases every few days — [GitHub tailscale/tailscale](https://github.com/tailscale/tailscale)
- Android: 1M+ Play installs, 4.2★, 5.4K reviews — [Google Play](https://play.google.com/store/apps/details?id=com.tailscale.ipn)
- Taildrop is **still "alpha"** but "available for all plans," so the free tier works. It requires tailnet opt-in ("Send Files"), sends only between **your own** devices, and excludes tagged nodes. **Transfers can't resume when macOS or iOS is the receiver.** The Mac needs Sharing enabled in Login Items & Extensions — [Tailscale docs: Taildrop](https://tailscale.com/kb/1106/taildrop)
- Taildrop is internet-capable (WireGuard over NAT traversal, with DERP relay fallback), and it is the closest mainstream free answer to off-LAN Android→Mac. A third-party review reports the Android app sometimes caches previously sent files — [engineered.at](https://engineered.at/articles/taildrop-transfer-files-between-android-and-macos); [lon.tv](https://blog.lon.tv/2025/01/19/taildrop-simple-device-to-device-file-sharing-via-tailscale/)
- The Mac App Store has a Tailscale listing (v1.106.4, 2026-12-07) — iTunes lookup, [App Store](https://apps.apple.com/us/app/tailscale/id1475387142)

#### croc and magic-wormhole (code-phrase CLI, relay-based, internet-capable)
- croc: **41,121★**, ~182 contributors, **v11.6.9 on 2026-12-05** with releases roughly weekly. Only 4 open issues, so it is very actively maintained — [GitHub schollz/croc](https://github.com/schollz/croc)
- magic-wormhole: **23,143★**, ~101 contributors, pushed 2026-12-07, no GitHub releases (it ships via PyPI) — [GitHub magic-wormhole](https://github.com/magic-wormhole/magic-wormhole)
- Both are CLI-first and need a third-party Android client, which is a barrier for mainstream users (inference; Android wrapper apps were not verified in this pass).

#### Resilio Sync (free tier; proprietary, not OSS)
- Android: 500K+ installs, **3.7★**, 5.83K reviews, **last updated Oct 27, 2025**, more than a year stale — [Google Play](https://play.google.com/store/apps/details?id=com.resilio.sync)

#### scrcpy and GUIs (mirroring and remote input over ADB/USB or Wi-Fi ADB)
- scrcpy: **156,806★** (the most-starred tool in this category), 14,365 forks, ~185 contributors; **v5.0 on 2026-10-05**, v5.0.1 on 2026-10-08, v4.1 on 2026-07-12 — [GitHub Genymobile/scrcpy](https://github.com/Genymobile/scrcpy)
- QtScrcpy: 33,204★, v4.2.1 on 2026-09-19 — [GitHub barry-ran/QtScrcpy](https://github.com/barry-ran/QtScrcpy)
- Escrcpy (Electron GUI): 12,581★, ~18 contributors, v3.3.1 on 2026-10-10 — [GitHub viarotel-org/escrcpy](https://github.com/viarotel-org/escrcpy)
- AirSync (macOS-native "Android continuity": notifications, clipboard, optional mirroring through scrcpy and adb from brew, Sparkle updates): airsync-mac **915★**, v4.2.0 on 2026-11-10; airsync-android 299★, v4.2.1 on 2026-11-19. The license is "NOASSERTION," so it is **not clearly OSI open source** — [GitHub sameerasw/airsync-mac](https://github.com/sameerasw/airsync-mac); [airsync-android](https://github.com/sameerasw/airsync-android)

#### OpenMTP / Android File Transfer / MacDroid (USB/MTP)
- Google's Android File Transfer: the link was removed from android.com in **Feb 2024** (9to5Google), and Beebom dates the formal discontinuation to **May 2024**. Users report the page now points to Quick Share, which is Windows-only — [9to5Google 2024-02-16](https://9to5google.com/2024/02/16/android-file-transfer-mac-hidden/); [Beebom](https://gadgets.beebom.com/guides/android-file-transfer-guide); [Apple Community](https://discussions.apple.com/thread/256100333)
- OpenMTP (Electron): **7,863★**, ~11 contributors. **v3.3.0 on 2026-08-22 ended a two-year release gap** (previous v3.2.25 on 2024-07-04). It has 183 open issues — [GitHub ganeshrvel/openmtp](https://github.com/ganeshrvel/openmtp)
- MacDroid (Electronic Team) is a paid or freemium alternative that mounts the phone in Finder. Free-tier limits were not verified this pass (see Gaps) — [eltima](https://mac.eltima.com/android-file-transfer-not-available/)

#### Clipboard and notification sync
- ClipCascade: **2,004★**, but **~2 contributors**, v3.5.1 on 2026-11-08 with frequent releases. It supports Windows, macOS, Android, and Linux. It offers end-to-end encryption, server-based sync (self-hosted or a free "Live Community Server" that requires an account), and a P2P mode — [GitHub Sathvik-Rao/ClipCascade](https://github.com/Sathvik-Rao/ClipCascade)
- ntfy: 35,955★, ~461 contributors, v2.38.3 on 2026-11-27. It is used as a push backbone for DIY notification forwarding, not as a turnkey Android→Mac mirror — [GitHub binwiederhier/ntfy](https://github.com/binwiederhier/ntfy)
- GitHub searches for "android notification mac" and "clipboard sync android" returned mostly 0–11★ hobby repos. Outside KDE Connect, Soduto, and AirSync there is no well-adopted free notification mirror for the Mac — [GitHub search, 2026-12-08](https://github.com/search?q=notification+mirror+android+macos&type=repositories)
- The awesome-iroh list includes "biter" (clipboard sync over iroh) and "Bru" (read and send phone SMS and sync clipboard text from desktop, built on iroh). Both are small projects — [awesome-iroh](https://github.com/n0-computer/awesome-iroh)

#### iroh-based apps (direct competitors on the Brimdrop transport)
- **DashBeam** (tonyantony300/dashbeam, formerly "alt-sendme"; the old repo name redirects): **10,463★**, created **2025-10-17**, AGPL-3.0, TypeScript with a Tauri desktop app. Releases are v0.7.1 (2026-09-01, 191,516 asset downloads), v0.7.2 (2026-10-14, **320,914** downloads), and v0.7.3 (2026-12-02) — [GitHub dashbeam](https://github.com/tonyantony300/dashbeam)
  - Features: desktop, Android, CLI, and browser receiver (no install); files and folders with BLAKE3 verification; LAN "Nearby" auto-discovery plus "Pair once with a code (remote)"; trusted devices with auto-accept; resumable multi-peer transfers; "roaming" across Wi-Fi and cellular mid-transfer; TLS 1.3 end-to-end; self-hostable relays; background tray and service with start at login — [DashBeam README](https://github.com/tonyantony300/dashbeam)
  - Self-reported speeds: peak 125 MB/s (~1 Gbps); 54 GB at 123 MB/s; 328 GB at 93 MB/s; largest transfer 452 GB — [DashBeam README](https://github.com/tonyantony300/dashbeam)
  - Monetization: "DashBeam Pro is coming." Planned paid server-backed features include share by email or 6-digit code, offline delivery, expiring links, dedicated relays, and teams. Sponsors include TestMu AI and the Vercel OSS program — [DashBeam README](https://github.com/tonyantony300/dashbeam)
  - Android Play listing (com.dashbeam.android): only **1K+ installs** scraped. The desktop dominates its downloads — [Google Play](https://play.google.com/store/apps/details?id=com.dashbeam.android)
- n0's own demos: **sendme** 1,274★, v0.37.2 on 2026-12-03; **dumbpipe** 837★, v0.40.3 on 2026-12-03. Both are CLI only — [GitHub sendme](https://github.com/n0-computer/sendme); [GitHub dumbpipe](https://github.com/n0-computer/dumbpipe)
- Other iroh apps: rayfish (iroh P2P mesh VPN, 841★), iroh-ssh (344★), iroh-lan (236★), and a "Show HN: Flipflop – Iroh-powered persistent tunnels for filesharing" post (Oct 2026, 148 points). The awesome-iroh "File Sharing" section lists about 15 projects (ARK Drop, DataBeam, Dropwire, fsend, sendblob, Strada, ringdrop, etc.), mostly small — [GitHub search "iroh"](https://github.com/search?q=iroh&type=repositories); [HN 50099136](https://news.ycombinator.com/item?id=50099136); [awesome-iroh](https://github.com/n0-computer/awesome-iroh)

### Inferences
- **Feature coverage map.** File transfer in both directions is solved on the LAN by LocalSend, NearDrop, KDE Connect, and Soduto, and off the LAN by Taildrop, croc, and DashBeam. Folders are handled by LocalSend, DashBeam, Syncthing, and croc. Notifications, reply, SMS, find phone, and media control appear only in the KDE Connect family (the App Store app, Soduto v4) and AirSync. Mirroring and remote input mean scrcpy and its GUIs. **Image clipboard** is the thinnest area: no reviewed tool clearly advertises reliable Android↔Mac image clipboard. Text clipboard on Android 10+ needs a foreground or manual action in most tools (background knowledge about the Android 10 clipboard restriction; not re-cited).
- **Mac build quality ranking (inference).** Native Swift with a menu bar: NearDrop, Soduto, AirSync, and the KDE Connect App Store app. Flutter: LocalSend (App Store, polished but not native-feeling). Tauri: DashBeam, rquickshare. Electron: OpenMTP, Escrcpy. Qt: QtScrcpy and the unofficial KDE Connect Qt Mac build. Only LocalSend, KDE Connect, and Tailscale are confirmed on the Mac App Store. NearDrop is explicitly not notarized.
- DashBeam is Brimdrop's most direct OSS threat. It ships the same iroh "works anywhere" value proposition, has roughly 0.5M+ desktop downloads in a quarter, and is moving to paid "Pro" relays. Its Android presence is still weak (1K+ Play installs), and it focuses on file transfer, not phone-integration features.

### Gaps
- Reddit (r/macapps, r/Android, r/kde, r/selfhosted) could not be fetched; the domain blocks the crawler. Community-consensus claims rely on HN and secondary articles.
- Mac App Store ratings for LocalSend and KDE Connect come from universal iOS+Mac listings and could not be split by platform.
- No independent (non-self-reported) Android→Mac throughput benchmarks were found for LocalSend, NearDrop, KDE Connect, or Taildrop.
- The MacDroid free-tier limits, the AirSync paid "Plus" tier details, the Clipt status (the repo slgobinath/clipt returned 404), and the croc and wormhole Android clients were not verified this pass.
- The DashBeam macOS signing or notarization status and its framework were not verified. TypeScript plus a Tauri desktop is inferred from the repo language and the alt-sendme lineage.
- Snapdrop's LimeWire acquisition and Syncthing's macOS wrapper status come from background knowledge and were not re-verified.

## Which free tool is the de facto default for Android+Mac users in 2026, and why?

### Takeaway
For ad-hoc file sending, **LocalSend** is the de facto free default: the largest user base by far, cross-platform, no account, on the Mac App Store, and the top recommendation in HN and blog roundups. For "phone integration" (notifications, SMS, clipboard), the default is **KDE Connect**, with Soduto v4 now the most polished native Mac client. For anyone on a 2026 Pixel or Galaxy flagship, **built-in Quick Share→AirDrop** is becoming the zero-install default for Android→Mac sends.

### Cited Findings
- LocalSend has 102.7k★, 10M+ Play installs at 4.6★, and 164k macOS DMG downloads of v1.19.0 alone within two weeks, the largest footprint of any tool reviewed — [GitHub](https://github.com/localsend/localsend); [Play](https://play.google.com/store/apps/details?id=org.localsend.localsend_app)
- LocalSend repeatedly hits the HN front page: 923 points in Apr 2026, 563 in Oct 2023, 447 in Mar 2024 — [HN 47933208](https://news.ycombinator.com/item?id=47933208); [HN 37938183](https://news.ycombinator.com/item?id=37938183); [HN 39662721](https://news.ycombinator.com/item?id=39662721)
- 2026 "Android to Mac" roundups converge on LocalSend for wireless, OpenMTP for cable, and NearDrop as the Quick Share receiver — [bestforandroid](https://bestforandroid.com/transfer-files-between-android-and-mac/); [riekapps](https://riekapps.com/blog/android-file-transfer-mac); [bishare](https://bishare.app/android-file-transfer-mac) (vendor or SEO content; low weight individually, notable for consistency)
- In the KDE Connect HN thread (Oct 2025, 476 points), Mac users were steered to LocalSend, PairDrop, Blip, and Syncthing, with KDE Connect for broader integration — [HN 45557599](https://news.ycombinator.com/item?id=45557599)
- AirDrop interop now covers Pixel 8a and later, plus Galaxy S26 and Fold7 (rolling to more S and Z devices with One UI 8.5), but it is limited to "Everyone for 10 Minutes" mode. An HN commenter in Apr 2026 complained "One Android phone supports it so far" — [MacRumors](https://www.macrumors.com/2026/02/11/airdrop-quick-share-interoperability-more-phones/); [9to5Google](https://9to5google.com/2026/04/11/android-airdrop-list-of-supported-devices/); [HN 47933208](https://news.ycombinator.com/item?id=47933208)

### Inferences
- LocalSend wins because it is free, has no account, runs on every OS with identical UX, and installs from app stores. Its weaknesses (LAN-only, discovery flakiness, no resume, no background or clipboard integration) define the opening for paid or iroh tools.
- Quick Share→AirDrop is the biggest 2026 threat to any "Android→Mac file send" product on flagship phones. It needs no Mac app, but it is one-shot, LAN-proximity, Everyone-mode only, and covers no clipboard, notifications, or off-LAN use.

### Gaps
- Without Reddit access, I could not quantify recommendation frequency on r/macapps or r/Android. The claim rests on install counts, HN, and roundups.

## What specific jobs do free tools still fail at?

### Takeaway
Free tools are strong on same-LAN one-shot transfers and USB mirroring. They remain weak at: (1) **off-LAN transfers without technical setup**; (2) **reliable background connectivity on Android**; (3) **discovery on real-world networks** (AP isolation, VPNs, mDNS breakage); (4) **resume and robustness** on interrupted transfers; (5) **Mac polish and trust** (notarization, App Store presence, native UI); (6) **image clipboard and notification mirroring** on the Mac, which only niche or single-maintainer projects attempt.

### Cited Findings
- **Off-LAN:** LocalSend, NearDrop, KDE Connect, and Soduto are LAN-only. NearDrop says both devices "must be on the same network" and that public networks may block local traffic. Off-LAN options are Taildrop (alpha, own devices only, account required), croc or wormhole (CLI), PairDrop (TURN, slow WebRTC), and DashBeam — [NearDrop](https://github.com/grishka/NearDrop); [Taildrop docs](https://tailscale.com/kb/1106/taildrop); [PairDrop](https://github.com/schlagmichdoch/PairDrop); [DashBeam](https://github.com/tonyantony300/dashbeam)
- **Discovery failures:** these include AP client isolation, mDNS-breaking drivers, VPNs, and Tailscale's lack of multicast (KDE Connect). LocalSend discovery can take "upwards of 10 minutes" behind a firewall and fails with Tailscale on — [HN 45557599](https://news.ycombinator.com/item?id=45557599); [HN 47933208](https://news.ycombinator.com/item?id=47933208)
- **Background reliability:** KDE Connect users must reopen the Android app to reconnect, or it shows "disconnected" while open — [HN 45557599](https://news.ycombinator.com/item?id=45557599)
- **Resume:** LocalSend leaves half-written files after an interruption. Taildrop can't resume when a Mac is the receiver — [HN 47933208](https://news.ycombinator.com/item?id=47933208); [Taildrop docs](https://tailscale.com/kb/1106/taildrop)
- **Speed:** LocalSend's own README acknowledges an Android-side slow-transfer known issue (SAF stream) and suggests disabling encryption. Browser WebRTC tools are reported at about 3–7 MB/s versus about 30 MB/s LAN — [LocalSend README](https://github.com/localsend/localsend); [HN 47933208](https://news.ycombinator.com/item?id=47933208)
- **Mac polish and trust:** NearDrop is not notarized. KDE Connect's Qt Mac build is "not official" (the App Store build is a separate Swift port). rquickshare has not shipped since Feb 2025. OpenMTP went two years without a release. Soduto only reached "stable" on 2026-12-06 — [NearDrop](https://github.com/grishka/NearDrop); [kdeconnect-kde](https://github.com/kde/kdeconnect-kde); [rquickshare](https://github.com/Martichou/rquickshare); [OpenMTP](https://github.com/ganeshrvel/openmtp); [Soduto](https://github.com/sannidhyaroy/Soduto/releases/tag/v4.0.0)
- **Clipboard:** an HN user "couldn't get a shared clipboard working between Android and Mac," with no reply. ClipCascade (two contributors) relies on a server or community server with an account — [HN 45557599](https://news.ycombinator.com/item?id=45557599); [ClipCascade](https://github.com/Sathvik-Rao/ClipCascade)
- **Platform fragility:** syncthing-android was discontinued over Play policy burdens, and the fork's Play listing lags GitHub by months. KDE Connect has a history of Play SMS-policy removal and Play Protect uninstalls — [Syncthing forum](https://forum.syncthing.net/t/discontinuing-syncthing-android/23002); [Play listing](https://play.google.com/store/apps/details?id=com.github.catfriend1.syncthingandroid); [HN 19429193](https://news.ycombinator.com/item?id=19429193); [HN 37879935](https://news.ycombinator.com/item?id=37879935)
- **Quick Share interop limits:** Everyone-mode only, a 10-minute window, and a per-device rollout — [MacRumors](https://www.macrumors.com/2026/02/11/airdrop-quick-share-interoperability-more-phones/)

### Inferences
- No single free tool combines (a) off-LAN transfer, (b) a native, notarized Mac menu-bar app, (c) image clipboard sync, and (d) notification mirroring. Users stack LocalSend, KDE Connect or Soduto, scrcpy, and Tailscale. Consolidating that stack is the defensible gap.
- Monetizing apps in the OSS space (DashBeam Pro, AirSync's non-OSI license) suggest the market is drifting toward "free core, paid server-backed extras."

### Gaps
- No systematic data (e.g., top-reacted GitHub issues per repo) was pulled in this pass. The issue-reaction ranking for LocalSend and KDE Connect remains to be done.

## What do iroh / n0 publish about direct-connection rates, relay usage, and production deployments?

### Takeaway
n0 claims that about **95% of data** typically flows directly, with "95–99%" in some posts and a live chart example at **93.10%**. Its FAQ says hole-punching works about **9 in 10 times**. The public relays saw **200M+ endpoints created in 30 days** (June 2026), and n0 says iroh runs on "millions of devices," though another n0 page says "hundreds of thousands." Public relays are **free but rate-limited, "can change at any time,"** with paid tiers from $19/month. "No server cost" is therefore true only if most traffic goes direct and the free relay limits are acceptable, or you self-host relays.

### Cited Findings
- iroh 1.0 shipped on **2026-06-15**. The post says: "It's normal to see 95% of data transferred in a connection pass directly between devices." "The public relays we run have seen more than 200 million endpoints created, *in the last 30 days alone*." iroh is "running on millions of devices today." "Public relays are rate-limited for relayed traffic, which can change at any time." Relay support for 0.35 ends Dec 31, 2026, and for 0.9x and 1.0-rc on Sept 30, 2026. Wire-breaking relay changes will get new URLs — [iroh blog: 1.0](https://iroh.computer/blog/v1)
- The FAQ says hole-punching succeeds roughly 9 out of 10 times. The language-support post says to expect a "95–99% direct connection rate" depending on use case and region — [iroh FAQ](https://www.iroh.computer/docs/faq); [iroh language support blog](https://www.iroh.computer/blog/iroh-language-support)
- The shared-relays post (2026-09-08) shows a chart at **93.10% direct data rate**. It models 2,000 users × 10 GB at 98% direct, leaving only 400 GB relayed. A relay keeps about 100k hole-punched connections alive. Relay plans: **Community $0 (rate-limited, "variable")**; **Pro $19/month (5 MB/s, 100 GB egress, $0.09/GB over, 10k concurrent)**; **Dedicated $199 per region**. Rate-limit messages require iroh ≥1.1.0 — [iroh blog: shared relays](https://www.iroh.computer/blog/shared-relays)
- Heise (2026-06-18) relays n0's claim that "about 95 percent of data traffic can flow directly"; it names no production users — [heise](https://www.heise.de/en/news/Iroh-1-0-turns-the-internet-into-a-secure-localhost-11337046.html)
- Named deployments on n0's solutions page: **Nous Research** (gradient sharing across AWS, GCP, Azure, and self-hosted nodes) and **Paycode** (payments, highway toll booths), plus categories like media streaming, data sync, and IoT. Another n0 page says "hundreds of thousands of devices," which conflicts with "millions" in the 1.0 post — [iroh solutions](https://iroh.computer/solutions); [iroh.computer](https://www.iroh.computer/)
- Delta Chat is listed as built with iroh — [awesome-iroh](https://github.com/n0-computer/awesome-iroh)
- iroh repo: 13,247★, ~79 contributors, **v1.6.0 on 2026-12-02** (1.5.0 and 1.4.2 on 2026-11-19), so releases come every couple of weeks — [GitHub n0-computer/iroh](https://github.com/n0-computer/iroh)
- Third-party claims of "~95% vs ~70% for libp2p" have no primary source — [byteiota](https://byteiota.com/iroh-1-0-peer-to-peer-networking/) (unverified)
- Real-world iroh app throughput (DashBeam, self-reported) reaches about 1 Gbps (123–125 MB/s) on large transfers — [DashBeam README](https://github.com/tonyantony300/dashbeam)

### Inferences
- For Brimdrop's "works anywhere, no server cost" claim, the defensible wording is roughly this: direct paths for about 9 in 10 connections and about 93–95% of bytes (n0's figures). The remaining 5–10% depends on n0's free community relays, which are rate-limited and may change without notice, or on a paid or self-hosted relay. "No server cost" holds today on the free tier but is a dependency risk, not a guarantee.
- Version-pinning matters: n0 sunsets public relay support for old minor versions (e.g., 0.35 on 2026-12-31), so shipped apps must keep updating iroh or lose relay fallback.
- 200M endpoints in 30 days counts ephemeral endpoint creations, not users or devices. Don't cite it as an install base.

### Gaps
- n0 publishes no per-NAT-type breakdown, no mobile-specific (Android cellular CGNAT) direct-rate data, and no methodology for the 93–95% figure.
- No independent third-party measurement of iroh direct-connection rates was found.
- The current exact rate limits of the free Community relay are listed as "variable" and are not published numerically.
