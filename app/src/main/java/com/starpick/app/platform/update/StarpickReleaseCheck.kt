package com.starpick.app.platform.update

import dev.cuculus.update.ReleaseAsset
import dev.cuculus.update.ReleaseInfo
import dev.cuculus.update.ReleaseVersionResolver
import dev.cuculus.update.UpdateCheck
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/** Cuculus 1.1.1 不负责网页降级；星匣保留自己的固定名 APK 发布约定。 */
internal class StarpickReleaseCheck(
    private val primary: suspend (Long) -> UpdateCheck,
    private val latestTag: suspend () -> String?,
) {
    constructor(primary: suspend (Long) -> UpdateCheck, client: OkHttpClient) :
        this(primary, { latestTagFromWeb(client) })

    private val resolver = ReleaseVersionResolver.TagScheme()

    suspend fun check(installedVersion: Long): UpdateCheck {
        val result = try {
            primary(installedVersion)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return fallback(installedVersion) ?: throw error
        }
        return if (result == UpdateCheck.NoInstallableAsset) fallback(installedVersion) ?: result else result
    }

    private suspend fun fallback(installedVersion: Long): UpdateCheck? {
        val tag = try {
            latestTag()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            null
        } ?: return null
        val version = resolver.versionCodeOf(tag, FIXED_APK_NAME) ?: return null
        // 把地址绑定到刚解析的 tag；发布在检查与下载之间变化时也不会取到另一个版本。
        val assetUrl = RELEASES.newBuilder().addPathSegment("download")
            .addPathSegment(tag).addPathSegment(FIXED_APK_NAME).build().toString()
        val asset = ReleaseAsset(FIXED_APK_NAME, assetUrl, 0L, null)
        val release = ReleaseInfo(tag, tag, null, null, listOf(asset))
        return if (version > installedVersion) UpdateCheck.Available(release, asset, version)
        else UpdateCheck.UpToDate(release, asset)
    }

    companion object {
        private const val FIXED_APK_NAME = "Starpick.apk"
        private const val RELEASES_URL = "https://github.com/lwtor/Starpick/releases"
        internal const val LATEST_APK_URL = "$RELEASES_URL/latest/download/$FIXED_APK_NAME"
        private val RELEASES = RELEASES_URL.toHttpUrl()

        private suspend fun latestTagFromWeb(client: OkHttpClient): String? =
            suspendCancellableCoroutine { continuation ->
                val request = Request.Builder()
                    .url("$RELEASES_URL/latest")
                    .header("Cache-Control", "no-cache")
                    .build()
                val call = client.newCall(request)
                continuation.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        continuation.resumeWith(Result.failure(e))
                    }

                    override fun onResponse(call: Call, response: Response) {
                        continuation.resumeWith(runCatching {
                            response.use {
                                val url = it.request.url
                                val prefix = RELEASES.pathSegments + "tag"
                                if (it.isSuccessful && url.scheme == RELEASES.scheme &&
                                    url.host == RELEASES.host && url.port == RELEASES.port &&
                                    url.pathSegments.size == prefix.size + 1 &&
                                    url.pathSegments.take(prefix.size).zip(prefix).all { (actual, expected) ->
                                        actual.equals(expected, ignoreCase = true)
                                    }
                                ) url.pathSegments.last() else null
                            }
                        })
                    }
                })
            }
    }
}
