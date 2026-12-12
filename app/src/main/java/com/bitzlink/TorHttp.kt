package com.bitzlink

import android.content.Context
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/** Fetch a URL through the app's own Tor SOCKS proxy, so the
 *  server never sees this phone's real IP.
 *
 *  Used only for the Relay Map: OpenStreetMap tiles and the
 *  Leaflet library. Nothing else goes through here, and only
 *  those two hosts are allowed. If Tor is not ready, or the
 *  fetch fails, this returns an EMPTY response — never null.
 *  Returning null would make the WebView fall back to a direct
 *  internet load, which would leak the real IP. An empty
 *  response means a blank tile / no library, never a leak.
 *  DNS is resolved by the Tor exit (SOCKS5, unresolved host),
 *  not locally. Tiles over Tor are slower than direct — that
 *  is the price of hiding the IP. */
object TorHttp {

    private val ALLOWED_HOSTS = setOf(
        "tile.openstreetmap.org", "unpkg.com")

    private fun empty(): WebResourceResponse =
        WebResourceResponse("text/plain", "UTF-8",
            ByteArrayInputStream(ByteArray(0)))

    @JvmStatic
    fun fetch(context: Context, urlString: String): WebResourceResponse {
        val url = try { URL(urlString) } catch (_: Exception) {
            return empty()
        }
        if (url.protocol != "https" || url.host !in ALLOWED_HOSTS)
            return empty()
        // Tor's SOCKS port is picked per group (not always 9050),
        // so always ask TorManager for the live one. <= 0 means
        // Tor is not up yet: fail closed, do not go direct.
        val socksPort = TorManager.get(context).getSocksPort()
        if (socksPort <= 0) return empty()
        return try {
            val proxy = Proxy(Proxy.Type.SOCKS,
                InetSocketAddress("127.0.0.1", socksPort))
            // Redirects are followed manually, and only to
            // allowlisted https hosts: automatic following
            // would happily chase a redirect off the allowlist
            // (still through Tor, but to a host the map never
            // asked for).
            var current = url
            var conn: HttpURLConnection? = null
            var hops = 0
            while (true) {
                val c = current.openConnection(proxy)
                    as HttpURLConnection
                c.connectTimeout = 20_000
                c.readTimeout = 20_000
                c.requestMethod = "GET"
                // OSM's tile policy asks for an identifying agent.
                c.setRequestProperty("User-Agent",
                    "MeshChat/0.5.3 (Android; OpenStreetMap)")
                c.instanceFollowRedirects = false
                val code = c.responseCode
                if (code == HttpURLConnection.HTTP_OK) {
                    conn = c
                    break
                }
                val location = c.getHeaderField("Location")
                c.disconnect()
                if (code !in intArrayOf(301, 302, 303, 307, 308) ||
                    location == null || hops >= 3) return empty()
                val next = try { URL(current, location) }
                    catch (_: Exception) { return empty() }
                if (next.protocol != "https" ||
                    next.host !in ALLOWED_HOSTS) return empty()
                current = next
                hops++
            }
            val conn2 = conn ?: return empty()
            val mime = conn2.contentType
                ?.substringBefore(";")?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: when {
                    urlString.endsWith(".png") -> "image/png"
                    urlString.endsWith(".css") -> "text/css"
                    urlString.endsWith(".js") ->
                        "text/javascript"
                    else -> "application/octet-stream"
                }
            // Binary (tiles): no charset. Text: UTF-8.
            val encoding =
                if (mime.startsWith("text/")) "UTF-8" else null
            WebResourceResponse(mime, encoding, conn2.inputStream)
        } catch (_: Exception) {
            empty()
        }
    }
}
