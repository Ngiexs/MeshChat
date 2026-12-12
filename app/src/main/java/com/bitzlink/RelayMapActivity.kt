package com.bitzlink

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.TextView

/** Relay Map screen (0.5.3): shows the mesh topology — who is
 *  connected to the host — as a network diagram drawn on a
 *  Canvas. No precise location, no street map, no map SDK: this shows
 *  who is connected and, for host/backups, which city they are
 *  in — coarse "City, Country" only, never where anyone lives.
 *  Screenshots are allowed now, like the rest of the app. */
class RelayMapActivity : Activity() {

    companion object {
        const val EXTRA_MY_NAME = "myName"
        const val EXTRA_IS_HOST = "isHost"
        const val EXTRA_HOST_NAME = "hostName"
        const val EXTRA_MEMBERS = "members"
        const val EXTRA_BACKUPS = "backups"
        const val EXTRA_CLIENTS = "clients"
        // "name|City, Country" lines, host + backups only.
        const val EXTRA_CITIES = "cities"
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        // App lock gate: never show the relay map behind the
        // lock. Unlocking replays this intent (city extras
        // and all). No PIN set = no-op.
        if (AppLock.gate(this)) return
        // Screenshots: blocked when the menu toggle is on, and
        // always while an app-lock PIN is set.
        if (SessionStore(this).isScreenshotBlockEnabled() ||
            AppLock.isPinSet(this)) {
            window.setFlags(
                android.view.WindowManager.LayoutParams.FLAG_SECURE,
                android.view.WindowManager.LayoutParams.FLAG_SECURE)
        }
        setContentView(R.layout.activity_relay_map)

        val myName = intent.getStringExtra(EXTRA_MY_NAME)
        val isHost = intent.getBooleanExtra(EXTRA_IS_HOST, false)
        val hostName = intent.getStringExtra(EXTRA_HOST_NAME) ?: myName
        val members = intent.getStringArrayListExtra(EXTRA_MEMBERS)
            ?: arrayListOf()
        val backups = intent.getIntExtra(EXTRA_BACKUPS, 0)
        val clients = intent.getIntExtra(EXTRA_CLIENTS, 0)
        val cities = HashMap<String, String>()
        for (line in intent.getStringArrayListExtra(EXTRA_CITIES)
            ?: arrayListOf<String>()) {
            val parts = line.split("|", limit = 2)
            if (parts.size == 2) {
                CityLabel.sanitize(parts[1])?.let { cities[parts[0]] = it }
            }
        }

        val statsTv = findViewById<TextView>(R.id.relayStatsText)
        val mapView = findViewById<RelayMapView>(R.id.relayMapView)
        val webView = findViewById<WebView>(R.id.relayMapWebView)
        val toggleBtn = findViewById<Button>(R.id.relayMapToggleBtn)
        val closeBtn = findViewById<Button>(R.id.relayCloseBtn)

        // Members shown = host + everyone else. If the roster
        // has not arrived yet, fall back to the client count.
        val shown = members.filter { it != hostName }
        val memberCount = if (shown.isNotEmpty()) shown.size + 1
            else if (clients > 0) clients + 1 else 1
        val hostCity = cities[hostName]
        statsTv.text = "Host: " + Ghost.display(hostName) +
            (if (hostCity != null) " • $hostCity" else "") +
            "  •  Members: " + memberCount +
            "  •  Backups: " + backups +
            if (isHost) "  •  You are the host" else ""

        mapView.setData(hostName, shown, myName, cities)

        // Actual map: pins at MAIN city centres only, from the
        // cities map. A city with no centre in the table gets no
        // pin (it still shows as a text label on the network view).
        val markers = ArrayList<RelayMapPage.Marker>()
        for ((who, city) in cities) {
            val centre = CityLabel.centreFor(city) ?: continue
            markers.add(RelayMapPage.Marker(
                who, city, who == hostName,
                centre.first, centre.second))
        }
        if (markers.isEmpty()) {
            // No cities shared yet: network view only, no map.
            toggleBtn.visibility = View.GONE
            webView.visibility = View.GONE
            mapView.visibility = View.VISIBLE
        } else {
            // Map first: that's what the user asked for. The
            // toggle flips back to the network view. Every tile
            // and the Leaflet library go through Tor (TorHttp):
            // OSM/unpkg see a Tor exit, never this phone's IP.
            // A failed Tor fetch returns an empty response, never
            // a direct load — so a tile can be blank, never a leak.
            webView.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse {
                    // Fail closed: EVERY request is answered
                    // here. Allowlisted hosts go through Tor;
                    // anything else gets an empty response.
                    // Returning null (or super) would let the
                    // WebView load it directly, leaking the
                    // phone's real IP.
                    val url = request?.url?.toString()
                    if (url != null && (url.startsWith(
                            "https://tile.openstreetmap.org/") ||
                        url.startsWith(
                            "https://unpkg.com/leaflet@1.9.4/"))) {
                        return TorHttp.fetch(
                            this@RelayMapActivity, url)
                    }
                    return WebResourceResponse(
                        "text/plain", "UTF-8",
                        java.io.ByteArrayInputStream(ByteArray(0)))
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean = true // never navigate away
            }
            webView.settings.javaScriptEnabled = true
            webView.settings.domStorageEnabled = false
            webView.settings.allowFileAccess = false
            webView.settings.allowContentAccess = false
            webView.settings.javaScriptCanOpenWindowsAutomatically =
                false
            // Geolocation stays off: the map never asks the
            // WebView for a position.
            webView.loadDataWithBaseURL(
                "https://tile.openstreetmap.org/",
                RelayMapPage.html(markers),
                "text/html", "utf-8", null)
            webView.visibility = View.VISIBLE
            mapView.visibility = View.GONE
            toggleBtn.text = "Show network"
            toggleBtn.setOnClickListener {
                val showingMap = webView.visibility == View.VISIBLE
                webView.visibility =
                    if (showingMap) View.GONE else View.VISIBLE
                mapView.visibility =
                    if (showingMap) View.VISIBLE else View.GONE
                toggleBtn.text =
                    if (showingMap) "Show map" else "Show network"
            }
        }
        closeBtn.setOnClickListener { finish() }
    }

    override fun onResume() {
        super.onResume()
        // Grace period expired while backgrounded: cover with
        // the lock screen.
        AppLock.coverIfLocked(this)
    }
}
