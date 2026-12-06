package com.liveStream.app.provider.shortmax

import com.liveStream.contract.DramaProvider
import com.liveStream.contract.EpisodeItem
import com.liveStream.contract.EpisodePage
import com.liveStream.contract.FeedPage
import com.liveStream.contract.FilterLadder
import com.liveStream.contract.FilterOption
import com.liveStream.contract.FilterSelection
import com.liveStream.contract.MediaItem
import com.liveStream.contract.PlaybackSource
import com.liveStream.contract.TabSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

class ShortMaxProvider : DramaProvider {
    override val id: String = "shortmax"
    override val displayName: String = "ShortMax"
    override val iconUrl: String =
        "https://play-lh.googleusercontent.com/qFAWc6vT4KKSCK_SAek_9Zr8Q1KQ7wHxLB_AT1pU6fqRFHvUPU7R1ZtlUqD0qdOF17M5jGI50qbJ4n7JQ2FOrto=w240-h480"

    private val baseUrl = "https://api.shorttv.live"
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var deviceId: String = UUID.randomUUID().toString().replace("-", "").take(16)
    @Volatile
    private var authToken: String = ""
    @Volatile
    private var rc4Key: String = ShortMaxCrypto.DEFAULT_RC4_KEY
    private val tokenMutex = kotlinx.coroutines.sync.Mutex()

    private val classIdMap = mapOf(
        "5" to 200001,
        "214" to 200003,
        "367" to 200008,
        "378" to 200002,
        "234" to 200004,
        "254" to 200001
    )

    override suspend fun getTabs(): List<TabSpec> = listOf(
        TabSpec("5", "Rekomendasi", isDefault = true),
        TabSpec("214", "Baru ✨"),
        TabSpec("367", "HOT"),
        TabSpec("378", "Baper Cinta"),
        TabSpec("254", "Peringkat"),
        TabSpec("234", "Gudang Drama"),
        TabSpec("dubbing", "Sulih Suara")
    )

    override suspend fun getForYouTabs(): List<TabSpec> = listOf(
        TabSpec("retain", "Untukmu", isDefault = true),
        TabSpec("dubbing", "Sulih Suara")
    )

    override suspend fun getForYouFeed(tabId: String, cursor: String): FeedPage {
        if (tabId == "dubbing") return search("Dubbing", cursor)
        val seedId = cursor.toLongOrNull() ?: 5387L
        val res = postEncrypted(
            "/app/retain/encrypt/list",
            JSONObject().put("shortPlayId", seedId).put("pageNum", 1).put("pageSize", 10)
        )
        val arr = res?.optJSONArray("data")
        val items = if (arr != null) parseMediaArray(arr) else emptyList()
        if (items.isEmpty()) return getFeed("5", cursor)
        val nextSeed = items.lastOrNull()?.mediaId?.takeIf { it != seedId.toString() }.orEmpty()
        return FeedPage(
            items = items.distinctBy { it.mediaId },
            nextCursor = nextSeed,
            hasMore = nextSeed.isNotBlank()
        )
    }

    override suspend fun getFilterLadders(): List<FilterLadder> = listOf(
        FilterLadder(
            id = "classId",
            title = "Kategori",
            options = listOf(
                FilterOption("200001", "Populer"),
                FilterOption("200008", "HOT"),
                FilterOption("200003", "Baru"),
                FilterOption("200002", "Baper Cinta"),
                FilterOption("200004", "Gudang Drama")
            )
        )
    )

    override suspend fun getFilteredFeed(filters: List<FilterSelection>, cursor: String): FeedPage {
        val classId = filters.firstOrNull()?.optionId?.toIntOrNull() ?: 200001
        val page = cursor.toIntOrNull() ?: 1
        return fetchClassFeed(classId, page)
    }

