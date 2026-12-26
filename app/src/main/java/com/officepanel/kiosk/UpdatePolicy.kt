package com.officepanel.kiosk

import java.net.URI
import java.security.MessageDigest

/** Fixed public distribution source. No credentials or arbitrary user-controlled links. */
internal object UpdatePolicy {
    const val REPO = "yayaya142/office-panel-kiosk"
    const val API = "https://api.github.com/repos/$REPO/releases/latest"
    const val MAX_APK_BYTES = 32L * 1024 * 1024
    const val MAX_METADATA_BYTES = 512L * 1024
    private val versionPattern = Regex("""v(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})\.(0|[1-9][0-9]{0,8})""")
    private val digestPattern = Regex("sha256:[0-9a-f]{64}")
    /** Only the visible, local first-setup screen (configuration not saved yet) or authenticated settings. */
    fun allowsLocalAction(firstSetup: Boolean, setupComplete: Boolean, authenticatedMaintenance: Boolean,
                          activeScreen: Boolean, savingSettings: Boolean): Boolean =
        activeScreen && !savingSettings &&
            if (firstSetup) !setupComplete else setupComplete && authenticatedMaintenance

    fun version(tag: String): String? = if (versionPattern.matches(tag)) tag.substring(1) else null
    fun assetName(tag: String): String? = version(tag)?.let { "OfficePanelKiosk-$it.apk" }
    fun assetUrl(tag: String): String? = assetName(tag)?.let { "https://github.com/$REPO/releases/download/$tag/$it" }
    fun validAsset(tag: String, name: String, url: String, size: Long, digest: String): Boolean =
        assetName(tag) == name && assetUrl(tag) == url && size in 1..MAX_APK_BYTES && digestPattern.matches(digest)
    fun allowedRedirect(raw: String): Boolean = runCatching {
        val uri = URI(raw)
        uri.scheme == "https" && uri.userInfo == null && uri.port in listOf(-1, 443) &&
            uri.fragment == null && uri.host in setOf(
                "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"
            )
    }.getOrDefault(false)
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
    fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
    fun acceptsArchive(installedCode: Long, candidateCode: Long, installedPackage: String,
                       candidatePackage: String, expectedVersion: String, candidateVersion: String?,
                       installedSigners: Set<String>, candidateSigners: Set<String>): Boolean =
        candidateCode > installedCode && installedPackage == candidatePackage &&
            expectedVersion == candidateVersion && installedSigners.isNotEmpty() && installedSigners == candidateSigners
}
