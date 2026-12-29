package com.music.bitchord.data.canvas

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.Http
import com.music.bitchord.data.settings.AppSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import com.music.bitchord.data.web.QuietWebChromeClient

/**
 * The bearer token behind Spotify's own web player, minted from the
 * listener's session cookie ([AppSettings.spotifySpdcToken]) rather than an
 * app credential — there is no public API for a track's Canvas, so this walks
 * the same door the web player itself uses to fetch one.
 *
 * Call [init] once at process start, same as [CanvasCache] and the other
 * app-scoped singletons — the WebView harvest below needs a [Context] and
 * none of the suspend call chain that reaches [accessToken] has one to hand.
 */
private val SPOTIFY_ORIGINS = listOf(
    "https://open.spotify.com",
    "https://accounts.spotify.com",
)

/** The canvas harvest may only run on Spotify's own player hosts. */
internal fun isAllowedSpotifyWebUrl(url: String?): Boolean {
    val host = runCatching { java.net.URI(url ?: return false).host?.lowercase() }.getOrNull() ?: return false
    return host == "open.spotify.com" || host == "accounts.spotify.com" || host.endsWith(".spotify.com")
}

object SpotifyToken {

    private const val TAG = "SpotifyToken"
    private const val BRIDGE_NAME = "BitChordSpotifyTokenBridge"
    private const val HARVEST_TIMEOUT_MS = 20_000L

    /**
     * How long a failed mint is remembered. Without this, a cookie or
     * network state that cannot mint pays the full WebView harvest on every
     * track — and with Spotify prioritised, that stall sits in front of
     * every other Canvas source in the player.
     */
    private const val HARVEST_FAILURE_TTL_MS = 5L * 60 * 1000
    private const val DEFAULT_TOKEN_LIFETIME_MS = 3_600_000L

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val harvestMutex = Mutex()

    @Volatile private var appContext: Context? = null

    @Volatile private var cachedAccessToken: String? = null
    @Volatile private var accessTokenExpiresAtMs = 0L
    @Volatile private var harvestFailedUntilMs = 0L
    @Volatile private var cachedClientId: String? = null

    @Volatile private var cachedSession: SessionInfo? = null
    @Volatile private var cachedClientToken: String? = null
    @Volatile private var clientTokenExpiresAtMs = 0L

    private data class SessionInfo(val clientVersion: String, val deviceId: String)
    private data class HarvestedToken(val token: String, val expiresAt: Long, val clientId: String?)

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    /**
     * Whether Spotify refused the saved session cookie the last time a token
     * was minted (signed out, expired, account closed). Surfaced to the
     * listener instead of a silent grey button — Morphe-style diagnostics.
     */
    @Volatile
    var spDcRejected: Boolean = false
        private set

    fun invalidate() {
        spDcRejected = false
        cachedAccessToken = null
        accessTokenExpiresAtMs = 0L
        harvestFailedUntilMs = 0L
        cachedClientId = null
        cachedClientToken = null
        clientTokenExpiresAtMs = 0L
    }

    /**
     * The current bearer token, or null when there is no cookie to mint one
     * from, [init] was never called, or the harvest failed. Cached until
     * shortly before it expires so a skip through a queue doesn't pay for
     * this per track.
     *
     * Minted by loading the real web player in an offscreen WebView with the
     * listener's cookie applied and reading the token it mints for itself —
     * see [harvestViaWebView] for why signing the request ourselves isn't
     * enough.
     */
    suspend fun accessToken(): String? {
        val cookie = AppSettings.spotifySpdcToken.value
        if (cookie.isBlank()) return null

        val now = System.currentTimeMillis()
        cachedAccessToken?.let { if (now < accessTokenExpiresAtMs - 30_000) return it }
        if (now < harvestFailedUntilMs) return null

        return harvestMutex.withLock {
            val stillNow = System.currentTimeMillis()
            cachedAccessToken?.let { if (stillNow < accessTokenExpiresAtMs - 30_000) return@withLock it }
            if (stillNow < harvestFailedUntilMs) return@withLock null

            val context = appContext
            if (context == null) {
                Log.w(TAG, "SpotifyToken.init was never called; no context for the harvest")
                return@withLock null
            }

            val harvested = withContext(Dispatchers.Main) { harvestViaWebView(context, cookie) }
                // Morphe-style fallback: sign the token request ourselves with
                // a TOTP whose secret is refreshed hourly from the public
                // spot-secrets repo. The WebView harvest stays first — its
                // token is the one downstream endpoints honour most reliably.
                ?: withContext(Dispatchers.IO) { mintViaTotp(cookie) }
            if (harvested == null) {
                Log.w(TAG, "token harvest failed or timed out")
                harvestFailedUntilMs = System.currentTimeMillis() + HARVEST_FAILURE_TTL_MS
                return@withLock null
            }
            harvestFailedUntilMs = 0L
            spDcRejected = false

            cachedAccessToken = harvested.token
            accessTokenExpiresAtMs = harvested.expiresAt
            harvested.clientId?.let { cachedClientId = it }
            Log.d(TAG, "harvested access token, good until ${java.util.Date(harvested.expiresAt)}")
            harvested.token
        }
    }

