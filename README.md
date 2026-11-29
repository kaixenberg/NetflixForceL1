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

Stable (unobfuscated) targets are hooked by name. Obfuscated ones are found at runtime with
[DexKit](https://github.com/LuckyPray/DexKit) by what they do, so the module keeps working across
Netflix updates as long as that behaviour stays the same.

| Hook | Found by | Effect |
| --- | --- | --- |
| `DeviceConfigData.isWidevineL1Enabled()` | name | always `true` |
| `DeviceConfigData.isDolbyVisionEnabled()` | name | always `true` |
| `SharedPreferencesImpl.getBoolean` for `cs_forced_l3`, `disable_widevine`, `pref_wl1_exception` | name | always `false` |
| WidevineCryptoConfig constructor | class whose `toString` uses `"WidevineCryptoConfig(isWidevineL1Enabled="` | L1 flag forced on, also before the config is fetched |
| "Should force L3" check | `boolean f(1 arg)` using `"pref_wl1_exception"` and `"nf_drm_esn"` | always `false`, breaks the sticky-L3 fallback |
| Dolby Vision gate | `boolean f(3 args)` calling `VideoCodecSelector.hasSecureDolbyVisionDecoder$default` | always `true` |
| CryptoProvider selector | returns `CryptoProvider`, uses `"Falling to L3 when device should support L1"` | logs the selected provider |
| `VideoCodecSelector.hasSecureDolbyVisionDecoder` | implementation of the interface | logs the real value |

The DexKit scan takes about 0.3 s and runs once per Netflix build; results are cached in
Netflix's `cache/forcel1-targets.properties`. If a fingerprint stops matching after an update,
the log says `not found in this Netflix version` and the stable-name hooks still run.

### Dolby Vision

Netflix requests the `hevc-dv5` profiles only when its DV gate passes: secure playback (L1), the
server config's `enableDolbyVision`, a secure Dolby Vision decoder (`video/dolby-vision`, e.g.
`c2.dolby.decoder.hevc.secure`), and a display reporting Dolby Vision. Servers often omit
`enableDolbyVision` for custom ROMs, so the module forces it on. If the device has no secure DV
decoder, playback of DV streams will fail.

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
