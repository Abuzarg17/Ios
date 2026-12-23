package app.printjet.lock

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.hardware.fingerprint.FingerprintManager
import android.os.Build
import android.os.CancellationSignal
import android.util.Log
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** Opening something by fingerprint or face instead of its PIN. */
interface Biometrics {

    enum class Support { NONE, NOT_SET_UP, READY }

    fun support(context: Context): Support

    /** Shows the phone's own prompt; false if the user would rather type the PIN, or it didn't work. */
    suspend fun ask(activity: Activity, title: String): Boolean

    companion object {
        /** Tests put a stand-in here. */
        var phone: Biometrics = PhoneBiometrics
    }
}

/** Android's own prompt, from Android 9 on. Older phones have only the PIN. */
private object PhoneBiometrics : Biometrics {

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    override fun support(context: Context): Biometrics.Support {
        val answer = when {
            Build.VERSION.SDK_INT < 28 -> return Biometrics.Support.NONE
            Build.VERSION.SDK_INT == 28 -> {
                val fingers = context.getSystemService(FingerprintManager::class.java)
                return when {
                    !context.packageManager.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT) || fingers == null || !fingers.isHardwareDetected -> Biometrics.Support.NONE
                    fingers.hasEnrolledFingerprints() -> Biometrics.Support.READY
                    else -> Biometrics.Support.NOT_SET_UP
                }
            }
            Build.VERSION.SDK_INT == 29 -> context.getSystemService(BiometricManager::class.java)?.canAuthenticate()
            else -> context.getSystemService(BiometricManager::class.java)?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_WEAK)
        }
        return when (answer) {
            BiometricManager.BIOMETRIC_SUCCESS -> Biometrics.Support.READY
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> Biometrics.Support.NOT_SET_UP
            else -> Biometrics.Support.NONE
        }
    }

    override suspend fun ask(activity: Activity, title: String): Boolean {
        if (Build.VERSION.SDK_INT < 28) return false
        return suspendCancellableCoroutine { wait ->
            fun answer(ok: Boolean) {
                if (wait.isActive) wait.resume(ok)
            }
            val stop = CancellationSignal()
            wait.invokeOnCancellation { stop.cancel() }
            val main = activity.mainExecutor
            runCatching {
                BiometricPrompt.Builder(activity)
                    .setTitle(title)
                    .setNegativeButton("Use the PIN", main) { _, _ -> answer(false) }
                    .apply {
                        // A look at the phone is enough, without a tap after it.
                        if (Build.VERSION.SDK_INT >= 29) setConfirmationRequired(false)
                        if (Build.VERSION.SDK_INT >= 30) setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK)
                    }
                    .build()
                    .authenticate(stop, main, object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = answer(true)
                        override fun onAuthenticationError(code: Int, message: CharSequence?) = answer(false)
                    })
            }.onFailure {
                Log.w("PrintJet", "fingerprint prompt not shown", it)
                answer(false)
            }
        }
    }
}
