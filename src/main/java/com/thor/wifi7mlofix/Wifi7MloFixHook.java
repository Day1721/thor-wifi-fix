package com.thor.wifi7mlofix;

import android.net.MacAddress;
import android.net.wifi.MloLink;
import android.net.wifi.ScanResult;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed hook for system_server ("android") that replaces the buggy Android 13
 * InformationElementUtil$MultiLink.parseLinkInfoField inside /apex/com.android.wifi/javalib/service-wifi.jar.
 */
public class Wifi7MloFixHook implements IXposedHookLoadPackage {
    private static final String TAG = "ThorWifi7MloFix";
    private static final String TARGET_CLASS =
            "com.android.server.wifi.util.InformationElementUtil$MultiLink";
    private static final String TARGET_METHOD = "parseLinkInfoField";
    private static final String SERVICE_WIFI_JAR_SUBSTR = "service-wifi.jar";

    private static final AtomicBoolean sHookInstalled = new AtomicBoolean(false);
    private static final AtomicInteger sLoopPreventedCount = new AtomicInteger(0);

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (!"android".equals(lpparam.packageName)) {
            return;
        }

        log("Loaded in system_server (process=" + lpparam.processName + ")");

        // Path 1: Direct lookup (in case a ROM includes service-wifi in base classpath)
        if (tryInstallHook(lpparam.classLoader, "base classLoader")) {
            return;
        }

        // Path 2: Check already-created standalone system server classloaders
        tryCheckExistingStandaloneClassLoaders(lpparam.classLoader);
        if (sHookInstalled.get()) {
            return;
        }

        // Path 3a: Hook SystemServerClassLoaderFactory.getOrCreateClassLoader
        hookClassLoaderFactory(lpparam.classLoader);

