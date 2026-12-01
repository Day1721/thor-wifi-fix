# Thor Wi-Fi 7 MLO Fix (LSPosed Module)

Fixes an Android 13 Wi-Fi framework infinite loop on the **AYN Thor** (and other Android 13 devices with unpatched `com.android.wifi` APEX) that freezes Wi-Fi scanning and pins a CPU core at 100% whenever a nearby Wi-Fi 7 (802.11be) router broadcasts a Multi-Link Operation (MLO) beacon.

## Root Cause

In `/apex/com.android.wifi/javalib/service-wifi.jar`, `com.android.server.wifi.util.InformationElementUtil$MultiLink.parseLinkInfoField(ScanResult.InformationElement, int)` parses TLV subelements (`[1-byte ID][1-byte Length][payload]`) inside Basic Multi-Link Information Elements (Element ID `255`, Ext ID `107`), but advances the cursor by `subElementLen` instead of `2 + subElementLen`.

When a scan encounters a 0-length non-Per-STA subelement (or misaligns into a `0x00` byte after a Per-STA subelement), `offset` stops advancing and `WifiScanningService` loops forever while holding `WificondScannerImpl`'s lock:

```text
"WifiScanningService" Runnable (100% CPU)
  at com.android.server.wifi.util.InformationElementUtil$MultiLink.parseLinkInfoField(InformationElementUtil.java:975)
  at com.android.server.wifi.util.InformationElementUtil$MultiLink.from(InformationElementUtil.java:1096)
  at com.android.server.wifi.hotspot2.NetworkDetail.<init>(NetworkDetail.java:261)
  at com.android.server.wifi.WifiNative.convertNativeScanResults(WifiNative.java:1837)
  at com.android.server.wifi.scanner.WificondScannerImpl.pollLatestScanData(WificondScannerImpl.java:396)
```

Once triggered, no further Wi-Fi scans complete until the device is rebooted.

## How This Fix Works

- Scoped to **System Framework (`android`)** in LSPosed.
- Locates the isolated `PathClassLoader` used for `STANDALONE_SYSTEMSERVER_JARS` (`/apex/com.android.wifi/javalib/service-wifi.jar`) via `SystemServerClassLoaderFactory` / `SystemServiceManager`.
- Replaces `InformationElementUtil$MultiLink.parseLinkInfoField` with a bounds-checked IEEE 802.11be TLV parser (`MultiLinkParser.java`) that always advances by `2 + subElementLen` and validates `subElementLen >= 3` and `subElementLen >= 2 + staInfoLen`.

## Prerequisites

- Rooted AYN Thor (Magisk with **Zygisk** enabled)
- **LSPosed (Zygisk)** installed
- For building: JDK 11+ (`javac`, `java`, `keytool`), Python 3, and Android SDK (`platforms\android-35` + `build-tools\35.0.0`)

## Build & Test

```powershell
.\build.ps1
```

This compiles and runs the JVM unit + fuzz tests (`MultiLinkParserTest`, including 10,000 randomized buffers), compiles the module against compile-only Xposed stubs, packages `classes.dex` without stubs, aligns, and signs `wifi7-mlo-fix.apk`.

## Install & Verify

1. Install the APK:
   ```powershell
   adb install -r .\wifi7-mlo-fix.apk
   ```
2. Open **LSPosed Manager** → **Modules** → enable **Thor Wi-Fi 7 MLO Fix** with **System Framework (`android`)** checked.
3. Reboot the device.
4. Verify the hook loaded cleanly:
   ```powershell
   adb logcat -d -s ThorWifi7MloFix
   ```
   You should see:
   ```text
   SUCCESS: Hooked com.android.server.wifi.util.InformationElementUtil$MultiLink.parseLinkInfoField via ...
   ```
