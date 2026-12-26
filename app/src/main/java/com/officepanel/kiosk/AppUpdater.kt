package com.officepanel.kiosk

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

internal class UpdateProblem(message: String) : Exception(message)
internal sealed class UpdateResult {
    data class Current(val message: String) : UpdateResult()
    data class Ready(val version: String, val code: Long, val file: File) : UpdateResult()
}

/** Only called on a dedicated worker after an explicit first-setup or PIN-protected settings action. */
internal class AppUpdater(private val context: Context) {
    companion object {
        private const val MAX_AGE_MS = 24L * 60 * 60 * 1000
        internal fun directory(context: Context) = File(context.cacheDir, "verified-updates")
        internal fun cleanup(context: Context) {
            directory(context).listFiles()?.forEach {
                if (it.name.endsWith(".part") || System.currentTimeMillis() - it.lastModified() > MAX_AGE_MS) it.delete()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun installed(): PackageInfo =
        context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    private fun signers(info: PackageInfo): Set<String> =
        info.signingInfo?.apkContentsSigners?.map { UpdatePolicy.sha256(it.toByteArray()) }?.toSet() ?: emptySet()

    fun versionLabel(): String = installed().let { "${it.versionName} (build ${it.longVersionCode})" }

    fun check(): UpdateResult {
        cleanup(context)
        val deadline = SystemClock.elapsedRealtime() + 120_000
        val current = installed()
        val bytes = ByteArrayOutputStream()
        val status = request(UpdatePolicy.API, false, deadline) { connection ->
            if (connection.responseCode == 200) {
                connection.inputStream.use { copyBounded(it, UpdatePolicy.MAX_METADATA_BYTES, deadline) { b, n -> bytes.write(b, 0, n) } }
            }
            connection.responseCode
        }
        if (status == 404) return UpdateResult.Current("No published stable update found.")
        if (status != 200) throw UpdateProblem("GitHub is unavailable or rate limited (HTTP $status). Try again later.")
        val release = JSONObject(bytes.toString("UTF-8"))
        if (release.optBoolean("draft", true) || release.optBoolean("prerelease", true))
            throw UpdateProblem("No stable release available.")
        val tag = release.optString("tag_name")
        val version = UpdatePolicy.version(tag) ?: throw UpdateProblem("Release has an unsupported version tag.")
        if (current.versionName == version) return UpdateResult.Current("You're up to date ($version).")
        val expectedName = UpdatePolicy.assetName(tag)!!
        val assets = release.optJSONArray("assets") ?: throw UpdateProblem("Release has no assets.")
        val matches = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
            .filter { it.optString("name") == expectedName }
        if (matches.size != 1) throw UpdateProblem("Release must contain exactly one $expectedName asset.")
        val asset = matches.single()
        val size = asset.optLong("size", -1)
        val url = asset.optString("browser_download_url")
        val digest = asset.optString("digest")
        if (asset.optString("state") != "uploaded" || !UpdatePolicy.validAsset(tag, expectedName, url, size, digest))
            throw UpdateProblem("Release asset is missing a valid size, URL or SHA-256 digest.")
        val dir = directory(context)
        if (!dir.isDirectory && !dir.mkdirs()) throw UpdateProblem("Cannot create update storage.")
        val id = UUID.randomUUID().toString().replace("-", "")
        val part = File(dir, "$id.part")
        val final = File(dir, "$id.apk")
        try {
            val hash = MessageDigest.getInstance("SHA-256")
            val downloaded = request(url, true, deadline) { connection ->
                if (connection.responseCode != 200) throw UpdateProblem("APK download failed (HTTP ${connection.responseCode}).")
                val length = connection.contentLengthLong
                if (length != -1L && length != size) throw UpdateProblem("APK size does not match the release.")
                connection.inputStream.use { input ->
                    part.outputStream().use { out ->
                        copyBounded(input, size, deadline) { b, n -> out.write(b, 0, n); hash.update(b, 0, n) }
                    }
                }
            }
            if (downloaded != size || "sha256:" + with(UpdatePolicy) { hash.digest().hex() } != digest)
                throw UpdateProblem("APK checksum or size mismatch.")
            // Archive parsing needs .apk on some Android builds. Only the final verified path is shared.
            if (!part.renameTo(final)) throw UpdateProblem("Could not stage update.")
            val archive = archive(final) ?: throw UpdateProblem("Invalid or unreadable APK.")
            if (archive.packageName != current.packageName || archive.versionName != version ||
                signers(archive).isEmpty() || signers(archive) != signers(current))
                throw UpdateProblem("APK package, version or signing certificate does not match.")
            if (archive.longVersionCode <= current.longVersionCode) {
                final.delete()
                return UpdateResult.Current("No newer build available (installed build ${current.longVersionCode}).")
            }
            if (!UpdatePolicy.acceptsArchive(current.longVersionCode, archive.longVersionCode, current.packageName,
                    archive.packageName, version, archive.versionName, signers(current), signers(archive)))
                throw UpdateProblem("APK failed identity verification.")
            return UpdateResult.Ready(version, archive.longVersionCode, final)
        } catch (e: Exception) {
            final.delete()
            throw e
        } finally {
            part.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun archive(file: File): PackageInfo? =
        context.packageManager.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)

    private fun <T> request(raw: String, redirects: Boolean, deadline: Long, consume: (HttpsURLConnection) -> T): T {
        var url = raw
        repeat(6) {
            checkDeadline(deadline)
            if (redirects && !UpdatePolicy.allowedRedirect(url)) throw UpdateProblem("Unsafe download redirect rejected.")
            if (!redirects && url != UpdatePolicy.API) throw UpdateProblem("Unexpected update endpoint.")
            val conn = URL(url).openConnection() as HttpsURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 12_000
                conn.readTimeout = 12_000
                conn.setRequestProperty("User-Agent", "OfficePanelKiosk-Updater")
                conn.setRequestProperty("Accept-Encoding", "identity")
                if (!redirects) {
                    conn.setRequestProperty("Accept", "application/vnd.github+json")
                    conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                }
                if (conn.responseCode in listOf(301, 302, 303, 307, 308)) {
                    if (!redirects) throw UpdateProblem("Unexpected release API redirect.")
                    val next = conn.getHeaderField("Location") ?: throw UpdateProblem("Missing download redirect.")
                    url = URL(URL(url), next).toString()
                } else return consume(conn)
            } finally { conn.disconnect() }
        }
        throw UpdateProblem("Too many download redirects.")
    }

    private fun checkDeadline(deadline: Long) {
        if (Thread.currentThread().isInterrupted || SystemClock.elapsedRealtime() >= deadline)
            throw UpdateProblem("Update check timed out or was cancelled.")
    }
    private fun copyBounded(input: InputStream, limit: Long, deadline: Long, consume: (ByteArray, Int) -> Unit): Long {
        val buffer = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            checkDeadline(deadline)
            val n = input.read(buffer)
            if (n < 0) return total
            total += n
            if (total > limit) throw UpdateProblem("Update response exceeds its allowed size.")
            consume(buffer, n)
        }
    }
}
