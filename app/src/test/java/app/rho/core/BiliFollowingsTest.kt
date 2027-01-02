package app.rho.core

import app.rho.core.data.PersistentConnectorCache
import app.rho.core.model.ConnectorId
import app.rho.core.model.CoreJson
import java.util.Collections
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.cli.VirtualCliRouter
import app.rho.core.protocol.connectors.bili.BiliApiClient
import app.rho.core.protocol.connectors.bili.BiliConnector

class BiliFollowingsTest {
    @get:Rule val temp = TemporaryFolder()
    private val publicList = """{"code":0,"data":{"total":23,"list":[{"mid":42,"uname":"Creator","sign":"<p>Bio &amp; text</p>","face":"//i0.hdslb.com/avatar.jpg","mtime":1700000000,"official_verify":{"desc":"Verified account"}}]}}"""
    private class Fixture(body: String) {
        val body = AtomicReference(body)
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        val connector = BiliConnector(BiliApiClient(OkHttpClient.Builder().addInterceptor { chain ->
            requests.add(chain.request())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(this.body.get().toResponseBody("application/json".toMediaType())).build()
        }.build()))
        fun context(cookie: String? = null, allowed: Boolean = true) = ConnectorExecutionContext(
            cookie != null, if (allowed) setOf(BiliConnector.PERM_USER_FOLLOWINGS) else emptySet(), "TestFirefox/1", { cookie },
        )
        suspend fun call(vararg args: String, cookie: String? = null) = connector.execute(listOf("user", "followings") + args, context(cookie))
    }

    @Test fun publicListUsesReferenceParametersAndProvidesPagingAndProfileDetails() = runBlocking {
        val f = Fixture(publicList)
        val result = f.call("https://space.bilibili.com/123/fans/follow", "-p", "2", "-n", "10", "--json", cookie = "SESSDATA=synthetic")
        assertFalse(result.output, result.isError)
        val data = CoreJson.Default.parseToJsonElement(result.output).jsonObject
        assertEquals(123L, data["mid"]!!.jsonPrimitive.long)
        assertEquals(23L, data["totalCount"]!!.jsonPrimitive.long)
        assertTrue(data["hasMore"]!!.jsonPrimitive.boolean)
        assertEquals(3, data["nextPage"]!!.jsonPrimitive.int)
        val item = data["items"]!!.jsonArray.single().jsonObject
        assertEquals("https://space.bilibili.com/42", item["url"]!!.jsonPrimitive.content)
        assertEquals("Bio & text", item["sign"]!!.jsonPrimitive.content)
        assertEquals("https://i0.hdslb.com/avatar.jpg", item["face"]!!.jsonPrimitive.content)
        assertTrue(item["followedAt"]!!.jsonPrimitive.content.matches(Regex("""\d{4}-\d{2}-\d{2} \d{2}:\d{2}""")))
        val request = f.requests.single()
        assertEquals("/x/relation/followings", request.url.encodedPath)
        assertEquals("123", request.url.queryParameter("vmid"))
        assertEquals("2", request.url.queryParameter("pn"))
        assertEquals("10", request.url.queryParameter("ps"))
        assertEquals("desc", request.url.queryParameter("order"))
        assertEquals("", request.url.queryParameter("order_type"))
        assertEquals("SESSDATA=synthetic", request.header("Cookie"))
        assertEquals("TestFirefox/1", request.header("User-Agent"))
        assertTrue(request.header("Referer")!!.startsWith("https://space.bilibili.com/123/"))
        val text = f.call("123").output
        assertTrue(text.contains("Creator (42)")); assertTrue(text.contains("--page 2 --limit 8"))
    }

    @Test fun privacyChangeIsReturnedAsPermissionErrorWithoutServingCachedPublicList() = runBlocking {
        val f = Fixture(publicList)
        val cache = PersistentConnectorCache(temp.newFolder("followings-cache"))
        val router = VirtualCliRouter(listOf(f.connector), cache)
        suspend fun query() = router.execute("bili user followings 123", setOf(ConnectorId.BILIBILI)) { f.context("SESSDATA=synthetic") }
        assertFalse(query().isError)
        f.body.set("""{"code":22115,"message":"用户设置隐私，不能查看","data":null}""")
        val refused = query()
        assertTrue(refused.isError)
        assertEquals(CliErrorCode.PERMISSION_DENIED, refused.errorCode)
        assertTrue(refused.output.contains("private")); assertTrue(refused.output.contains("22115"))
        assertFalse(refused.output.contains("Creator"))
        assertEquals(2, f.requests.size) // No cached success or alternate/anonymous request.
        assertEquals(0, cache.statsSnapshot().entryCount)
        assertNull(f.connector.resolveCachePolicy(listOf("user", "followings", "123"), f.context()))
    }

    @Test fun emptyLastPageIsSuccessfulButMalformedOrDeniedResponsesAreErrors() = runBlocking {
        val f = Fixture("""{"code":0,"data":{"total":0,"list":null}}""")
        val empty = f.call("123", "--json")
        assertFalse(empty.isError)
        val data = CoreJson.Default.parseToJsonElement(empty.output).jsonObject
        assertTrue(data["items"]!!.jsonArray.isEmpty())
        assertFalse(data["hasMore"]!!.jsonPrimitive.boolean)
        for (body in listOf("""{"code":0,"data":null}""", """{"data":{"total":0,"list":[]}}""", """{"code":0,"data":{"total":8,"list":null}}""")) {
            f.body.set(body); assertTrue(f.call("123").isError)
        }
        f.body.set("""{"code":-101,"message":"账号未登录"}""")
        assertEquals(CliErrorCode.AUTH_REQUIRED, f.call("123").errorCode)
        f.body.set("""{"code":22007,"message":"访问受限"}""")
        val limited = f.call("123")
        assertTrue(limited.isError); assertTrue(limited.output.contains("22007"))
    }

    @Test fun helpPermissionsAndArgumentValidationRunBeforeNetwork() = runBlocking {
        val f = Fixture(publicList)
        val help = f.call("-h")
        assertFalse(help.isError)
        listOf("--page", "--limit", "default 8", "1..20", "--json", "nextPage", "items").forEach { assertTrue(it, help.output.contains(it)) }
        assertTrue(f.connector.execute(listOf("user", "-h"), f.context()).output.contains("followings"))
        assertTrue(f.connector.execute(listOf("user", "-h"), f.context(allowed = false)).output.contains("[denied]"))
        assertEquals(CliErrorCode.PERMISSION_DENIED, f.connector.execute(listOf("user", "followings", "123"), f.context(allowed = false)).errorCode)
        for (args in listOf(emptyList(), listOf("invalid"), listOf("0"), listOf("-2"), listOf("123", "extra"), listOf("123", "--page", "0"), listOf("123", "--limit", "21"), listOf("123", "--sort", "other"))) {
            val result = f.connector.execute(listOf("user", "followings") + args, f.context())
            assertEquals(args.toString(), CliErrorCode.INVALID_ARGS, result.errorCode)
            assertTrue(result.output.contains("Usage:"))
        }
        assertTrue(f.requests.isEmpty())
    }
}
