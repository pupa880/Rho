package app.rho.core

import java.util.Collections
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import app.rho.core.protocol.cli.CliErrorCode
import app.rho.core.protocol.cli.ConnectorExecutionContext
import app.rho.core.protocol.connectors.coolapk.CoolapkApiClient
import app.rho.core.protocol.connectors.coolapk.CoolapkConnector
import app.rho.core.protocol.connectors.coolapk.CoolapkCredential
import app.rho.core.protocol.connectors.coolapk.CoolapkVerificationGate

class CoolapkToolVerificationTest {
    private class Fixture {
        val credential = AtomicReference(CoolapkCredential(cookie = "uid=1; token=synthetic", device = "test-device"))
        val paths = Collections.synchronizedList(mutableListOf<String>())
        val gate = CoolapkVerificationGate()
        val api = CoolapkApiClient(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            paths.add(request.url.encodedPath + "?" + request.url.encodedQuery.orEmpty())
            val accepted = request.header("Cookie").orEmpty().contains("validate=NEC%3A414e5c9b%3Aaccepted-proof")
            val json = if (accepted) """{"data":{"id":123,"message":"Original query result"}}"""
            else """{"messageStatus":"err_request_captcha_v2","messageExtra":{"captchaId":"414e5c9b866a03db03f860a1a9101672","captchaField":""}}"""
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(json.toResponseBody("application/json".toMediaType())).build()
        }.build(), credential::get, persistValidation = { cookie, proof ->
            credential.updateAndGet { if (it.cookie == cookie) it.copy(validation = proof) else it }
        })
        val connector = CoolapkConnector(api, gate::awaitVerification)
        val context = ConnectorExecutionContext(true, connector.permissions.map { it.id }.toSet(), "test", { credential.get().cookie })
    }

    @Test(timeout = 15000) fun originalToolStaysPendingAndReturnsOriginalResultAfterAcceptedVerification() = runBlocking {
        val f = Fixture()
        val tool = async { f.connector.execute(listOf("feed", "123", "--json"), f.context) }
        f.gate.requested.first { it }
        assertFalse(tool.isCompleted)
        f.gate.begin()
        val challenge = f.api.prepareVerification("test").getOrThrow()!!
        assertFalse("Opening verification must not complete the tool", tool.isCompleted)
        assertTrue(f.api.completeVerification(challenge, "accepted-proof", "test").isSuccess)
        f.gate.succeed()
        val result = tool.await()
        assertFalse(result.output, result.isError)
        assertTrue(result.output.contains("Original query result"))
        assertEquals(3, f.paths.size) // Initial read, proof confirmation, bounded original read retry.
        assertEquals(1, f.paths.toSet().size)
    }

    @Test(timeout = 15000) fun repeatedChallengeAfterSuccessReturnsErrorInsteadOfPromptingForever() = runBlocking {
        val f = Fixture()
        val tool = async { f.connector.execute(listOf("feed", "123"), f.context) }
        f.gate.requested.first { it }
        f.gate.begin()
        f.gate.succeed()
        assertTrue(tool.await().isError)
        assertEquals(2, f.paths.size)
        assertFalse(f.gate.requested.value)
        f.gate.finish()
    }

    @Test(timeout = 15000) fun stoppingToolCancelsWaitAndNeverSendsOriginalRequestAgain() = runBlocking {
        val f = Fixture()
        val tool = async { f.connector.execute(listOf("feed", "123"), f.context) }
        f.gate.requested.first { it }
        tool.cancelAndJoin()
        f.gate.succeed()
        assertFalse(f.gate.requested.value)
        assertEquals(1, f.paths.size)
    }

    @Test(timeout = 15000) fun changedAccountCannotResumeAnOldAccountsQuery() = runBlocking {
        val f = Fixture()
        val tool = async { f.connector.execute(listOf("feed", "123"), f.context) }
        f.gate.requested.first { it }
        f.credential.updateAndGet { it.copy(cookie = "uid=2; token=other") }
        f.gate.succeed()
        assertEquals(CliErrorCode.AUTH_REQUIRED, tool.await().errorCode)
        assertEquals(1, f.paths.size)
    }
}
