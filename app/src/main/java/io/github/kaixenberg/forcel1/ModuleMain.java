package io.github.kaixenberg.forcel1;

import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Set;

import io.github.libxposed.api.XposedModule;

/**
 * Runs inside Netflix. Netflix picks its CryptoProvider (WIDEVINE_L1 / WIDEVINE_L3 / LEGACY) from a
 * WidevineCryptoConfig built out of the server-pushed DeviceConfigData. When the server sends
 * {"enableWidevineL1":false} the config's L1 flag is false and the selector returns WIDEVINE_L3
 * without ever trying L1. This module forces that flag (and the local "force L3" prefs) to allow L1.
 *
 * Mapped against Netflix 9.93.0 build 8 (74808):
 *   DeviceConfigData.isWidevineL1Enabled()  -> stable name (kotlinx-serialization model)
 *   o.gYk(ZZZLo/jas;)                       -> WidevineCryptoConfig, arg0 = isWidevineL1Enabled
 *   o.gYx.e(Context,gYn,gYk,gYo,omF,pbO)    -> CryptoProvider selector (logged only)
 */
public class ModuleMain extends XposedModule {
    static final String TAG = "ForceL1";
    private static final String NETFLIX = "com.netflix.mediaclient";
    private static final String DEVICE_CONFIG =
            "com.netflix.mediaclient.service.webclient.model.leafs.DeviceConfigData";

    /** Local prefs that make Netflix skip or abandon L1. Forced to false. */
    private static final Set<String> L3_PREFS = Set.of(
            "cs_forced_l3", "disable_widevine", "pref_wl1_exception");

    private void i(String m) { log(Log.INFO, TAG, m); }
    private void e(String m, Throwable t) { log(Log.ERROR, TAG, m, t); }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!NETFLIX.equals(param.getPackageName()) || !param.isFirstPackage()) return;
        ClassLoader cl = param.getClassLoader();

        // 1. Server flag, by stable name.
        try {
            Method m = cl.loadClass(DEVICE_CONFIG).getDeclaredMethod("isWidevineL1Enabled");
            hook(m).intercept(chain -> {
                Object real = chain.proceed();
                if (!Boolean.TRUE.equals(real)) i("DeviceConfigData.isWidevineL1Enabled " + real + " -> true");
                return true;
            });
            i("hooked DeviceConfigData.isWidevineL1Enabled");
        } catch (Throwable t) {
            e("DeviceConfigData hook failed", t);
        }

        // 2. Local force-L3 prefs.
        try {
            Method gb = cl.loadClass("android.app.SharedPreferencesImpl")
                    .getDeclaredMethod("getBoolean", String.class, boolean.class);
            hook(gb).intercept(chain -> {
                Object key = chain.getArg(0);
                if (key instanceof String k && L3_PREFS.contains(k)) {
                    Object real = chain.proceed();
                    if (Boolean.TRUE.equals(real)) i("pref " + k + " true -> false");
                    return false;
                }
                return chain.proceed();
            });
            i("hooked SharedPreferencesImpl.getBoolean");
        } catch (Throwable t) {
            e("prefs hook failed", t);
        }

        // 3. Version-specific: the WidevineCryptoConfig itself, covers a null DeviceConfigData
        //    (first launch before the config is fetched, which also defaults L1 off).
        try {
            Class<?> cfg = cl.loadClass("o.gYk");
            for (Constructor<?> c : cfg.getDeclaredConstructors()) {
                Class<?>[] p = c.getParameterTypes();
                if (p.length != 4 || p[0] != boolean.class) continue;
                hook(c).intercept(chain -> {
                    Object[] a = chain.getArgs().toArray();
                    if (!Boolean.TRUE.equals(a[0])) i("WidevineCryptoConfig L1 " + a[0] + " -> true");
                    a[0] = true;
                    return chain.proceed(a);
                });
                i("hooked o.gYk.<init> (WidevineCryptoConfig)");
            }
        } catch (Throwable t) {
            i("o.gYk not found (Netflix version changed?): " + t);
        }

        // 4. Version-specific: o.gYt.d(gYk) = "should force L3". Netflix makes L3 sticky: if the
        //    last provider was WIDEVINE_L3 it keeps returning true unless a recovery rule fires,
        //    even with the L1 flag on. Force it to false.
        try {
            Class<?> cfg = cl.loadClass("o.gYk");
            for (Method m : cl.loadClass("o.gYt").getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (m.getReturnType() != boolean.class || p.length != 1 || p[0] != cfg) continue;
                hook(m).intercept(chain -> {
                    Object real = chain.proceed();
                    if (Boolean.TRUE.equals(real)) i("o.gYt." + m.getName() + " forceL3 true -> false");
                    return false;
                });
                i("hooked o.gYt." + m.getName() + " (sticky-L3 check)");
            }
        } catch (Throwable t) {
            i("o.gYt not found: " + t);
        }

        // 5. Log which CryptoProvider Netflix ends up with.
        try {
            for (Method m : cl.loadClass("o.gYx").getDeclaredMethods()) {
                if (!m.getReturnType().getName().endsWith("crypto.api.CryptoProvider")) continue;
                hook(m).intercept(chain -> {
                    Object r = chain.proceed();
                    i("CryptoProvider selected: " + r);
                    return r;
                });
                i("hooked o.gYx." + m.getName() + " (provider logger)");
            }
        } catch (Throwable t) {
            i("o.gYx not found: " + t);
        }
    }
}
