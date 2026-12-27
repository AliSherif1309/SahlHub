<div align="center">

<img src="docs/banner.svg" alt="Sahl Hub · سهل هب" width="100%"/>

<br/><br/>

[![Latest Release](https://img.shields.io/github/v/release/AliSherif1309/SahlHub?label=Latest%20Release&color=0B5D4B&style=for-the-badge)](https://github.com/AliSherif1309/SahlHub/releases/latest)
![License](https://img.shields.io/badge/License-Open%20Source-1E8A70?style=for-the-badge)
![Android API](https://img.shields.io/badge/Android-API%2026%E2%80%9335-073D32?style=for-the-badge)
![Kotlin](https://img.shields.io/badge/Kotlin-1.9.24-D4AF37?style=for-the-badge&labelColor=073D32)
![Zero Ads](https://img.shields.io/badge/Privacy-Zero%20Ads-0B5D4B?style=for-the-badge)

</div>

---

**Sahl Hub (`سهل هب`)** is the official lightweight updater and catalog for verified **Sahl Apps** (`com.sahl.hub`). It verifies every downloaded APK against `SHA256SUMS.txt` and pins the unified `CN=Sahl Apps` signing certificate before install.

> **سهل هب:** متجر وتحديثات تطبيقات سهل الموثّقة — يتحقق تلقائياً من بصمة `SHA-256` وشهادة التوقيع `CN=Sahl Apps` قبل التثبيت، مع فحص خفيف للبطارية ودعم كامل للعربية والإنجليزية (RTL/LTR) بهوية الزمرد الداكن والذهب بدون أي إعلانات.

---

## ✨ Highlights · أبرز المميزات

| Feature | What it gives you |
|---|---|
| 🏪 **3-Tab Storefront & Quick Setup Packs** | Dedicated **Store**, **Updates**, and **My Apps** navigation with Arabic-normalized search, smart/recency/size sorting, bespoke offline app icons, and 1-tap **Quick Setup Packs** (Essentials, Productivity, Communication, Media). |
| 🚀 **Live Unified Install Queue** | Tap any apps to enqueue sequentially with live speed (`MB/s`), MB progress, per-app or full cancellation, **Retry Failed**, and automatic Sahl Hub self-update ordering last. |
| 📜 **Markdown Changelogs & Version History** | Formatted **What's New** previews right on update cards plus on-demand **Version History** to inspect older releases and install verified previous versions. |
| 🔐 **Live Suite Security & Cryptographic Verification** | Audits every installed Sahl app against the pinned `CN=Sahl Apps` signing key on-device, warns before incompatible key updates, verifies `SHA256SUMS.txt`, and supports seamless Android 12+ updates. |
| 📦 **Hybrid & Auto-Discovery Catalog** | Combines bundled `catalog.json`, remote GitHub catalog sync, and ETag-cached auto-discovery of newly published `AliSherif1309/Sahl*` repos with zero-rate-limit web fallback. |
| 🔗 **Dynamic Sahl Union Detection** | Detects installed Sahl apps via `com.sahl.action.UNION_APP` and explicit `<queries>` with zero `QUERY_ALL_PACKAGES` permission, plus live install/uninstall sync and **Share My Suite** export. |
| 🔋 **Battery-Safe Background Checks** | Defaults to **Daily (24h)**, **Wi-Fi Only**, and `requiresBatteryNotLow`, checking **only installed apps** and posting Emerald/Gold `SahlNotif` cards that deep-link straight to Updates. |
| 🌙 **Bilingual & Calm** | Arabic & English interface (RTL/LTR), bundled offline **Thmanyah** typography, numeral style (`١٢٣` / `123`), and classic Sahl Dark-Emerald & Gold theme. |

---

## 📲 Install & Update

### 1. SahlHub (Self-Updating)
- **Sahl Hub** checks for new releases of itself and all installed Sahl apps so you stay up to date in one tap.

### 2. GitHub Releases
1. Tap **[Latest Release](https://github.com/AliSherif1309/SahlHub/releases/latest)** above and download `SahlHub-v*.apk`.
2. Verify the APK SHA-256 checksum against `SHA256SUMS.txt` attached to the release.
3. Open the downloaded `.apk` on your Android device (Android 8.0+ / API 26+) to install.

### 3. Obtainium
Track signed releases automatically in **[Obtainium](https://github.com/ImranR98/Obtainium)**:
- **App Source URL:** `https://github.com/AliSherif1309/SahlHub`
- **APK Asset Pattern:** `SahlHub-v.*\.apk`

### Signing Key Transparency
- **Package ID:** `com.sahl.hub`
- **Release Signer:** `CN=Sahl Apps`
- **SHA-256 Fingerprint:** `29:74:9F:66:4C:0B:22:34:98:14:F7:10:F6:D8:56:FB:3D:85:7B:15:B9:E8:A2:17:CB:FA:4B:74:E6:6C:79:BE`

---

## 🛠️ Build & Test

Requires JDK 17 and Android SDK 35 (`minSdk = 26`, `targetSdk = 35`):

```bash
./gradlew assembleDebug
```

---

## 🌿 The Sahl Apps Family · عائلة تطبيقات سهل

A calm, ad-free, bilingual (**Arabic & English**) suite of everyday Android apps crafted in **Dark Emerald & Gold**:

| App | Purpose |
|---|---|
| [Sahl Hub](https://github.com/AliSherif1309/SahlHub) | Verified catalog & updater for the Sahl suite |
| [Sahl Adhan](https://github.com/AliSherif1309/SahlAdhan) | Offline prayer times, adhan alerts & widgets |
| [Sahl Qibla](https://github.com/AliSherif1309/SahlQibla) | Qibla compass & orientation |
| [Sahl Clock](https://github.com/AliSherif1309/SahlClock) | Alarms, Fajr prayer-linked alarms, world clock, timer & stopwatch |
| [Sahl Calendar](https://github.com/AliSherif1309/SahlCalendar) | Dual Gregorian & Hijri (Umm al-Qura) calendar |
| [Sahl Weather](https://github.com/AliSherif1309/SahlWeather) | Weather, Gulf dust & air quality via Open-Meteo |
| [Sahl Calc](https://github.com/AliSherif1309/SahlCalc) | Zero-permission scientific calculator & unit converter |
| [Sahl Recorder](https://github.com/AliSherif1309/SahlRecorder) | Offline AAC/M4A voice recorder with waveform & bookmarks |
| [Sahl Tasks](https://github.com/AliSherif1309/SahlTasks) | Offline task, habit & focus manager |
| [Sahl Notes](https://github.com/AliSherif1309/SahlNotes) | Offline-first dark-emerald notes & checklists |
| [Sahl Bookmarks](https://github.com/AliSherif1309/SahlBookmarks) | Lightweight Share-to-Save inbox |

Also in the family: [Sahl Theme](https://github.com/AliSherif1309/SahlHome) · [Sahl Phone](https://github.com/AliSherif1309/SahlPhone) · [Sahl Contacts](https://github.com/AliSherif1309/SahlContacts) · [Sahl Messages](https://github.com/AliSherif1309/SahlMessages) · [Sahl Voice](https://github.com/AliSherif1309/SahlVoice) · [Sahl Camera](https://github.com/AliSherif1309/SahlCamera) · [Sahl Gallery](https://github.com/AliSherif1309/SahlGallery) · [Sahl Files](https://github.com/AliSherif1309/SahlFiles) · [Sahl PDF](https://github.com/AliSherif1309/SahlPDF) · [Sahl Maps](https://github.com/AliSherif1309/SahlMaps) · [Sahl Tools](https://github.com/AliSherif1309/SahlTools) · [Sahl Sync](https://github.com/AliSherif1309/SahlSync) · [Sahl Kids](https://github.com/AliSherif1309/SahlKids) · [Sahl TV](https://github.com/AliSherif1309/SahlTV-Launcher)

---

## 📄 License

Part of the **Sahl Apps** open-source suite by Aly Sherif. See repository history for licensing details.