    override suspend fun getFeed(tabId: String, cursor: String): FeedPage {
        val page = cursor.toIntOrNull() ?: 1
        return when (tabId) {
            "dubbing" -> search("Dubbing", cursor)
            "254" -> {
                if (page == 1) {
                    val res = postEncrypted("/app/search/searchRankingV2", JSONObject().put("pageNum", 1).put("pageSize", 30))
                    val data = res?.optJSONObject("data")
                    val items = mutableListOf<MediaItem>()
                    data?.optJSONArray("hotResponseList")?.let { items.addAll(parseMediaArray(it)) }
                    data?.optJSONArray("topResponseList")?.let { items.addAll(parseMediaArray(it)) }
                    FeedPage(items = items.distinctBy { it.mediaId }, nextCursor = "2", hasMore = items.isNotEmpty())
                } else {
                    fetchClassFeed(200001, page)
                }
            }
            else -> {
                if (page == 1) {
                    val tabNum = tabId.toIntOrNull() ?: 0
                    val res = postEncrypted(
                        "/app/homeData/encrypt/getTabHomeData",
                        JSONObject().put("tabId", tabNum).put("pageNum", 1).put("pageSize", 20)
                    )
                    val banners = res?.optJSONObject("data")
                        ?.optJSONObject("tabPageResponse")
                        ?.optJSONArray("bannerResponseList")
                    val items = mutableListOf<MediaItem>()
                    if (banners != null) {
                        for (i in 0 until banners.length()) {
                            val list = banners.optJSONObject(i)?.optJSONArray("shortPlayResponseList")
                            if (list != null) items.addAll(parseMediaArray(list))
                        }
                    }
                    FeedPage(items = items.distinctBy { it.mediaId }, nextCursor = "2", hasMore = items.isNotEmpty())
                } else {
                    val classId = classIdMap[tabId] ?: 200001
                    fetchClassFeed(classId, page)
                }
            }
        }
    }

    override suspend fun search(query: String, cursor: String): FeedPage {
        val page = cursor.toIntOrNull() ?: 1
        val payload = JSONObject()
            .put("keyword", query)
            .put("pageNum", page)
            .put("pageSize", 20)
        val res = postEncrypted("/app/search/searchPage", payload)
        val data = res?.optJSONObject("data")
        val list = data?.optJSONArray("list") ?: data?.optJSONArray("shortPlayResponseList")
        val items = if (list != null) parseMediaArray(list) else emptyList()
        val isEnd = data?.optBoolean("isEnd", items.isEmpty()) ?: items.isEmpty()
        return FeedPage(
            items = items,
            nextCursor = if (!isEnd && items.isNotEmpty()) (page + 1).toString() else "",
            hasMore = !isEnd && items.isNotEmpty()
        )
    }

