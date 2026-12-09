package io.github.taskin26.baskonus

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Telefonun o anki konumu; Google hizmetleri gerekmez. */
object Locator {
    fun isAllowed(context: Context) = listOf(
        Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION
    ).any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** En geç [timeoutMs] içinde konum; bulunamazsa son 10 dakikadaki bilinen konum, o da yoksa null. */
    @SuppressLint("MissingPermission")
    suspend fun current(context: Context, timeoutMs: Long = 20_000): Location? {
        if (!isAllowed(context)) return null
        val manager = context.getSystemService(LocationManager::class.java)
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
            .filter { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
        val recent = providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 10 * 60_000 }
            .minByOrNull { it.accuracy }
        if (providers.isEmpty()) return recent
        val fresh = withTimeoutOrNull(timeoutMs) {
            coroutineScope {
                // Hangisi önce bulursa; biri hata verirse diğeri beklenir
                val found = Channel<Location>(Channel.CONFLATED)
                val tries = providers.map { provider ->
                    launch { runCatching { single(context, manager, provider) }.onSuccess { found.trySend(it) } }
                }
                found.receive().also { tries.forEach { it.cancel() } }
            }
        }
        return fresh ?: recent
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private suspend fun single(context: Context, manager: LocationManager, provider: String): Location {
        val result = CompletableDeferred<Location>()
        if (Build.VERSION.SDK_INT >= 30) {
            val signal = CancellationSignal()
            try {
                manager.getCurrentLocation(provider, signal, context.mainExecutor) { it?.let(result::complete) }
                return result.await()
            } finally {
                signal.cancel()
            }
        }
        val listener = LocationListener { result.complete(it) }
        try {
            manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            return result.await()
        } finally {
            manager.removeUpdates(listener)
        }
    }

    /** Haritada açılacak bağlantı. */
    fun mapUrl(lat: Double, lon: Double) = "https://maps.google.com/?q=$lat,$lon"
}
