# LumaPlay Android

<p align="left">
  <strong>🇺🇸 English</strong> | <a href="README.pt-BR.md">🇧🇷 Português (Brasil)</a>
</p>

Native open-source media player for **Android (Smartphones, Tablets, Android TV, Google TV, Fire Stick & Android Projectors)** built with **Kotlin + Jetpack Compose + Media3 (ExoPlayer)** with **Xtream Codes** API support.

> Looking for the web version for **Hisense Smart TVs (VIDAA OS)** with Docker, Cloudflare Workers, or OpenWrt self-hosting? Check out the companion repository: **[fksegundo/LumaPlay-TV](https://github.com/fksegundo/LumaPlay-TV)**.

> **Legal Disclaimer:** **LumaPlay** is strictly an open-source media player / Xtream Codes client. This repository does **not** provide, host, distribute, or promote any IPTV playlists, channels, movies, TV shows, or copyrighted content. Users are solely responsible for supplying their own legally authorized server credentials.

---

## Screenshots

### Android TV / Projectors
| Profile Selector | Offline Downloads & Top Bar |
| :---: | :---: |
| ![Profile Selector](docs/screenshots/tv-profiles.png) | ![Offline Downloads](docs/screenshots/tv-downloads.png) |

### Smartphone (Portrait)
<p align="center">
  <img src="docs/screenshots/mobile-login.png" alt="Xtream Codes Login (Mobile)" width="280" />
</p>

---

## Key Features

### Adaptive UI (Touch + D-Pad Remote Control)
- **Smartphone (Portrait):** compact top bar + bottom navigation bar.
- **Tablet / Landscape / Android TV / Projectors:** unified single-row top bar with live clock, full D-Pad remote navigation, high-contrast focus rings, and an accessible season selector.
- **Hierarchical Back navigation:** cleanly steps back through detail screens and tabs, requiring a **double-press Back** (*"Press Back again to exit"*) on the root screen to prevent accidental exits.

### Multi-Profile & Parental Controls
- *"Who's Watching?"* home screen with isolated watch history, favorites, **Continue Watching**, and preferences per profile.
- **Kids Profile:** curated allowlist (editable in Settings) combined with a precompiled safety regex blocklist.

### Catalog, Metadata & Smart Continue Watching
- **Smart Continue Watching:** resumes at the exact episode and timestamp where you stopped — or automatically advances to the **next episode** when the previous one is completed (`>= 90%`).
- Category filter bars, sorting (*Default*, *Recent*, *Top Rated*, *A–Z*), global search, 30-minute disk catalog cache, and Coil image caching (RAM + 120 MB disk).
- Episode synopses and ratings via **TVMaze** (automatic) with optional **TMDB** and **OMDb (IMDb)** API keys.

### Native Media3 / ExoPlayer
- Unified Jetpack Compose overlay designed for both **touch** and **D-Pad remote control**, with auto-hide during playback:
  - Progress bar with **progressive D-Pad acceleration** (`10s → 30s → 60s → 120s`);
  - **Previous / Next Episode**, `-10s`, `Play/Pause`, `+10s`, automatic **"Next Episode"** banner in the last 20 seconds, and **auto-play** on episode end;
  - **Skip Intro / Recap / Outro** (AniSkip + IntroDB) with a direct **OK** remote shortcut;
  - Resolution badge (`4K UHD`, `1080p FHD`, `720p HD`), **"Ends at HH:MM"** forecast, and live clock;
  - **Aspect Ratio**, **Audio Track**, and **Subtitle Track** selection with preferred language persistence;
  - **TiviMate-style Live TV:** fast channel zapping (`▲`/`▼` or `CH+`/`CH-`), **side Mini Channel List** with Favorites toggle (`◀` or `☰ Canais`), and automatic reconnect on stream drops.
- **Cast / Mirror:** automatic **DLNA/UPnP** TV discovery on Wi-Fi + direct shortcut to Android **Smart View / Cast**.
- **Picture-in-Picture (PiP):** floating window with Play/Pause and `±10s` remote actions.
- **Offline Downloads:** background downloads via Android `DownloadManager` with automatic offline mode when disconnected.

---

## Project Structure

- `app/src/main/java/com/lumaplay/app/data/` — Xtream client with disk cache, `ProfileStore`, `KidsFilter`, `SkipIntroService` (AniSkip/IntroDB/TMDB/TVMaze/OMDb), `DownloadStore`, and `TwitchResolver`.
- `app/src/main/java/com/lumaplay/app/player/` — `PlayerActivity` (ExoPlayer + TV/Touch Overlay + PiP + Cast + Mini Channel List), `PlayerSession`, `DlnaCaster`, and `KickEmbedActivity`.
- `app/src/main/java/com/lumaplay/app/ui/` — Adaptive Compose screens (`Screens.kt`) and vector branding/theme (`Theme.kt`).
- `.github/workflows/build-apk.yml` — Automated debug APK builds on pushes to `main`.
- `.github/workflows/release.yml` — Automated signed **GitHub Release** builds + `SHA256SUMS.txt` on `v*` tags.

---

## Building Locally

Prerequisites: **JDK 17**, **Gradle 8.9**, and **Android SDK 35**.

```bash
# Build debug APK
gradle assembleDebug

# Install via ADB (USB or Wi-Fi)
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Signed Release Build (Optional)
Create a local `.env` file (ignored by git) with your keystore details:

```env
KEYSTORE_PATH=/path/to/your-keystore.jks
KEYSTORE_ALIAS=lumaplay
KEYSTORE_PASS=your-password
KEY_PASS=your-password
```

```bash
set -a && source .env && set +a
gradle assembleRelease -x lintVitalRelease
zipalign -f -p 4 app/build/outputs/apk/release/app-release-unsigned.apk /tmp/aligned.apk
apksigner sign \
  --ks "$KEYSTORE_PATH" \
  --ks-key-alias "$KEYSTORE_ALIAS" \
  --ks-pass "pass:$KEYSTORE_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --out LumaPlay-release.apk /tmp/aligned.apk
```

---

## License

Distributed under the **MIT License**. See [LICENSE](LICENSE) for details.
