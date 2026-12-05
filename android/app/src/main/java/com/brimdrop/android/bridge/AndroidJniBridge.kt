package com.brimdrop.android.bridge

import android.content.Context
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Registers the Android `JavaVM` + `Application` context with `iroh::dns::install_android_jni_context`
 * inside `libbrimdrop_ffi.so` so Rust's `iroh` DNS resolver reads the active network's DNS servers
 * cleanly via `ConnectivityManager` without uninitialized `ndk_context` errors.
 */
object AndroidJniBridge {
    private const val TAG = "BrimdropJni"
    private val initialized = AtomicBoolean(false)

    @JvmStatic
    private external fun nativeInitContext(appContext: Context)

    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        runCatching {
            System.loadLibrary("brimdrop_ffi")
            nativeInitContext(context.applicationContext)
        }.onFailure { err ->
            Log.w(TAG, "Unable to initialize Android JNI context for iroh: ${err.message}")
        }
    }
}
