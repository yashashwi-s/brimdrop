# Commercial / Freemium Android-to-Mac Connectivity Apps: Competitive Landscape (observed 2026-12-08)

Method note: Data was gathered on 2026-12-08 with web search and page fetches. Apple App Store pages were readable. Google Play pages mostly would not render, so Play figures come from third-party mirrors (chrome-stats, Gizmodo), which can lag. Where a store listing shows a month but no year, this is marked "(year not shown)". Pricing pages for Blip, Pushbullet and Vysor could not be fetched (403, JS error or 404), so those prices come from secondary sources and are flagged.

## Q1. Product profiles: what each does, architecture, Mac quality, pricing, distribution, ratings, activity

### Takeaway
The market has split into three groups. First, legacy cloud-and-account suites: AirDroid is still big, while Pushbullet and Join are stagnant. Second, single-purpose paid Mac tools: MTP/ADB file managers (MacDroid, Commander One, SmoothDroid, AnyDroid) and Wondershare-style "phone managers." Third, a wave of 2025–2026 indie, local-first, no-account Mac apps that pair with an Android companion: QuickDrop, EasyJoin, Bounce Connect, Synqed, AndroMeld, AirSync, Droppy, tomac and NotiText. Separately, the platform shifted: since Nov 2025, Google's Quick Share interoperates with AirDrop on Macs for a growing list of flagship Android phones, which weakens the "AirDrop for Android" value proposition for basic file sending.

### Cited Findings

