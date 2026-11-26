# Foggy Boxes for Android

An Android recreation of **Foggy Boxes**, the classic steamed-window Dots & Boxes puzzle game from [After Dark Games (1998)](https://en.wikipedia.org/wiki/After_Dark_(software)). Draw lines in the condensation on a fogged-up windowpane, claim boxes to wipe the fog clear, chain captures for extra turns, and outscore your opponent.

## Features

- **Play vs. AI** — Three difficulty tiers (**Easy**, **Medium**, and chain-aware **Hard**).
- **2-Player Pass & Play** — Local hotseat mode on a single phone with turn banners and customizable player names.
- **Serverless 2-Device Multiplayer (No Server Needed)**
  - **Local Nearby (Bluetooth / Wi-Fi Direct):** Powered by [Google Nearby Connections](https://developers.google.com/android/guides/setup) for zero-internet local two-phone play. One phone taps **Host Nearby**, the other taps **Find Host**.
  - **Online Worldwide (Serverless WebRTC):** Direct peer-to-peer WebRTC DataChannels using public STUN servers and compact `FB1:` / `FB2:` Invite & Reply codes you can paste over any messaging app.
- **Colorblind & Accessibility Options** — Choose from 8 high-contrast dark-background line/box colors independently for Player 1 and Player 2/AI, plus an optional **Dashed lines for Player 2 / AI** stroke pattern.
- **Foggy Window Visuals & Retro Polish** — Condensation mist, slow-dripping water droplets, glowing finger-wiped lines, animated fog clearing, optional hidden **2× Bonus Boxes**, haptic feedback, and synthesized sound effects.
- **Multiple Board Sizes** — Small (`4×4`), Classic (`6×6`), and Large (`8×8`).
- **In-App GitHub Auto-Updater** — Checks [`wasney/foggy_boxes_android`](https://github.com/wasney/foggy_boxes_android) Releases on launch or manually in **Settings → About & Updates**, with a toggle for **Standard Releases only** vs. **Include Beta / Pre-releases**.
- **Diagnostics** — Persistent crash log viewer (`last_crash.txt`) inside **Settings → About & Updates**.

## Building & Releasing with GitHub Actions

This repository includes `.github/workflows/build-apk.yml`, which triggers automatically whenever a `.zip` archive is uploaded to `main` (or via manual **Run workflow**):

1. Upload a versioned `.zip` archive (e.g., `FoggyBoxes-v1.1.0.zip`) to the repo root.
2. The workflow unpacks the source files directly into the repository for code review, deletes the `.zip` archive with `[skip ci]`, compiles `FoggyBoxes-v<version>.apk` using the persistent signing key so updates install in place, and publishes it to **GitHub Releases**.
3. Tags containing `-alpha`, `-beta`, `-rc`, or `-pre` (or triggering **Run workflow** with **Publish as a Beta / Pre-release** checked) are marked as **Pre-releases**.