    /**
     * Spotify retired the endpoint this used to hit directly with a signed
     * request; its replacement (`/api/token`) checks a TOTP the web player
     * computes from a secret buried in its own JS bundle. That part is
     * reproducible — the secret is short-lived but published — and doing so
     * does get a 200 back with a token. What it doesn't get back is a token
     * anything downstream honours: api.spotify.com and spclient both turn a
     * forged one away with a 429 that reads exactly like rate limiting, right
     * up until it fires on the very first request of a session. So rather
     * than sign the request ourselves, this loads open.spotify.com for real
     * in an offscreen WebView with the cookie applied, and reads the token
     * the page mints for itself by hooking fetch/XHR before its own bundle
     * runs.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun harvestViaWebView(context: Context, cookie: String): HarvestedToken? {
        val deferred = CompletableDeferred<HarvestedToken?>()

        val cookieManager = CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setCookie("https://open.spotify.com/", "sp_dc=$cookie; Domain=.spotify.com; Path=/; Secure")
            setCookie("https://accounts.spotify.com/", "sp_dc=$cookie; Domain=.spotify.com; Path=/; Secure")
            flush()
        }
        // The player caches its token in web storage and skips a fresh
        // /api/token request if a live one is already sitting there, leaving
        // the hook with nothing to see — wipe storage so every harvest forces
        // a real mint.
        // Only Spotify's own player storage is cleared; wiping every origin
        // would sign the user out of unrelated WebView integrations.
        runCatching {
            val storage = WebStorage.getInstance()
            SPOTIFY_ORIGINS.forEach { storage.deleteOrigin(it) }
        }

        // Written by the WebView client on the UI thread, read by the bridge on
        // WebView's JavaBridge thread: an AtomicReference, so the origin check
        // never sees a stale URL.
        val pageUrl = java.util.concurrent.atomic.AtomicReference<String?>(null)
        var webView: WebView? = null
        return try {
            webView = WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString = CANVAS_UA
                cookieManager.setAcceptThirdPartyCookies(this, true)
                addJavascriptInterface(TokenBridge(deferred) { pageUrl.get() }, BRIDGE_NAME)
                webChromeClient = QuietWebChromeClient()

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                        !isAllowedSpotifyWebUrl(url)

                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                        super.onPageStarted(view, url, favicon)
                        pageUrl.set(url)
                        view.evaluateJavascript(HOOK_SCRIPT, null)
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        super.onPageFinished(view, url)
                        pageUrl.set(url)
                        // Re-assert in case the player navigated client-side
                        // after the onPageStarted injection ran.
                        view.evaluateJavascript(HOOK_SCRIPT, null)
                    }
                }
                loadUrl("https://open.spotify.com/")
            }

            withTimeoutOrNull(HARVEST_TIMEOUT_MS) { deferred.await() }
        } catch (e: Exception) {
            Log.w(TAG, "token harvest threw: ${e.message}")
            null
        } finally {
            runCatching {
                webView?.removeJavascriptInterface(BRIDGE_NAME)
                webView?.stopLoading()
                webView?.destroy()
            }
        }
    }

    /** Receives raw `/api/token` response bodies from the hooked page. */
    private class TokenBridge(
        private val deferred: CompletableDeferred<HarvestedToken?>,
        private val pageUrl: () -> String?,
    ) {
        @JavascriptInterface
        fun onTokenPayload(payload: String?) {
            if (payload.isNullOrBlank() || deferred.isCompleted) return
            // A page that navigated off Spotify must not be able to feed the
            // bridge a token, even if it can reach the injected interface.
            if (!isAllowedSpotifyWebUrl(pageUrl())) return
            runCatching {
                val root = json.parseToJsonElement(payload).jsonObject
                val token = root["accessToken"]?.jsonPrimitive?.contentOrNull
                val anonymous = root["isAnonymous"]?.jsonPrimitive?.contentOrNull
                    ?.toBooleanStrictOrNull() ?: false
                // The player also mints an anonymous token before the cookie
                // takes effect; that one can't read canvases, so keep waiting
                // for the logged-in one.
                if (token.isNullOrBlank() || anonymous) return
                val expiresAt = root["accessTokenExpirationTimestampMs"]?.jsonPrimitive?.contentOrNull
                    ?.toLongOrNull()?.takeIf { it > System.currentTimeMillis() }
                    ?: (System.currentTimeMillis() + DEFAULT_TOKEN_LIFETIME_MS)
                val clientId = root["clientId"]?.jsonPrimitive?.contentOrNull
                deferred.complete(HarvestedToken(token, expiresAt, clientId))
            }
        }
    }