        // Path 3b: Fallback hook on SystemServiceManager.startServiceFromJar
        hookSystemServiceManager(lpparam.classLoader);
    }

    private void tryCheckExistingStandaloneClassLoaders(ClassLoader baseClassLoader) {
        try {
            Class<?> factoryClass = XposedHelpers.findClassIfExists(
                    "com.android.internal.os.SystemServerClassLoaderFactory", baseClassLoader);
            if (factoryClass == null) {
                return;
            }
            Object loadedPaths = XposedHelpers.getStaticObjectField(factoryClass, "sLoadedPaths");
            if (loadedPaths instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, ClassLoader> map = (Map<String, ClassLoader>) loadedPaths;
                for (Map.Entry<String, ClassLoader> entry : map.entrySet()) {
                    String path = entry.getKey();
                    if (path != null && path.contains(SERVICE_WIFI_JAR_SUBSTR)) {
                        tryInstallHook(entry.getValue(), "sLoadedPaths:" + path);
                    }
                }
            }
        } catch (Throwable t) {
            log("Note: could not inspect sLoadedPaths: " + t);
        }
    }

    private void hookClassLoaderFactory(ClassLoader baseClassLoader) {
        try {
            Class<?> factoryClass = XposedHelpers.findClassIfExists(
                    "com.android.internal.os.SystemServerClassLoaderFactory", baseClassLoader);
            if (factoryClass == null) {
                log("SystemServerClassLoaderFactory not found");
                return;
            }
            XposedBridge.hookAllMethods(factoryClass, "getOrCreateClassLoader", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (sHookInstalled.get() || param.args == null || param.args.length == 0) {
                        return;
                    }
                    Object arg0 = param.args[0];
                    Object result = param.getResult();
                    if (arg0 instanceof String
                            && ((String) arg0).contains(SERVICE_WIFI_JAR_SUBSTR)
                            && result instanceof ClassLoader) {
                        tryInstallHook((ClassLoader) result, "getOrCreateClassLoader:" + arg0);
                    }
                }
            });
            log("Hooked SystemServerClassLoaderFactory.getOrCreateClassLoader");
        } catch (Throwable t) {
            logError("Failed hooking SystemServerClassLoaderFactory", t);
        }
    }

    private void hookSystemServiceManager(ClassLoader baseClassLoader) {
        try {
            Class<?> ssmClass = XposedHelpers.findClassIfExists(
                    "com.android.server.SystemServiceManager", baseClassLoader);
            if (ssmClass == null) {
                log("SystemServiceManager not found");
                return;
            }
            XposedBridge.hookAllMethods(ssmClass, "startServiceFromJar", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (sHookInstalled.get() || param.args == null || param.args.length < 2) {
                        return;
                    }
                    Object pathArg = param.args[1];
                    Object service = param.getResult();
                    if (pathArg instanceof String
                            && ((String) pathArg).contains(SERVICE_WIFI_JAR_SUBSTR)
                            && service != null) {
                        ClassLoader wifiCl = service.getClass().getClassLoader();
                        tryInstallHook(wifiCl, "startServiceFromJar:" + pathArg);
                    }
                }
            });
            log("Hooked SystemServiceManager.startServiceFromJar");
        } catch (Throwable t) {
            logError("Failed hooking SystemServiceManager", t);
        }
    }

    private boolean tryInstallHook(ClassLoader wifiClassLoader, String source) {
        if (wifiClassLoader == null || sHookInstalled.get()) {
            return sHookInstalled.get();
        }
        Class<?> multiLinkClass = XposedHelpers.findClassIfExists(TARGET_CLASS, wifiClassLoader);
        if (multiLinkClass == null) {
            return false;
        }
        if (!sHookInstalled.compareAndSet(false, true)) {
            return true;
        }

        try {
            final Field ieBytesField = ScanResult.InformationElement.class.getDeclaredField("bytes");
            ieBytesField.setAccessible(true);

            final Field affiliatedLinksField = multiLinkClass.getDeclaredField("mAffiliatedLinks");
            affiliatedLinksField.setAccessible(true);

            final Method setLinkIdMethod = MloLink.class.getDeclaredMethod("setLinkId", int.class);
            setLinkIdMethod.setAccessible(true);

            final Method setApMacAddressMethod =
                    MloLink.class.getDeclaredMethod("setApMacAddress", MacAddress.class);
            setApMacAddressMethod.setAccessible(true);

            XposedHelpers.findAndHookMethod(
                    multiLinkClass,
                    TARGET_METHOD,
                    ScanResult.InformationElement.class,
                    int.class,
                    new XC_MethodReplacement() {
                        @Override
                        protected Object replaceHookedMethod(MethodHookParam param) {
                            try {
                                Object ieObj = param.args[0];
                                int offset = (Integer) param.args[1];
                                if (ieObj == null) {
                                    return Boolean.FALSE;
                                }
                                byte[] bytes = (byte[]) ieBytesField.get(ieObj);
                                @SuppressWarnings("unchecked")
                                final List<Object> affiliatedLinks =
                                        (List<Object>) affiliatedLinksField.get(param.thisObject);

                                MultiLinkParser.ParseResult res = MultiLinkParser.parseLinkInfoField(
                                        bytes,
                                        offset,
                                        new MultiLinkParser.LinkConsumer() {
                                            @Override
                                            public void onAffiliatedLink(int linkId, byte[] apMacBytes) {
                                                try {
                                                    MloLink link = new MloLink();
                                                    setLinkIdMethod.invoke(link, linkId);
                                                    if (apMacBytes != null) {
                                                        setApMacAddressMethod.invoke(
                                                                link, MacAddress.fromBytes(apMacBytes));
                                                    }
                                                    if (affiliatedLinks != null) {
                                                        affiliatedLinks.add(link);
                                                    }
                                                } catch (Throwable inner) {
                                                    logError("Failed creating MloLink", inner);
                                                }
                                            }
                                        });

                                if (res.wouldHaveLooped) {
                                    int count = sLoopPreventedCount.incrementAndGet();
                                    if (count <= 5 || (count % 100) == 0) {
                                        log("Prevented MultiLink infinite loop (count=" + count
                                                + ", valid=" + res.valid
                                                + ", ieLen=" + (bytes != null ? bytes.length : -1)
                                                + ", offset=" + offset + ")");
                                    }
                                }

                                return Boolean.valueOf(res.valid);
                            } catch (Throwable t) {
                                logError("Error in hooked parseLinkInfoField; returning false safely", t);
                                return Boolean.FALSE;
                            }
                        }
                    });

            log("SUCCESS: Hooked " + TARGET_CLASS + "." + TARGET_METHOD + " via " + source);
            return true;
        } catch (Throwable t) {
            sHookInstalled.set(false);
            logError("Failed installing hook via " + source, t);
            return false;
        }
    }

    private static void log(String msg) {
        Log.i(TAG, msg);
        XposedBridge.log(TAG + ": " + msg);
    }

    private static void logError(String msg, Throwable t) {
        Log.e(TAG, msg, t);
        XposedBridge.log(TAG + ": " + msg + " -> " + t);
    }
}
