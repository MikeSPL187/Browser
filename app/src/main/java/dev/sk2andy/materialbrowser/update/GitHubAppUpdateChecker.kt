package dev.sk2andy.materialbrowser.update

import android.os.Build
import android.util.JsonReader
import dev.sk2andy.materialbrowser.VolaProject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.StringReader
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection

internal class GitHubAppUpdateChecker {
    suspend fun findAvailableUpdate(
        currentVersionName: String,
        channel: AppReleaseChannel,
    ): AvailableAppUpdate? =
        withContext(Dispatchers.IO) {
            val activeConnection = AtomicReference<HttpsURLConnection?>()
            val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                if (cause != null) runCatching { activeConnection.getAndSet(null)?.disconnect() }
            }
            try {
                ensureActive()
                val release = fetchLatestRelease(activeConnection)
                ensureActive()
                AppUpdateRules.findAvailableUpdate(
                    currentVersionName = currentVersionName,
                    release = release,
                    channel = channel,
                    supportedAbis = Build.SUPPORTED_ABIS.asList(),
                )
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                ensureActive()
                null
            } finally {
                cancelHandle?.dispose()
                runCatching { activeConnection.getAndSet(null)?.disconnect() }
            }
        }

    private fun fetchLatestRelease(
        activeConnection: AtomicReference<HttpsURLConnection?>,
    ): GitHubReleaseMetadata {
        val connection = URL(LATEST_RELEASE_URL).openConnection() as HttpsURLConnection
        activeConnection.set(connection)
        return try {
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("X-GitHub-Api-Version", GITHUB_API_VERSION)
            connection.setRequestProperty("User-Agent", USER_AGENT)
            check(connection.responseCode == HttpsURLConnection.HTTP_OK)
            val json = connection.inputStream.bufferedReader(Charsets.UTF_8).use(::readBounded)
            JsonReader(StringReader(json)).use(::readRelease)
        } finally {
            activeConnection.compareAndSet(connection, null)
            connection.disconnect()
        }
    }

    private fun readBounded(reader: BufferedReader): String {
        val result = StringBuilder()
        val buffer = CharArray(8_192)
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) break
            check(result.length + count <= MAX_RESPONSE_CHARACTERS)
            result.append(buffer, 0, count)
        }
        check(result.isNotEmpty())
        return result.toString()
    }

    private fun readRelease(reader: JsonReader): GitHubReleaseMetadata {
        var tagName = ""
        var draft = true
        var prerelease = true
        var assets = emptyList<GitHubReleaseAsset>()
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "tag_name" -> tagName = reader.nextString()
                "draft" -> draft = reader.nextBoolean()
                "prerelease" -> prerelease = reader.nextBoolean()
                "assets" -> assets = readAssets(reader)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return GitHubReleaseMetadata(tagName, draft, prerelease, assets)
    }

    private fun readAssets(reader: JsonReader): List<GitHubReleaseAsset> = buildList {
        reader.beginArray()
        while (reader.hasNext()) {
            var name = ""
            var contentType = ""
            var downloadUrl = ""
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "name" -> name = reader.nextString()
                    "content_type" -> contentType = reader.nextString()
                    "browser_download_url" -> downloadUrl = reader.nextString()
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            if (size < MAX_ASSETS) add(GitHubReleaseAsset(name, contentType, downloadUrl))
        }
        reader.endArray()
    }

    private companion object {
        const val LATEST_RELEASE_URL =
            "https://api.github.com/repos/${VolaProject.GITHUB_OWNER}/${VolaProject.GITHUB_REPOSITORY}/releases/latest"
        const val GITHUB_API_VERSION = "2026-03-10"
        const val USER_AGENT = "Vola-Android"
        const val CONNECT_TIMEOUT_MILLIS = 5_000
        const val READ_TIMEOUT_MILLIS = 8_000
        const val MAX_RESPONSE_CHARACTERS = 256 * 1_024
        const val MAX_ASSETS = 20
    }
}
