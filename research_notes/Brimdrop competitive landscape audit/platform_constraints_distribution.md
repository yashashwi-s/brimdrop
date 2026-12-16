# Platform Constraints, Technical Limits & Distribution Risks for an Android↔Mac Connectivity App (as of 8 Dec 2026)

Scope: file transfer, clipboard sync (incl. images), notification mirroring, find-my-phone ring, persistent background connection. Every rule below is dated; "ANNOUNCED / NOT YET ENFORCED" is flagged explicitly. Research was done on 2026-12-08 with ~22 search/fetch calls. Where a claim was not re-verified this session, it is listed under Gaps rather than stated as fact.

---

## 1. Android developer verification & sideloading (affects APK-from-website + in-app updater)

### Takeaway
Developer verification is **live but only partially enforced**: since **30 Sep 2026** it blocks unregistered apps only when installed from a short list of *participating stores* in Brazil, Indonesia, Singapore and Thailand. Website/APK sideloads are **not yet blocked anywhere**; global enforcement "for all apps on certified devices" is scheduled for **2027** (no exact date published). Registering (US$25, government ID, signing-key proof) removes the risk entirely; not registering means that from 2027 users need ADB or a 24-hour "advanced flow" to install *and update* the app — fatal for a mainstream consumer app distributed by website.

