package git.artdeell.mojo.social.music

import android.content.Context
import android.util.Log
import com.metrolist.innertubex.InnerTube as InnerTubeX
import com.metrolist.innertubex.InnerTubeLogLevel
import com.metrolist.innertubex.InnerTubeLogger
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities
import com.metrolist.innertubex.extraction.YtConfigParser
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.extraction.generateClientPlaybackNonce
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.metrolist.innertubex.models.YouTubeLocale
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Jembatan ke mesin ekstraksi Muzza: library innertubex (MetrolistGroup/innertubex).
 * Isinya meniru utils/InnerTubeXPlayer.kt di Muzza: klien web + token PO (BotGuard lewat
 * [PoTokenProvider]) + pemecah cipher, sehingga URL audio yang didapat tidak dibatasi 1 MB
 * seperti URL klien Android VR.
 */
object InnerTubeBridge {
    private const val TAG = "InnerTubeBridge"

    /** Hasil yang mudah dibaca dari Java. */
    class Resolved(
        @JvmField val url: String,
        @JvmField val headers: Map<String, String>,
        @JvmField val length: Long,
        @JvmField val chunkBytes: Long,
        @JvmField val useChunks: Boolean,
        @JvmField val client: String,
    )

    private class Bundle(
        val cipherService: YouTubeCipherService,
        val extractor: InnerTubeExtractor,
    )

    @Volatile
    private var bundle: Bundle? = null
    private val lock = Any()

    @Volatile
    private var visitorPotFor: String? = null

    @Volatile
    private var visitorPot: String? = null

    /** Memblokir; panggil dari thread latar belakang. Melempar exception kalau gagal. */
    @JvmStatic
    fun resolve(ctx: Context, videoId: String): Resolved {
        // Percobaan 1: seperti Muzza. 2: lewati WEB_KIDS (satu-satunya klien yang dicoba tapi kosong).
        // 3: izinkan SABR (hanya untuk melihat apakah semua klien memang SABR-only).
        val tries = listOf(
            Triple("a", emptySet<String>(), false),
            Triple("b", setOf("WEB_KIDS"), false),
            Triple("c", emptySet<String>(), true),
        )
        val errors = ArrayList<String>()
        val failed = failedClients(videoId)
        for ((label, excl, sabr) in tries) {
            val excluded = excl + failed
            synchronized(recent) { recent.clear() }
            try {
                return resolveInternal(ctx, videoId, excluded, sabr)
            } catch (e: Throwable) {
                val why = synchronized(recent) { recent.takeLast(2).joinToString(" | ") }
                val msg = (e.message ?: e.javaClass.simpleName).take(140)
                errors.add("$label: $msg" + if (why.isEmpty()) "" else " [$why]")
            }
        }
        throw java.io.IOException(errors.joinToString(" ## "))
    }

    // Sama dengan InnerTubeXPlayer di Muzza: klien yang stream-nya ditolak dilewati 5 menit untuk video itu
    private const val FAILURE_TTL_MS = 5 * 60 * 1000L
    private class Failed(val names: Set<String>, val at: Long)
    private val failures = java.util.concurrent.ConcurrentHashMap<String, Failed>()

    private fun failedClients(videoId: String): Set<String> {
        val f = failures[videoId] ?: return emptySet()
        if (System.currentTimeMillis() - f.at !in 0 until FAILURE_TTL_MS) {
            failures.remove(videoId, f)
            return emptySet()
        }
        return f.names
    }

    /** Dipanggil kalau unduhan dari klien [clientName] ditolak server (403 dan sejenisnya). */
    @JvmStatic
    fun markClientFailed(videoId: String, clientName: String) {
        failures.compute(videoId) { _, old -> Failed(old?.names.orEmpty() + clientName, System.currentTimeMillis()) }
    }

    /** Muat ulang konfigurasi cipher setelah stream ditolak (sama dengan Muzza). */
    @JvmStatic
    fun refreshAfterRejection(ctx: Context): Boolean = try {
        runBlocking { bundleFor(ctx.applicationContext).cipherService.refreshAfterStreamRejection() }
    } catch (e: Throwable) {
        false
    }

    private val recent = ArrayList<String>()

    private fun note(text: String) {
        synchronized(recent) {
            recent.add(text.take(110))
            if (recent.size > 12) recent.removeAt(0)
        }
    }

    private fun resolveInternal(
        ctx: Context,
        videoId: String,
        excluded: Set<String>,
        sabr: Boolean,
    ): Resolved = runBlocking {
        val app = ctx.applicationContext
        val b = bundleFor(app)
        val hints = ContentHints().withStreamCapabilities(
            allowHls = false,
            allowSabr = sabr,
            allowBoundedRange = true,
        )
        val stream = requireNotNull(
            b.extractor.extract(
                videoId = videoId,
                hints = hints,
                excludedClients = excluded,
                audioQuality = AudioQuality.AUTO,
                clientPlaybackNonce = generateClientPlaybackNonce(),
            ),
        ) { "innertubex tidak mengembalikan stream" }
        check(stream.sabrBootstrap == null) { "stream SABR belum didukung" }
        Resolved(
            url = stream.audioUrl,
            headers = stream.headers,
            length = stream.contentLengthBytes ?: 0L,
            chunkBytes = stream.rangeChunkSizeBytes,
            useChunks = stream.useRangeChunks,
            client = "${stream.clientName}",
        )
    }

