<div align="center">

<img src="logo.svg" width="120" alt="H Files logo">

# H Files

**A file manager for Android — 100% offline, lightweight and tracker-free.**

![License GPL-3.0](https://img.shields.io/badge/license-GPL--3.0-blue)
![Android](https://img.shields.io/badge/Android-8.0%2B-green)
![No internet](https://img.shields.io/badge/no%20internet-offline-orange)
![No tracking](https://img.shields.io/badge/no%20tracking-privacy-brightgreen)

</div>

---

**H Files** is a complete file manager for Android that works **without internet**: the app has no network permission, no account, no ads and no tracking. Your files stay on your phone, and only on your phone.

## ✨ Features

- 📁 Browse your phone's folders, with search, recents, favorites and pinned items
- 🗑️ A real trash bin, with restore
- ✂️ Copy, move, rename and delete (always with confirmation)
- ↩️ Undo the last action
- 🗜️ Compress and extract **ZIP** and **7z**, with optional password
- 📦 Extract **tar** and **tar.gz**
- 👁️ Built-in viewer for photos, videos, audio, text, PDF and HTML
- 📊 Storage analysis, showing what really takes up space
- 🌓 Light and dark themes following your phone's theme
- 🫧 Liquid-glass look, with a bottom pill bar that follows your finger

## 🔒 Privacy

- **No INTERNET permission** in the manifest: Android itself blocks the app from accessing the network.
- No account, no ads, no tracking, no data collection.
- To work as a complete file manager, H Files asks for **all-files access**, granted by you in Android Settings. With no internet, nothing ever leaves the device.

## 📲 How to install

For now, installation is via APK, outside the app stores:

1. Download the latest APK from the **Releases** tab of this repository (current version: **v2.9**).
2. Allow installing apps from unknown sources if Android asks.
3. Install it and grant all-files access when the app asks.

> Publishing on F-Droid is planned. Once it's there, installs and updates will come from F-Droid.

**SHA-256 of the v2.9 APK:** `11e4354f4bcfccd33524d0e8f26b26fb8b4205f073329f518ca2b9941d4911d7`

## 🛠️ How to build

Requires **JDK 17** and the **Android SDK** (platform 34). With Gradle:

```bash
gradle assembleRelease
```

The release APK comes out unsigned; sign it with your own key to distribute it.

## 📄 License

This project is free software under the [GPL-3.0](LICENSE) license. You may use, study, modify and share it, keeping the same license.
