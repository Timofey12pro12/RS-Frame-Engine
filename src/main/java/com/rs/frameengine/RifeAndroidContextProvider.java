package com.rs.frameengine;

/**
 * Implemented by an Android launcher integration and registered before the
 * Fabric client entrypoint initializes. The returned object must be an Android
 * Context; the bridge normalizes it to the application Context.
 *
 * Object is used deliberately so this API adds no Android SDK compile-time
 * dependency to the Fabric mod.
 */
public interface RifeAndroidContextProvider {
    /** Returns the launcher's current Android Context without blocking. */
    Object getContext();

    /** Stable diagnostic name for the launcher integration. */
    String getProviderName();
}