    private val HOOK_SCRIPT = """
        (function () {
          if (window.__bitchordTokenHook) return;
          window.__bitchordTokenHook = true;
          var report = function (body) {
            try { $BRIDGE_NAME.onTokenPayload(body); } catch (e) {}
          };
          var isToken = function (u) {
            try { return String(u).indexOf('/api/token') !== -1; } catch (e) { return false; }
          };
          var origFetch = window.fetch;
          if (origFetch) {
            window.fetch = function (input, init) {
              var url = (input && input.url) ? input.url : input;
              var result = origFetch.apply(this, arguments);
              if (isToken(url)) {
                try {
                  result.then(function (res) {
                    res.clone().text().then(report).catch(function () {});
                  }).catch(function () {});
                } catch (e) {}
              }
              return result;
            };
          }
          var origOpen = XMLHttpRequest.prototype.open;
          XMLHttpRequest.prototype.open = function (method, url) {
            this.__bitchordUrl = url;
            return origOpen.apply(this, arguments);
          };
          var origSend = XMLHttpRequest.prototype.send;
          XMLHttpRequest.prototype.send = function () {
            var xhr = this;
            try {
              xhr.addEventListener('load', function () {
                if (isToken(xhr.__bitchordUrl)) {
                  try { report(xhr.responseText); } catch (e) {}
                }
              });
            } catch (e) {}
            return origSend.apply(this, arguments);
          };
        })();
    """.trimIndent()

    /**
     * The second header these endpoints have started demanding alongside the
     * bearer token — api.spotify.com and spclient both turn away a request
     * that only carries [accessToken] with a 429. Best-effort: a caller with
     * no client token just sends the bearer alone and takes whatever the
     * endpoint does with that. Requires [accessToken] to have already
     * succeeded once, since the client id it needs comes off that response.
     */
    @Synchronized
    fun clientToken(): String? {
        val now = System.currentTimeMillis()
        cachedClientToken?.let { if (now < clientTokenExpiresAtMs - 30_000) return it }

        val clientId = cachedClientId
        if (clientId == null) {
            Log.w(TAG, "no client id yet (access token not minted); skipping client token")
            return null
        }
        val session = session() ?: return null

        val payload = buildJsonObject {
            putJsonObject("client_data") {
                put("client_version", session.clientVersion)
                put("client_id", clientId)
                putJsonObject("js_sdk_data") {
                    put("device_brand", "unknown")
                    put("device_model", "unknown")
                    put("os", "android")
                    put("os_version", android.os.Build.VERSION.RELEASE.orEmpty())
                    put("device_id", session.deviceId)
                    put("device_type", "smartphone")
                }
            }
        }

        // The ByteArray overload, deliberately: the String overload of
        // toRequestBody rewrites a charset-less MediaType to
        // "application/json; charset=utf-8", and clienttoken 400s on that
        // exact header rather than the bare "application/json" the real web
        // player sends.
        val request = Request.Builder()
            .url("https://clienttoken.spotify.com/v1/clienttoken")
            .post(payload.toString().toByteArray(Charsets.UTF_8).toRequestBody("application/json".toMediaType()))
            .header("Accept", "application/json")
            .header("User-Agent", CANVAS_UA)
            .build()

        var lastCode = -1
        val body = runCatching {
            Http.client.newCall(request).execute().use { response ->
                lastCode = response.code
                if (response.isSuccessful) response.body?.string() else null
            }
        }.onFailure { Log.w(TAG, "client-token request threw: ${it.message}") }.getOrNull()
        if (body == null) {
            Log.w(TAG, "client-token request failed, http $lastCode")
            return null
        }

        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
        if (root == null) {
            Log.w(TAG, "client-token response wasn't JSON")
            return null
        }
        val responseType = root["response_type"]?.jsonPrimitive?.contentOrNull
        if (responseType != "RESPONSE_GRANTED_TOKEN_RESPONSE") {
            Log.w(TAG, "client-token request rejected: $responseType")
            return null
        }
        val granted = root["granted_token"]?.jsonObject
        val token = granted?.get("token")?.jsonPrimitive?.contentOrNull
        if (token == null) {
            Log.w(TAG, "client-token response had no granted_token.token")
            return null
        }
        val ttlSeconds = granted["expires_after_seconds"]?.jsonPrimitive?.contentOrNull
            ?.toLongOrNull() ?: 3600L

        cachedClientToken = token
        clientTokenExpiresAtMs = now + ttlSeconds * 1000
        Log.d(TAG, "minted client token, good for ${ttlSeconds}s")
        return token
    }

