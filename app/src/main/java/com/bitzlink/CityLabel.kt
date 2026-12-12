package com.bitzlink

import android.content.Context
import android.content.pm.PackageManager
import android.location.Criteria
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** City labels for the Relay Map: MAIN city only, "City, Country".
 *
 *  Privacy rules, by design:
 *  - Coarse location only, never fine/precise location.
 *  - The phone turns a fix into a MAIN city on-device, using a
 *    built-in table of major cities — never a suburb. Inala,
 *    Forest Lake, Springfield etc. all resolve to Brisbane.
 *    A suburb name is never shared: that would say where
 *    someone lives, and that is too sketchy.
 *  - Latitude/longitude are NEVER stored, logged, or sent anywhere.
 *    Only the "City, Country" text leaves the phone, over Tor.
 *    Map pins are placed at the major city's centre (a public
 *    point, the same for everyone in that city), never at a
 *    phone's real position.
 *  - Only the host and backups share a city. Regular members share
 *    nothing. A city is shown on the Relay Map under the host node
 *    and under backup nodes — never under a regular member.
 *  - No map SDK, no Google Maps, no API key. The actual map is a
 *    WebView showing OpenStreetMap tiles (Leaflet), with pins at
 *    city centres only. */
object CityLabel {

    // A cached fix older than this is not "my city now".
    private const val MAX_FIX_AGE_MS = 5 * 60 * 1000L

    data class MajorCity(
        val name: String, val country: String,
        val lat: Double, val lon: Double)

