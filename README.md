# Taro-Package-Installer

Clean-room ColorOS 17 (COUI) replacement for AOSP `com.android.packageinstaller` (`PackageInstaller.apk`) built for Android 17 (`targetSdk=37`, `minSdk=34`) and signed with the standard **AOSP `testkey`** (`SHA-256 = a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc`) for seamless `PUIInstaller` update compatibility.

## Features
- **Native ColorOS 17 COUI Bottom-Sheet UI (Light & Dark Mode):** Rounded `28dp` bottom-anchored card, `64dp` centered adaptive app icon, app name, install/update/uninstall prompt, `#007AFF` capsule progress bar, side-by-side `48dp` pill buttons (`[Cancel | Install/Update]` and `[Done | Open]`), and ColorOS ROM haptic feedback (`302`).
- **Live ColorOS Flux & Normal Icon Preview:** Routes loaded `ApplicationInfo` icons (including uninstalled APKs and extracted bundle `base.apk` icons) through ColorOS 17's UXIcon pipeline (`UxIconPackageManagerExt` / `OplusUXIconLoadHelper`) so previews automatically render **Flux icons** when Flux is enabled and **Normal icons** when Flux is disabled.
- **Zero-Rebuild Signature-Preserving Split Bundle Support:** Supports standalone `.apk` plus split/bundled packages (`.apkm`, `.apks`, `.xapk`, `.aspk`, `.zip`). Streams untouched inner APK entries directly into `PackageInstaller.Session.openWrite(...)` and commits atomically without modifying or re-signing any target app.
- **`"Open as > Documents"` Compatibility:** Registers `.DocumentsInstallerAlias` (`ACTION_VIEW` for `*/*`, `application/octet-stream`, `application/zip`, `content`/`file`) so unknown bundle extensions open directly from any file manager.
- **Full System Installer Contract:** Preserves `INSTALL_PACKAGE`, `CONFIRM_INSTALL`, `CONFIRM_PRE_APPROVAL`, `DELETE` / `UNINSTALL_PACKAGE`, and `UNARCHIVE_DIALOG` with zero polling loops and zero background services.

## Build
Requires Android SDK platform (`android-37.0`), `build-tools` (`aapt2`, `d8`, `zipalign`, `apksigner`), OpenJDK 17+, and AOSP `testkey.pk8` + `testkey.x509.pem`:

```bash
./build.sh
```

Output: `out/PackageInstaller.apk` (`16 KB` aligned, V1/V2/V3 signed with AOSP `testkey`).
