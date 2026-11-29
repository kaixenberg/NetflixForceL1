# Netflix Force L1

An LSPosed module (libxposed API 102) that lets Netflix use **Widevine L1** on devices where
the hardware supports L1 but Netflix falls back to L3 (SD, no HDR/Dolby Vision). This is
common on custom ROMs and devices with unlocked bootloaders.

It does not touch DRM, keys or licenses. Netflix keeps using the device's own Widevine L1. The
module only overrides the app's own decision not to use it.

## Why Netflix picks L3

Netflix builds a `WidevineCryptoConfig` from the device config its server pushes, then picks a
`CryptoProvider` (`WIDEVINE_L1`, `WIDEVINE_L3` or `LEGACY`). Two things keep it on L3:

1. **The server flag.** The device config can contain `"enableWidevineL1": false`. The app
   honours it locally; the server does not enforce it at license time.
2. **Sticky L3.** Once the last provider used was `WIDEVINE_L3`, Netflix stays on L3 even after
   the flag allows L1, unless one of its internal recovery rules fires.

## What the module hooks

| Hook | Effect |
| --- | --- |
| `DeviceConfigData.isWidevineL1Enabled()` | always `true` (stable name) |
| `SharedPreferencesImpl.getBoolean` for `cs_forced_l3`, `disable_widevine`, `pref_wl1_exception` | always `false` |
| `o.gYk.<init>` (WidevineCryptoConfig) | L1 flag forced on, also before the config is fetched |
| `o.gYt.d(gYk)` ("should force L3") | always `false`, breaks the sticky-L3 fallback |
| `o.gYx.e(...)` (provider selector) | logs the selected `CryptoProvider` |
| `DeviceConfigData.isDolbyVisionEnabled()` | always `true` (stable name) |
| `o.jfJ.e(jfq, VideoCodecSelector, jft)` (Dolby Vision gate) | always `true`; logs its inputs |

### Dolby Vision

Netflix requests the `hevc-dv5` profiles only when its DV gate passes: secure playback (L1), the
server config's `enableDolbyVision`, a secure Dolby Vision decoder (`video/dolby-vision`, e.g.
`c2.dolby.decoder.hevc.secure`), and a display reporting Dolby Vision. Servers often omit
`enableDolbyVision` for custom ROMs, so the module forces it on. The other inputs are logged with
their real values. If the device has no secure DV decoder, playback of DV streams will fail.

The `o.*` names are obfuscated and mapped against **Netflix 9.93.0 build 8 (74808)**. After a
Netflix update they will likely move; the module then fails silently and Netflix goes back to L3.
Search the app's dex for the strings `WidevineCryptoConfig(isWidevineL1Enabled=`,
`Falling to L3 when device should support L1` and `pref_wl1_exception` to re-map them.

## Requirements

- Device whose Widevine reports **L1** (check with DRM Info) and is provisioned
- LSPosed with libxposed API 102

## Usage

1. Install the APK and enable **Netflix Force L1** in LSPosed (scope: Netflix).
2. Force-stop Netflix and open it. It re-registers with a new non-L3 ESN by itself; no data
   clear or re-login was needed in testing.
3. Check the module's log in `/data/adb/lspd/log/modules_*` (LSPosed's log, not logcat). You
   should see `CryptoProvider selected: WIDEVINE_L1`.

If your device's Widevine keybox is actually revoked, Netflix will refuse the L1 license and
playback will fail. Disable the module in that case.

## Tested

POCO F3 (alioth), Android 17 custom ROM, Netflix 9.93.0 build 8: L1 and Dolby Vision playback work.

## Build

```bash
./gradlew assembleRelease
```

Release signing reads `keystore.properties` (gitignored); without it the debug key is used.

## License

GPL-3.0
