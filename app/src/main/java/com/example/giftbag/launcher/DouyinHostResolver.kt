package com.example.giftbag.launcher

import android.content.Context
import com.example.giftbag.data.GiftBagRepository
import com.example.giftbag.data.Room
import com.example.giftbag.data.SettingsStore
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.util.Collections
import java.util.concurrent.Executors

/**
 * Resolves a Douyin live share short link (`https://v.douyin.com/...`) via a lightweight
 * single-hop HTTP HEAD redirect (zero HTML body downloaded) to extract the streamer's
 * permanent `sec_user_id` so expired live links can jump directly to the streamer's profile.
 *
 * Strictly opt-in: NEVER invoked unless the user enables `expiredJumpToProfileEnabled`.
 */
object DouyinHostResolver {
    private val allowedHostSuffixes = listOf(
        "douyin.com",
        "iesdouyin.com",
        "amemv.com",
    )
    private val secUidRegex = Regex("^[A-Za-z0-9_.\\-~]{16,160}$")
    private val queryParamRegex = Regex("(?:^|[?&])(?:sec_user_id|sec_uid)=([^&#]+)")
    private val inFlightRoomIds: MutableSet<Long> = Collections.synchronizedSet(mutableSetOf())
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DouyinHostResolveThread").apply { isDaemon = true }
    }

    fun isAllowedDouyinUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "https" && scheme != "http") return false
        val host = uri.host?.lowercase() ?: return false
        return allowedHostSuffixes.any { suffix -> host == suffix || host.endsWith(".$suffix") }
    }

    /**
     * Extracts top-level `sec_user_id` / `sec_uid` query parameter from a Douyin redirect URL.
     * Deliberately ignores nested JSON parameters like `ecom_share_track_params.secuid`
     * (which belongs to the sharer rather than the streamer).
     */
    fun extractSecUserId(rawUrl: String?): String? {
        val text = rawUrl?.trim().orEmpty()
        if (text.isEmpty()) return null
        val match = queryParamRegex.find(text) ?: return null
        val encoded = match.groupValues.getOrNull(1)?.trim().orEmpty()
        if (encoded.isEmpty()) return null
        val decoded = runCatching { URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(encoded).trim()
        return decoded.takeIf { secUidRegex.matches(it) }
    }

    fun buildProfileUri(secUserId: String): String =
        "snssdk1128://user/profile?sec_uid=$secUserId"

    /**
     * Performs a lightweight HEAD redirect probe (max 3 hops) on an allowed Douyin URL
     * and returns the streamer's `sec_user_id`, or null if unavailable/offline.
     */
    fun resolveSecUserIdBlocking(shareUrl: String, timeoutMs: Int = 2200): String? {
        val initial = shareUrl.trim()
        extractSecUserId(initial)?.let { return it }
        if (!isAllowedDouyinUrl(initial)) return null

        var currentUrl = initial
        repeat(3) {
            if (!isAllowedDouyinUrl(currentUrl)) return null
            val location = probeRedirectLocation(currentUrl, method = "HEAD", timeoutMs = timeoutMs)
                ?: probeRedirectLocation(currentUrl, method = "GET", timeoutMs = timeoutMs)
                ?: return null
            extractSecUserId(location)?.let { return it }
            if (location == currentUrl) return null
            currentUrl = location
        }
        return null
    }

    private fun probeRedirectLocation(targetUrl: String, method: String, timeoutMs: Int): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(targetUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                useCaches = false
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")?.trim()
                if (loc.isNullOrEmpty()) null else resolveRelativeUrl(targetUrl, loc)
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun resolveRelativeUrl(baseUrl: String, location: String): String {
        return runCatching { URI(baseUrl).resolve(location).toString() }.getOrDefault(location)
    }

    fun prefetchMissingHostsAsync(context: Context, rooms: List<Room>) {
        val appContext = context.applicationContext
        // Extreme power saving: never fire background HEAD network requests when Power-Saving Mode is ON
        if (SettingsStore.powerSavingModeEnabled(appContext)) return
        val pending = rooms.filter { it.hostSecUserId.isNullOrBlank() && isAllowedDouyinUrl(it.url) }
        if (pending.isEmpty()) return
        for (room in pending) {
            if (!inFlightRoomIds.add(room.id)) continue
            executor.execute {
                try {
                    val secUid = resolveSecUserIdBlocking(room.url)
                    if (!secUid.isNullOrBlank()) {
                        GiftBagRepository.getInstance(appContext).updateRoomHostSecUserId(room.id, secUid)
                    }
                } finally {
                    inFlightRoomIds.remove(room.id)
                }
            }
        }
    }
}
