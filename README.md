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

Netflix's code is obfuscated and the names change between builds, so targets are found at runtime
with [DexKit](https://github.com/LuckyPray/DexKit) by what they do rather than by name.

| Hook | Found by | Effect |
| --- | --- | --- |
| DeviceConfigData constructor | the model whose kotlinx serializer names both `"enableWidevineL1"` and `"enableDolbyVision"` | sets the fields `isWidevineL1Enabled` and `isDolbyVisionEnabled` to `true` |
| WidevineCryptoConfig constructor | class whose `toString` uses `"WidevineCryptoConfig(isWidevineL1Enabled="` | L1 flag forced on, also before the config is fetched |
| "Should force L3" check | `boolean f(1 arg)` using `"pref_wl1_exception"` and `"nf_drm_esn"` | always `false`, breaks the sticky-L3 fallback |
| CryptoProvider selector | uses `"Falling to L3 when device should support L1"` | logs the selected provider |
| `SharedPreferencesImpl.getBoolean` for `cs_forced_l3`, `disable_widevine`, `pref_wl1_exception` | framework name | always `false` |

Since Netflix 9.94 the config getters are inlined into direct field reads, so the module writes the
fields after construction instead of hooking getters. R8 keeps those field names because the class
is a kotlinx serialization model.

The DexKit scan runs once per Netflix build (0.3 to 4 s); results are cached in Netflix's
`cache/forcel1-targets.properties`. If a fingerprint stops matching after an update, the log says
`not found in this Netflix version`.

### Dolby Vision

Netflix requests the `hevc-dv5` profiles only when its DV check passes: secure playback (L1), the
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

POCO F3 (alioth), Android 17 custom ROM, Netflix 9.94.0 build 2 (v1.3) and 9.93.0 build 8 (v1.1 to v1.2): L1 and Dolby Vision playback work.

## Build

```bash
./gradlew assembleRelease
```

Release signing reads `keystore.properties` (gitignored); without it the debug key is used.

## License

GPL-3.0