    override suspend fun getEpisodes(mediaId: String, cursor: String): EpisodePage {
        val playId = mediaId.toLongOrNull() ?: 0L
        val payload = JSONObject()
            .put("shortPlayId", playId)
            .put("pageNum", 1)
            .put("pageSize", 150)
        val res = postEncrypted("/app/hiDrama/dramaListV4", payload)
        val arr = res?.optJSONObject("data")?.optJSONArray("dramaListResponseList")
        val episodes = mutableListOf<EpisodeItem>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val epId = obj.optLong("id").toString()
                val num = obj.optInt("episodeNum", i + 1)
                episodes.add(
                    EpisodeItem(
                        episodeId = epId,
                        number = num,
                        title = "Episode $num",
                        isLocked = false
                    )
                )
            }
        }
        return EpisodePage(episodes = episodes, nextCursor = "", hasMore = false)
    }

    override suspend fun resolvePlayback(mediaId: String, episodeId: String): PlaybackSource {
        val bizId = episodeId.toLongOrNull() ?: return PlaybackSource("")
        var videoUrlRaw = fetchVideoUrl(bizId)
        if (videoUrlRaw.isBlank()) {
            val unlockRes = postEncrypted(
                "/app/ad/watchAdCompleteV4",
                JSONObject()
                    .put("businessId", bizId)
                    .put("autoUnlock", true)
                    .put("playDuration", 30)
            )
            // Status 20028: Sequential Level Progression Gate -> catch up from lockBegin
            if (unlockRes?.optInt("status", -1) == 20028) {
                val eps = getEpisodes(mediaId, "").episodes
                val targetIdx = eps.indexOfFirst { it.episodeId.toLongOrNull() == bizId }
                if (targetIdx > 0) {
                    val lockBegin = fetchLockBegin(mediaId.toLongOrNull() ?: 0L)
                    val startIdx = (lockBegin - 2).coerceIn(0, targetIdx)
                    for (i in startIdx..targetIdx) {
                        val epBizId = eps[i].episodeId.toLongOrNull() ?: continue
                        val stepRes = postEncrypted(
                            "/app/ad/watchAdCompleteV4",
                            JSONObject()
                                .put("businessId", epBizId)
                                .put("autoUnlock", true)
                                .put("playDuration", 30)
                        )
                        if (stepRes?.optInt("status", -1) == 20007) {
                            ensureToken(forceNewDevice = true)
                            postEncrypted(
                                "/app/ad/watchAdCompleteV4",
                                JSONObject()
                                    .put("businessId", epBizId)
                                    .put("autoUnlock", true)
                                    .put("playDuration", 30)
                            )
                        }
                    }
                }
            }
            videoUrlRaw = fetchVideoUrl(bizId)
        }
        if (videoUrlRaw.isBlank()) return PlaybackSource("")
        val url = runCatching {
            val vObj = JSONObject(videoUrlRaw)
            vObj.optString("video_720")
                .ifBlank { vObj.optString("video_1080") }
                .ifBlank { vObj.optString("video_480") }
        }.getOrDefault("")
        if (url.isBlank()) return PlaybackSource("")
        return PlaybackSource(
            streamUrl = url,
            headers = mapOf("User-Agent" to "okhttp/4.12.0")
        )
    }

    private suspend fun fetchLockBegin(shortPlayId: Long): Int {
        if (shortPlayId <= 0L) return 1
        val res = postEncrypted("/app/hiShortPlay/shortPlayDetail", JSONObject().put("shortPlayId", shortPlayId))
        return res?.optJSONObject("data")?.optInt("lockBegin", 1)?.coerceAtLeast(1) ?: 1
    }

    private suspend fun fetchVideoUrl(bizId: Long): String {
        val res = postEncrypted("/app/hiDrama/dramaDetailV3", JSONObject().put("businessId", bizId))
        return res?.optJSONObject("data")?.optString("videoUrl", "").orEmpty()
    }

    private suspend fun fetchClassFeed(classId: Int, page: Int): FeedPage {
        val payload = JSONObject()
            .put("classId", classId)
            .put("pageIndex", page)
            .put("pageNum", page)
            .put("pageSize", 20)
        val res = postEncrypted("/app/homeData/getShortPlayListByClassId", payload)
        val data = res?.optJSONObject("data")
        val list = data?.optJSONArray("list")
        val items = if (list != null) parseMediaArray(list) else emptyList()
        val isEnd = data?.optBoolean("isEnd", items.isEmpty()) ?: items.isEmpty()
        return FeedPage(
            items = items,
            nextCursor = if (!isEnd && items.isNotEmpty()) (page + 1).toString() else "",
            hasMore = !isEnd && items.isNotEmpty()
        )
    }

    private fun parseMediaArray(arr: JSONArray): List<MediaItem> {
        val out = mutableListOf<MediaItem>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val mediaId = obj.optLong("id", obj.optLong("shortPlayId", 0L)).takeIf { it > 0 }?.toString()
                ?: continue
            val title = obj.optString("shortPlayName", "").trim()
            val cover = obj.optString("picUrl", obj.optString("coverId", ""))
            val totalEp = obj.optInt("totalEpisodes", obj.optInt("totalEpisode", 0))
            val badge = if (title.contains("[Dubbing]", ignoreCase = true)) "DUB" else null
            out.add(
                MediaItem(
                    providerId = id,
                    mediaId = mediaId,
                    title = title,
                    coverUrl = cover,
                    totalEpisodes = totalEp,
                    badge = badge,
                    description = obj.optString("summary", "")
                )
            )
        }
        return out
    }

    private suspend fun ensureToken(forceNewDevice: Boolean = false) {
        if (!forceNewDevice && authToken.isNotBlank()) return
        tokenMutex.lock()
        try {
            if (!forceNewDevice && authToken.isNotBlank()) return
            if (forceNewDevice) {
                deviceId = UUID.randomUUID().toString().replace("-", "").take(16)
                authToken = ""
            }
            performInitLogin()
        } finally {
            tokenMutex.unlock()
        }
    }

    private suspend fun performInitLogin() = withContext(Dispatchers.IO) {
        runCatching {
            val seq = UUID.randomUUID().toString()
            val curDevId = deviceId
            val newKey = ShortMaxCrypto.generateRandomRc4Key(32)
            val secretKey = ShortMaxCrypto.rsaEncryptPkcs1(newKey)
            val md5Hex = ShortMaxCrypto.md5Hex("$curDevId$seq${secretKey}34")
            val traceParam = ShortMaxCrypto.encryptHex(md5Hex, newKey)
            val body = JSONObject()
                .put("deviceCode", curDevId)
                .put("seq", seq)
                .put("secretKey", secretKey)
                .toString()

            val req = Request.Builder()
                .url("$baseUrl/app/login/v4/initLogin")
                .post(body.toRequestBody("application/json;charset=utf-8".toMediaType()))
                .header("isEncrypt", "false")
                .header("channel", "googleplay")
                .header("deviceId", curDevId)
                .header("clientPlatform", "android")
                .header("TraceId", seq)
                .header("TraceParam", traceParam)
                .header("language", "id")
                .header("locale", "id_ID")
                .header("timeZone", "Asia/Jakarta")
                .header("model", "2201116PG")
                .header("systemVersion", "14")
                .header("androidVersion", "34")
                .header("mcc", "510")
                .header("environment", "prod")
                .header("buildValue", "328")
                .header("afVersion", "1")
                .header("hasProxy", "false")
                .header("resolution", "1080x2400")
                .header("system_country_code", "ID")
                .header("isR", "false")
                .header("isE", "false")
                .header("isD", "false")
                .header("vefCode", ShortMaxCrypto.calculateVefCode(curDevId))
                .header("User-Agent", "okhttp/4.11.0")
                .build()

            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (raw.isNotBlank()) {
                    val json = JSONObject(raw)
                    val tok = json.optJSONObject("data")?.optString("token", "").orEmpty()
                    if (tok.isNotBlank()) {
                        authToken = tok
                        rc4Key = newKey
                    }
                }
            }
        }
    }

    private suspend fun postEncrypted(path: String, payload: JSONObject): JSONObject? {
        ensureToken()
        val res = postRaw(path, payload, withAuth = true)
        val status = res?.optInt("status", -1) ?: -1
        if (status == 20001 || status == 20002 || status == 20007) {
            authToken = ""
            ensureToken(forceNewDevice = (status == 20007))
            return postRaw(path, payload, withAuth = true)
        }
        return res
    }

    private suspend fun postRaw(path: String, payload: JSONObject, withAuth: Boolean): JSONObject? =
        withContext(Dispatchers.IO) {
            runCatching {
                val activeKey = rc4Key
                val curDevId = deviceId
                val encBody = ShortMaxCrypto.encryptHex(payload.toString(), activeKey)
                val reqBuilder = Request.Builder()
                    .url("$baseUrl$path")
                    .post(encBody.toRequestBody("application/json;charset=utf-8".toMediaType()))
                    .header("User-Agent", "okhttp/4.12.0")
                    .header("appVersion", "2.28.1")
                    .header("isEncrypt", "true")
                    .header("channel", "googleplay")
                    .header("deviceId", curDevId)
                    .header("clientPlatform", "android")
                    .header("language", "id")
                    .header("locale", "id_ID")
                    .header("system_country_code", "ID")
                    .header("timeZone", "Asia/Jakarta")
                    .header("vefCode", ShortMaxCrypto.calculateVefCode(curDevId))
                if (withAuth && authToken.isNotBlank()) {
                    reqBuilder.header("Authorization", authToken)
                }
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (raw.isBlank()) return@use null
                    val wrapper = JSONObject(raw)
                    val resultHex = wrapper.optString("result", "")
                    if (resultHex.isNotBlank()) {
                        JSONObject(ShortMaxCrypto.decryptHex(resultHex, activeKey))
                    } else {
                        wrapper
                    }
                }
            }.getOrNull()
        }
}
