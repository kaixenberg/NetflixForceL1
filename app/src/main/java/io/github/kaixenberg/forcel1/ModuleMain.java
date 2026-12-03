package io.github.kaixenberg.forcel1;

import android.util.Log;

import org.luckypray.dexkit.wrap.DexMethod;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Properties;
import java.util.Set;

import io.github.libxposed.api.XposedModule;

/**
 * Runs inside Netflix. Netflix picks its CryptoProvider (WIDEVINE_L1 / WIDEVINE_L3 / LEGACY) from a
 * WidevineCryptoConfig built out of the server-pushed DeviceConfigData, and adds the Dolby Vision
 * profiles only when the config's DV flag is set (plus real decoder/display checks). The server can switch both off for a device
 * ({"enableWidevineL1":false}, no "enableDolbyVision"); this module turns them back on.
 *
 * Obfuscated targets are found at runtime with DexKit by what they do (see {@link Targets}), so
 * they survive Netflix updates. The device-config class name below is only a fallback.
 */
public class ModuleMain extends XposedModule {
    static final String TAG = "ForceL1";
    private static final String NETFLIX = "com.netflix.mediaclient";
    private static final String DEVICE_CONFIG =
            "com.netflix.mediaclient.service.webclient.model.leafs.DeviceConfigData";

    /** Local prefs that make Netflix skip or abandon L1. Forced to false. */
    /** Server config flags forced on. Field names are kept by R8 (kotlinx serialization model). */
    private static final String[] CONFIG_FLAGS = {"isWidevineL1Enabled", "isDolbyVisionEnabled"};

    private static final Set<String> L3_PREFS = Set.of(
            "cs_forced_l3", "disable_widevine", "pref_wl1_exception");

    private void i(String m) { log(Log.INFO, TAG, m); }
    private void e(String m, Throwable t) { log(Log.ERROR, TAG, m, t); }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        if (!NETFLIX.equals(param.getPackageName()) || !param.isFirstPackage()) return;
        ClassLoader cl = param.getClassLoader();

        hookL3Prefs(cl);

        Properties t;
        try {
            t = Targets.resolve(param.getApplicationInfo(), BuildConfig.VERSION_CODE, this::i);
        } catch (Throwable th) {
            e("DexKit resolution failed; only stable hooks are active", th);
            return;
        }

        // WidevineCryptoConfig(isWidevineL1Enabled, ...): force arg0. Covers a null
        // DeviceConfigData (first launch before the config is fetched), which defaults L1 off.
        String cfg = t.getProperty(Targets.CONFIG_CLASS);
        if (cfg != null) {
            try {
                int n = 0;
                for (Constructor<?> c : cl.loadClass(cfg).getDeclaredConstructors()) {
                    Class<?>[] p = c.getParameterTypes();
                    if (p.length == 0 || p[0] != boolean.class) continue;
                    hook(c).intercept(chain -> {
                        Object[] a = chain.getArgs().toArray();
                        if (!Boolean.TRUE.equals(a[0])) i("WidevineCryptoConfig L1 " + a[0] + " -> true");
                        a[0] = true;
                        return chain.proceed(a);
                    });
                    n++;
                }
                i("hooked " + n + " WidevineCryptoConfig constructor(s) in " + cfg);
            } catch (Throwable th) {
                e("WidevineCryptoConfig hook failed", th);
            }
        }

        // Server device config: force the L1 and Dolby Vision flags on every instance. Since 9.94
        // the class is obfuscated and its getters are inlined, but the field names survive.
        hookDeviceConfig(cl, t.getProperty(Targets.DEVICE_CONFIG, DEVICE_CONFIG));

        // "Should force L3": Netflix keeps L3 once the last provider was WIDEVINE_L3.
        hookMethod(cl, t, Targets.STICKY_L3, "sticky-L3 check", false);
        // Provider selector: log only.
        hookMethod(cl, t, Targets.SELECTOR, "CryptoProvider selected", null);
    }

    /** After every constructor of the config model, set {@link #CONFIG_FLAGS} to true. */
    private void hookDeviceConfig(ClassLoader cl, String cls) {
        try {
            Class<?> c = cl.loadClass(cls);
            java.lang.reflect.Field[] fs = new java.lang.reflect.Field[CONFIG_FLAGS.length];
            for (int k = 0; k < fs.length; k++) {
                fs[k] = c.getDeclaredField(CONFIG_FLAGS[k]);
                fs[k].setAccessible(true);
            }
            final boolean[] logged = new boolean[fs.length];
            int n = 0;
            for (Constructor<?> ctor : c.getDeclaredConstructors()) {
                hook(ctor).intercept(chain -> {
                    Object r = chain.proceed();
                    Object self = chain.getThisObject();
                    for (int k = 0; k < fs.length; k++) {
                        boolean real = fs[k].getBoolean(self);
                        if (!real) {
                            fs[k].setBoolean(self, true);
                            if (!logged[k]) { logged[k] = true; i("DeviceConfig." + CONFIG_FLAGS[k] + " false -> true"); }
                        }
                    }
                    return r;
                });
                n++;
            }
            i("hooked " + n + " DeviceConfig constructor(s) in " + cls);
        } catch (Throwable th) {
            e("DeviceConfig hook failed (" + cls + ")", th);
        }
    }

    private void hookL3Prefs(ClassLoader cl) {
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
        } catch (Throwable th) {
            e("prefs hook failed", th);
        }
    }

    /** Hooks a DexKit-resolved method; returns {@code force} if non-null, else logs the result. */
    private void hookMethod(ClassLoader cl, Properties t, String key, String label, Object force) {
        String desc = t.getProperty(key);
        if (desc == null) {
            i(label + ": not found in this Netflix version");
            return;
        }
        try {
            Method m = new DexMethod(desc).getMethodInstance(cl);
            final Object[] last = {null};
            hook(m).intercept(chain -> {
                Object real = chain.proceed();
                if (!String.valueOf(real).equals(String.valueOf(last[0]))) {
                    last[0] = real;
                    i(label + ": " + real + (force != null && !force.equals(real) ? " -> " + force : ""));
                }
                return force != null ? force : real;
            });
            i("hooked " + label + " = " + desc);
        } catch (Throwable th) {
            e(label + " hook failed (" + desc + ")", th);
        }
    }
}
