package app.rho.core.protocol.connectors.ths

import java.io.IOException
import java.nio.charset.Charset
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ReadApiException

/** Lightweight anonymous HTTP reader; endpoint references are recorded in the parser files. */
internal class ThsApiClient(
    client: OkHttpClient,
    private val quoteBase: String = "https://d.10jqka.com.cn",
    private val boardBase: String = "https://q.10jqka.com.cn",
    private val now: () -> String = { OffsetDateTime.now(ZoneOffset.ofHours(8)).toString() },
) {
    private val http = client.newBuilder().cookieJar(CookieJar.NO_COOKIES)
        .callTimeout(15, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).connectTimeout(10, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).build()
    private val requestMutex = Mutex()
    private var lastRequestNs = 0L

    suspend fun quote(symbol: String, ua: String): ThsQuote = withContext(Dispatchers.IO) {
        val root = ThsResponseParser.json(get(quoteBase, "/v6/realhead/hs_$symbol/last.js", ua))
        ThsResponseParser.quote(root, symbol, now())
    }

    suspend fun kline(symbol: String, period: String, adjust: String, limit: Int, ua: String): ThsKline = withContext(Dispatchers.IO) {
        val code = PERIODS.getValue(period) + ADJUSTMENTS.getValue(adjust)
        val root = ThsResponseParser.json(get(quoteBase, "/v6/line/hs_$symbol/$code/last.js", ua))
        ThsResponseParser.kline(root, symbol, period, adjust, limit, "https://stockpage.10jqka.com.cn/$symbol/", now())
    }

    suspend fun boards(type: String, keyword: String, offset: Int, limit: Int, ua: String): ThsBoards = withContext(Dispatchers.IO) {
        val path = if (type == "industry") "/thshy/" else "/gn/"
        val all = ThsBoardParser.boards(get(boardBase, path, ua, GB18030), type)
            .filter { keyword.isBlank() || it.name.contains(keyword, true) || it.id.contains(keyword, true) }
        val page = all.drop(offset).take(limit)
        val next = offset + page.size
        ThsBoards(type, page, all.size, offset, next, next < all.size, now())
    }

    suspend fun boardInfo(ref: ThsBoardRef, ua: String): ThsBoardInfo = withContext(Dispatchers.IO) {
        ThsBoardParser.info(get(boardBase, ref.path, ua, GB18030), ref, now())
    }

    suspend fun boardKline(ref: ThsBoardRef, limit: Int, ua: String): ThsKline = withContext(Dispatchers.IO) {
        // Concept directory IDs (30xxxx) differ from their index codes (88xxxx).
        val info = boardInfo(ref, ua)
        val root = ThsResponseParser.json(get(quoteBase, "/v4/line/bk_${info.indexCode}/01/last.js", ua))
        ThsResponseParser.kline(root, ref.canonical, "day", "upstream", limit, ref.url, now()).copy(name = info.name, volumeUnit = "shares")
    }

    private suspend fun get(base: String, path: String, ua: String, charset: Charset = Charsets.UTF_8): String = requestMutex.withLock {
        repeat(2) { attempt ->
            val elapsedMs = (System.nanoTime() - lastRequestNs) / 1_000_000
            if (elapsedMs in 0..149) delay(150 - elapsedMs)
            val request = Request.Builder().url(base.trimEnd('/') + path)
                .header("User-Agent", ua).header("Referer", "https://www.10jqka.com.cn/")
                .header("Accept", "*/*").build()
            try {
                return@withLock fetch(request, charset)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ThsTransientException) {
                if (attempt == 1) throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Tonghuashun is temporarily unavailable. Retry later.")
            } finally {
                lastRequestNs = System.nanoTime()
            }
            delay(400)
        }
        error("Unreachable")
    }

    private suspend fun fetch(request: Request, charset: Charset): String = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(ThsTransientException())
            }

            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        when (it.code) {
                            408, 500, 502, 503, 504 -> throw ThsTransientException()
                            404, 410 -> throw ReadApiException(CliErrorCode.NOT_FOUND, "No Tonghuashun data is available for this security or period.")
                            401, 403, 429 -> throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Tonghuashun restricted this public request (HTTP ${it.code}). Please retry later.")
                        }
                        if (!it.isSuccessful) throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Tonghuashun request failed (HTTP ${it.code}).")
                        val source = it.body.source()
                        source.request(MAX_BODY_BYTES + 1)
                        if (source.buffer.size > MAX_BODY_BYTES) throw ReadApiException(CliErrorCode.UPSTREAM_ERROR, "Tonghuashun response is too large.")
                        source.readString(charset).takeIf(String::isNotBlank) ?: throw ThsTransientException()
                    }
                }
                if (continuation.isActive) result.fold(continuation::resume, continuation::resumeWithException)
            }
        })
    }

    private class ThsTransientException : IOException()

    private companion object {
        val GB18030: Charset = Charset.forName("GB18030")
        const val MAX_BODY_BYTES = 4L * 1024 * 1024
        val PERIODS = mapOf("day" to "0", "week" to "1", "month" to "2", "1min" to "6", "5min" to "3", "30min" to "4", "60min" to "5")
        val ADJUSTMENTS = mapOf("none" to "0", "qfq" to "1", "hfq" to "2")
    }
}
