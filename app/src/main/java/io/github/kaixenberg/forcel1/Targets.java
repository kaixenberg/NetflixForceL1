package io.github.kaixenberg.forcel1;

import android.content.pm.ApplicationInfo;

import org.luckypray.dexkit.DexKitBridge;
import org.luckypray.dexkit.query.FindClass;
import org.luckypray.dexkit.query.FindMethod;
import org.luckypray.dexkit.query.enums.StringMatchType;
import org.luckypray.dexkit.query.matchers.ClassMatcher;
import org.luckypray.dexkit.query.matchers.MethodMatcher;
import org.luckypray.dexkit.query.matchers.MethodsMatcher;
import org.luckypray.dexkit.result.ClassData;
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
    static final String DV_GATE = "dv_gate";             // Dolby Vision support check
    static final String CODEC_SELECTOR = "codec_selector"; // VideoCodecSelector impl class

    static final String VIDEO_CODEC_SELECTOR =
            "com.netflix.mediaclient.playerdevicehardwarecapabilities.api.video.VideoCodecSelector";
    private static final String CRYPTO_PROVIDER = "com.netflix.mediaclient.crypto.api.CryptoProvider";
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

            // CryptoProvider selector: logs this when it falls back from L1.
            put(p, SELECTOR, one(dk.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .usingStrings("Falling to L3 when device should support L1")
                    .returnType(CRYPTO_PROVIDER, StringMatchType.Equals, false))), log, SELECTOR), false);

            // Dolby Vision gate: boolean f(caps, VideoCodecSelector, displayCaps) that asks the
            // codec selector for a secure DV decoder (a kept, unobfuscated API).
            put(p, DV_GATE, one(dk.findMethod(FindMethod.create().matcher(MethodMatcher.create()
                    .returnType("boolean", StringMatchType.Equals, false)
                    .paramCount(3)
                    .invokeMethods(MethodsMatcher.create().add(MethodMatcher.create()
                            .declaredClass(VIDEO_CODEC_SELECTOR)
                            .name("hasSecureDolbyVisionDecoder$default"))))), log, DV_GATE), false);

            // VideoCodecSelector implementation (diagnostics only).
            ClassData impl = null;
            for (ClassData c : dk.findClass(FindClass.create().matcher(ClassMatcher.create()
                    .addInterface(VIDEO_CODEC_SELECTOR, StringMatchType.Equals, false)))) {
                if (impl != null) { log.accept(CODEC_SELECTOR + ": multiple matches"); impl = null; break; }
                impl = c;
            }
            if (impl != null) p.setProperty(CODEC_SELECTOR, impl.getName());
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
