# Sahl Hub (`com.sahl.hub`)

Official lightweight updater and catalog for the **Sahl Suite** of Android apps.

## Features
- **Hybrid Catalog:** Bundles all 20 Sahl apps (including Sahl Hub itself) and syncs `catalog.json` from GitHub so new Sahl apps appear automatically.
- **Cryptographic Verification:** Verifies every downloaded APK against the release's `SHA256SUMS.txt` / `SHA256SUMS` checksum **and** pins the `CN=Sahl Apps` signing certificate fingerprint (`29:74:9F:66:4C:0B:22:34:98:14:F7:10:F6:D8:56:FB:3D:85:7B:15:B9:E8:A2:17:CB:FA:4B:74:E6:6C:79:BE`) before handing off to Android's package installer.
- **Rate-Limit Resilient:** Uses HTTP `ETag` conditional requests (`304 Not Modified` uses 0 API quota) with an automatic zero-rate-limit GitHub web fallback and optional personal token support.
- **Smart APK Selection:** Automatically picks the matching ABI split (e.g., `arm64-v8a` for `SahlPDF`) or specific target APK (`SahlTV.apk` for `SahlTV-Launcher`).
- **Background Notifications:** Periodic WorkManager update checks with Wi-Fi-only and interval controls (6h / 12h / 24h).
- **Bilingual & Edge-to-Edge:** Native English (LTR) and Arabic (RTL) UI in the Sahl Emerald & Gold palette with full Android 15+ (`targetSdk 35`) safe-area WindowInsets.
- **Play Protect Hygiene:** Uses explicit `<queries>` for Sahl package visibility instead of `QUERY_ALL_PACKAGES`.

## Adding Future Sahl Apps
Add an entry to `catalog.json` (and keep `app/src/main/assets/catalog.json` in sync). Existing Sahl Hub installs will discover the new app on their next refresh.
