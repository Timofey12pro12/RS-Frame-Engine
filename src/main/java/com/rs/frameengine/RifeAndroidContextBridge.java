package com.rs.frameengine;

import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Explicit launcher-owned bridge for obtaining an Android application Context.
 *
 * The mod never probes hidden Android APIs or guesses which Activity or
 * Application instance owns the process. A launcher must opt in by registering
 * a provider before the Fabric client entrypoint initializes. Context is
 * resolved only when a runtime backend requests it, normally on the worker.
 */
public final class RifeAndroidContextBridge {
    private static final String ANDROID_CONTEXT = "android.content.Context";
    private static final AtomicReference<RifeAndroidContextProvider> PROVIDER =
            new AtomicReference<>();

    private RifeAndroidContextBridge() {}

    /** Registers the launcher bridge exactly once. Re-registering the same instance is harmless. */
    public static void register(RifeAndroidContextProvider provider) {
        if (provider == null) {
            throw new IllegalArgumentException("Context provider must not be null");
        }
        RifeAndroidContextProvider current = PROVIDER.get();
        if (current == provider) return;
        if (!PROVIDER.compareAndSet(null, provider)) {
            throw new IllegalStateException("An Android Context provider is already registered");
        }
    }

    public static boolean isProviderRegistered() {
        return PROVIDER.get() != null;
    }

    /** Safe diagnostic: does not invoke the provider or acquire Context. */
    public static String describe() {
        RifeAndroidContextProvider provider = PROVIDER.get();
        if (provider == null) return "launcher Context bridge not registered";
        String name;
        try {
            name = provider.getProviderName();
        } catch (RuntimeException failure) {
            name = "provider-name-error";
        }
        if (name == null || name.isBlank()) name = "unnamed launcher provider";
        return "launcher Context bridge registered: " + name;
    }

    /**
     * Obtains and validates the application's Context. Call only from a
     * background initialization path, never from a render callback.
     */
    public static Object requireApplicationContext(ClassLoader suppliedLoader) {
        RifeAndroidContextProvider provider = PROVIDER.get();
        if (provider == null) {
            throw new IllegalStateException(
                    "No launcher Context provider is registered; LiteRT initialization is unavailable");
        }

        ClassLoader loader = suppliedLoader != null
                ? suppliedLoader : RifeAndroidContextBridge.class.getClassLoader();
        final Class<?> contextType;
        try {
            contextType = Class.forName(ANDROID_CONTEXT, false, loader);
        } catch (ClassNotFoundException | LinkageError | SecurityException unavailable) {
            throw new IllegalStateException(
                    "Android Context API is not visible to the game class loader", unavailable);
        }

        final Object supplied;
        try {
            supplied = provider.getContext();
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Launcher Context provider failed", failure);
        }
        if (supplied == null || !contextType.isInstance(supplied)) {
            throw new IllegalStateException("Launcher provider did not return an Android Context");
        }

        try {
            Method accessor = contextType.getMethod("getApplicationContext");
            Object applicationContext = accessor.invoke(supplied);
            if (applicationContext == null || !contextType.isInstance(applicationContext)) {
                throw new IllegalStateException("Android application Context is unavailable");
            }
            return applicationContext;
        } catch (ReflectiveOperationException | LinkageError failure) {
            throw new IllegalStateException("Could not resolve Android application Context", failure);
        }
    }
}