    // Major cities only — city centres, public points. The nearest
    // one within 200 km wins, so a suburb always snaps to its main
    // city (Inala -> Brisbane, Parramatta -> Sydney, etc.).
    private val MAJOR_CITIES = listOf(
        MajorCity("Brisbane", "Australia", -27.4698, 153.0251),
        MajorCity("Gold Coast", "Australia", -28.0167, 153.4000),
        MajorCity("Sunshine Coast", "Australia", -26.6500, 153.0667),
        MajorCity("Sydney", "Australia", -33.8688, 151.2093),
        MajorCity("Melbourne", "Australia", -37.8136, 144.9631),
        MajorCity("Perth", "Australia", -31.9505, 115.8605),
        MajorCity("Adelaide", "Australia", -34.9285, 138.6007),
        MajorCity("Canberra", "Australia", -35.2809, 149.1300),
        MajorCity("Hobart", "Australia", -42.8821, 147.3272),
        MajorCity("Darwin", "Australia", -12.4634, 130.8456),
        MajorCity("Cairns", "Australia", -16.9186, 145.7781),
        MajorCity("Townsville", "Australia", -19.2590, 146.8169),
        MajorCity("Newcastle", "Australia", -32.9283, 151.7817),
        MajorCity("Wollongong", "Australia", -34.4278, 150.8931),
        MajorCity("Geelong", "Australia", -38.1499, 144.3617),
        MajorCity("Toowoomba", "Australia", -27.5598, 151.9507),
        MajorCity("Ballarat", "Australia", -37.5622, 143.8503),
        MajorCity("Bendigo", "Australia", -36.7570, 144.2794),
        MajorCity("Alice Springs", "Australia", -23.6980, 133.8807),
        MajorCity("Launceston", "Australia", -41.4332, 147.1441),
        MajorCity("Auckland", "New Zealand", -36.8485, 174.7633),
        MajorCity("Wellington", "New Zealand", -41.2865, 174.7762),
        MajorCity("Christchurch", "New Zealand", -43.5321, 172.6362),
        MajorCity("New York", "USA", 40.7128, -74.0060),
        MajorCity("Los Angeles", "USA", 34.0522, -118.2437),
        MajorCity("Chicago", "USA", 41.8781, -87.6298),
        MajorCity("Houston", "USA", 29.7604, -95.3698),
        MajorCity("Phoenix", "USA", 33.4484, -112.0740),
        MajorCity("San Francisco", "USA", 37.7749, -122.4194),
        MajorCity("Seattle", "USA", 47.6062, -122.3321),
        MajorCity("Miami", "USA", 25.7617, -80.1918),
        MajorCity("Atlanta", "USA", 33.7490, -84.3880),
        MajorCity("Boston", "USA", 42.3601, -71.0589),
        MajorCity("Dallas", "USA", 32.7767, -96.7970),
        MajorCity("Denver", "USA", 39.7392, -104.9903),
        MajorCity("Las Vegas", "USA", 36.1699, -115.1398),
        MajorCity("Portland", "USA", 45.5152, -122.6784),
        MajorCity("San Diego", "USA", 32.7157, -117.1611),
        MajorCity("Austin", "USA", 30.2672, -97.7431),
        MajorCity("Nashville", "USA", 36.1627, -86.7816),
        MajorCity("New Orleans", "USA", 29.9511, -90.0715),
        MajorCity("Honolulu", "USA", 21.3099, -157.8581),
        MajorCity("Anchorage", "USA", 61.2181, -149.9003),
        MajorCity("Toronto", "Canada", 43.6532, -79.3832),
        MajorCity("Vancouver", "Canada", 49.2827, -123.1207),
        MajorCity("Montreal", "Canada", 45.5017, -73.5673),
        MajorCity("Mexico City", "Mexico", 19.4326, -99.1332),
        MajorCity("London", "United Kingdom", 51.5074, -0.1278),
        MajorCity("Manchester", "United Kingdom", 53.4808, -2.2426),
        MajorCity("Birmingham", "United Kingdom", 52.4862, -1.8904),
        MajorCity("Glasgow", "United Kingdom", 55.8642, -4.2518),
        MajorCity("Edinburgh", "United Kingdom", 55.9533, -3.1883),
        MajorCity("Dublin", "Ireland", 53.3498, -6.2603),
        MajorCity("Paris", "France", 48.8566, 2.3522),
        MajorCity("Berlin", "Germany", 52.5200, 13.4050),
        MajorCity("Amsterdam", "Netherlands", 52.3676, 4.9041),
        MajorCity("Madrid", "Spain", 40.4168, -3.7038),
        MajorCity("Rome", "Italy", 41.9028, 12.4964),
        MajorCity("Barcelona", "Spain", 41.3874, 2.1686),
        MajorCity("Vienna", "Austria", 48.2082, 16.3738),
        MajorCity("Stockholm", "Sweden", 59.3293, 18.0686),
        MajorCity("Oslo", "Norway", 59.9139, 10.7522),
        MajorCity("Copenhagen", "Denmark", 55.6761, 12.5683),
        MajorCity("Athens", "Greece", 37.9838, 23.7275),
        MajorCity("Lisbon", "Portugal", 38.7223, -9.1393),
        MajorCity("Warsaw", "Poland", 52.2297, 21.0122),
        MajorCity("Tokyo", "Japan", 35.6762, 139.6503),
        MajorCity("Seoul", "South Korea", 37.5665, 126.9780),
        MajorCity("Beijing", "China", 39.9042, 116.4074),
        MajorCity("Shanghai", "China", 31.2304, 121.4737),
        MajorCity("Hong Kong", "China", 22.3193, 114.1694),
        MajorCity("Singapore", "Singapore", 1.3521, 103.8198),
        MajorCity("Bangkok", "Thailand", 13.7563, 100.5018),
        MajorCity("Mumbai", "India", 19.0760, 72.8777),
        MajorCity("Delhi", "India", 28.6139, 77.2090),
        MajorCity("Sao Paulo", "Brazil", -23.5505, -46.6333),
        MajorCity("Rio de Janeiro", "Brazil", -22.9068, -43.1729),
        MajorCity("Buenos Aires", "Argentina", -34.6037, -58.3816),
        MajorCity("Cape Town", "South Africa", -33.9249, 18.4241),
        MajorCity("Johannesburg", "South Africa", -26.2041, 28.0473),
        MajorCity("Cairo", "Egypt", 30.0444, 31.2357),
        MajorCity("Dubai", "UAE", 25.2048, 55.2708)
    )

    private const val MAX_CITY_KM = 200.0