    private fun bundleFor(app: Context): Bundle {
        bundle?.let { return it }
        synchronized(lock) {
            bundle?.let { return it }
            val httpClient = HttpClient(OkHttp) {
                expectSuccess = true
                install(ContentNegotiation) {
                    json(
                        Json {
                            ignoreUnknownKeys = true
                            explicitNulls = false
                            encodeDefaults = true
                        },
                    )
                }
                install(ContentEncoding) {
                    gzip(0.9F)
                    deflate(0.8F)
                }
                defaultRequest {
                    url("https://music.youtube.com/youtubei/v1/")
                    header("Accept", "application/json")
                    header("Cache-Control", "no-cache")
                }
            }
            val innerTubeX = InnerTubeX(httpClient)
            // sama dengan App.kt di Muzza: negara dan bahasa mengikuti perangkat
            val loc = java.util.Locale.getDefault()
            innerTubeX.locale = YouTubeLocale(
                gl = loc.country.takeIf { it.length == 2 } ?: "US",
                hl = loc.language.takeIf { it.isNotEmpty() } ?: "en",
            )
            val remoteStore = RemotePlayerConfigStore(httpClient, AndroidPlayerConfigRepository(app), logger)
            val cipherService = YouTubeCipherService(httpClient, remoteStore, logger)
            val extractor = InnerTubeExtractor(
                configParser = YtConfigParserImpl(httpClient, innerTubeX, remoteStore, logger)
                    .withEmbeddedConfigFallback(),
                cipherService = cipherService,
                innerTube = innerTubeX,
                tokenProvider = tokenProvider(app),
                logger = logger,
            )
            return Bundle(cipherService, extractor).also { bundle = it }
        }
    }

    /** Sama dengan tokenProvider di Muzza, tapi token dicetak oleh PoTokenProvider milik app ini. */
    private fun tokenProvider(app: Context) = object : TokenProvider {
        override val capabilities = TokenProviderCapabilities(
            providers = setOf(PoTokenProviderKind.WEB_BOTGUARD),
            usesWebView = true,
        )

        override suspend fun getPoToken(
            videoId: String,
            visitorData: String,
            cookie: String?,
        ): PoTokenResult? = try {
            withContext(Dispatchers.IO) {
                // urutan sama dengan Muzza: token sesi (visitorData) dicetak dulu, lalu token video
                val session = if (visitorPotFor == visitorData && visitorPot != null) {
                    visitorPot!!
                } else {
                    PoTokenProvider.mint(app, visitorData).also {
                        visitorPot = it
                        visitorPotFor = visitorData
                    }
                }
                val video = PoTokenProvider.mint(app, videoId)
                PoTokenResult(
                    playerRequestToken = session,
                    streamingDataToken = video,
                    visitorData = visitorData,
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "token PO gagal: ${e.message}")
            note("token PO gagal: ${e.message}")
            null
        }

        override suspend fun close() {}
    }

    private val logger = InnerTubeLogger { event ->
        val details = event.details.entries.joinToString(prefix = " [", postfix = "]") { "${it.key}=${it.value}" }
        val message = event.message + details.takeUnless { event.details.isEmpty() }.orEmpty()
        if (event.level == InnerTubeLogLevel.WARN || event.level == InnerTubeLogLevel.ERROR) note(message)
        when (event.level) {
            InnerTubeLogLevel.DEBUG -> Log.d(event.tag, message)
            InnerTubeLogLevel.INFO -> Log.i(event.tag, message)
            InnerTubeLogLevel.WARN -> Log.w(event.tag, message)
            InnerTubeLogLevel.ERROR -> Log.e(event.tag, message)
        }
    }

    private class AndroidPlayerConfigRepository(context: Context) : PlayerConfigRepository {
        private val preferences = context.getSharedPreferences("innertubex_player_config", Context.MODE_PRIVATE)

        override val enabled: Boolean = true
        override val sourceUrl: String = PLAYER_CONFIG_URL
        override val defaultSourceUrl: String = PLAYER_CONFIG_URL
        override var cachedJson: String
            get() = preferences.getString("json", "").orEmpty()
            set(value) = preferences.edit().putString("json", value).apply()
        override var cachedAtMs: Long
            get() = preferences.getLong("cached_at_ms", 0L)
            set(value) = preferences.edit().putLong("cached_at_ms", value).apply()
        override var cachedSourceUrl: String
            get() = preferences.getString("source_url", "").orEmpty()
            set(value) = preferences.edit().putString("source_url", value).apply()
        override var cachedEtag: String
            get() = preferences.getString("etag", "").orEmpty()
            set(value) = preferences.edit().putString("etag", value).apply()

        private companion object {
            const val PLAYER_CONFIG_URL =
                "https://raw.githubusercontent.com/ZemerTeam/zemer-cipher/master/library/src/main/assets/player_configs.json"
        }
    }

    private fun YtConfigParser.withEmbeddedConfigFallback(): YtConfigParser =
        object : YtConfigParser by this {
            override suspend fun fetchConfig(
                videoId: String,
                useLoginCookies: Boolean,
            ) =
                try {
                    this@withEmbeddedConfigFallback.fetchConfig(videoId, useLoginCookies)
                } catch (_: IllegalStateException) {
                    this@withEmbeddedConfigFallback.fetchEmbeddedConfig(videoId, useLoginCookies = false)
                }
        }
}
