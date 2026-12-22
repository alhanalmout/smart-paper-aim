package com.example

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

import java.util.UUID

private const val TAG = "AppCheckInit"
private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

@Volatile
private var debugTokenSource: String = "Unavailable"

fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            val initialized = FirebaseApp.initializeApp(context)
            if (initialized == null && FirebaseApp.getApps(context).isEmpty()) {
                debugTokenSource = "Firebase not configured"
                Log.w(TAG, "FirebaseApp is not configured (missing or invalid google-services.json). Skipping App Check setup.")
                return
            }
        }

        if (BuildConfig.DEBUG) {
            val persistenceKey = FirebaseApp.getInstance().persistenceKey
            val prefs = context.getSharedPreferences(
                "$DEBUG_STORE_PREFIX$persistenceKey",
                Context.MODE_PRIVATE
            )
            val intentToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.trim()
            val savedToken = prefs.getString(DEBUG_SECRET_KEY, null)?.trim()

            when {
                !intentToken.isNullOrEmpty() -> {
                    // Synchronous commit ensures token is persisted before DebugAppCheckProviderFactory initializes.
                    prefs.edit()
                        .putString(DEBUG_SECRET_KEY, intentToken)
                        .commit()
                    debugTokenSource = "Intent extra"
                    Log.d(TAG, "App Check debug secret configured from Intent extra.")
                }
                !savedToken.isNullOrEmpty() -> {
                    debugTokenSource = "Saved on device"
                    Log.d(TAG, "Reusing persisted App Check debug secret.")
                }
                else -> {
                    val generated = UUID.randomUUID().toString()
                    prefs.edit()
                        .putString(DEBUG_SECRET_KEY, generated)
                        .commit()
                    debugTokenSource = "Generated on device"
                    Log.d(TAG, "Generated and persisted new App Check debug secret for sideloaded debug build.")
                }
            }

            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        } else {
            debugTokenSource = "Release build (reCAPTCHA)"
            val resId = context.resources.getIdentifier(
                RECAPTCHA_SITE_KEY_RES,
                "string",
                context.packageName
            )
            if (resId != 0) {
                val siteKey = context.getString(resId)
                if (siteKey.isNotBlank()) {
                    FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                    )
                    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
                } else {
                    Log.e(TAG, "recaptcha_site_key resource string is blank.")
                }
            } else {
                Log.e(TAG, "recaptcha_site_key string resource not found in package.")
            }
        }
    } catch (e: Exception) {
        debugTokenSource = "Initialization failed"
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}

/**
 * Returns the local App Check debug secret UUID ONLY in debug builds.
 * Always returns null in release builds so no secret material is exposed.
 */
fun getAppCheckDebugToken(context: Context): String? {
    if (!BuildConfig.DEBUG) return null
    return try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
        val persistenceKey = FirebaseApp.getInstance().persistenceKey
        val prefs = context.getSharedPreferences(
            "$DEBUG_STORE_PREFIX$persistenceKey",
            Context.MODE_PRIVATE
        )
        prefs.getString(DEBUG_SECRET_KEY, null)?.takeIf { it.isNotBlank() }
    } catch (e: Exception) {
        Log.w(TAG, "Could not read App Check debug secret", e)
        null
    }
}

fun getAppCheckDebugTokenSource(): String = debugTokenSource

fun isAppCheckDebugBuild(): Boolean = BuildConfig.DEBUG
