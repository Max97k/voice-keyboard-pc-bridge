// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.util

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import java.util.concurrent.atomic.AtomicBoolean

fun Context.hasPermission(permission: String): Boolean {
    return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
}

fun Context.canDrawOverlays(): Boolean = Settings.canDrawOverlays(this)

fun Context.isNetworkAvailable(): Boolean {
    val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
    val net = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(net) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}

/**
 * Observes default network switches/losses while ignoring the initial callback for the already-active network.
 * Returns an idempotent unregister lambda.
 */
fun Context.observeDefaultNetworkChanges(onNetworkChanged: () -> Unit): () -> Unit {
    val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return {}
    var activeNetwork: Network? = runCatching { cm.activeNetwork }.getOrNull()
    var sawInitial = activeNetwork != null
    val unregistered = AtomicBoolean(false)

    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (!sawInitial) {
                sawInitial = true
                activeNetwork = network
                return
            }
            if (activeNetwork != network) {
                activeNetwork = network
                onNetworkChanged()
            }
        }

        override fun onLost(network: Network) {
            if (activeNetwork == network) {
                activeNetwork = null
                onNetworkChanged()
            }
        }
    }

    val registered = runCatching {
        cm.registerDefaultNetworkCallback(callback)
        true
    }.getOrDefault(false)
    if (!registered) return {}

    return {
        if (unregistered.compareAndSet(false, true)) {
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }
}

fun Context.openAppDetailsSettings() {
    runCatching {
        startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
            }
        )
    }
}

fun Context.openExternalUrl(url: String): Boolean {
    return try {
        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

fun Context.readClipboardText(): String? {
    return try {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        if (!cm.hasPrimaryClip()) return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        clip.getItemAt(0)?.text?.toString()?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }
}

/** Writes plain text to the system clipboard and returns false if empty or Binder rejects it. */
fun Context.copyTextToClipboard(label: String, text: String): Boolean {
    if (text.isEmpty()) return false
    return try {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        true
    } catch (_: RuntimeException) {
        false
    }
}
