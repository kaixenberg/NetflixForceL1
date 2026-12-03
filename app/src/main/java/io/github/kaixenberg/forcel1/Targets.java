package io.github.kaixenberg.forcel1;

import android.content.pm.ApplicationInfo;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.result.MethodData;
import org.luckypray.dexkit.result.MethodDataList;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Properties;
import java.util.function.Consumer;

/**
 * Finds Netflix's obfuscated hook targets with DexKit, by behaviour rather than by name, and
 * caches the results per APK build so the dex scan runs only once after each Netflix update.
 *
 * Values are DexKit method descriptors (e.g. {@code Lo/gYt;->d(Lo/gYk;)Z}) or class names.
 */
final class Targets {
    static final String CONFIG_CLASS = "config_class";   // WidevineCryptoConfig
    static final String STICKY_L3 = "sticky_l3";         // "should force L3" check
    static final String SELECTOR = "selector";           // CryptoProvider selector
    static final String DEVICE_CONFIG = "device_config"; // server-pushed DeviceConfigData model

    private static final String CACHE_FILE = "forcel1-targets.properties";

    private Targets() {}

    /** Loads cached targets for this exact APK build, or scans the dex and caches the result. */
    static Properties resolve(ApplicationInfo app, int moduleVersion, Consumer<String> log) {
        File apk = new File(app.sourceDir);
        String key = moduleVersion + ":" + apk.length() + ":" + apk.lastModified();
        File cache = new File(app.dataDir, "cache/" + CACHE_FILE);

        Properties p = new Properties();
        try (InputStream in = new FileInputStream(cache)) {
            p.load(in);
            if (key.equals(p.getProperty("key"))) {
                log.accept("targets from cache");
                return p;
            }
        } catch (Throwable ignored) {
        }

        p = new Properties();
        p.setProperty("key", key);
        long t0 = System.currentTimeMillis();
        System.loadLibrary("dexkit");
        try (DexKitBridge dk = DexKitBridge.create(app.sourceDir)) {
            // WidevineCryptoConfig: its toString() is the only user of this string.
            put(p, CONFIG_CLASS, one(dk.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .usingStrings("WidevineCryptoConfig(isWidevineL1Enabled="))), log, CONFIG_CLASS), true);

            // Sticky-L3 check: boolean f(config), reads the cached ESN and the L1 exception pref.
            put(p, STICKY_L3, one(dk.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .usingStrings("pref_wl1_exception", "nf_drm_esn")
                    .returnType("boolean", StringMatchType.Equals, false)
                    .paramCount(1))), log, STICKY_L3), false);

            // CryptoProvider selector: logs this when it falls back from L1. (Return type is
            // obfuscated since 9.94, so match on the string only.)
            put(p, SELECTOR, one(dk.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .usingStrings("Falling to L3 when device should support L1"))), log, SELECTOR), false);

            // DeviceConfigData (obfuscated since 9.94): its kotlinx serializer is the only code
            // that names both JSON keys. The model is the serializer's outer class.
            MethodData ser = one(dk.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .usingStrings("enableWidevineL1", "enableDolbyVision"))), log, DEVICE_CONFIG);
            if (ser != null) {
                String c = ser.getClassName();
                int d = c.indexOf('$');
                p.setProperty(DEVICE_CONFIG, d > 0 ? c.substring(0, d) : c);
            }
        }
        log.accept("DexKit scan took " + (System.currentTimeMillis() - t0) + " ms");

        try {
            //noinspection ResultOfMethodCallIgnored
            cache.getParentFile().mkdirs();
            try (OutputStream out = new FileOutputStream(cache)) {
                p.store(out, "Netflix Force L1 DexKit targets");
            }
        } catch (Throwable t) {
            log.accept("cannot write target cache: " + t);
        }
        return p;
    }

    private static MethodData one(MethodDataList list, Consumer<String> log, String what) {
        if (list.size() == 1) return list.get(0);
        log.accept(what + ": " + list.size() + " matches, skipping");
        return null;
    }

    private static void put(Properties p, String key, MethodData m, boolean className) {
        if (m != null) p.setProperty(key, className ? m.getClassName() : m.getDescriptor());
    }
}
