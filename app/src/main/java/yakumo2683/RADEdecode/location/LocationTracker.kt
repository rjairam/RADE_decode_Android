// Modified 2026-12-22 for RADE Flex Preview to use Android location providers.
package yakumo2683.RADEdecode.location

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Looper
import androidx.core.content.ContextCompat
import android.location.LocationManager
import android.os.Build
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * GPS location tracker with Maidenhead grid square calculation.
 * Uses Android location providers without a Play Services dependency.
 */
class LocationTracker(private val context: Context) {

    data class LocationState(
        val latitude: Double? = null,
        val longitude: Double? = null,
        val altitude: Double? = null,
        val gridSquare: String = "",
        val hasPermission: Boolean = false,
        val isTracking: Boolean = false
    )

    private val _state = MutableStateFlow(LocationState())
    val state: StateFlow<LocationState> = _state.asStateFlow()

    private val manager = context.getSystemService(LocationManager::class.java)
    private val listener = object : LocationListenerCompat {
        override fun onLocationChanged(location: Location) {
            if (_state.value.isTracking) updateLocation(location)
        }
    }

    fun startTracking() {
        if (_state.value.isTracking) return
        if (!hasLocationPermission()) {
            _state.value = _state.value.copy(hasPermission = false)
            return
        }

        _state.value = _state.value.copy(hasPermission = true)

        val locationManager = manager ?: return
        val request = LocationRequestCompat.Builder(30_000)
            .setQuality(LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY)
            .setMinUpdateIntervalMillis(10_000)
            .setMinUpdateDistanceMeters(50f)
            .build()
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
        }
        // Prefer a single power-efficient provider and allow GPS-only devices.
        for (provider in providers) {
            try {
                if (!locationManager.isProviderEnabled(provider)) continue
                LocationManagerCompat.requestLocationUpdates(
                    locationManager, provider, request, listener, Looper.getMainLooper()
                )
                _state.value = _state.value.copy(isTracking = true)
                locationManager.getLastKnownLocation(provider)?.let(::updateLocation)
                return
            } catch (_: SecurityException) {
                if (!hasLocationPermission()) {
                    _state.value = _state.value.copy(hasPermission = false)
                    return
                }
            } catch (_: IllegalArgumentException) {
                // A provider can disappear between the availability check and request.
            }
        }
    }

    fun stopTracking() {
        manager?.let { LocationManagerCompat.removeUpdates(it, listener) }
        _state.value = _state.value.copy(isTracking = false)
    }

    private fun updateLocation(location: Location) {
        val grid = toMaidenhead(location.latitude, location.longitude)
        _state.value = _state.value.copy(
            latitude = location.latitude,
            longitude = location.longitude,
            altitude = if (location.hasAltitude()) location.altitude else null,
            gridSquare = grid
        )
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        /**
         * Convert latitude/longitude to 6-character Maidenhead grid square.
         * e.g. (35.6762, 139.6503) → "PM95ur"
         */
        /**
         * Convert Maidenhead grid square to approximate center lat/lon.
         * Supports 2, 4, or 6 character grids.
         */
        fun fromMaidenhead(grid: String): Pair<Double, Double>? {
            val g = grid.uppercase()
            if (g.length < 2) return null
            // Validate the field/square ranges: placeholder locators such as
            // "UN00KN" (ezDV / this app's "unknown" fallback, field U > R)
            // must not be plotted at a bogus map position.
            if (g[0] !in 'A'..'R' || g[1] !in 'A'..'R') return null
            if (g.length >= 4 && (!g[2].isDigit() || !g[3].isDigit())) return null
            if (g.length >= 6 && (g[4] !in 'A'..'X' || g[5] !in 'A'..'X')) return null

            var lon = (g[0] - 'A') * 20.0 - 180.0
            var lat = (g[1] - 'A') * 10.0 - 90.0

            if (g.length >= 4) {
                lon += (g[2] - '0') * 2.0
                lat += (g[3] - '0') * 1.0
            }
            if (g.length >= 6) {
                val c4 = g[4].lowercaseChar()
                val c5 = g[5].lowercaseChar()
                lon += (c4 - 'a') / 12.0
                lat += (c5 - 'a') / 24.0
                // Center of subsquare
                lon += 1.0 / 24.0
                lat += 1.0 / 48.0
            } else if (g.length >= 4) {
                lon += 1.0; lat += 0.5   // Center of square
            } else {
                lon += 10.0; lat += 5.0  // Center of field
            }
            return Pair(lat, lon)
        }

        fun toMaidenhead(lat: Double, lon: Double): String {
            val adjLon = lon + 180.0
            val adjLat = lat + 90.0

            val field1 = ('A' + (adjLon / 20.0).toInt())
            val field2 = ('A' + (adjLat / 10.0).toInt())

            val square1 = ('0' + ((adjLon % 20.0) / 2.0).toInt())
            val square2 = ('0' + ((adjLat % 10.0) / 1.0).toInt())

            val sub1 = ('a' + ((adjLon % 2.0) * 12.0).toInt())
            val sub2 = ('a' + ((adjLat % 1.0) * 24.0).toInt())

            return "$field1$field2$square1$square2$sub1$sub2"
        }
    }
}