    /**
     * [SessionInfo.clientVersion] and [SessionInfo.deviceId] both come off the
     * plain, unauthenticated web player page — the client version from a JSON
     * blob it embeds for itself, the device id from the `sp_t` cookie it hands
     * out to every visitor. Fetched once and held for the process: neither
     * changes inside a session.
     */
    private fun session(): SessionInfo? {
        cachedSession?.let { return it }

        val request = Request.Builder()
            .url("https://open.spotify.com")
            .header("User-Agent", CANVAS_UA)
            .build()
        val (html, deviceId) = runCatching {
            Http.client.newCall(request).execute().use { response ->
                val body = response.body?.string()
                val spT = response.headers("Set-Cookie").firstNotNullOfOrNull { header ->
                    Regex("""sp_t=([^;]+)""").find(header)?.groupValues?.get(1)
                }
                body to spT
            }
        }.getOrNull() ?: (null to null)
        if (html == null) {
            Log.w(TAG, "couldn't load the web player page for session info")
            return null
        }

        val configB64 = Regex("""<script id="appServerConfig" type="text/plain">([^<]+)</script>""")
            .find(html)?.groupValues?.get(1)
        if (configB64 == null) {
            Log.w(TAG, "web player page had no appServerConfig block")
            return null
        }
        val clientVersion = runCatching {
            val configJson = String(Base64.getDecoder().decode(configB64), Charsets.UTF_8)
            json.parseToJsonElement(configJson).jsonObject["clientVersion"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        if (clientVersion == null) {
            Log.w(TAG, "appServerConfig had no clientVersion")
            return null
        }

        val session = SessionInfo(clientVersion, deviceId ?: java.util.UUID.randomUUID().toString())
        cachedSession = session
        return session
    }
    // ---- TOTP fallback mint (Morphe-style) ------------------------------

    private const val SECRETS_URL =
        "https://raw.githubusercontent.com/xyloflake/spot-secrets-go/refs/heads/main/secrets/secretDict.json"
    private const val SECRET_REFRESH_MS = 60L * 60 * 1000

    @Volatile private var totpSecret: String? = null
    @Volatile private var totpVersion: String? = null
    @Volatile private var totpFetchedAtMs = 0L

    /**
     * Mints a bearer token directly: `/api/token` signed with a TOTP computed
     * from the web player's rotating secret, refreshed hourly from the public
     * spot-secrets dictionary. A 401 or an anonymous token means the saved
     * session cookie itself was refused — recorded in [spDcRejected] so the
     * UI can say "reconnect Spotify" instead of going quietly grey.
     */
    private fun mintViaTotp(cookie: String): HarvestedToken? {
        val (secret, version) = totpSecret() ?: return null
        val serverTimeMs = serverTimeMs(cookie) ?: System.currentTimeMillis()
        val totp = generateTotp(serverTimeMs, secret)
        val url = "https://open.spotify.com/api/token" +
            "?reason=init&productType=web-player&totp=$totp&totpVer=$version&totpServer=$totp"
        val request = Request.Builder().url(url)
            .header("User-Agent", CANVAS_UA)
            .header("Accept", "application/json")
            .header("App-Platform", "WebPlayer")
            .header("Referer", "https://open.spotify.com/")
            .header("Cookie", "sp_dc=$cookie")
            .build()
        val (code, body) = runCatching {
            Http.client.newCall(request).execute().use { response ->
                response.code to if (response.isSuccessful) response.body?.string() else null
            }
        }.getOrDefault(-1 to null)
        if (code == 401) {
            Log.w(TAG, "Spotify refused the saved session cookie (401)")
            spDcRejected = true
            return null
        }
        if (body == null) {
            Log.w(TAG, "TOTP token mint failed, http $code")
            return null
        }
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val token = root["accessToken"]?.jsonPrimitive?.contentOrNull
        if (token.isNullOrBlank()) return null
        val anonymous = root["isAnonymous"]?.jsonPrimitive?.contentOrNull
            ?.toBooleanStrictOrNull() ?: false
        if (anonymous) {
            Log.w(TAG, "Spotify returned an anonymous token; session cookie refused")
            spDcRejected = true
            return null
        }
        val expiresAt = root["accessTokenExpirationTimestampMs"]?.jsonPrimitive?.contentOrNull
            ?.toLongOrNull()?.takeIf { it > System.currentTimeMillis() }
            ?: (System.currentTimeMillis() + DEFAULT_TOKEN_LIFETIME_MS)
        val clientId = root["clientId"]?.jsonPrimitive?.contentOrNull
        Log.d(TAG, "minted access token via TOTP fallback")
        return HarvestedToken(token, expiresAt, clientId)
    }

    /** The current TOTP secret + version, refreshed at most hourly. */
    @Synchronized
    private fun totpSecret(): Pair<String, String>? {
        val now = System.currentTimeMillis()
        totpSecret?.let { secret ->
            totpVersion?.let { version ->
                if (now - totpFetchedAtMs < SECRET_REFRESH_MS) return secret to version
            }
        }
        val body = canvasGet(SECRETS_URL, mapOf("User-Agent" to CANVAS_UA))
        if (body != null) {
            val parsed = runCatching {
                val root = json.parseToJsonElement(body).jsonObject
                // Highest numeric version key is the current secret.
                val version = root.keys.mapNotNull { it.toIntOrNull() }.maxOrNull()?.toString()
                    ?: return@runCatching null
                val data = root[version]?.jsonArray ?: return@runCatching null
                val decoded = buildString {
                    data.forEachIndexed { index, element ->
                        val value = element.jsonPrimitive.intOrNull ?: return@runCatching null
                        append(value xor ((index % 33) + 9))
                    }
                }
                decoded to version
            }.getOrNull()
            if (parsed != null) {
                totpSecret = parsed.first
                totpVersion = parsed.second
                totpFetchedAtMs = now
                return parsed
            }
        }
        // Stale secret beats none; Spotify rotates on its own schedule.
        val secret = totpSecret
        val version = totpVersion
        return if (secret != null && version != null) secret to version else null
    }

    private fun serverTimeMs(cookie: String): Long? {
        val request = Request.Builder()
            .url("https://open.spotify.com/api/server-time")
            .header("User-Agent", CANVAS_UA)
            .header("Origin", "https://open.spotify.com")
            .header("Referer", "https://open.spotify.com/")
            .header("Cookie", "sp_dc=$cookie")
            .build()
        val body = runCatching {
            Http.client.newCall(request).execute().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            }
        }.getOrNull() ?: return null
        val seconds = runCatching {
            json.parseToJsonElement(body).jsonObject["serverTime"]?.jsonPrimitive?.contentOrNull
                ?.toLongOrNull()
        }.getOrNull() ?: return null
        return seconds * 1000
    }

    private fun generateTotp(timestampMs: Long, secret: String): String {
        val counter = (timestampMs / 1000) / 30
        val counterBytes = ByteArray(8)
        var remaining = counter
        for (i in 7 downTo 0) {
            counterBytes[i] = (remaining and 0xFF).toByte()
            remaining = remaining ushr 8
        }
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA1"))
        val hash = mac.doFinal(counterBytes)
        val offset = hash[hash.size - 1].toInt() and 0x0F
        val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        return String.format(Locale.US, "%06d", binary % 1_000_000)
    }
}
