package com.wmods.wppenhacer.xposed.features.general

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.os.Build
import com.highcapable.kavaref.KavaRef.Companion.resolve
import com.highcapable.yukihookapi.extension.kavaref.hook
import com.wmods.wppenhacer.xposed.core.Feature
import com.wmods.wppenhacer.xposed.utils.YukiLog

/**
 * Forces Android's predictive back gesture animation on in WhatsApp.
 *
 * Android 13+ decides whether an app gets the predictive back preview through
 * the hidden framework method
 * `android.window.WindowOnBackInvokedDispatcher.isOnBackInvokedCallbackEnabled`.
 * Returning `true` from both of its overloads makes the system treat WhatsApp as
 * opted in. This only runs inside WhatsApp / WhatsApp Business processes, which
 * are the only packages [FeatureLoader][com.wmods.wppenhacer.xposed.core.FeatureLoader]
 * is loaded into.
 */
class PredictiveBack(classLoader: ClassLoader, preferences: SharedPreferences) :
    Feature(classLoader, preferences) {

    override fun getPluginName(): String = "PredictiveBack"

    override fun isEnabled(): Boolean = xprefs.getBoolean("predictive_back", false)

    override fun doHook() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            log("Predictive back skipped: requires Android 13+ (API ${Build.VERSION.SDK_INT})")
            return
        }

        val dispatcher = try {
            classLoader.loadClass("android.window.WindowOnBackInvokedDispatcher")
        } catch (e: ClassNotFoundException) {
            logError("Predictive back skipped: WindowOnBackInvokedDispatcher class not found", e)
            return
        }

        try {
            dispatcher.resolve().firstMethod {
                name = "isOnBackInvokedCallbackEnabled"
                parameters(Context::class)
            }.hook {
                after { result = true }
            }
            log("Hooked isOnBackInvokedCallbackEnabled(Context)")
        } catch (e: Throwable) {
            logError("Predictive back: isOnBackInvokedCallbackEnabled(Context) not hooked", e)
        }

        try {
            dispatcher.resolve().firstMethod {
                name = "isOnBackInvokedCallbackEnabled"
                parameters(ActivityInfo::class, ApplicationInfo::class, SupplierClass)
            }.hook {
                after { result = true }
            }
            log("Hooked isOnBackInvokedCallbackEnabled(ActivityInfo, ApplicationInfo, Supplier)")
        } catch (e: Throwable) {
            logError("Predictive back: isOnBackInvokedCallbackEnabled(ActivityInfo, ApplicationInfo, Supplier) not hooked", e)
        }
    }

    private fun logError(message: String, throwable: Throwable) {
        YukiLog.log(throwable)
        log(message)
    }

    private companion object {
        /** `java.util.function.Supplier`, resolved reflectively to avoid API-level coupling. */
        val SupplierClass: Class<*> = Class.forName("java.util.function.Supplier")
    }
}
