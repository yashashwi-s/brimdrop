# First-party (OS vendor and phone OEM) phone↔computer integrations: what Android + Mac users can and cannot get (as of 8 Dec 2026)

Research date: 2026-12-08. About 23 search/fetch calls. Every claim is dated where the source gives a date. Items marked **[UNVERIFIED CURRENT]** may have changed since the source was written. Several 2026 sources are secondary recaps or SEO guides; where the only source is weak, I say so.

---

## 1. Google: Quick Share, AirDrop interop, cross-device services, Android PC, any Mac app?

### Takeaway
Google has **no native macOS app** for Quick Share, Messages, Photos or Phone Hub-style integration. Its only official path to a Mac is the **Quick Share ↔ AirDrop interop**. It launched on 20 Nov 2025 for Pixel 10 and expanded on 2 Jun 2026 to about 30 flagship models from Samsung, OnePlus, OPPO, vivo, Xiaomi and Honor. It moves files only: no notifications, SMS, calls, clipboard or mirroring. It also requires the Apple device to be set to "Everyone for 10 minutes". Google's desktop effort is going into its own Android-based PCs (Aluminium OS / "Googlebook"), not the Mac.

### Cited Findings
**Quick Share ↔ AirDrop interop**
- Announced 20 Nov 2025: Quick Share works with AirDrop, starting with the Pixel 10 family. Coverage says it works with iPad and macOS as well as iPhone. — [9to5Google](https://9to5google.com/2025/11/20/android-quick-share-airdrop-pixel-10/); [TechCrunch](https://techcrunch.com/2025/11/20/androids-quick-share-now-works-with-iphones-airdrop-starting-with-the-pixel-10-lineup); [Google blog](https://blog.google/products/android/quick-share-airdrop/); [Android Authority on macOS/iPad support](https://www.androidauthority.com/quick-share-airdrop-functionality-macos-ipad-3618107/)
- Press framed it as built without Apple's cooperation ("No Apple Help Needed"). Google emphasised a direct peer-to-peer, server-free link and red-team penetration testing, but I did not read Google's primary security text. — [TechRepublic](https://www.techrepublic.com/de/article/news-google-quick-share-airdrop-pixel-10-cross-platform/); [Hypebeast](https://hypebeast.com/2025/11/android-quick-share-connects-pixel-10-directly-to-airdrop)
- Feb 2026: Android engineering VP Eric Kay said the feature would reach many more devices in 2026. Google also moved the Quick Share extension into a Play Store-updatable APK, which makes it easier to deploy on other OEMs' devices. — [MacRumors, 11 Feb 2026](https://www.macrumors.com/2026/02/11/airdrop-quick-share-interoperability-more-phones/); [Business Standard](https://www.business-standard.com/technology/tech-news/google-likely-to-expand-quick-share-airdrop-interoperability-beyond-pixels-126020900348_1.html)
- **2 Jun 2026 expansion (Google blog post, as reported by MacRumors).** Supported devices:
  - Samsung: Galaxy S26/S26+/S26 Ultra, S25 family incl. S25 Edge, S24 family, Z Flip7/Fold7, Z Flip6/Fold6, Z TriFold.
  - Pixel: 10/10 Pro/10 Pro XL/10 Pro Fold/10a, 9 family incl. 9a, Pixel 8a.
  - Others: Honor Magic V6, OnePlus 15, Xiaomi 17T Pro, OPPO Find X9/X9 Pro/X9 Ultra/X9s, OPPO Find N6, vivo X300/X300 Pro/X300 Ultra.
  - "Coming months": Motorola Razr Fold 2026, OPPO Find X8 series, Honor Magic8 Pro.
  - Unsupported Android devices can make a QR code to share via the cloud. — [MacRumors, 2 Jun 2026](https://www.macrumors.com/2026/06/02/google-airdrop-support-more-android-phones/)
- How it works. Android → Apple: the Android user enables "Share with Apple devices", and the iPhone/Mac must have AirDrop set to "Everyone for 10 minutes". Apple → Android: the Android device appears in the normal AirDrop sheet and must be in Quick Share receive mode. Android users "can also exchange files with iPads and Macs", but the article gives no Mac-specific detail. — [MacRumors, 2 Jun 2026](https://www.macrumors.com/2026/06/02/google-airdrop-support-more-android-phones/)
- Samsung added the AirDrop toggle in March 2026, initially on Galaxy S26. It needs Quick Share v13.8.51.30+, and the receiving Mac/iPhone must be set to "Everyone". — [Sammy Fans, 23 Mar 2026](https://www.sammyfans.com/2026/03/23/samsung-airdrop-quick-share-feature-everything-you-need-to-know/); [SamMobile](https://www.sammobile.com/news/how-to-share-files-galaxy-phone-iphone-ipad-macbook/)
- Limitation: sharing currently works only in the "Everyone for 10 minutes" AirDrop mode, not Contacts Only. — [Gadget Hacks](https://smartphones.gadgethacks.com/news/quick-share-airdrop-android-compatibility-rolls-out-2026/)
- Nothing said it is "working on" the feature, and Qualcomm hinted at Snapdragon-wide support. — [MacRumors, 2 Jun 2026](https://www.macrumors.com/2026/06/02/google-airdrop-support-more-android-phones/)
- Google reportedly plans to extend Quick Share into third-party apps such as WhatsApp (revealed around The Android Show 2026). This is secondary reporting. — [TechRepublic](https://www.techrepublic.com/article/news-google-air-drop-android-2026/)

**No official Mac client**
- Google's Quick Share pages list Android, Windows PCs, Chromebooks and iPhones (via AirDrop), not Macs. No native macOS Quick Share client exists. The Mac gaps are filled by third-party apps: NearDrop (open source, receive-only), QuickDrop (App Store) and QuickShareMac (GitHub). — [AlterSend guide](https://altersend.com/quick-share-for-mac); [fwd guide](https://usefwd.io/blog/quick-share-for-mac/); [GitHub QuickShareMac](https://github.com/omsoni-codes/QuickShareMac)
- The Chrome Web Store "Quick Share for Mac" extension is third-party and only opens the macOS share sheet. It is not a Google client. — [Chrome Web Store](https://chromewebstore.google.com/detail/quick-share-for-mac/bfkjncenndpnhgkhfhklcpdljpjofepb?hl=en)
- One Vietnamese report claims Google added browser-based Quick Share sending (May 2026) that works on Mac and Linux. **I could not confirm this in English or Google sources.** — [macplanet.vn](https://macplanet.vn/google-quick-share-chinh-thuc-ho-tro-gui-file-cuc-nhanh-qua-trinh-duyet)

**Android desktop / Android PC**
- Android desktop mode: connected-display windowing became a user-facing feature with Android 16 QPR3 (Mar 2026) on Pixel and Galaxy devices. On Pixel 8 and later it works over USB-C DisplayPort Alt Mode with no dock. Android 17 is listed as released 16 Jun 2026. — [XDA](https://www.xda-developers.com/pixel-desktop-mode-feels-like-real-operating-system-already-better-than-i-expected/); [Android Police](https://www.androidpolice.com/android-17-pixel-desktop-mode/); [Wikipedia: Android 17](https://en.wikipedia.org/wiki/Android_17)
- Aluminium OS (Android-based PC OS replacing ChromeOS): at MWC 2026, Sameer Samat said launch is planned for end of 2026. Wikipedia lists "Googlebook" devices from Lenovo, HP, Asus, Acer and Dell, announced 21 Sep 2026 and launched 4 Oct 2026, priced around $1,299–$1,799. **Sources conflict:** some say a broad consumer or enterprise rollout comes in 2028. **I could not confirm the Googlebook launch against an official Google source.** — [Android Authority](https://www.androidauthority.com/aluminium-os-android-for-pcs-3619092/); [Wikipedia: Googlebook](https://en.wikipedia.org/wiki/Googlebook); [Wikipedia: Aluminium OS](https://en.wikipedia.org/wiki/Aluminium_OS); [Gadget Hacks](https://android.gadgethacks.com/news/google-aluminium-os-android-chromeos-merge-set-for-2026/)

### Inferences
- Google's 2026 investment is in **(a)** making Android interoperate with Apple *devices* via AirDrop, and **(b)** its own PC platform (Googlebook). Neither gives a Mac user notifications, SMS, calls, clipboard, a phone file browser or app mirroring. Google's Mac story is "use AirDrop plus web apps" (Messages for web, photos.google.com).
- AirDrop interop solves the "send a photo" job only for flagship owners, and only under the awkward "Everyone for 10 minutes" constraint. Mid-range, older and budget phones (most Android users globally, especially in India) are excluded or pushed to the QR/cloud fallback.
- Threat for 2027: **high for file transfer** (device list expanding, now Play-updatable). **Low for full Mac integration.** Google has a strategic incentive to make Googlebook, not the Mac, the best Android companion.

### Gaps
- I did not verify Google's current Quick Share support page list beyond the June 2026 expansion, or whether more devices were added Jul–Dec 2026. **[UNVERIFIED CURRENT]**
- I did not research Pixel "Connected devices" / cross-device services: call casting, app streaming to Chromebook, Phone Hub on ChromeOS, and how they map onto Googlebook in 2026.
- No source found on whether Mac AirDrop receive works as smoothly as iPhone, or whether "Contacts Only" support is planned.
- Google Messages for web and Google Photos: these work in any Mac browser, but I fetched no 2026 sources on changes such as new device-pairing requirements.

---

## 2. Microsoft Phone Link / Link to Windows

### Takeaway
Phone Link remains Windows-only and is the richest first-party Android↔PC integration. In 2025 it added a Start-menu phone panel, and in 2026 it added Copilot phone actions, with taskbar/flyout controls in Insider testing. There is no Mac version or signal of one.

### Cited Findings
- On Android, Link to Windows is preinstalled on select Samsung, Honor, Surface Duo and OPPO devices, and other phones with Android 7.0+ download it from Google Play. Screen mirroring/app streaming works only on select Android devices in select markets, on Android 10+. — [Microsoft Support](https://support.microsoft.com/en-us/help/4532454)
- Start-menu phone panel (battery, connection, messages, calls, photos) rolled out in 2025 with KB5055627 for Windows 11 24H2. — [Windows Latest, 29 Apr 2025](https://www.windowslatest.com/2025/04/29/you-can-now-access-android-iphone-from-windows-11-start-menu-and-transfer-files/); [Gizchina, Jun 2025](https://www.gizchina.com/2025/06/10/windows-11-start-menu-now-has-a-phone-link-panel/amp/)
- July 2025: Microsoft previewed a refreshed Link to Windows experience for Android. — [Windows Insider Blog, 24 Jul 2025](https://blogs.windows.com/windows-insider/2025/07/24/previewing-a-refreshed-link-to-windows-experience-for-android-phones/)
- Copilot on PC "Phone connection" lets Copilot send texts and manage alarms on a linked Android phone, via the Phone Link platform. It is Android-only. — [Microsoft Support](https://support.microsoft.com/en-gb/topic/using-phone-connection-in-microsoft-copilot-with-your-android-device-9e7182b4-22b8-4940-ae24-7b3be04bb646); [9to5Google, 17 Mar 2025](https://9to5google.com/2025/03/17/microsoft-copilot-in-windows-11-android-phone-connection/)
- 2026 work in progress:
  - Reported tests: taskbar phone panel, richer Start integration, clipboard-history sync, standalone Messages app. — [Pureinfotech](https://pureinfotech.com/windows-11-new-phone-link-integration-features/)
  - Oct 2026: message preview/reply and ring/silence controls in Windows, plus a Quick Settings tile for Android phone controls (verified only on Android). No release date. — [Android Authority](https://www.androidauthority.com/windows-11-phone-integration-messaging-controls-3724205/); [Android Authority](https://androidauthority.com/windows-11-android-phone-quick-settings-controls-3720383)

### Inferences
- Phone Link is the "Android Continuity" benchmark on Windows: notifications, SMS, calls, photos, app mirroring on select devices, Copilot actions. It is free and bundled. It sets the feature-parity bar a Mac product would need to hit for Windows-to-Mac switchers.
- Microsoft has no business reason to build a Mac version, since Phone Link exists to make Windows stickier. Threat of a Mac version in 2027: **very low**.

### Gaps
- No primary Microsoft statement found explicitly ruling out a Mac version. The Mac absence is inferred from Microsoft's Windows-only support docs.
- No quantitative 2026 sentiment data (store ratings, Reddit threads).

---

## 3. Intel Unison

### Takeaway
Unison shut down on 30 Jun 2025 (Windows 11 and Android) and was removed from the Microsoft Store on 1 Jul 2025. Intel gave no specific reason. Users were pointed to Microsoft Phone Link, and HP and Lenovo users to their OEM apps. It never supported Mac.

### Cited Findings
- Service ended 30 Jun 2025, and the app was removed from the Microsoft Store 1 Jul 2025. Intel's support page says the product and drivers are no longer available and Intel support will not respond to Unison inquiries. — [Intel Support](https://www.intel.com/content/www/us/en/support/articles/000102120/software.html); [9to5Google, 3 Apr 2025](https://9to5google.com/2025/04/03/intel-unison-app-shutting-down/); [Tom's Hardware](https://www.tomshardware.com/software/intel-discontinues-unison-app-for-connecting-pcs-and-smartphones)
- Lenovo Aura Edition platforms reportedly kept service through 2025. — [Thurrott](https://thurrott.com/mobile/319294/intel-is-killing-its-unison-app-and-service); [Wikipedia](https://en.wikipedia.org/wiki/Intel_Unison)
- Dell told users to uninstall it because it would stop working after 30 Jun 2025. — [Dell KB](https://www.dell.com/support/kbdoc/en-us/000337603/intel-unison-end-of-service-announcement?lang=en)
- Intel did not give specific reasons. Successors named were Microsoft Phone Link and HP/Lenovo Smart Connect apps. — [Intel Support](https://www.intel.com/content/www/us/en/support/articles/000102120/software.html); [Android Central](https://www.androidcentral.com/apps-software/intel-unison-a-powerful-and-free-app-bridging-android-phones-and-pcs-is-shutting-down)

### Inferences
- Unison is a cautionary data point. A free cross-device app from a non-platform owner, here a chip vendor during cost-cutting, was killed with about 3 months' notice. That supports positioning an independent product on longevity and a sustainable business model.

### Gaps
- Intel's support page mentions a change effective 1 Jan 2026 that I did not read in full.
- No data on where ex-Unison users actually migrated.

---

## 4. Samsung: Flow, Quick Share, Link to Windows, Multi Control, Mac story

### Takeaway
Samsung's deep integrations (Samsung Flow, Multi Control, Link to Windows preinstalled, Quick Share for PC) target Windows and especially Galaxy Book. There is **no official Samsung Mac app** as of 2026. A Galaxy user's only first-party path to a Mac is Quick Share's AirDrop mode (Mar 2026 on S26, then S24/S25/Z6/Z7 from Jun 2026).

### Cited Findings
- No official Galaxy Mac app in 2026; Samsung Flow is Windows-only. A Samsung Community moderator acknowledged macOS users would benefit but announced nothing. One LearnProTips article claims Flow is on the Mac App Store, which contradicts other sources and is likely unreliable. — [Samsung Community (CA)](https://community.samsung.com/ca/conversations/solutions-tips/samsung-macos/r1_37599301); [RiekApps](https://riekapps.com/blog/samsung-to-mac-file-transfer); [LearnProTips](https://learnprotips.com/does-samsung-flow-work-on-mac/)
- Samsung DeX for Mac was discontinued. Smart Switch for Mac only does backup and restore. — [RiekApps](https://riekapps.com/blog/samsung-to-mac-file-transfer) (third-party blog; medium confidence)
- Quick Share → AirDrop on Galaxy:
  - From Mar 2026 on S26 (Quick Share v13.8.51.30+). The Mac needs no app but must be set to AirDrop "Everyone". — [Sammy Fans](https://www.sammyfans.com/2026/03/23/samsung-airdrop-quick-share-feature-everything-you-need-to-know/)
  - Expanded Jun 2026 to S24/S25 families, Z Flip/Fold 6 and 7, and Z TriFold. — [MacRumors](https://www.macrumors.com/2026/06/02/google-airdrop-support-more-android-phones/)
- Link to Windows comes preinstalled on select Samsung devices. — [Microsoft Support](https://support.microsoft.com/en-us/help/4532454)

### Inferences
- Samsung, the largest Android OEM in the US and EU, tells its Mac-owning users to use AirDrop or nothing. Galaxy owners on Mac have no first-party notifications, SMS, calls, clipboard or screen mirroring. Older and A-series Galaxy phones are excluded from AirDrop interop entirely.
- Samsung's Galaxy Book strategy makes a Mac app strategically unlikely. Threat for 2027: **low**.

### Gaps
- I did not verify current Multi Control device and OS requirements (believed to be Galaxy Book plus Galaxy Tab/phone only). I did not confirm Samsung's own 2026 statements on Mac.
- No data on whether A-series Galaxy phones will get AirDrop interop.

---

## 5. Xiaomi HyperOS: Xiaomi Interconnectivity / HyperConnect for Apple devices

### Takeaway
Xiaomi is the most aggressive OEM on Apple interop. Its free **Xiaomi Interconnectivity** app for iOS, iPadOS and macOS was announced with HyperOS 2 in Oct 2024 and expanded in HyperOS 3 (2025). Xiaomi documentation (as reported) describes:
- on Mac: phone screen mirroring, phone apps in separate macOS windows, drag-and-drop, phone as Mac webcam (macOS 13+), and a Xiaomi tablet as a second Mac display;
- on iPhone: Touch to Share, plus hotspot join.

Several features appear China-first, and global availability by feature is unclear.

### Cited Findings
- Xiaomi Interconnectivity exists on the Apple App Store. — [App Store listing](https://apps.apple.com/app/xiaomi-interconnectivity/id6673908449)
- Xiaomi's official HyperOS 3 post lists Touch to Share (photos, videos, Wi-Fi passwords, including to iPhone), one-tap iPhone hotspot join, and locating a Xiaomi phone from the iPhone. Requirements: iOS/iPadOS 14, macOS 12, Interconnectivity app 2.0.0+. Touch to Share rolls out via OTA from late Nov (2025) on Xiaomi 15T and 15T Pro. — [Xiaomi Community (c.mi.com)](https://c.mi.com/global/post/1959837) (via search summary, not fetched directly)
- **Conflicting requirement:** Portuguese-language coverage (Techenet) says Touch to Share needs iPhone 12+ on iOS 17+. Wi-Fi password transfer is one-way, Xiaomi → iPhone. — [Techenet, Aug 2026](https://www.techenet.com/2026/08/xiaomi-hyperconnect-iphone-mac-windows/)
- Mac features per Xiaomi docs (via Techenet, Aug 2026):
  - mirror the phone screen and use phone apps on Mac, with apps in separate macOS windows (the maximum varies by device);
  - drag-and-drop files;
  - phone camera as Mac webcam (macOS 13+);
  - HyperOS 3 Xiaomi tablet as an extended Mac display;
  - Chinese HyperOS 4 docs describe AI functions: phone notifications and photo transfer for Apple Silicon Macs on macOS 12+.

  Some functions remain China-only, and Techenet does not confirm global availability of the Mac features. — [Techenet](https://www.techenet.com/2026/08/xiaomi-hyperconnect-iphone-mac-windows/)
- Reports also describe unlocking a Mac with the Xiaomi phone's fingerprint reader. **Secondary, unverified.** — [Hipertextual guide](https://hipertextual.com/guias/conectividad-con-apple-xiaomi-hyperos-3/)
- HyperConnect Apple support was first announced Oct 2024 with HyperOS 2, and Tap-to-Share/Apple connectivity went live with HyperOS 3 in Aug 2025. — [XimiTime](https://ximitime.com/xiaomi-adopts-seamless-connection-with-iphone-in-latest-hyperconnect-update-86853/); [Tudo Xiaomi](https://tudoxiaomi.com/hyperos-3-transferencia-arquivos-apple-xiaomi/)
- Xiaomi 17T Pro is also on Google's Quick Share-AirDrop list (Jun 2026). — [MacRumors](https://www.macrumors.com/2026/06/02/google-airdrop-support-more-android-phones/)

### Inferences
- Xiaomi is the closest any Android OEM gets to "Continuity for Mac" (mirroring, windows, webcam, drag-and-drop), but it is locked to recent Xiaomi devices on HyperOS 3+, with China-first rollout and inconsistent global availability. It is a strong competitor in China and select markets but serves only Xiaomi owners.
- Threat for 2027: **medium within the Xiaomi installed base** (India and Europe are big Xiaomi/Redmi/POCO markets). Whether the Mac features reach budget Redmi/POCO globally is the key unknown.

### Gaps
- Could not confirm which Mac features (mirroring, notifications) are live in global or India ROMs versus China only. **[UNVERIFIED CURRENT]**
- No App Store rating or review data captured for Xiaomi Interconnectivity.
- HyperOS 4 status (Dec 2026) unconfirmed.

---

## 6. OPPO / OnePlus / realme (O+ Connect), Honor, Huawei, Motorola, vivo, Nothing

### Takeaway
- **O+ Connect** (OPPO/OnePlus/realme) has a free Mac app. File transfer is reliable. Mirroring, app control from the Mac, clipboard and notification sync work on newer OPPO devices, such as the Find N6 in Oct 2026. Features vary heavily by model and region, and store ratings are mediocre (iOS listing: 3.1★ from 34 ratings).
- **Honor** has a Mac app (Honor Connect, formerly Honor WorkStation), which requires MagicOS 11+.
- **Huawei** shipped Apple file-transfer interop in Nov 2025 (China-first).
- I found **no Mac integration** from **Motorola, vivo or Nothing**.

### Cited Findings
**O+ Connect (OPPO / OnePlus / realme)**
- App Store listing (iOS/iPad), developer Guangdong Heytap Technology:
  - 3.1/5 from 34 ratings; latest v1.5.1 (24 Nov, year not stated, presumably 2026); free; supports OPPO, OnePlus and realme.
  - v1.3.2 (4 Nov 2025) added connecting with Apple devices. v1.2.0 (17 Apr 2025) added same-network transfer without a hotspot.
  - The description includes syncing iPhone calls, messages and notifications to a paired OPPO-family phone.
  - Reviews complain about hotspot connection trouble.

  — [App Store](https://apps.apple.com/us/app/o-connect/id6636520579)
- OnePlus Mac support began with the OnePlus 13R in Europe. File transfer is the dependable core, and drag-and-drop from Mac to phone is supported. Screen casting, clipboard/notification sync, keyboard/mouse sharing and remote control depend on model, OxygenOS version, region and permissions. Pairing is by QR code on the same Wi-Fi with Bluetooth on, and data goes device-to-device. — [T3](https://www.t3.com/tech/android-phones/cheaper-oneplus-android-phone-gets-mac-connection-update-before-its-big-brother); [TechPP, 29 Oct 2025](https://techpp.com/2025/10/29/how-to-connect-oneplus-phone-to-a-mac-using-o-connect/); [TechRadar](https://www.techradar.com/phones/oneplus-phones/no-iphone-no-problem-the-o-connect-app-from-oneplus-gives-uk-users-airdrop-style-file-sharing)
- macOS minimums conflict across sources: TechRadar implies very old versions, OnePlus docs reportedly say 10.14+, and one App Store reading says macOS 15+. — [search summary of TechRadar/MakeTechEasier](https://maketecheasier.com/o-connect-transfer-files-between-android-iphone-windows-mac)
- OPPO Find N6 hands-on (6 Oct 2026, updated 2 Nov 2026):
  - Mac Screencast shows phone apps in a grid, controlled by Mac keyboard and mouse ("very fast").
  - Quality options Auto/Smooth/HD/UHD; the view adapts to the fold state.
  - Clipboard sync setting; notification sync needs a separate permission; auto-connect to nearby same-account devices; "Save to PC".
  - The author had not tested long-session stability.

  — [The Gadgeteer](https://the-gadgeteer.com/2026/10/06/o-connect-made-me-appreciate-my-oppo-find-n6-all-over-again/)
- ColorOS 17 / OnePlus adds automatic PC unlocking. Mac applicability was not confirmed. — [Digital Trends](https://digitaltrends.com/phones/oneplus-coloros-17-automatic-pc-unlocking)
- OPPO Find X9 series, Find N6 and OnePlus 15 are on Google's AirDrop-interop list. — [MacRumors](https://www.macrumors.com/2026/06/02/google-airdrop-support-more-android-phones/)

**Honor**
- Mac App Store "HonorConnect-HonorWorkStation" (renamed to Honor Connect): latest v1.0.1633 (19 Nov, presumably 2026). Features include one-click phone hotspot for Mac and phone/foldable screen as an extended Mac display. Requires macOS 12+ and MagicOS 11.0+ on the phone. — [Mac App Store](https://apps.apple.com/us/app/honorconnect-honorworkstation/id6742048745?mt=12); [Honor Global](https://www.honor.com/global/tech/connect/)
- Honor Magic V6 is on Google's AirDrop-interop list, and Magic8 Pro is "coming". — [MacRumors](https://www.macrumors.com/2026/06/02/google-airdrop-support-more-android-phones/)

**Huawei**
- Huawei released an app in Nov 2025 to swap files with iPhone, iPad and Mac. The HarmonyOS 6 beta schedule includes Huawei↔Apple file transfer but is China-specific, with no global timeline. — [the5krunner, 11 Oct 2026](https://the5krunner.com/2026/10/11/apple-watch-huawei-phone/); [Notebookcheck](https://www.notebookcheck.net/These-Huawei-devices-are-getting-HarmonyOS-6.1146842.0.html)
- HiSuite for Mac supports only pictures, videos, files and backup/restore. — [Huawei HiSuite](https://consumer.huawei.com/en/support/hisuite/)

**Motorola / vivo / Nothing**
- No Mac integration found for Motorola Smart Connect. Search returned only generic USB/Bluetooth guides. — [AnyViewer guide](https://www.anyviewer.com/how-to/connect-motorola-phone-to-mac-2578.html)
- Nothing said it is working on AirDrop-interop support. No other Mac integration found. — [MacRumors](https://www.macrumors.com/2026/06/02/google-airdrop-support-more-android-phones/)
- vivo X300 series is on Google's AirDrop-interop list. No vivo Mac app found. — [MacRumors](https://www.macrumors.com/2026/06/02/google-airdrop-support-more-android-phones/)

### Inferences
- The Chinese OEMs (Xiaomi, OPPO/OnePlus/realme, Honor, Huawei) are building Mac apps because their markets include many Mac and iPhone owners. Each serves only its own brand's recent devices, with uneven global rollout and middling quality (O+ Connect 3.1★).
- **No first-party solution is brand-agnostic.** A Samsung, Pixel, Motorola, Nothing or vivo owner gets nothing for Mac beyond file-only AirDrop interop on flagships.
- Threat for 2027: OPPO/OnePlus and Honor are **medium**, as features are expanding quickly on flagships. Motorola, Nothing and vivo are **low** for Mac apps.

### Gaps
- I could not find the Mac App Store (macOS) rating for O+ Connect specifically. The fetched listing showed iOS/iPad compatibility only, so macOS ratings are unknown.
- Mac-side feature details for Huawei, realme- and OnePlus-specific Mac mirroring, and vivo Office Kit are not confirmed.
- Motorola Smart Connect remains Windows-only to my knowledge, but this is not confirmed by a 2026 source.

---

## 7. Apple: the Continuity bar, and whether the EU DMA opens macOS to Android

### Takeaway
iPhone + Mac Continuity is the envy bar:
- AirDrop, Universal Clipboard, Handoff, Continuity Camera and call/SMS relay;
- iPhone Mirroring (Sequoia, 2024);
- in macOS Tahoe 26 (2025): a Phone app on Mac, Live Activities in the Mac menu bar, and iPhone notifications on Mac.

The DMA has forced Apple to open **iOS** (not macOS) to third-party **wearables** in the EU: notification forwarding and proximity pairing became generally available with iOS 26.5 in May 2026. Nothing found opens macOS to Android phones. iPhone Mirroring is still unavailable in the EU, partly because Apple fears regulators would demand Android mirroring on Mac.

### Cited Findings
**Continuity bar**
- macOS Tahoe 26 (announced Jun 2025):
  - Phone app on Mac with Recents, Contacts, Voicemail, Call Screening and Hold Assist, relayed via the nearby iPhone.
  - Live Activities from iPhone appear in the Mac menu bar and open in iPhone Mirroring.

  — [Apple Newsroom](https://apple.com/newsroom/2025/06/macos-tahoe-26-makes-the-mac-more-capable-productive-and-intelligent-than-ever); [BGR](https://bgr.com/tech/4-ways-macos-tahoe-improves-continuity-features-with-your-iphone)
- On macOS Tahoe 26.4+, you choose the iPhone under AirDrop & Continuity and can toggle "Allow Live Activities from iPhone". — [Apple Support](https://support.apple.com/en-my/120684)
- iPhone Mirroring got an upgrade in Tahoe. — [9to5Mac, 23 Sep 2025](https://9to5mac.com/2025/09/23/iphone-mirroring-on-the-mac-gets-a-key-upgrade-in-macos-tahoe/)
- macOS 27 (WWDC 8 Jun 2026): a Siri app across iPhone, iPad and Mac with iCloud-synced conversation context. Some recaps mention improved Handoff and Continuity Camera. **Secondary recaps only.** It is the first macOS to drop Intel Macs. — [MacObserver](https://www.macobserver.com/tips/round-ups/everything-apple-announced-at-wwdc-2026/); [TechVerdict](https://www.techverdict.io/articles/ios-27-macos-27-wwdc-2026-recap); [Gizbot](https://www.gizbot.com/features/ios-27-macos-27-golden-gate-ipados-27-top-features-announced-wwdc-2026-126145.html)

**EU status**
- iPhone Mirroring is still "currently unavailable in the European Union" per Apple's support page, which references macOS 27. Apple cited DMA "regulatory uncertainties". Commentary says Apple fears regulators could demand Android mirroring on Mac or Windows support. Mac Live Activities, which depend on Mirroring, are also missing in the EU. — [Apple Support](https://support.apple.com/en-us/120421); [Cult of Mac](https://www.cultofmac.com/news/apple-wont-bring-iphone-mirroring-to-the-eu-with-macos-tahoe); [Mac Observer](https://www.macobserver.com/news/why-apple-wont-bring-iphone-mirroring-to-eu-on-macos-tahoe/); [heise](https://www.heise.de/en/news/iPhone-mirroring-on-the-Mac-even-better-but-without-the-EU-10670669.html)

**DMA interoperability (iOS, not macOS)**
- iOS 26.3 beta (Dec 2025):
  - Notification Forwarding to third-party wearables, EU only. Only one device at a time; Apple Watch stops receiving notifications while it is on.
  - Proximity pairing (AirPods-like, NFC-based) for third-party earbuds.
  - A "Transfer to Android" feature.

  — [MacRumors, 15 Dec 2025](https://www.macrumors.com/2025/12/15/ios-26-3-notification-forwarding/); [MacRumors, 22 Dec 2025](https://www.macrumors.com/2025/12/22/ios-26-3-dma-airpods-pairing/); [Engadget](https://www.engadget.com/mobile/apples-ios-263-will-introduce-proximity-pairing-to-third-party-devices-in-the-eu-133037696.html); [Thurrott](https://www.thurrott.com/apple/331005/ios-26-3-to-improve-interoperability-with-third-party-earbuds-and-smartwatches-in-the-eu)
- Mar 2026: Apple set licence rules. Third parties may not use forwarded data for advertising, profiling, model training or location monitoring. Live Activities forwarding was added for EU accessories. — [MacRumors, 31 Mar 2026](https://www.macrumors.com/2026/03/31/apple-sets-privacy-rules-live-activities-alerts/); [9to5Mac, 30 Mar 2026](https://9to5mac.com/2026/03/30/apple-introduces-privacy-rules-for-third-party-access-to-notifications-and-live-activities/)
- **iOS 26.5 (May 2026)** made these generally available to EU users with an EU-region Apple Account. — [MacRumors, 11 May 2026](https://macrumors.com/2026/05/11/ios-26-5-eu-third-party-wearable-changes); [Daring Fireball](https://daringfireball.net/linked/2026/05/12/new-dma-compliance-features-for-eu-users-in-ios-265)
- The EU Commission's Mar 2025 DMA specification decisions covered connected devices and features for iOS/iPadOS. — [TechCrunch, 19 Mar 2025](https://techcrunch.com/2025/03/19/eu-sends-apple-first-dma-interoperability-instructions-for-apps-and-connected-devices/)

### Inferences
- The DMA obligations target **iOS** as the gatekeeper platform and **connected devices** (watches, earbuds). They let an Android *accessory* get iPhone notifications. They do **not** let an Android *phone* push notifications, SMS or calls into macOS. I found no DMA designation or obligation for macOS interop. Apple's macOS Continuity stays closed to Android.
- The one Apple-side opening Android+Mac users get is **AirDrop on the Mac**, which Google reverse-engineered/interoperated with (Nov 2025). Apple could in principle break or restrict it; no evidence it has as of Dec 2026.
- The Continuity bar an Android+Mac product must approximate is: instant AirDrop-like sharing, Universal Clipboard, notifications and SMS on Mac, calls via Mac, phone mirroring and app control, phone camera as webcam, and Live Activities-like status. No first-party offering gives this to non-Xiaomi/OPPO Android users on Mac.

### Gaps
- Not confirmed whether macOS 27 changed iPhone Mirroring's EU status or any Mac DMA interop. Apple's support page still says unavailable. **[UNVERIFIED CURRENT for macOS 27.x]**
- Whether Apple has restricted Android AirDrop interop (e.g., in iOS/macOS 27) is unknown. No reports found.
- No primary Apple macOS 27 newsroom text fetched.

---

## 8. Summary matrix and threat assessment (synthesised from the above)

### Takeaway
On Mac, **every** first-party option is one of three things: file-transfer-only (Google/Samsung AirDrop interop), brand-locked (Xiaomi, OPPO/OnePlus/realme, Honor, Huawei), or absent (Microsoft, Samsung Flow, Motorola, Nothing, vivo, Intel). The brand-agnostic "Phone Link for Mac" slot is unserved by any platform owner.

### Cited Findings
| Offering | Cost | Device lock | Mac support | Key 2025–26 change | Source |
|---|---|---|---|---|---|
| Google Quick Share ↔ AirDrop | Free | Flagships only (~30 models, Jun 2026) | Partial: files via Mac AirDrop "Everyone" mode | Pixel 10 Nov 2025 → multi-OEM Jun 2026 | [MacRumors](https://www.macrumors.com/2026/06/02/google-airdrop-support-more-android-phones/) |
| Google native Mac app | n/a | n/a | No | none | [AlterSend](https://altersend.com/quick-share-for-mac) |
| Googlebook / Aluminium OS | Hardware | Android | n/a (competes with Mac) | Reported launch Oct 2026 | [Wikipedia](https://en.wikipedia.org/wiki/Googlebook) |
| Microsoft Phone Link | Free | Any Android 7+ (mirroring on select devices) | No | Start panel 2025; Copilot phone; 2026 Insider tests | [Microsoft](https://support.microsoft.com/en-us/help/4532454) |
| Intel Unison | Free | Intel Evo PCs | No | Killed 30 Jun 2025 | [Intel](https://www.intel.com/content/www/us/en/support/articles/000102120/software.html) |
| Samsung Flow / Multi Control | Free | Galaxy + Windows/Galaxy Book | No | none for Mac | [Samsung Community](https://community.samsung.com/ca/conversations/solutions-tips/samsung-macos/r1_37599301) |
| Xiaomi Interconnectivity | Free | Xiaomi HyperOS 2/3+ | Yes (mirroring, windows, webcam, D&D; some China-only) | HyperOS 3, Aug 2025 | [Techenet](https://www.techenet.com/2026/08/xiaomi-hyperconnect-iphone-mac-windows/) |
| O+ Connect | Free | OPPO/OnePlus/realme | Yes (files; mirroring/control/clipboard on newer OPPO) | OnePlus Mac 2025; Find N6 Oct 2026 | [Gadgeteer](https://the-gadgeteer.com/2026/10/06/o-connect-made-me-appreciate-my-oppo-find-n6-all-over-again/) |
| Honor Connect (Mac) | Free | Honor MagicOS 11+ | Yes (hotspot, extended display) | Renamed from WorkStation; v1.0.1633 Nov | [Mac App Store](https://apps.apple.com/us/app/honorconnect-honorworkstation/id6742048745?mt=12) |
| Huawei Apple file app | Free | Huawei/HarmonyOS (China-first) | Partial (files) | Nov 2025 | [the5krunner](https://the5krunner.com/2026/10/11/apple-watch-huawei-phone/) |
| Motorola / Nothing / vivo | n/a | n/a | No Mac app found | AirDrop interop (vivo X300; Moto Razr Fold coming) | [MacRumors](https://www.macrumors.com/2026/06/02/google-airdrop-support-more-android-phones/) |
| Apple DMA interop | n/a | EU iPhone + third-party wearables | No (iOS only) | iOS 26.5 GA May 2026 | [MacRumors](https://macrumors.com/2026/05/11/ios-26-5-eu-third-party-wearable-changes) |

### Inferences
- **Biggest 2027 threats:**
  1. **Google** broadening AirDrop interop to most Android phones, commoditising basic file send to Mac.
  2. **OEM Mac apps** (Xiaomi, OPPO/OnePlus, Honor) deepening features for their own users, eroding brand-specific segments (notably in India and Europe for Xiaomi/OnePlus).
- **Least likely to come to Mac:** Microsoft Phone Link, Samsung Flow/Multi Control, Google Messages/Phone Hub-style integration (Google prefers Googlebook).
- **Unserved:** Samsung (the largest US/EU Android base), Pixel beyond file send, Motorola, Nothing, mid-range and budget phones of every brand, and anyone wanting notifications, SMS, clipboard or mirroring on a Mac without being locked to one OEM.

### Gaps
- No quantitative sentiment (Reddit, store reviews) gathered beyond the O+ Connect iOS rating. User sentiment is largely unresearched here.
- India- and China-specific availability per vendor is mostly unconfirmed beyond Xiaomi and Huawei China-first notes.
