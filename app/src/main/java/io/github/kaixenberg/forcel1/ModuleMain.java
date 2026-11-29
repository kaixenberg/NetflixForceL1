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
 * profiles only when its DV gate passes. The server can switch both off for a device
 * ({"enableWidevineL1":false}, no "enableDolbyVision"); this module turns them back on.
 *
 * Stable (unobfuscated) targets are hooked by name. Obfuscated ones are found at runtime with
 * DexKit by what they do (see {@link Targets}), so they survive Netflix updates.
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

        // Stable names first, so they work even if DexKit fails.
        forceBool(cl, DEVICE_CONFIG, "isWidevineL1Enabled", true);
        forceBool(cl, DEVICE_CONFIG, "isDolbyVisionEnabled", true);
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

        // "Should force L3": Netflix keeps L3 once the last provider was WIDEVINE_L3.
        hookMethod(cl, t, Targets.STICKY_L3, "sticky-L3 check", false);
        // Dolby Vision gate: L1 && DV enabled && secure DV decoder && display DV.
        hookMethod(cl, t, Targets.DV_GATE, "DV gate", true);
        // Provider selector: log only.
        hookMethod(cl, t, Targets.SELECTOR, "CryptoProvider selected", null);

        // Diagnostics: the real answer to "has a secure Dolby Vision decoder".
        String vcs = t.getProperty(Targets.CODEC_SELECTOR);
        if (vcs != null) forceBool(cl, vcs, "hasSecureDolbyVisionDecoder", null);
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

    /**
     * Hooks every boolean method {@code cls.name}. Logs the real value whenever it changes;
     * returns {@code force} if non-null.
     */
    private void forceBool(ClassLoader cl, String cls, String name, Boolean force) {
        String tag = cls.substring(cls.lastIndexOf('.') + 1) + "." + name;
        try {
            int n = 0;
            for (Method m : cl.loadClass(cls).getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.getReturnType() != boolean.class) continue;
                final Object[] last = {null};
                hook(m).intercept(chain -> {
                    Object real = chain.proceed();
                    if (!real.equals(last[0])) {
                        last[0] = real;
                        i(tag + " = " + real + (force != null && !force.equals(real) ? " -> " + force : ""));
                    }
                    return force != null ? force : real;
                });
                n++;
            }
            i(n > 0 ? "hooked " + tag : tag + ": no matching method");
        } catch (Throwable th) {
            e(tag + " hook failed", th);
        }
    }
}
