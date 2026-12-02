package ture.dashphonera.record

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Where a clip was recorded, as a town name ("Stockholm", or "Stockholm → Uppsala" when it starts and ends in
 * different places). Looked up once from the clip's first and last GPS fix and saved next to the clip (place.txt).
 * Uses the phone's own geocoder; if the phone has none (or it fails), OpenStreetMap's Nominatim.
 */
object ClipPlace {
    private const val FILE = "place.txt"
    private val memory = ConcurrentHashMap<String, String>()

    /** Already known (no lookup). Empty string = looked up, nothing found. */
    fun cached(clip: Clip): String? = memory[clip.dir.path] ?: File(clip.dir, FILE).takeIf { it.exists() }
        ?.readText()?.trim()?.also { memory[clip.dir.path] = it }

    suspend fun lookup(context: Context, clip: Clip): String? {
        cached(clip)?.let { return it.ifEmpty { null } }
        val fixes = SpeedLog.forClip(clip).filter { it.lat != null && it.lon != null }
        if (fixes.isEmpty()) return null
        val start = town(context, fixes.first().lat!!, fixes.first().lon!!) ?: return null   // offline: try again later
        val end = town(context, fixes.last().lat!!, fixes.last().lon!!)
        val name = if (end != null && end != start) "$start → $end" else start
        memory[clip.dir.path] = name
        withContext(Dispatchers.IO) { runCatching { File(clip.dir, FILE).writeText(name) } }
        return name
    }

    private suspend fun town(context: Context, lat: Double, lon: Double): String? =
        fromGeocoder(context, lat, lon) ?: withContext(Dispatchers.IO) { fromNominatim(lat, lon) }

    private fun Address.town(): String? = locality ?: subLocality ?: subAdminArea ?: adminArea

    @Suppress("DEPRECATION")
    private suspend fun fromGeocoder(context: Context, lat: Double, lon: Double): String? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.getDefault())
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                withTimeoutOrNull(6000) {
                    suspendCancellableCoroutine { cont ->
                        geocoder.getFromLocation(lat, lon, 1, object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) { if (cont.isActive) cont.resume(addresses.firstOrNull()?.town()) }
                            override fun onError(errorMessage: String?) { if (cont.isActive) cont.resume(null) }
                        })
                    }
                }
            } else withContext(Dispatchers.IO) { geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()?.town() }
        }.getOrNull()
    }

    private fun fromNominatim(lat: Double, lon: Double): String? = runCatching {
        val lang = URLEncoder.encode(Locale.getDefault().toLanguageTag(), "UTF-8")
        val url = URL("https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=10&lat=$lat&lon=$lon&accept-language=$lang")
        val conn = url.openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", "Dashphonera/0.1 (Android dash cam app; personal use)")
        conn.connectTimeout = 8000; conn.readTimeout = 8000
        try {
            if (conn.responseCode != 200) return@runCatching null
            val a = JSONObject(conn.inputStream.bufferedReader().readText()).optJSONObject("address") ?: return@runCatching null
            listOf("city", "town", "village", "municipality", "county").firstNotNullOfOrNull { k -> a.optString(k).takeIf { it.isNotBlank() } }
        } finally { conn.disconnect() }
    }.getOrNull()
}
