package com.bitzlink

/** Actual map for the Relay Map: a WebView page using Leaflet +
 *  OpenStreetMap tiles. No map SDK, no Google Maps, no API key,
 *  no new Gradle dependency — so it still builds in Code On The
 *  Go. Pins are at MAIN city centres only (from CityLabel), the
 *  same public point for everyone in that city — never a phone's
 *  real position, never a suburb. Tiles load THROUGH Tor
 *  (TorHttp): OpenStreetMap sees a Tor exit's IP, never this
 *  phone's IP, and never who looked at which city. Slower than
 *  direct — that is the price of hiding the IP. */
object RelayMapPage {

    data class Marker(
        val who: String, val city: String, val isHost: Boolean,
        val lat: Double, val lon: Double)

    private fun js(s: String): String =
        s.replace("\\", "\\\\").replace("'", "\\'")
            .replace("\n", " ").replace("\r", " ")

    /** Full HTML page. Markers are city-centre pins. With one
     *  marker the map centres on it at city zoom (10); with
     *  several it fits them all. No markers: a plain world map
     *  with a note — callers should hide the map view instead. */
    @JvmStatic
    fun html(markers: List<Marker>): String {
        val centreLat = markers.firstOrNull()?.lat ?: -27.4698
        val centreLon = markers.firstOrNull()?.lon ?: 153.0251
        val sb = StringBuilder()
        sb.append("<!DOCTYPE html><html><head>")
        sb.append("<meta name=\"viewport\" content=\"width=device-width,")
        sb.append(" initial-scale=1, maximum-scale=1\">")
        sb.append("<link rel=\"stylesheet\" href=\"https://unpkg.com/")
        sb.append("leaflet@1.9.4/dist/leaflet.css\">")
        sb.append("<style>html,body,#map{height:100%;margin:0;")
        sb.append("padding:0;background:#18191a;}</style>")
        sb.append("</head><body><div id=\"map\"></div>")
        sb.append("<script src=\"https://unpkg.com/leaflet@1.9.4/")
        sb.append("dist/leaflet.js\"></script><script>")
        sb.append("var map=L.map('map').setView([")
        sb.append(centreLat).append(",").append(centreLon)
        sb.append("],10);")
        sb.append("L.tileLayer('https://tile.openstreetmap.org/")
        sb.append("{z}/{x}/{y}.png',{maxZoom:19,attribution:")
        sb.append("'© OpenStreetMap contributors'}).addTo(map);")
        // Lines first, so pins sit on top of them: a blue dashed
        // line from the host pin to every other pin, like the
        // network view. Same city as the host = same centre, so
        // no line to draw. No host pin (host hasn't shared a
        // city yet) = no lines, pins only.
        val host = markers.firstOrNull { it.isHost }
        if (host != null) {
            for (m in markers) {
                if (m.isHost) continue
                if (m.lat == host.lat && m.lon == host.lon) continue
                sb.append("L.polyline([[").append(host.lat)
                    .append(",").append(host.lon).append("],[")
                    .append(m.lat).append(",").append(m.lon)
                    .append("]],{color:'#1877F2',weight:2,")
                    .append("opacity:0.8,dashArray:'6,4'}).addTo(map);")
            }
        }
        if (markers.size > 1) {
            sb.append("var bounds=[];")
        }
        for (m in markers) {
            val role = if (m.isHost) "HOST" else "BACKUP"
            val label = Ghost.display(m.who) + " • " + m.city +
                " — " + role
            sb.append("L.marker([").append(m.lat).append(",")
            sb.append(m.lon).append("]).addTo(map)")
            sb.append(".bindPopup('").append(js(label)).append("');")
            if (markers.size > 1) {
                sb.append("bounds.push([").append(m.lat).append(",")
                sb.append(m.lon).append("]);")
            }
        }
        if (markers.size > 1) {
            sb.append("map.fitBounds(bounds,{padding:[40,40]});")
        }
        sb.append("</script></body></html>")
        return sb.toString()
    }
}