    private fun distanceKm(
        lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Nearest major city within 200 km, or null. A suburb is
     *  never returned — only a main city from the table. */
    @JvmStatic
    fun nearestMajorCity(lat: Double, lon: Double): MajorCity? {
        var best: MajorCity? = null
        var bestKm = Double.MAX_VALUE
        for (c in MAJOR_CITIES) {
            val d = distanceKm(lat, lon, c.lat, c.lon)
            if (d < bestKm) { bestKm = d; best = c }
        }
        return if (bestKm <= MAX_CITY_KM) best else null
    }

    /** "City, Country" for a fix, or null if no major city is
     *  nearby. Never a suburb, never a street. */
    @JvmStatic
    fun labelFor(lat: Double, lon: Double): String? {
        val c = nearestMajorCity(lat, lon) ?: return null
        return "${c.name}, ${c.country}"
    }

    /** True only for a major-city label from the table. A suburb
     *  like "Inala, Australia" fails this, even though it passes
     *  sanitize — so a spoofed / old client can never get a suburb
     *  label onto anyone's Relay Map. */
    @JvmStatic
    fun isMajorCityLabel(label: String?): Boolean =
        centreFor(sanitize(label)) != null

    /** City-centre coordinates for a "City, Country" label, for
     *  the map pin. This is a public city-centre point, the same
     *  for everyone in that city — never a phone's position. */
    @JvmStatic
    fun centreFor(label: String?): Pair<Double, Double>? {
        if (label == null) return null
        val want = label.trim()
        for (c in MAJOR_CITIES) {
            if ("${c.name}, ${c.country}".equals(want, ignoreCase = true)) {
                return Pair(c.lat, c.lon)
            }
        }
        return null
    }

    /** Validate a city string. Must be exactly "City, Country",
     *  letters/spaces/hyphen/apostrophe/period only, no digits,
     *  no newlines, no separators. Anything else is rejected. */
    @JvmStatic
    fun sanitize(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val t = raw.trim().take(48)
        if (!t.contains(",")) return null
        if (t.any { it.isDigit() }) return null
        if (t.contains("\n") || t.contains("\r") ||
            t.contains("\u0001") || t.contains("\u0002")) return null
        val parts = t.split(",").map { it.trim() }
        if (parts.size != 2) return null
        if (parts.any { it.isEmpty() || it.length > 30 }) return null
        if (parts.any { p ->
                !p.all { c ->
                    c.isLetter() || c == ' ' || c == '-' ||
                        c == '\'' || c == '.'
                }
            }) return null
        return "${parts[0]}, ${parts[1]}"
    }

    /** Resolve this phone's MAIN city on a background thread, then
     *  call [cb] with "City, Country" or null. The callback may run
     *  off the UI thread — callers must post to the UI thread
     *  themselves. Lat/lon are used only inside this function to
     *  find the nearest major city, and are never returned. No
     *  Geocoder is used: its locality is a suburb (Inala), which
     *  is exactly what must never be shared. */
    @JvmStatic
    fun resolve(context: Context, cb: (String?) -> Unit) {
        Thread({
            try {
                if (context.checkSelfPermission(
                        android.Manifest.permission.ACCESS_COARSE_LOCATION)
                    != PackageManager.PERMISSION_GRANTED) {
                    cb(null); return@Thread
                }
                val lm = context.getSystemService(
                    Context.LOCATION_SERVICE) as? LocationManager
                    ?: run { cb(null); return@Thread }
                var loc: Location? = null
                for (provider in listOf(
                    LocationManager.NETWORK_PROVIDER,
                    LocationManager.PASSIVE_PROVIDER)) {
                    try {
                        val candidate =
                            lm.getLastKnownLocation(provider)
                        // Reject stale fixes: a cached location
                        // from hours ago (another city entirely)
                        // must not be shared as "my city now".
                        if (candidate != null &&
                            System.currentTimeMillis() -
                                candidate.time < MAX_FIX_AGE_MS) {
                            loc = candidate
                            break
                        }
                    } catch (_: Exception) { }
                }
                if (loc == null) {
                    // No cached fix: one coarse single update,
                    // at most 10 seconds, then give up.
                    val latch = CountDownLatch(1)
                    var found: Location? = null
                    val listener = object : LocationListener {
                        override fun onLocationChanged(l: Location) {
                            found = l; latch.countDown()
                        }
                        @Deprecated("Deprecated in Java")
                        override fun onStatusChanged(
                            provider: String?, status: Int,
                            extras: Bundle?) { }
                        override fun onProviderEnabled(
                            provider: String) { }
                        override fun onProviderDisabled(
                            provider: String) { latch.countDown() }
                    }
                    try {
                        val criteria = Criteria().apply {
                            accuracy = Criteria.ACCURACY_COARSE
                            powerRequirement = Criteria.POWER_LOW
                        }
                        lm.requestSingleUpdate(
                            criteria, listener, Looper.getMainLooper())
                        latch.await(10, TimeUnit.SECONDS)
                        try { lm.removeUpdates(listener) }
                        catch (_: Exception) { }
                    } catch (_: Exception) { }
                    loc = found
                }
                if (loc == null) { cb(null); return@Thread }
                cb(labelFor(loc.latitude, loc.longitude))
            } catch (_: Exception) {
                cb(null)
            }
        }, "meshchat-city-resolve").start()
    }
}