### Cited Findings
- Official timeline: **Aug 2026** — developer APIs, limited-distribution accounts and the power-user "advanced flow" launch; **30 Sep 2026** — protections begin for users installing from *participating stores* in Brazil, Indonesia, Singapore, Thailand on certified devices running Android 8 (API 26)+; **2027 and beyond** — "Verification capability will be expanded globally for all apps on certified Android devices." — [Android Developers: developer verification](https://developer.android.com/developer-verification)
- Sideloads/other stores are **not covered by the Sept 2026 phase**: "If you distribute your app through other stores, or if users sideload your app directly, these new verification requirements won't apply to your app yet… we still recommend that you plan to complete your verification before the global rollout begins in 2027." (FAQ updated 15 Jul 2026) — [Developer verification FAQ](https://developer.android.com/developer-verification/guides/faq)
- Enforcement only applies to mobile and tablet form factors for non-Play distribution (FAQ, 15 Jul 2026) — [FAQ](https://developer.android.com/developer-verification/guides/faq)
- Participating stores in the Sept 2026 phase: Google Play, HONOR App Market, OPPO App Market, Samsung Galaxy Store, Transsion Palm Store, vivo V-Appstore, Xiaomi GetApps; F-Droid and GitHub not on the list (article 1–2 Oct 2026). Note: Android Authority says "Android 7+", Google's FAQ (updated 10 Nov 2026) says Android 8 (API 26)+ — Google's figure is authoritative. — [Android Authority, 1 Oct 2026](https://www.androidauthority.com/how-to-bypass-android-developer-verification-sideloading-rules-3718002/); [FAQ](https://developer.android.com/developer-verification/guides/faq)
- Enforcement is delivered via Google Play services to all certified devices on Android 8+ (FAQ, 10 Nov 2026) — i.e., not tied to an OS update; can arrive on old phones. — [FAQ](https://developer.android.com/developer-verification/guides/faq)
- **Fees/accounts:** Full Distribution account in Android Developer Console costs **US$25** (FAQ 25 Mar 2026); Play Console developers manage verification inside Play Console; Play App Signing apps are auto-registered ("Google Play automatically registers 99% of apps"). Organizations need a D-U-N-S number (up to 28 days). — [FAQ](https://developer.android.com/developer-verification/guides/faq); [Developer verification](https://developer.android.com/developer-verification)
- **Limited distribution (hobbyist/student) accounts:** free, no government ID, share with **up to 50 specific devices** (FAQ 30 Nov 2026); can be upgraded to full, not downgraded. — [FAQ](https://developer.android.com/developer-verification/guides/faq)
- **Open-source registry** path for registering open-source apps was added (2026). — [Developer verification](https://developer.android.com/developer-verification)
- **Signing keys:** lost key = cannot register the package; multiple signing keys per package supported; if a package name is already used by others, the key may not be eligible and "you should consider using a different package name." Android Studio Panda 4+ shows registration status when building signed APK/AAB. — [FAQ](https://developer.android.com/developer-verification/guides/faq)
- **ADB exception:** "you are free to install apps without verification with ADB" (FAQ 3 Sep 2025); ADB installs not subject to the 24-h wait. No ADB command to bypass the 24-h wait "at this point." — [FAQ](https://developer.android.com/developer-verification/guides/faq)
- **Advanced flow (power users):** enable Developer Options → confirm not being coached → restart & re-authenticate → **one-time 24-hour wait** → biometric/PIN confirm → allow for **7 days or indefinitely**; still shows "unverified developer" warning with "Install anyway." Dev Options can be turned off afterwards. — [FAQ](https://developer.android.com/developer-verification/guides/faq); rollout began gradually Aug 2026 — [9to5Google, 18 Aug 2026](https://9to5google.com/2026/08/18/google-gradually-rolling-out-androids-advanced-sideloading-ahead-of-developer-verification/)
- **Updates are also gated:** "Unregistered apps can only be installed or updated when the advanced flow is enabled or by using ADB so if the advanced flow is disabled updates to unregistered apps will fail." Apps installed before enforcement keep running but updates need a bypass. — [FAQ](https://developer.android.com/developer-verification/guides/faq); [Android Authority](https://www.androidauthority.com/how-to-bypass-android-developer-verification-sideloading-rules-3718002/)
- Shizuku (on-device wireless debugging) can install/update unverified apps without the 24-h wait; custom ROMs (LineageOS, GrapheneOS) won't ship the verifier. — [Android Authority, 1 Oct 2026](https://www.androidauthority.com/how-to-bypass-android-developer-verification-sideloading-rules-3718002/)
- Verification checks do not run on devices physically in comprehensively sanctioned countries (FAQ 30 Sep 2026). — [FAQ](https://developer.android.com/developer-verification/guides/faq)

### Inferences
- For a website-distributed APK with an in-app updater (REQUEST_INSTALL_PACKAGES): **today (Dec 2026) nothing changes** outside the 4 countries' participating stores. In 2027, an *unregistered* app's in-app updater will fail for normal users. **Action: register the package name and signing key now** (US$25 full account, or free via Play Console). Once registered, website + in-app updater keeps working with no user friction — verification is about identity, not distribution channel.
- The 50-device limited account is useless for a product; it is only for beta testers.
- Registration requires the *existing* release signing key; if the app's current APK key is lost/rotated, users must reinstall under a new key.
- Competitors: LocalSend, KDE Connect are on F-Droid (open-source registry path available); Google's own Quick Share is preinstalled — no exposure.

### Gaps
- No exact 2027 global enforcement date or country sequence was published as of Dec 2026.
- Whether the 2027 phase will block sideloads from browsers/file managers in the same way as from stores is implied ("all apps") but the mechanics for non-store installers weren't detailed.
- Exact final fee for non-US payment methods not found.

---

## 2. Google Play policies relevant to this category

### Takeaway
Play is viable but constraining: no self-updating (REQUEST_INSTALL_PACKAGES for self-update banned), every foreground-service type must be declared and justified, NotificationListener use is allowed but scrutinised, and new *personal* accounts must run a 12-tester/14-day closed test before production. The cleanest FGS type for a persistent phone↔Mac link is **connectedDevice** (no time limit); **dataSync** is capped at 6h/24h on Android 15+ and must not be used for an always-on link.

### Cited Findings
- **FGS types:** Since Android 14 (API 34) every foreground service must declare a type and the matching `FOREGROUND_SERVICE_*` permission. — [FGS types](https://developer.android.com/develop/background-work/services/fgs/service-types)
- **connectedDevice:** "Interactions with external devices that require a Bluetooth, NFC, IR, USB, or network connection." Prerequisite: declare one of CHANGE_NETWORK_STATE / CHANGE_WIFI_STATE / CHANGE_WIFI_MULTICAST_STATE / NFC / TRANSMIT_IR, or hold a BT/UWB runtime permission. Google suggests Companion Device Manager + presence API as the alternative for continuous transfer. No timeout listed. — [FGS types](https://developer.android.com/develop/background-work/services/fgs/service-types)
- **dataSync:** for uploads/downloads/backup/transfer; apps targeting Android 15+ get **6 hours per 24h** (shared with mediaProcessing), then `Service.onTimeout()`; cannot restart until the user foregrounds the app; cannot be started from BOOT_COMPLETED on Android 15+ targets. — [FGS timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout); [FGS types](https://developer.android.com/develop/background-work/services/fgs/service-types)
- **remoteMessaging:** "Transfer text messages from one device to another. Assists with continuity of a user's messaging tasks when they switch devices." No runtime prerequisite. — [FGS types](https://developer.android.com/develop/background-work/services/fgs/service-types)
- **specialUse:** catch-all; must include a `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` explanation that Play reviewers read. — [FGS types](https://developer.android.com/develop/background-work/services/fgs/service-types)
- **shortService:** ~3 minutes, good for a single quick send. — [FGS types](https://developer.android.com/develop/background-work/services/fgs/service-types)
- **Play declaration:** apps targeting Android 14+ must declare FGS types on Policy > App content; "All foreground service types are subject to review." April 2026 policy update removed geofencing as an approved FGS use case, effective 26 Aug 2026. — [Play Console help 13392821 (linked from FGS docs)](https://support.google.com/googleplay/android-developer/answer/13392821); [Play policy preview 16965181](https://support.google.com/googleplay/android-developer/answer/16965181)
- **Android 16:** background jobs started while a foreground service is running now count against JobScheduler/WorkManager runtime quotas (previously unlimited while an FGS ran). — [Android 16 behavior changes](https://developer.android.com/about/versions/16/behavior-changes-all)
- **REQUEST_INSTALL_PACKAGES:** high-risk permission requiring a Permissions Declaration Form; may **not** be used "to perform self updates, modifications, or the bundling of other APKs in the asset file unless for device management purposes"; apps that don't comply may be removed. — [Play help 12085295](https://support.google.com/googleplay/android-developer/answer/12085295); [Policy preview 13986130](https://support.google.com/googleplay/android-developer/answer/13986130)
- **QUERY_ALL_PACKAGES** is also a restricted permission requiring declaration. — [Play help 10158779](https://support.google.com/googleplay/android-developer/answer/10158779)
- **Closed testing:** personal developer accounts created after 13 Nov 2023 must run a closed test with **≥12 testers opted in continuously for ≥14 days** before applying for production (reduced from 20). Organisation accounts are exempt (need D-U-N-S). — [Play help 14151465](https://support.google.com/googleplay/android-developer/answer/14151465); [Android Authority](https://www.androidauthority.com/google-play-app-testing-requirement-3510580)

### Inferences
- **Play build must strip the in-app APK updater** (build flavor: `play` without REQUEST_INSTALL_PACKAGES; `web` with it). Shipping the updater in the Play build = policy violation and removal risk.
- **Use connectedDevice** for the persistent Mac link (justification: maintains network connection to user's paired computer). Use `remoteMessaging` only if mirroring SMS/notifications is the core. Use dataSync/shortService only per-transfer. A permanent dataSync service will be killed after 6h on Android 15+ targets.
- NotificationListenerService itself is not a Play "restricted permission" with a declaration form (users grant it in Settings), but it falls under User Data / prominent-disclosure policy; Data Safety form must disclose notification content, clipboard and files handled (even if only transmitted device-to-device; on-device/E2E transfer may qualify for "not collected" if never sent to developer servers).

### Gaps
- I did not fetch Play's current NotificationListener-specific policy text or Data Safety guidance for E2E peer-to-peer transfers; Play's "Permissions and APIs that Access Sensitive Information" page should be checked directly.
- No official Play guidance specific to "connectedDevice for a PC companion app" was found; review outcomes are case-by-case.
- Background location: not needed if the app avoids Wi-Fi SSID reads; not verified this session.

---

## 3. Android clipboard restrictions (text + images)

### Takeaway
Since **Android 10 (2019)** only the default IME and the focused app can read the clipboard, so **automatic phone→Mac clipboard sync is impossible for a normal app**. Mac→phone (writing) is unrestricted. Every competitor uses a workaround with friction: share-sheet/"send clipboard" button, quick-settings tile, ADB-granted READ_LOGS + invisible overlay (KDE Connect, Join), Shizuku, or being the keyboard (Gboard/SwiftKey). Paste toasts exist since Android 12 and clipboard auto-clears since Android 13.

### Cited Findings
- Android 10 (API 29)+ blocks background processes from reading clipboard data; Android 12 (API 31)+ shows a toast each time an app reads clipboard data; Android 13 (API 33) auto-clears clipboard after a period; `ClipDescription.EXTRA_IS_SENSITIVE` should flag sensitive clips. — [Secure Clipboard Handling](https://developer.android.com/privacy-and-security/risks/secure-clipboard-handling)
- KDE's bug tracker: "only the configured default input method editor and the currently focused app can access the clipboard." — [KDE Bug 428167](https://bugs.kde.org/show_bug.cgi?id=428167)
- **KDE Connect workaround:** grant `READ_LOGS` via `adb shell pm grant` and `SYSTEM_ALERT_WINDOW` via appops; the app watches logcat for its own "denied clipboard" line, pops an invisible foreground window, reads clipboard, closes. The "Send clipboard" button is the non-root fallback. — [KDE Userbase](https://userbase.kde.org/KDEConnect); [KDE mailing list, Nov 2023](https://mail.kde.org/pipermail/kdeconnect/2023-November/007744.html)
- A July 2026 KDE forum thread suggests non-root users use a Shizuku variant ("kdeconnect-android-shizuku"). — [KDE Discuss](https://discuss.kde.org/t/kde-connect-clipboard-sync/6422)
- Join (joaoapps) documents the same Android 10 READ_LOGS ADB approach. — [Join: Read Clipboard Permissions on Android 10](https://joaoapps.com/AutoApps/Help/Info/com.joaomgcd.join/android_10_read_logs.html)

### Inferences
- **Defensible:** Mac→Android clipboard push (text and images via ClipData with a FileProvider `content://` URI) and Android→Mac on explicit user action (share sheet "Copy to Mac", QS tile that briefly opens a transparent activity to gain focus, notification action). **Impossible without power-user setup:** silent automatic Android→Mac clipboard sync. Any marketing claim of "automatic two-way clipboard" on stock Android 10+ is misleading unless it discloses ADB/Shizuku.
- The READ_LOGS trick requires ADB per install and would be scrutinised on Play; Accessibility-service-based clipboard reading is a Play policy risk (Accessibility API policy restricts non-accessibility uses) — not verified this session, see Gaps.
- Image clipboard: reading another app's image clip also requires URI permission grants; writing an image clip requires exposing it through a FileProvider with read grant.

### Gaps
- Did not verify whether the READ_LOGS trick still works on Android 15/16/17 builds (2024 gist comments questioned it).
- Play's Accessibility API policy text (and whether any competitor was removed for clipboard-via-accessibility) not fetched.
- Pushbullet/SwiftKey specific mechanics not verified this session (SwiftKey/Gboard work because they are the IME — per the KDE rule above).

---

## 4. Android background survival (OEM killers, Doze, buckets)

### Takeaway
A persistent connection survives reliably only with a visible foreground service + user exemption from battery optimisation, and even then Huawei, Xiaomi, OnePlus and Samsung (all rated 5/5 "worst" on dontkillmyapp) kill apps. Onboarding must walk users through OEM-specific settings.

### Cited Findings
- dontkillmyapp ranking (score /5, worse = higher): Huawei 5, Xiaomi 5 (Android One excepted), OnePlus 5, Samsung 5 ("especially after Android P"), Meizu 4, Asus 4, Oppo 4, Vivo 3, realme 3, Motorola 3, Sony 2, Pixel/AOSP/Nokia 0. Honor not listed. — [dontkillmyapp.com](https://dontkillmyapp.com/)
- Android 15: dataSync FGS 6h/24h limit and no dataSync/mediaPlayback/etc. FGS from BOOT_COMPLETED for Android 15 targets. — [FGS timeouts](https://developer.android.com/develop/background-work/services/fgs/timeout); [FGS types](https://developer.android.com/develop/background-work/services/fgs/service-types)
- Android 16: jobs started from an FGS now subject to standby-bucket runtime quotas. — [Android 16 behavior changes](https://developer.android.com/about/versions/16/behavior-changes-all)
- Google recommends Companion Device Manager presence API "to help your app stay running while the companion device is in range" as an alternative to connectedDevice FGS. — [FGS types](https://developer.android.com/develop/background-work/services/fgs/service-types)

### Inferences
- Best practice stack: connectedDevice FGS with low-importance notification; request `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (Play-restricted use case; acceptable for companion/sync apps but justify); OEM deep-links (MIUI autostart, Samsung "Never sleeping apps", OnePlus/Oppo "Allow background activity"); reconnect logic driven by network callbacks; FCM high-priority push for "find my phone" ring when the socket is dead (requires a server — conflicts with "no cloud" positioning).
- Find-my-phone ring when the app has been killed is **not reliable without FCM** on Xiaomi/Huawei-class devices; with FCM it is reliable on Play-services devices (not on Huawei without GMS).

### Gaps
- Specific Android 16/17 standby-bucket or "app hibernation" changes beyond job quotas were not found this session.
- CDM `startObservingDevicePresence` works for BLE/associated devices; whether it can be used for a Mac over Wi-Fi (no BLE advertising from the Mac app) was not verified.

---

## 5. Android 15/16/17 changes hitting this category

### Takeaway
Two big ones: **(a) Android 15 hides OTP/sensitive notification content from third-party NotificationListeners** (KDE Connect users see "Sensitive notification content hidden"), and **(b) Android 17 (API 37) local network permission** — apps targeting SDK 37 lose LAN access by default and must request `ACCESS_LOCAL_NETWORK` (NEARBY_DEVICES group) or use the NSD picker.

### Cited Findings
- **Local network protection:** "Starting in Android 17 (API level 37), local network protections are enforced for apps targeting Android 17 or higher." Covers outgoing and **incoming** TCP, UDP unicast/multicast/broadcast, mDNS/SSDP, NsdManager, `.local` resolution, all libraries (OkHttp, Cronet). Apps targeting <37 keep implicit access via INTERNET (temporary). Permission is `ACCESS_LOCAL_NETWORK` in the NEARBY_DEVICES group; if user already granted Bluetooth/nearby permissions, no re-prompt. Blocked TCP times out; UDP returns EPERM. NSD picker (`DiscoveryRequest.FLAG_SHOW_PICKER`) avoids the permission. Android 16 had an opt-in (`RESTRICT_LOCAL_NETWORK` + NEARBY_WIFI_DEVICES), now deprecated. — [Local network permission](https://developer.android.com/privacy-and-security/local-network-permission)
- **OTP redaction (Android 15):** notifications with one-time codes are withheld from listeners lacking `RECEIVE_SENSITIVE_NOTIFICATIONS`, which is granted only to system-signed apps or certain roles; KDE Connect users reported "Sensitive notification content hidden" after Android 15. — [KDE Bug 495146](https://bugs.kde.org/show_bug.cgi?id=495146); [KDE Bug 497676](https://bugs.kde.org/show_bug.cgi?id=497676); [Android Authority](https://androidauthority.com/android-15-two-factor-authentication-codes-3492585)
- Secondary sources say companion roles (COMPANION_DEVICE_WATCH/GLASSES) and the default launcher qualify; Microsoft Phone Link reportedly restored sensitive notifications. Not confirmed in official docs. — [juejin.cn](https://juejin.cn/post/7428157656257478682); [Yahoo Tech](https://tech.yahoo.com/articles/microsoft-phone-restores-sensitive-notification-191847825.html)

### Inferences
- **OTP mirroring to Mac is effectively impossible** for a third-party app on Android 15+ (stock/Pixel with Android System Intelligence); only OEM-blessed apps (Phone Link via Samsung/HONOR partnership) get it. Don't advertise "copy 2FA codes on your Mac" from notifications. SMS-based OTP via READ_SMS is blocked by Play's SMS policy for non-default-SMS apps (not verified this session).
- Targeting SDK 37 is required on Play around Aug 2027 (pattern: new target within ~1 year); after that the app must request ACCESS_LOCAL_NETWORK. The QR/manual-IP pairing path will also need it (it's not via the NSD picker). Plan the prompt and rationale UI now.

### Gaps
- Android 16 "notification cooldown" and "intrusion detection" were not researched this session — no source found linking them to listener apps.
- Official Play target-SDK deadline for API 37 not fetched.

---

## 6. macOS: sandbox, privacy prompts, App Store rules, notarization

### Takeaway
A Mac App Store build is feasible (sandbox + network client/server entitlements), but **2.4.5(vii) bans non-App-Store update mechanisms** (no Sparkle in MAS build) and **2.4.5(iii)** forbids auto-launch-at-login without consent. Local Network privacy (macOS 15+) gates Bonjour/outgoing LAN connections; **macOS 27.2** adds user management of the list. Pasteboard privacy alerts for programmatic reads were introduced in macOS 15.4 preview / macOS 26 but default enforcement is uncertain. US storefront now allows external purchase links/buttons.

### Cited Findings
- **2.4.5 (Mac App Store):** (i) must be sandboxed; (ii) Xcode packaging, no third-party installers; (iii) no auto-launch/login items or lingering processes "without consent"; (iv) may not download/install additional code; (vi) no license screens/license keys/own copy protection; (vii) "must use the Mac App Store to distribute updates; other update mechanisms are not allowed." — [App Review Guidelines](https://developer.apple.com/app-store/review/guidelines/) (fetched 8 Dec 2026; page shows no last-updated date)
- **2.1:** provide full access, demo account or "fully-featured demo mode, plus any other hardware or resources that might be needed to review your app." Demo mode in lieu of account requires prior approval. — [App Review Guidelines](https://developer.apple.com/app-store/review/guidelines/)
- **3.1.1:** unlocking features/full version must use IAP; "Apps may not use their own mechanisms to unlock content or functionality, such as license keys…". **3.1.1(a)/3.1.3:** in the **United States storefront**, buttons, external links and other calls to action to other purchasing methods are allowed without entitlement; prohibited in all other storefronts (except via entitlements). — [App Review Guidelines](https://developer.apple.com/app-store/review/guidelines/); context of May 2025 court-driven update — [MacRumors, 1 May 2025](https://www.macrumors.com/2025/05/01/apple-updates-u-s-app-review-guidelines-epic/)
- **3.1.4:** hardware-dependent features may unlock without IAP only in limited circumstances. **2.3.10:** don't include "names, icons, or imagery of other mobile platforms" in app/metadata unless there's specific approved interactive functionality. **5.2.1/5.2.4/5.2.5:** no third-party trademarks without permission; don't imply Apple endorsement; don't look confusingly similar to an Apple product. — [App Review Guidelines](https://developer.apple.com/app-store/review/guidelines/)
- **Local Network privacy (macOS 15 Sequoia, 2024):** all Bonjour operations (register, browse, resolve) require local network access; list service types in `NSBonjourServices`; users manage in Privacy & Security > Local Network. — [TN3179](https://developer.apple.com/documentation/technotes/tn3179-understanding-local-network-privacy)
- It's a Network-Extension packet filter, per-user; **listening for incoming TCP and receiving incoming UDP unicast need no privilege**; exemptions include launchd daemons, Terminal tools, system Bonjour services. Ad-hoc-signed code may not be tracked reliably. **macOS 27.2** (late Oct/Nov 2026) lets users add/remove apps from the Local Network list (previously no way to reset). — [Eclectic Light, 22 Oct 2026](https://eclecticlight.co/2026/10/22/local-network-privacy-is-getting-better/)
- Known bug: local network access blocked after restart even though shown as enabled. — [Apple Dev Forums 769037](https://developer.apple.com/forums/thread/769037)
- **Pasteboard privacy:** Apple previewed in macOS 15.4 an alert when an app "programmatically reads the general pasteboard" not triggered by user paste UI; new `detect` APIs inspect types without reading; `NSPasteboard.accessBehavior` (always/never/ask). — [MacRumors, 12 May 2025](https://www.macrumors.com/2025/05/12/apple-mac-apps-clipboard-change/); [Apple docs: accessBehavior.default](https://developer.apple.com/documentation/appkit/nspasteboard/accessbehavior-swift.enum/default.md). Conflicting reports on whether it is on by default in macOS 26 (one Sept 2025 report says it required a `defaults` toggle; a "Paste from Other Apps" privacy pane exists). — [Michael Tsai](https://mjtsai.com/blog/2025/05/12/pasteboard-privacy-preview-in-macos-15-4); [9to5Mac](https://9to5mac.com/2025/05/12/macos-16-clipboard-privacy-protection/)

### Inferences
- **Mac clipboard watcher** (polling `changeCount` then reading) is the core of Mac→Android clipboard sync; if/when the pasteboard alert is on by default, every read triggers a "Paste from Other Apps" prompt until the user picks "Always allow." Use `changeCount` + `detect` APIs to avoid reading until needed and build onboarding for the permission. Test on the current macOS 27 release.
- MAS vs direct: direct (Developer ID + notarization + Sparkle) keeps freedom on updates, login items, licence keys and pricing; MAS build must remove Sparkle and license keys, use IAP for unlock. US storefront can now also link out to web checkout.
- App Review needs a way to test without an Android phone — provide a demo mode/video and note in review notes (2.1). Using Android imagery in Mac App Store screenshots risks 2.3.10 unless clearly tied to functionality.
- Mirrored notifications on Mac: UNUserNotificationCenter requires user authorization; fine in sandbox.

### Gaps
- Did not fetch Apple's notarization docs; notarization (Developer ID, hardened runtime) is a standard requirement for Gatekeeper on direct downloads — not re-verified this session.
- Final default state of pasteboard privacy in macOS 26/27 release builds not confirmed by Apple documentation.
- Exact date of the most recent (2026) App Review Guidelines revision unconfirmed — secondary aggregators cite 9 Jun 2026 and 16 Oct 2026. — [ConductAtlas](https://conductatlas.com/change/2026-06-09-apple-apple-app-store-review-guidelines-2759/)

---

## 7. Networking: client isolation, CGNAT, hole punching, QUIC, mDNS

### Takeaway
LAN discovery fails on AP-isolated networks (campus/hotel/office) and mDNS doesn't cross subnets; internet P2P with hole punching succeeds roughly 70–90% of the time, so a **relay fallback is mandatory** for "works anywhere" claims.

### Cited Findings
- iroh docs: "roughly 9 out of 10 network configurations allow a direct connection." — [iroh docs: hole punching](https://docs.iroh.computer/concepts/holepunching)
- Secondary write-up of iroh 1.0: ~90% direct hole-punch success, ~95% of data volume over direct connections (also mentions ~70% elsewhere — inconsistent). — [Pinggy blog](https://pinggy.io/blog/iroh_1_0_dial_keys_not_ips/)
- Independent large-scale measurement of libp2p DCUtR hole punching: **70% ± 7.1%** success. — [arXiv 2510.27500](https://arxiv.org/html/2510.27500v1); earlier ~72% over ~13,300 attempts — [ProbeLab](https://probelab.io/talks/libp2p-nat-hole-punching-success-rate/)
- iroh users report success depends heavily on UPnP or public IPv6 availability. — [iroh GitHub #2317](https://github.com/n0-computer/iroh/issues/2317)
- NearDrop (Quick Share for macOS) works over Wi-Fi LAN only; Android's auto-visibility relies on BLE advertisements that macOS apps can't send. — [NearDrop GitHub](https://www.github.com/grishka/NearDrop)

### Inferences
- Expect ~10–30% of off-LAN sessions to need a relay; same-LAN sessions on AP-isolated Wi-Fi also need relay or phone hotspot/Wi-Fi Direct. LocalSend (LAN-only) and KDE Connect (LAN-only) simply fail on isolated networks; Tailscale and iroh fall back to DERP/relay servers.
- QUIC/UDP blocked networks require a TCP/HTTPS (443) relay fallback.

### Gaps
- Tailscale's published direct-vs-DERP percentages were not retrieved this session.
- No quantitative source found for prevalence of AP isolation or QUIC blocking.

---

## 8. Legal / brand: "AirDrop", "Quick Share", protocol interop

### Takeaway
Avoid "AirDrop" and "Quick Share" in the app name/icon; descriptive comparative use with a non-affiliation disclaimer is the industry norm. Reverse-engineered Quick Share interop (NearDrop) has existed since 2023 and Google itself shipped independent AirDrop interop in Nov 2025, but App Store 5.2.1 gives Apple reviewers latitude to reject trademark use.

### Cited Findings
- App Review 5.2.1: don't use trademarks without permission or "misleading, false, or copycat representations, names"; 5.2.4: don't imply Apple endorsement; 5.2.5: don't look confusingly similar to Apple products. — [App Review Guidelines](https://developer.apple.com/app-store/review/guidelines/)
- NearDrop is an unofficial partial implementation of Google's Nearby Share/Quick Share on macOS; its name blends "Nearby Share" and "AirDrop"; it remains on GitHub. — [NearDrop README](https://raw.githubusercontent.com/grishka/NearDrop/master/README.md); [Android Central](https://androidcentral.com/apps-software/nearby-share-macos-unofficial)
- QuickDrop (Mac App Store, "Share from Android") is listed with a disclaimer "not affiliated with Google, LLC or Samsung Electronics" — evidence Apple approves Quick Share-compatible apps with disclaimers. — [App Store: QuickDrop](https://apps.apple.com/us/app/quickdrop-share-from-android/id6740147178?uo=4)
- Google added AirDrop interoperability to Quick Share (Nov 2025), developed "independently, without relying on any Apple APIs or cooperation." — [AlternativeTo, Nov 2025](https://alternativeto.net/news/2025/11/android-users-can-finally-share-files-with-iphone-through-airdrop-interoperability)

### Inferences
- "AirDrop for Android and Mac" in marketing copy is a trademark risk (Apple is aggressive with "AirDrop", "Mac" in names); "an AirDrop alternative" in comparative copy is common but still a judgment call — consult counsel. Never use "AirDrop"/"Quick Share" in the product name, bundle name or icon.
- Google's own Quick Share↔AirDrop interop (Pixel, Nov 2025) is a direct competitive threat to the "Android↔Apple file transfer" value proposition for Pixel users with Macs.

### Gaps
- Apple's trademark usage guidelines page (apple.com/legal/intellectual-property/guidelinesfor3rdparties) was not fetched.
- No source found on Google's position re: third-party Quick Share protocol implementations or any takedown attempts; legality of interoperability reverse engineering (DMCA §1201(f) in US, EU Software Directive Art. 6) not researched this session.
