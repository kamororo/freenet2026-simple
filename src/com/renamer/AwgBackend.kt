package com.renamer

import android.content.Context
import android.util.Log
import org.amnezia.awg.backend.GoBackend

/** Single shared AmneziaWG GoBackend instance, mirroring
 *  WgBackend: only one tunnel can be up at a time, and
 *  its state lives in this backend, not in an activity.
 *
 *  v1.34 fix (pre-existing v1.33 defect, found while harvesting
 *  the AWG classes from the v1.33 APK): the harvested
 *  org.amnezia.awg.backend.GoBackend loads "wg-go" — the plain
 *  WireGuard core, whose JNI symbols are Java_com_wireguard_* —
 *  but the org.amnezia JNI symbols
 *  (Java_org_amnezia_awg_GoBackend_awgTurnOn etc.) live ONLY in
 *  libawg-go.so, and nothing ever loaded it, so an AWG turn-on
 *  would throw UnsatisfiedLinkError. This object therefore
 *  preloads "awg-go" (AwgNativePure.NATIVE_LIB) before the first
 *  GoBackend is built; JNI resolves the symbols from any loaded
 *  library, so both .so files coexist and each engine finds its
 *  own symbols. */
object AwgBackend {
    @Volatile private var backend: GoBackend? = null

    @Volatile private var nativePreloaded = false

    /** Load libawg-go.so once, before any GoBackend native call.
     *  A missing library is logged and rethrown as
     *  IllegalStateException — an AWG turn-on without it cannot
     *  work, so failing here with a clear message beats a cryptic
     *  UnsatisfiedLinkError later. */
    @Synchronized
    fun preloadNative() {
        if (nativePreloaded) return
        try {
            System.loadLibrary(AwgNativePure.NATIVE_LIB)
            nativePreloaded = true
            Log.i("AwgBackend", "Loaded lib${AwgNativePure.NATIVE_LIB}.so")
        } catch (e: UnsatisfiedLinkError) {
            Log.e("AwgBackend", "Failed to load lib${AwgNativePure.NATIVE_LIB}.so: ${e.message}")
            throw IllegalStateException("AWG native library lib${AwgNativePure.NATIVE_LIB}.so missing", e)
        }
    }

    @Synchronized
    fun get(ctx: Context): GoBackend {
        preloadNative()
        return backend ?: GoBackend(ctx.applicationContext).also { backend = it }
    }
}
