package com.embow.tv.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * F2b · Signing-certificate fingerprint for the venue-device
 * attestation policy.
 *
 * EMBOW TV is distributed as a sideloaded APK, so Play Integrity's
 * app-recognition/licensing verdicts cannot pass for it. The server
 * policy therefore pins the SHA-256 of EMBOW's own signing
 * certificate: first contact records it, the same certificate keeps
 * the device SELF_SIGNED, and a different certificate flips the
 * device to FAILED (see record_device_attestation in the web repo).
 */
object DeviceIntegrity {

    @Volatile
    private var cached: String? = null
    @Volatile
    private var computed = false

    fun signingCertSha256(context: Context): String? {
        if (computed) return cached
        synchronized(this) {
            if (computed) return cached
            cached = compute(context)
            computed = true
            return cached
        }
    }

    private fun compute(context: Context): String? {
        return try {
            val pm = context.packageManager
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                info.signingInfo?.apkContentsSigners
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
            }
            val cert = signatures?.firstOrNull() ?: return null
            val digest = MessageDigest.getInstance("SHA-256").digest(cert.toByteArray())
            digest.joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            null
        }
    }
}