**Platform context (matters for every profile)**
- Google added AirDrop interop to Quick Share in November 2025. It started on Pixel 10 and works with Macs and iPads as well as iPhones. — [MacRumors, 2026-06-02](https://macrumors.com/2026/06/02/google-airdrop-support-more-android-phones); [Android Authority](https://www.androidauthority.com/quick-share-airdrop-functionality-macos-ipad-3618107/)
- As of 2026-06-02, supported phones include Galaxy S24/S25/S26 series, Z Flip6/7, Z Fold6/7, Z TriFold, Pixel 8a/9/9a/10/10a series, OnePlus 15, Xiaomi 17T Pro, OPPO Find X9 series and N6, Vivo X300 series, and HONOR Magic V6. Motorola Razr Fold 2026, OPPO Find X8 and HONOR Magic8 Pro are promised "in the coming months." — [MacRumors](https://macrumors.com/2026/06/02/google-airdrop-support-more-android-phones)
- Limitation: the Apple side must set AirDrop to "Everyone for 10 minutes," and Android must have "Share with Apple devices" enabled. Non-supported Android phones fall back to cloud QR sharing. — [MacRumors](https://macrumors.com/2026/06/02/google-airdrop-support-more-android-phones)
- No official Google Quick Share app for macOS was found as of Dec 2026. Mac options for Quick Share are third-party (QuickDrop, NearDrop, QuickShare Receiver). — [9to5Google 2024 hint](https://9to5google.com/2024/11/01/google-quick-share-macos-ios-hint/); [QuickDrop listing](https://apps.apple.com/us/app/quickdrop-android-transfer/id6740147178?mt=12)
- Google discontinued its own "Android File Transfer" Mac app in 2024 (per Setapp). That created an opening for paid MTP tools. — [Setapp how-to](https://setapp.com/how-to/transfer-photos-from-android-to-mac)
- Intel Unison, a free PC-phone bridge, shut down on June 30, 2025 per Dell/HP notices. Wikipedia says June 3, 2025, which conflicts. Select Lenovo PCs kept it until the end of 2025. The reason given was Intel cost-cutting. — [Dell notice](https://www.dell.com/support/kbdoc/en-us/000337603/intel-unison-end-of-service-announcement?lang=en); [Notebookcheck](https://www.notebookcheck.net/Intel-Unison-app-for-connecting-Android-and-iOS-devices-to-Windows-is-shutting-down-in-June.993223.0.html); [Wikipedia](https://en.wikipedia.org/wiki/Intel_Unison); [3DNews](https://3dnews.ru/1125402/konets-epohi-intel-zakrila-prilogenie-unison-dlya-sinhronizatsii-pk-i-smartfonov)

**AirDroid Personal (Sand Studio): legacy all-in-one, cloud + local, account required**
- Features: file and folder transfer, Android file management, remote control (incl. remote keyboard), remote camera with one-way audio, screen mirroring/recording, notification sync with quick reply, call management, and Find Phone (intruder capture, remote erase). — [AirDroid pricing page](https://www.airdroid.com/pricing/airdroid-personal/)
- Pricing (observed 2026-12-08): free, or Premium at $3.99/mo or $29.99/yr ($2.50/mo, "Best Value"). There is no lifetime tier on the page. A 10% promo banner is shown. — [AirDroid pricing](https://www.airdroid.com/pricing/airdroid-personal/)
- Free limits: 2 Android devices (paid: 3, expandable to 10). Remote-network transfer is capped at 30MB per file and 200MB total; paid raises this to 1GB per file and unlimited. Local-network transfer is unlimited on free. — [AirDroid pricing](https://www.airdroid.com/pricing/airdroid-personal/)
- Google Play: about 64.2M downloads, 3.81 rating from 629,916 ratings (chrome-stats). Gizmodo shows 3.9 from 633,485. AirDroid claims "500 million users," which is unverified. — [chrome-stats](https://chrome-stats.com/d/com.sand.airdroid); [Gizmodo](https://gizmodo.com/download/airdroid); [AirDroid reviews page](https://www.airdroid.com/reviews/airdroid-personal/)
- Trustpilot (web.airdroid.com): TrustScore 1.7/5, 44 reviews, 66% 1-star. The profile is unclaimed. Complaints cover connection and lag, cancellation and refund trouble, slow support, an antivirus flag on install, and full-file-access permission prompts. Praise covers local transfer and ease. — [Trustpilot](https://ie.trustpilot.com/review/web.airdroid.com)
- Privacy incident: in Dec 2016 Zimperium disclosed that AirDroid encrypted traffic with DES-ECB using a key hardcoded in the app, and that some data went over plain HTTP. Reports put exposure at 10M–50M+ users. The issue was disclosed to AirDroid in May 2016, and AirDroid later moved to HTTPS. — [Zimperium](https://zimperium.com/blog/analysis-of-multiple-vulnerabilities-in-airdroid); [SecurityWeek](https://www.securityweek.com/50-million-potentially-impacted-airdroid-vulnerabilities/); [Tom's Guide fix](https://www.tomsguide.com/us/airdroid-fixes-security-flaw,news-24008.html)
- Mac App Store presence and Mac-native quality were not verified (no MAS listing found in results). — Gap

**AirDroid Cast: screen mirroring**
- Premium tiers are quoted inconsistently: "Standard $2.50/mo," "Premium from $2.49/mo after a 3-day trial," $1.67/mo (SourceForge) and $3.99/mo (comparison page). Team plan is $359.99/yr. It receives up to 5 screens at once on Win/Mac. Android control is premium only. — [AirDroid Cast pricing](https://www.airdroid.com/pricing/airdroid-cast/); [SourceForge](https://sourceforge.net/software/product/AirDroid-Cast)

**Pushbullet (and Portal): stagnant**
- Pro launched in Nov 2015 at $4.99/mo or $39.99/yr. Previously free features (universal copy-paste, unlimited mirroring/SMS) moved behind the paywall, and free users were capped at 100 messages per month. — [Pushbullet blog](https://blog.pushbullet.com/2015/11/17/introducing-pushbullet-pro/); [Engadget](https://www.engadget.com/2015/11/17/pushbullets-pro-syncing-service-is-stuff-that-used-to-be-free/)
- 2026 pricing was not confirmed: pushbullet.com/pro failed to load. Courier comparison pages (2026) list an entry price of $4.99, unverified. — [Courier](https://www.courier.com/integrations/compare/pushbullet-vs-pusher-beams)
- Status: the Chrome extension was reportedly disabled after Chrome dropped Manifest V2 in 2025 and Pushbullet did not migrate. Reddit users report broken texting and unanswered support tickets. The Android app was reportedly updated in Aug 2025. — [Nerdschalk](https://nerdschalk.com/missing-pushbullet-chrome-extension-push-go-pushbullet/); [Reddit mirror r/PushBullet](https://reddit.sudovanilla.org/r/PushBullet); [Firefox add-on reviews](https://firefox.marketplace.browsertotal.com/en-GB/firefox/addon/pushbullet/reviews/?page=1)
- Android Authority's 10-year retrospective found notifications unreliable. It called Join more powerful but cluttered. — [Android Authority](https://www.androidauthority.com/pushbullet-10-years-later-3234987/)
- Pushbullet has no native Mac app. Mac users depend on the browser extension or third-party apps like Noti (github.com/jariz/Noti), which depends on Pushbullet. — [Noti GitHub](https://github.com/jariz/Noti/)
- Portal by Pushbullet: no 2025–2026 information found. — Gap

**Join by joaoapps: power-user, Tasker-centric, cloud (Google)**
- 30-day trial, then a one-time payment to unlock (Chrome Web Store listing). The exact current price was not confirmed. — [Chrome Web Store](https://chromewebstore.google.com/detail/join/flejfacjooompmliegamfbpjjdlhokhj)
- Desktop access is via a Chrome extension and a Windows app (older reports called it beta, without encryption). There is no native Mac app. Its distinguishing feature is deep Tasker integration. — [MSPowerUser](https://mspoweruser.com/tasker-developers-new-windows-10-app-lets-you-respond-to-android-interactive-notifications-in-your-action-centre); [Android Authority](https://www.androidauthority.com/pushbullet-10-years-later-3234987/)

**MacDroid (Electronic Team, Inc.): paid MTP/ADB file manager, Mac App Store + direct**
- Mounts Android in Finder over USB (MTP or ADB) or Wi-Fi. Needs no phone app for MTP. You can edit files in place. — [Mac App Store](https://apps.apple.com/us/app/id1476545828)
- Pricing: the free tier is Android→Mac only, and PRO adds bidirectional transfer. Direct: $19/yr or $34 lifetime ($49 list). MAS: $19.99/yr or $34.99 lifetime. One PRO license covers up to 5 Macs. Deal sites sell lifetime at $29.99. — [macdroid.app](https://macdroid.app/subscription/); [MAS](https://apps.apple.com/us/app/id1476545828); [StackSocial](https://stacksocial.com/sales/macdroid-pro-lifetime-subscription)
- MAS (US): version 2.10 released Jun 30 (year not shown), 21MB, macOS 11.5+. The US page shows "not enough ratings to display." Review complaints: a subscription "insulting for this simple kind of app," a cluttered Finder view, cache folder confusion, background uploads that can't be cancelled, and filename character failures. — [MAS](https://apps.apple.com/us/app/id1476545828)
- SEO: it dominates `site:apps.apple.com "Android File Transfer"` results (MacDroid occupies most of the top results). — [search observation](https://apps.apple.com/us/app/macdroid-manager-for-android/id1476545828?mt=12)

**Commander One PRO (Eltima/Electronic Team): file manager with MTP**
- MTP/Android mounting requires the PRO Pack, about $29.99 one-time (MAS lists PRO at $29.99, or €34.99 in Slovakia). It has a 15-day trial and a 5-pack for $99.99 (2019 data, stale). — [Phandroid 2019](https://phandroid.com/2019/01/16/commander-one-review-a-swiss-army-knife-for-file-management/amp/); [MAS PRO](https://apps.apple.com/us/app/commander-one-pro-ftp-cloud/id1035237815?mt=12&ls=1); [Eltima MTP](https://mac.eltima.com/mtp-file-transfer.html)
- Also on Setapp. — [Setapp](https://setapp.com/apps/commander-one)

**OpenMTP (free, open source): benchmark for paid MTP tools**
- Free and open source, supports Apple Silicon and Intel. A third-party listing shows v3.2.25 updated 2025-12-02 (unverified against GitHub). Note: "OpenMTP for ARM" on the MAS is a separate, unofficial app. — [openmtp.ganeshrvel.com](https://openmtp.ganeshrvel.com); [Gizmodo](https://gizmodo.com/download/openmtp); [MAS "OpenMTP for ARM"](https://apps.apple.com/app/id6754835025)

**Other MAS "Android File Transfer" alternatives (paid MTP)**
- Phone Mechanic (for Android): free read-only, PRO for transfers. MTPtransfer: $0.99, USB MTP. Also DroidSync, McDroid and My Files for Samsung Galaxy. Prices for most were not captured. — [Phone Mechanic MAS](https://apps.apple.com/us/app/id1599486428); [MTPtransfer MAS](https://apps.apple.com/us/app/mtptransfer/id6760402084); [DroidSync](https://apps.apple.com/ml/app/droidsync-android-manager/id6749570101); [McDroid](https://apps.apple.com/us/app/mcdroid/id1488201769)

**Setapp-listed utilities**
- SmoothDroid: USB/MTP bidirectional transfer (photos, video, music, APKs, folders), macOS 12+, standalone "from $9.00." — [Setapp SmoothDroid](https://setapp.com/apps/smoothdroid)
- AnyDroid (iMobie, at the anytrans-for-android URL): Wi-Fi Android→Mac transfer, promoted by Setapp as an Android File Transfer replacement. Setapp's Italian page lists $14.99/mo with a 7-day trial (likely the Setapp subscription price). — [Setapp AnyDroid](https://setapp.com/apps/anytrans-for-android); [Setapp how-to](https://setapp.com/how-to/transfer-photos-from-android-to-mac)
- Commander One is also on Setapp. MacDroid was not found on Setapp. — [Setapp](https://setapp.com/apps/commander-one)

**Wondershare (Dr.Fone, MobileTrans): high-price "phone manager" tools**
- Dr.Fone Phone Transfer (Mac): $39.95 perpetual ($59.95 list) or $99.95/yr. Dr.Fone Basic for Mac: $99.95/yr or $139.95 perpetual, covering 2 Macs and 1–5 devices. MobileTrans: $39.99/yr ($59.99 list), 1 computer and 5 devices, 7-day money-back. Licenses are platform-locked (Mac vs Windows). — [Dr.Fone Mac](https://drfone.wondershare.com/buy/drfone-mac-phone-switch.html); [Dr.Fone Basic Mac](https://drfone.wondershare.com/buy/drfone-mac-android-transfer.html); [MobileTrans Mac](https://mobiletrans.wondershare.com/buy/pricing-for-individuals-mac.html)

**QuickDrop (Leon Boettger): Quick Share protocol client for Apple devices, 2025 entrant**
- Sends and receives with Android via Google/Samsung Quick Share over Wi-Fi, end-to-end encrypted, no cloud. Supports clipboard send, trusted devices with auto-accept, and a share sheet. It is "an improved version of NearDrop" and not affiliated with Google or Samsung. — [MAS](https://apps.apple.com/us/app/quickdrop-android-transfer/id6740147178?mt=12)
- Pricing: free with a throttled speed. QuickDrop+ is $3.99/mo, $9.99/yr or $14.99 one-time and unlocks "unrestricted transfer speeds." — [MAS](https://apps.apple.com/us/app/quickdrop-android-transfer/id6740147178?mt=12)
- MAS: 4.7★ from 144 ratings, v5.5.4 on Nov 23 (year not shown, likely 2026). Universal across iOS, iPadOS, macOS 12+ and visionOS. Praise: fast, simple, works with Samsung. Complaint: transfers slow after the trial. — [MAS](https://apps.apple.com/us/app/quickdrop-android-transfer/id6740147178?mt=12)
- This is the strongest-rated MAS app found aimed squarely at Android→Mac transfer.

**EasyJoin (Panagiotis Spiropoulos): local, no account, freemium**
- Free: local Wi-Fi file transfer with no size caps, notification mirroring, and a Safari extension. Pro is $8.99 one-time and adds SMS read/reply/send from the Mac, universal clipboard, and remote file management. The listing mentions no calls. It claims P2P with E2E encryption, no account, and "Data Not Collected." — [MAS](https://apps.apple.com/app/id6752865855)
- MAS: v4.4.2 on Jul 11 (year not shown), 2.7MB (native), macOS 12+, and "not enough ratings." Two visible reviews report connection drops and freezing. — [MAS](https://apps.apple.com/app/id6752865855)

**Bounce Connect (indie, Deepak): Mac + Android, local, 2026**
- SMS with dual-SIM replies, call control (view, answer, mute, incl. WhatsApp calls, but no audio through the Mac), notification dismissal sync, universal clipboard, and files at a claimed 800–900 Mbps on Wi-Fi 6 with resume within 5 minutes. A "Smart Wi-Fi Lock" saves battery. It is fully local and encrypted. — [Product Hunt](https://www.producthunt.com/products/bounce-connect)
- Price: $10.99 one-time. Product Hunt (2026): #27 of the day, 80 upvotes, 0 reviews. Distributed via bounceconnect.app, with no MAS mention. The Android companion is on Play (com.bounce.connect). — [Product Hunt](https://www.producthunt.com/products/bounce-connect); [AppBrain](https://www.appbrain.com/app/bounce-companion/com.bounce.connect)

**Synqed (Kernel & Co.): Phone Link-style, 2026 entrant**
- Calls, SMS, notifications (per-app mute and profiles), clipboard and files. Pairing is by 6-digit code with "no account, no cloud, no relay server." The free Mac app needs macOS 14+. — [Play listing](https://play.google.com/store/apps/details?id=studio.synqed); [chrome-stats](https://chrome-stats.com/d/studio.synqed)
- Traction is tiny: 39 Play installs as of 2026-12-07. Created 2026-09-13, v1.0.14 updated 2026-12-01. Pricing was not listed. — [chrome-stats](https://chrome-stats.com/d/studio.synqed)

**AndroMeld (Ruoxin He): scrcpy-class mirroring + Finder integration, MAS**
- Finder sidebar mount with Quick Look, low-latency app mirroring with audio, multi-app windows, notifications, clipboard, handoff, APK install, USB or wireless ADB. v2.0.0 adds "Android Use" for AI agents to operate the phone. — [MAS](https://apps.apple.com/us/app/id6762439757)
- Pricing: $3.99/quarter, $10.99/yr or $21.99 lifetime. The free allowance resets weekly. macOS 15+, v2.0.0 on Oct 19 (year not shown), and not enough ratings. One review raises a privacy concern about the required companion APK. — [MAS](https://apps.apple.com/us/app/id6762439757)

**AirSync (sameerasw): open-source core + paid AirSync+**
- Notification mirroring into macOS Notification Center and clipboard sharing. Actionable notifications are listed as not yet done. — [awesome.ecosyste.ms](https://awesome.ecosyste.ms/projects/github.com%2Fsameerasw%2Fairsyncmac)
- AirSync+ is $2.49/mo or $50 one-time via Gumroad and adds Android/app mirroring, desktop mode, media and call controls, and a file browser. Android 11+. — [Gumroad](https://sameerasw.gumroad.com/l/airsyncplus); [developer site](https://sameerasw.netlify.app/airsync); [AlternativeTo](https://alternativeto.net/software/airsyncmac/about/)

**Droppy (Jordy Spruit): Mac shelf/notch utility that added Android (Nov 2026)**
- Droppy Companion (Android, free, no ads or IAP) was announced 2026-11-27. It mirrors the Mac clipboard with searchable history, sends files ("Beam"), pulls files ("File Tray"), syncs notes and controls Mac media. Pairing is by code with no account. It uses AES-256-GCM, connects directly on the same Wi-Fi and falls back to an encrypted relay otherwise. The phone clipboard is sent only when the user starts it, because of Android background clipboard limits. — [Digital Trends, 2026-11-30](https://digitaltrends.com/computing/mac-users-no-longer-have-to-jump-through-hoops-to-share-files-with-android); [AlternativeTo news](https://alternativeto.net/news/2026/11/droppy-lands-on-android-bringing-your-mac-s-clipboard-files-and-controls-to-your-phone/)
- The Mac app is $9.99 one-time for 2 Macs with a 3-day trial, macOS 14+. A quirk: Android phones show as "iPhones" in the device list. — [Digital Trends](https://digitaltrends.com/computing/mac-users-no-longer-have-to-jump-through-hoops-to-share-files-with-android)
- This is the "Dropover-like shelf app integrates phones" case the brief asked about.

**tomac**: mirrors notifications with two-way dismissal. Android 10+, macOS 14+. Pricing and ratings were not obtained. — [Play listing](https://play.google.com/store/apps/details?id=app.tomac.android)

**SMS-only Mac clients**
- NotiText: Google Messages in a native Mac app, with replyable banners, 2FA auto-copy, and a menu bar with recent chats. $12.99 one-time with a 3-day trial. Weak Product Hunt traction (0 upvotes, #89; mirror data, unverified). — [Product Hunt](https://www.producthunt.com/products/notitext); [hunted.space](https://www.hunted.space/product/notitext)
- Texty for Google Messages (Tunabelly): MAS, macOS 10.15+, listing dated March 2026 per search summary. Price not captured. — [MAS](https://apps.apple.com/app/texty-for-google-messages/id1538996043)

**Clipboard-only indies (2026)**: HiyokoClip (menu bar, no cloud, up to 10 devices, claims a workaround for Android 16 clipboard limits), Clipsync (E2E, Product Hunt Feb 2026), Clonlee (Product Hunt Jan 2026). — [DEV](https://dev.to/hiyoyok/i-built-a-mac-app-that-keeps-your-clipboard-in-sync-across-all-your-android-devices-5epg); [Product Hunt Clipsync](https://www.producthunt.com/products/clipsync-3); [Product Hunt Clonlee](https://www.producthunt.com/products/clonlee/launches)

**Send Anywhere (Estmob/Rakuten)**: cloud link + 6-digit key transfer. iOS "Remove Ads" is $14.99. Plus is about $5.99/mo (Capterra), with 50GB uploads, password links and no expiry. iOS rating 4.7 from 54.6K. No Mac-App-Store-specific listing was confirmed. — [Capterra](https://www.capterra.com/p/210250/Send-Anywhere/); [AppPricingLab](https://apppricinglab.com/app/apple/596642855); [AlternativeTo](https://alternativeto.net/software/send-anywhere/about)

**Blip (blip.net)**: free for personal use with unlimited size and P2P-style direct sending. Supports macOS 12.1+ and Android 9+. Paid business plans exist, but the price is unverified (AlternativeTo says $25–30/mo, and the official page returned 403). — [AlternativeTo](https://alternativeto.net/software/blip/about); [TidBITS 2024](https://tidbits.com/2024/09/06/appbits-use-blip-to-send-large-files-directly/); [Tom's Guide](https://www.tomsguide.com/phones/this-file-transfer-app-has-changed-my-life-im-annoyed-i-didnt-find-it-sooner)

**Feem**: Feem Pro licenses are per device count, valid 1 year and renewed manually (not auto-subscription) according to Feem's guide. AlternativeTo claims $5 perpetual, which conflicts. — [Feem guide](https://old.feem.io/help/feem-pro/); [AlternativeTo](https://alternativeto.net/software/feem/about)

**Zapya / SHAREit / Xender (ad-funded mass-market Android transfer apps)**
- SHAREit: Trend Micro (Feb 2021) found flaws allowing data leaks, possible RCE, and APK replacement via MITM. The vendor patched on 2021-02-19 after 3+ months of silence. India banned SHAREit in June 2020 alongside other Chinese apps, for unrelated national-security reasons. — [SecurityWeek](https://www.securityweek.com/several-vulnerabilities-found-popular-file-sharing-app-shareit); [Inc42](https://inc42.com/buzz/banned-in-india-chinese-app-shareit-said-to-have-data-privacy-flaws); [Android Authority](https://www.androidauthority.com/shareit-vulnerabilities-1201227/)
- Zapya was named among apps whose third-party ad SDKs could collect file information without consent. It was later cleaned up. — [PhoneArena](https://www.phonearena.com/news/delete-spying-android-apps-with-400-million-plus-installations_id147831)
- Zapya has a Mac/iOS App Store listing. — [MAS Zapya](https://apps.apple.com/us/app/zapya-file-transfer-tool/id1001064658)

**Screen mirroring tools**
- Vysor Pro: one third-party table (Feb 2026) lists $2.50/mo, $10/yr or $40 lifetime. Capterra says "from $2/mo." vysor.io/pricing returned 404. A reviewer called the upgrade flow "insanely obtuse." — [maqtoob](https://maqtoob.com/?p=7822); [Capterra](https://www.capterra.com/p/235009/Vysor/); [GetApp SG](https://www.getapp.sg/compare/2049465/2050433/apowermirror/vs/vysor)
- ApowerMirror: about $29.95/mo (Capterra), business from $79.95/yr, lifetime deals at $41.99. GetApp rating 4.3 from 23 reviews, vs Vysor 3.3 from 3. — [Capterra](https://www.capterra.com/p/202453/ApowerMirror/); [GetApp SG](https://www.getapp.sg/compare/2049465/2050433/apowermirror/vs/vysor); [PCWorld shop](https://shop.pcworld.com/sales/apowermirror-screen-mirroring-app-for-pc-iphone-android-and-tv-lifetime-subscription)

**Free/open-source baselines (context only)**: LocalSend is active, with 1.18.0 in Aug 2026 (CLI, Rust core) and 1.19.0 on 2026-11-24. It ranks #1 on AlternativeTo's Phone Link alternatives list. KDE Connect is the most-recommended OSS option for Mac+Android. — [UbuntuHandbook](https://ubuntuhandbook.org/index.php/2026/11/localsend-1-19-0-released-with-rpm-package-for-fedora-rhel-opensuse/); [AlternativeTo](https://alternativeto.net/software/your-phone/?p=3); [Yahoo Tech](https://tech.yahoo.com/apps/articles/mac-android-phone-app-120016830.html)

### Inferences
- The 2025–2026 entrants converge on one architecture: native Swift Mac app + Android companion, local P2P, pairing code instead of an account, "no cloud" privacy marketing, and a one-time price around $9–15. This is now the default positioning, not a differentiator.
- QuickDrop's 144 MAS ratings at 4.7★ make it the most-validated paid MAS app in the "AirDrop for Android" niche. Most other new entrants show "not enough ratings," which suggests small user bases.
- Quick Share↔AirDrop interop on flagships (Samsung S24+, Pixel 8a+) commoditizes basic phone→Mac file sending for high-end users. The remaining room is mid-range and older phones, large or folder transfers, speed, clipboard and notifications, and Mac-side ergonomics such as menu bar and Finder integration.

### Gaps
- Mac App Store ratings counts for MacDroid, EasyJoin and AndroMeld show "not enough ratings" on the US storefront. Global counts were not obtained.
- Play Store installs and ratings for Xender, SHAREit, Zapya, Send Anywhere, Feem, EasyJoin, Bounce, tomac and Droppy were not obtained (Play pages did not render).
- No 2025–2026 info was found for Portal by Pushbullet, Wormhole (wormhole.app), ShareDrop, Snapdrop/PairDrop commercial forks, AirServer (Android receive) or Microsoft Phone Link on Mac (none known to exist).
- No relevant Show HN or YC launch was found for "AirDrop for Android and Mac" or "Continuity for Android" in 2024–2026. Searches surfaced Product Hunt launches only.
- Official current prices for Pushbullet Pro, Join, Vysor and Blip business could not be fetched.

## Q2. Price point distribution and which apps make money

### Takeaway
Prices cluster in three bands. Free or ad-supported apps cover mass-market transfer (SHAREit, Xender, Zapya) and OSS (LocalSend, KDE Connect, OpenMTP). Indie one-time purchases run $9–15, sometimes with optional $2.49–3.99/mo or $9.99–10.99/yr subscriptions (QuickDrop, EasyJoin, Bounce, Droppy, NotiText, AndroMeld, Commander One at about $30). Legacy suites sell subscriptions at $19–40/yr (AirDroid $29.99/yr, MacDroid $19/yr, Pushbullet $39.99/yr, MobileTrans $39.99/yr), and Wondershare charges up to $99.95–139.95. AirDroid is the only clearly large revenue business. The rest appear small or indie scale.

### Cited Findings
- AirDroid Personal: $3.99/mo, $29.99/yr. — [AirDroid](https://www.airdroid.com/pricing/airdroid-personal/)
- MacDroid: $19/yr or $34 lifetime direct, $19.99 or $34.99 on the MAS. — [macdroid.app](https://macdroid.app/subscription/); [MAS](https://apps.apple.com/us/app/id1476545828)
- QuickDrop+: $3.99/mo, $9.99/yr or $14.99 once. — [MAS](https://apps.apple.com/us/app/quickdrop-android-transfer/id6740147178?mt=12)
- EasyJoin Pro: $8.99 once. — [MAS](https://apps.apple.com/app/id6752865855)
- Bounce Connect: $10.99 once. — [Product Hunt](https://www.producthunt.com/products/bounce-connect)
- Droppy: $9.99 once (2 Macs). — [Digital Trends](https://digitaltrends.com/computing/mac-users-no-longer-have-to-jump-through-hoops-to-share-files-with-android)
- NotiText: $12.99 once. — [hunted.space](https://www.hunted.space/product/notitext)
- AndroMeld: $3.99/qtr, $10.99/yr or $21.99 lifetime. — [MAS](https://apps.apple.com/us/app/id6762439757)
- AirSync+: $2.49/mo or $50 once. — [Gumroad](https://sameerasw.gumroad.com/l/airsyncplus)
- Commander One PRO: about $29.99 once. — [MAS](https://apps.apple.com/us/app/commander-one-pro-ftp-cloud/id1035237815?mt=12&ls=1)
- SmoothDroid: from $9. — [Setapp](https://setapp.com/apps/smoothdroid)
- Dr.Fone (Mac) Phone Transfer: $39.95 perpetual or $99.95/yr. Dr.Fone Basic Mac: $139.95 perpetual. MobileTrans: $39.99/yr. — [Dr.Fone](https://drfone.wondershare.com/buy/drfone-mac-phone-switch.html); [Dr.Fone Basic](https://drfone.wondershare.com/buy/drfone-mac-android-transfer.html); [MobileTrans](https://mobiletrans.wondershare.com/buy/pricing-for-individuals-mac.html)
- Pushbullet Pro: $4.99/mo or $39.99/yr (2015, still cited in 2026). — [Pushbullet blog](https://blog.pushbullet.com/2015/11/17/introducing-pushbullet-pro/); [Courier](https://www.courier.com/integrations/compare/pushbullet-vs-pusher-beams)
- Vysor Pro: about $2.50/mo, $10/yr or $40 lifetime (third-party). — [maqtoob](https://maqtoob.com/?p=7822)
- Send Anywhere: Plus about $5.99/mo, Remove Ads $14.99. — [Capterra](https://www.capterra.com/p/210250/Send-Anywhere/); [AppPricingLab](https://apppricinglab.com/app/apple/596642855)
- Blip: free for personal use. Business plan pricing is unverified ($25–30/mo per AlternativeTo). — [AlternativeTo](https://alternativeto.net/software/blip/about)
- Scale indicators: AirDroid has about 64M Play downloads and about 630K ratings. Synqed has 39 installs. Bounce has 80 Product Hunt upvotes. QuickDrop has 144 MAS ratings. — [chrome-stats AirDroid](https://chrome-stats.com/d/com.sand.airdroid); [chrome-stats Synqed](https://chrome-stats.com/d/studio.synqed); [Product Hunt](https://www.producthunt.com/products/bounce-connect); [MAS QuickDrop](https://apps.apple.com/us/app/quickdrop-android-transfer/id6740147178?mt=12)

### Inferences
- Rough distribution across about 25 paid or freemium products profiled: about 40% one-time only, about 30% subscription only, about 30% hybrid (sub plus lifetime). The hybrid model (QuickDrop, MacDroid, AndroMeld, AirSync) appears to be the 2025–2026 indie norm.
- Users anchor on a one-time price for "simple" utilities. MacDroid reviewers explicitly resent the subscription ([MAS](https://apps.apple.com/us/app/id1476545828)), and AndroMeld reviews praise the one-time option ([MAS](https://apps.apple.com/us/app/id6762439757)).
- Likely money-makers by evidence of scale: AirDroid (multi-product, business line), Wondershare (high ARPU and heavy SEO), Electronic Team (MacDroid and Commander One, owning MAS search), and possibly QuickDrop (ratings volume). Revenue numbers were not found.

### Gaps
- No revenue or Sensor Tower/Appfigures estimates were found for any product.

## Q3. Table stakes vs differentiators

### Takeaway
In late 2026, table stakes for a new Mac↔Android app are: local Wi-Fi file transfer in both directions with no size cap, no account (pairing code or QR), a native Mac app, text clipboard sync, and notification mirroring. Differentiators include SMS reply and call control, image clipboard sync, screen and app mirroring with input control, Finder/MTP mounting, measured high transfer speed with resume, battery-aware background behaviour, and remote (off-LAN) relay.

### Cited Findings
- Local, no-account, E2E encryption is claimed by nearly all 2025–2026 entrants: EasyJoin ("no email sign-up"), Synqed ("no account, no cloud, no relay server"), Bounce ("fully local, encrypted, cloud-free"), Droppy (pairing code, AES-256-GCM) and QuickDrop ("no cloud"). — [EasyJoin](https://apps.apple.com/app/id6752865855); [Synqed](https://play.google.com/store/apps/details?id=studio.synqed); [Bounce](https://www.producthunt.com/products/bounce-connect); [Droppy](https://digitaltrends.com/computing/mac-users-no-longer-have-to-jump-through-hoops-to-share-files-with-android); [QuickDrop](https://apps.apple.com/us/app/quickdrop-android-transfer/id6740147178?mt=12)
- SMS from Mac is gated as a Pro feature in EasyJoin and is a headline feature in Bounce, Synqed and NotiText. Call control exists in Bounce (no audio) and Synqed. — [EasyJoin](https://apps.apple.com/app/id6752865855); [Bounce](https://www.producthunt.com/products/bounce-connect); [NotiText](https://www.producthunt.com/products/notitext)
- Actionable notifications (reply) are missing in AirSync ("not yet done"). AirDroid offers quick reply. — [AirSync](https://awesome.ecosyste.ms/projects/github.com%2Fsameerasw%2Fairsyncmac); [AirDroid](https://www.airdroid.com/pricing/airdroid-personal/)
- Clipboard: the Android background clipboard restriction forces user-initiated phone→Mac sends (Droppy). HiyokoClip claims a workaround on Android 16. No profiled source explicitly advertised image clipboard sync. — [Digital Trends](https://digitaltrends.com/computing/mac-users-no-longer-have-to-jump-through-hoops-to-share-files-with-android); [DEV](https://dev.to/hiyoyok/i-built-a-mac-app-that-keeps-your-clipboard-in-sync-across-all-your-android-devices-5epg)
- Speed as a marketed differentiator: Bounce claims 800–900 Mbps on Wi-Fi 6 with resume. QuickDrop throttles free-tier speed as its paywall. Blip markets "You've never sent files this fast." — [Bounce](https://www.producthunt.com/products/bounce-connect); [QuickDrop](https://apps.apple.com/us/app/quickdrop-android-transfer/id6740147178?mt=12); [blip.net](https://blip.net/)
- Mirroring and control: AndroMeld (multi-app windows, Mac Dictation, AI "Android Use"), AirSync+ (app mirror, desktop mode), AirDroid (remote control, camera) and Vysor/ApowerMirror. — [AndroMeld](https://apps.apple.com/us/app/id6762439757); [AirSync+](https://sameerasw.gumroad.com/l/airsyncplus); [AirDroid](https://www.airdroid.com/pricing/airdroid-personal/)
- Finder integration and MTP: MacDroid, AndroMeld (Finder sidebar, Quick Look), Commander One and SmoothDroid. — [MacDroid](https://apps.apple.com/us/app/id1476545828); [AndroMeld](https://apps.apple.com/us/app/id6762439757)
- Battery: Bounce's "Smart Wi-Fi Lock" is the only explicit battery feature seen. — [Bounce](https://www.producthunt.com/products/bounce-connect)
- Find Phone and remote erase appear only in AirDroid. — [AirDroid](https://www.airdroid.com/pricing/airdroid-personal/)
- Off-LAN relay: AirDroid (cloud, metered on free), Droppy (encrypted relay), and QuickDrop ("transfer without shared Wi-Fi"). — [AirDroid](https://www.airdroid.com/pricing/airdroid-personal/); [Droppy](https://digitaltrends.com/computing/mac-users-no-longer-have-to-jump-through-hoops-to-share-files-with-android); [QuickDrop](https://apps.apple.com/us/app/quickdrop-android-transfer/id6740147178?mt=12)

### Inferences
- Because Quick Share↔AirDrop now covers flagship phone→Mac sending for free, plain file send is table stakes or commoditized. Value moves to the bundle (clipboard, notifications, SMS), reliability, and speed on large or multi-file transfers.
- No product found combines all of the following: a native menu-bar Mac app, image clipboard sync, verified transfer speed, folder support, and no account. That is a possible gap, but it was not exhaustively verified.

### Gaps
- No independent speed benchmarks comparing these apps were found.
- Image clipboard support per app was not confirmed from listings.

## Q4. Recurring complaints and praise

### Takeaway
Complaints cluster around unreliable connections and background behaviour, subscription resentment and cancellation friction, data and size caps on free tiers, ads and SDK privacy issues (mass-market apps), trust in companion APKs and permissions, poor support, and abandonment (Pushbullet). Praise centres on local transfer, simplicity, speed and one-time pricing.

### Cited Findings
- Connection reliability: EasyJoin reviews (drops, freezing), AirDroid Trustpilot (lag, failed connects, failed calls) and MacDroid (Nintendo Switch glitches). — [EasyJoin MAS](https://apps.apple.com/app/id6752865855); [Trustpilot](https://ie.trustpilot.com/review/web.airdroid.com); [MacDroid MAS](https://apps.apple.com/us/app/id1476545828)
- Subscription and billing: MacDroid subscription called "insulting." AirDroid trial cancellation failures and refused refunds. — [MacDroid MAS](https://apps.apple.com/us/app/id1476545828); [Trustpilot](https://ie.trustpilot.com/review/web.airdroid.com)
- Free caps: AirDroid's 30MB per file and 200MB remote limits. AndroMeld's free limit called "too restrictive." QuickDrop slows after the trial. — [AirDroid](https://www.airdroid.com/pricing/airdroid-personal/); [AndroMeld MAS](https://apps.apple.com/us/app/id6762439757); [QuickDrop MAS](https://apps.apple.com/us/app/quickdrop-android-transfer/id6740147178?mt=12)
- Permissions and trust: AndroMeld's companion APK "could compromise data." AirDroid's full-file-access prompts and an antivirus flag. Synqed's high-risk permissions (SMS, calls, files) per chrome-stats. — [AndroMeld MAS](https://apps.apple.com/us/app/id6762439757); [Trustpilot](https://ie.trustpilot.com/review/web.airdroid.com); [chrome-stats Synqed](https://chrome-stats.com/d/studio.synqed)
- Security history: AirDroid (2016 hardcoded DES key), SHAREit (2021 RCE/MITM) and Zapya (ad-SDK data collection). — [Zimperium](https://zimperium.com/blog/analysis-of-multiple-vulnerabilities-in-airdroid); [SecurityWeek](https://www.securityweek.com/several-vulnerabilities-found-popular-file-sharing-app-shareit); [PhoneArena](https://www.phonearena.com/news/delete-spying-android-apps-with-400-million-plus-installations_id147831)
- Abandonment: Pushbullet's Chrome extension disabled after MV2, SMS broken, support silent. Intel Unison shut down. — [Nerdschalk](https://nerdschalk.com/missing-pushbullet-chrome-extension-push-go-pushbullet/); [Reddit mirror](https://reddit.sudovanilla.org/r/PushBullet); [Tom's Hardware](https://www.tomshardware.com/software/intel-discontinues-unison-app-for-connecting-pcs-and-smartphones)
- UI clutter: MacDroid's Finder view and Join's cluttered interface. — [MacDroid MAS](https://apps.apple.com/us/app/id1476545828); [Android Authority](https://www.androidauthority.com/pushbullet-10-years-later-3234987/)
- Support: AirDroid support took days, or more than a month without resolution. — [Trustpilot](https://ie.trustpilot.com/review/web.airdroid.com)
- Upgrade UX: Vysor's upgrade called "insanely obtuse." — [GetApp SG](https://www.getapp.sg/compare/2049465/2050433/apowermirror/vs/vysor)
- Praise: "data is transferred locally" (AirDroid). QuickDrop is "fast, simple, connected immediately to Samsung." Bounce users praise the local approach, battery saving and speed. AndroMeld users praise the one-time purchase. — [Trustpilot](https://ie.trustpilot.com/review/web.airdroid.com); [QuickDrop MAS](https://apps.apple.com/us/app/quickdrop-android-transfer/id6740147178?mt=12); [Bounce PH](https://www.producthunt.com/products/bounce-connect); [AndroMeld MAS](https://apps.apple.com/us/app/id6762439757)

### Inferences
- "Unreliable background connection" is the most product-agnostic complaint. It probably stems from Android background execution limits and Wi-Fi sleep, and is the hardest problem for every entrant.
- Ads and battery-drain complaints specific to Xender, SHAREit and Zapya could not be sourced for 2025–2026. The ad-heavy reputation is well known but unverified here.

### Gaps
- Reddit r/macapps and r/Android threads could not be fetched directly. Sentiment from those communities is under-represented.
- Battery-drain complaints were not found with citations for specific products.

## Q5. SEO and App Store presence for "android file transfer mac" / "airdrop android mac"

### Takeaway
On the Mac App Store, the "Android File Transfer" query space is dominated by MacDroid (Electronic Team), followed by a long tail of small MTP apps. For "AirDrop Android Mac," the web search space is now dominated by Google's own Quick Share↔AirDrop news coverage. App-wise, QuickDrop, EasyJoin and LocalSend are the visible names. Vendors with content-marketing engines (AirDroid, Setapp/MacPaw, Wondershare, Coolmuster) rank for how-to queries.

### Cited Findings
- `site:apps.apple.com "Android File Transfer"`: MacDroid occupies most results across many country storefronts, followed by Phone Mechanic, MTPtransfer, McDroid, EasyJoin, DroidSync, My Files for Samsung Galaxy and Zapya. — [MAS MacDroid](https://apps.apple.com/us/app/id1476545828); [Phone Mechanic](https://apps.apple.com/us/app/id1599486428); [MTPtransfer](https://apps.apple.com/us/app/mtptransfer/id6760402084); [Zapya](https://apps.apple.com/us/app/zapya-file-transfer-tool/id1001064658)
- QuickDrop uses localized keyword-rich titles: "QuickDrop - Android Transfer" (US), "QuickDrop - Share from Android", and "Android 전송" (KR). The QuickShare Receiver MAS app also targets "Quick Share" queries. — [MAS US](https://apps.apple.com/us/app/quickdrop-android-transfer/id6740147178?mt=12); [MAS KR](https://apps.apple.com/kr/app/quickdrop-android-%EC%A0%84%EC%86%A1/id6740147178?uo=4); [QuickShare Receiver](https://apps.apple.com/us/app/quickshare-receiver/id6751060814)
- EasyJoin's subtitle markets itself as "the ultimate local AirDrop alternative for Android." Synqed's Play title variant is "Synqed – Airdrop for Android." — [EasyJoin MAS](https://apps.apple.com/app/id6752865855); [chrome-stats](https://chrome-stats.com/d/studio.synqed)
- A query for "AirDrop for Android Mac app" returns mainly Google Quick Share↔AirDrop news (MacRumors, 9to5Google, BGR, Android Central), plus EasyJoin and LocalSend. — [9to5Google device list](https://9to5google.com/2026/06/03/android-airdrop-list-of-supported-devices/); [TechRadar LocalSend](https://www.techradar.com/phones/this-free-app-gives-android-phones-airdrop-style-file-transfer-powers-and-it-even-works-with-mac)
- AirDroid runs SEO content for "android texting on mac." Setapp publishes "transfer photos from Android to Mac" pushing AnyDroid. Coolmuster and Wondershare publish similar guides. — [AirDroid blog](https://www.airdroid.com/file-transfer/android-texting-on-mac/); [Setapp](https://setapp.com/how-to/transfer-photos-from-android-to-mac); [Coolmuster](https://www.coolmuster.com/android/send-and-receive-android-messages-on-mac.html)
- AlternativeTo's Phone Link alternatives list ranks LocalSend first. — [AlternativeTo](https://alternativeto.net/software/your-phone/?p=3)

### Inferences
- Product names that embed "Android" (MacDroid, AndroMeld, "Android Transfer" subtitles) capture MAS search. A new entrant without "Android" or "Transfer" in its MAS title or subtitle will struggle on those queries.
- Because Google's interop now owns the "AirDrop Android" news cycle, indie apps are positioning around "Quick Share for Mac" (QuickDrop, NearDrop) and "Phone Link for Mac" (Synqed, Bounce) instead.

### Gaps
- No keyword-rank data (Appfigures, Sensor Tower, AppTweak) was accessible. MAS search-result order was inferred from web search, not from an actual in-store search.
- Google web SERP rankings for "android file transfer mac" were not directly captured.
