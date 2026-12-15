package com.starpick.app.platform.update

import dev.cuculus.update.ReleaseAsset
import dev.cuculus.update.ReleaseInfo
import dev.cuculus.update.UpdateCheck
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test

class StarpickReleaseCheckTest {
    @Test
    fun apiSuccessDoesNotDoWebFallback() = runBlocking {
        val asset = ReleaseAsset("Starpick-9051.apk", "https://example.invalid/main.apk", 10, null)
        val ready = UpdateCheck.Available(ReleaseInfo("v0.9.51", null, null, null, listOf(asset)), asset, 9051)
        val checker = StarpickReleaseCheck({ ready }, { error("must not call web fallback") })
        assertSame(ready, checker.check(9050))
    }

    @Test
    fun rateLimitFallsBackToFixedAssetUnderMatchedTag() = runBlocking {
        val primary = IOException("API rate limit")
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("/lwtor/Starpick/releases/latest", request.url.encodedPath)
            Response.Builder()
                .request(request.newBuilder().url("https://github.com/lwtor/Starpick/releases/tag/v0.9.51").build())
                .protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body("".toResponseBody()).build()
        }.build()
        val checker = StarpickReleaseCheck({ throw primary }, client)
        val available = checker.check(9050) as UpdateCheck.Available
        assertEquals(9051L, available.versionCode)
        assertEquals("Starpick.apk", available.asset.name)
        assertEquals("https://github.com/lwtor/Starpick/releases/download/v0.9.51/Starpick.apk", available.asset.downloadUrl)
        val current = checker.check(9051) as UpdateCheck.UpToDate
        assertEquals("v0.9.51", current.release.tagName)
    }

    @Test
    fun missingApiAssetUsesWebAndInvalidTagRemainsUnavailable() = runBlocking {
        val noAsset: suspend (Long) -> UpdateCheck = { UpdateCheck.NoInstallableAsset }
        assertEquals(9051L, (StarpickReleaseCheck(noAsset, { "v0.9.51" }).check(9050) as UpdateCheck.Available).versionCode)
        assertEquals(UpdateCheck.NoInstallableAsset, StarpickReleaseCheck(noAsset, { "not-a-version" }).check(9050))
    }

    @Test
    fun cancellationDoesNotStartFallback() = runBlocking {
        val cancel = CancellationException("cancel")
        val checker = StarpickReleaseCheck({ throw cancel }, { error("must not call web fallback") })
        try {
            checker.check(9050)
            fail("must propagate cancellation")
        } catch (error: CancellationException) {
            assertSame(cancel, error)
        }
    }

    @Test
    fun failedFallbackDoesNotHidePrimaryError() = runBlocking {
        val primary = IOException("the API failed")
        val checker = StarpickReleaseCheck({ throw primary }, { throw IOException("website failed") })
        try {
            checker.check(9050)
            fail("must propagate the primary error")
        } catch (error: IOException) {
            assertSame(primary, error)
        }
    }

    @Test
    fun transferRateIgnoresResumeBaselineAndRestartsOnByteReset() {
        var nanos = 0L
        val rate = ApkTransferRate { nanos }
        assertEquals(0L, rate.sample(40_000))
        nanos += 1_000_000_000L
        assertEquals(1_000L, rate.sample(41_000))
        nanos += 1_000_000_000L
        assertEquals(0L, rate.sample(0))
        nanos += 1_000_000_000L
        assertEquals(2_000L, rate.sample(2_000))
    }
}
