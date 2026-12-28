package com.rs.frameengine;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Best-effort Android host inspection without a compile-time Android SDK
 * dependency. It never initializes LiteRT and never requests permissions.
 *
 * A Fabric mod is not an Android application component. Finding Android API
 * classes does not imply that an application Context is available to it.
 */
public final class RifeRuntimeEnvironmentProbe {
    private static final String ANDROID_CONTEXT = "android.content.Context";
    private static final String ANDROID_APPLICATION = "android.app.Application";
    private static final String ACTIVITY_THREAD = "android.app.ActivityThread";

    public static final class Result {
        private final boolean androidRuntime;
        private final boolean contextApiVisible;
        private final boolean applicationApiVisible;
        private final boolean activityThreadVisible;
        private final boolean applicationAccessorVisible;
        private final String classLoaderName;

        private Result(boolean androidRuntime, boolean contextApiVisible,
                       boolean applicationApiVisible, boolean activityThreadVisible,
                       boolean applicationAccessorVisible, String classLoaderName) {
            this.androidRuntime = androidRuntime;
            this.contextApiVisible = contextApiVisible;
            this.applicationApiVisible = applicationApiVisible;
            this.activityThreadVisible = activityThreadVisible;
            this.applicationAccessorVisible = applicationAccessorVisible;
            this.classLoaderName = classLoaderName;
        }

        public boolean isAndroidRuntime() { return androidRuntime; }
        public boolean isContextApiVisible() { return contextApiVisible; }
        public boolean isApplicationApiVisible() { return applicationApiVisible; }
        public boolean isActivityThreadVisible() { return activityThreadVisible; }
        public boolean isApplicationAccessorVisible() { return applicationAccessorVisible; }

        public String describe() {
            if (!androidRuntime) {
                return "Android runtime not detected; Android Context unavailable";
            }
            return "Android runtime detected; Context API=" + contextApiVisible
                    + ", Application API=" + applicationApiVisible
                    + ", ActivityThread visible=" + activityThreadVisible
                    + ", currentApplication accessor visible=" + applicationAccessorVisible
                    + ", classLoader=" + classLoaderName
                    + "; no Context instance has been obtained";
        }
    }

    private RifeRuntimeEnvironmentProbe() {}

    public static Result inspect(ClassLoader suppliedLoader) {
        ClassLoader loader = suppliedLoader != null
                ? suppliedLoader : RifeRuntimeEnvironmentProbe.class.getClassLoader();
        boolean android = isAndroidRuntime();
        boolean context = hasClass(ANDROID_CONTEXT, loader);
        boolean application = hasClass(ANDROID_APPLICATION, loader);
        boolean activityThread = hasClass(ACTIVITY_THREAD, loader);
        boolean accessor = hasCurrentApplicationAccessor(loader);
        String loaderName = loader == null ? "bootstrap"
                : loader.getClass().getName();
        return new Result(android, context, application, activityThread, accessor, loaderName);
    }

    private static boolean isAndroidRuntime() {
        String vm = System.getProperty("java.vm.name", "");
        String runtime = System.getProperty("java.runtime.name", "");
        return vm.toLowerCase(java.util.Locale.ROOT).contains("dalvik")
                || runtime.toLowerCase(java.util.Locale.ROOT).contains("android");
    }

    private static boolean hasClass(String name, ClassLoader loader) {
        try {
            Class.forName(name, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
            return false;
        }
    }

    private static boolean hasCurrentApplicationAccessor(ClassLoader loader) {
        try {
            Class<?> type = Class.forName(ACTIVITY_THREAD, false, loader);
            for (Method method : type.getDeclaredMethods()) {
                if (method.getName().equals("currentApplication")
                        && Modifier.isStatic(method.getModifiers())
                        && method.getParameterCount() == 0) {
                    return true;
                }
            }
        } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
            return false;
        }
        return false;
    }
}
