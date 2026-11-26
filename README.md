# Foggy Boxes for Android

An Android recreation of **Foggy Boxes**, the classic steamed-window Dots & Boxes puzzle game from [After Dark Games (1998)](https://en.wikipedia.org/wiki/After_Dark_(software)). Draw lines in the condensation on a fogged-up windowpane, claim boxes to wipe the fog clear, chain captures for extra turns, and outscore your opponent.

## Features

- **Play vs. AI** — Three difficulty tiers:
  - **Easy** — Relaxed play for quick warm-up rounds.
  - **Medium** — Grabs available boxes and avoids handing over easy 3-sided setups.
  - **Hard** — Chain-aware strategy that minimizes long chain giveaways and uses smart endgame sacrifices.
- **2-Player Pass & Play** — Local hotseat mode on a single phone with turn banners and customizable player names.
- **Foggy Window Visuals & Retro Polish** — Condensation mist, slow-dripping water droplets, glowing finger-wiped lines, animated fog clearing when boxes are claimed, optional hidden **2× Bonus Boxes**, haptic feedback, and synthesized wipe/chime sound effects.
- **Multiple Board Sizes** — Small (`4×4` boxes), Classic (`6×6` boxes), and Large (`8×8` boxes).
- **In-App GitHub Auto-Updater** — Automatically checks [`wasney/foggy_boxes_android`](https://github.com/wasney/foggy_boxes_android) Releases on startup (or manually from **Settings → About & Updates**), with a toggle to choose **Standard Releases only** or **Include Beta / Pre-releases**. When a newer release is found, it opens GitHub to download and install the versioned APK.
- **Diagnostics** — Persistent crash log viewer (`last_crash.txt`) inside **Settings → About & Updates**.

## Building & Releasing with GitHub Actions

This repository includes `.github/workflows/build-apk.yml` so you can build and publish versioned APKs automatically without installing Android Studio locally:

1. Upload the project files (or a `.zip` archive of this project) to the `main` branch of `https://github.com/wasney/foggy_boxes_android`.
2. Push to `main`, push a version tag (`v1.0.0`, `v1.1.0-beta.1`), or trigger **Actions → Build & Release Foggy Boxes APK → Run workflow**.
3. The workflow extracts `versionName` from `app/build.gradle.kts`, compiles `FoggyBoxes-v<version>.apk`, uploads it as a workflow artifact, and publishes it to **GitHub Releases**.
4. Tags containing `-alpha`, `-beta`, `-rc`, or `-pre` (or triggering `workflow_dispatch` with **Publish as a Beta / Pre-release** checked) are automatically marked as **Pre-releases** so users who enable the beta toggle in-app will receive them.

### Persistent Signing (Recommended for Seamless Updates)

Out of the box, the workflow builds an installable APK using the debug signing fallback so your very first push works immediately. To ensure future updates always install cleanly over older versions without uninstalling, add these four repository secrets under **Settings → Secrets and variables → Actions**:

| Secret Name | Description |
| :--- | :--- |
| `FOGGY_BOXES_KEYSTORE_BASE64` | Base64-encoded `.jks` keystore file |
| `FOGGY_BOXES_KEYSTORE_PASSWORD` | Keystore password |
| `FOGGY_BOXES_KEY_ALIAS` | Key alias inside the keystore |
| `FOGGY_BOXES_KEY_PASSWORD` | Key password |

*(Never commit `.jks` or `.keystore` files to a public repository; they are excluded in `.gitignore`.)*

## Updating Version Numbers

Before releasing a new version, bump `appVersionName` and `appVersionCode` in `app/build.gradle.kts`:

```kotlin
val appVersionName = "1.0.1" // or "1.1.0-beta.1" for a pre-release
val appVersionCode = 2
```

## Roadmap: Serverless Peer-to-Peer Multiplayer

A future release plans to add two-phone multiplayer without requiring a dedicated backend server, targeting:
- **Nearby Play (Offline P2P):** Google Nearby Connections API (Bluetooth + Wi-Fi Direct) for zero-server local play.
- **Remote Play (Serverless WebRTC):** WebRTC DataChannel with a tiny copy-paste or QR-code SDP handshake (or free public STUN + GitHub-hosted static signaling page).
