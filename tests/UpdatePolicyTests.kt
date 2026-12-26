package com.officepanel.kiosk

fun main() {
    val p = UpdatePolicy
    // Exhaustive UI gate matrix: first setup never bypasses an existing configuration;
    // configured settings still require an active authenticated lease.
    for (first in listOf(false,true)) for (pin in listOf(false,true))
        for (lease in listOf(false,true)) for (visible in listOf(false,true))
            for (saving in listOf(false,true)) {
                val expected = visible && !saving &&
                    ((first && !pin) || (!first && pin && lease))
                check(p.allowsLocalAction(first,pin,lease,visible,saving) == expected)
            }
    println("PASS updater UI access: 32 combinations (first setup, setup completion, lease, foreground, save in progress)")
    val tag = "v0.5.1"
    val name = "OfficePanelKiosk-0.5.1.apk"
    val url = "https://github.com/yayaya142/office-panel-kiosk/releases/download/$tag/$name"
    val digest = "sha256:" + "a".repeat(64)
    check(p.validAsset(tag, name, url, 100, digest))
    for (bad in listOf("v0.5.1-rollback", "v0.5.1-beta", "v01.2.3", "../v0.5.1", "v0.5.1/evil")) check(p.version(bad) == null)
    for (bad in listOf("rollback.apk", "OfficePanelKiosk-0.5.1-rollback.apk", "other.apk")) check(!p.validAsset(tag, bad, url, 100, digest))
    for (bad in listOf(0L, -1L, p.MAX_APK_BYTES+1)) check(!p.validAsset(tag,name,url,bad,digest))
    for (bad in listOf("", "sha256:bad", "sha1:"+"a".repeat(64))) check(!p.validAsset(tag,name,url,100,bad))
    for (bad in listOf("http://github.com/x","https://github.com.evil.com/x","https://evil.com@github.com/x","https://github.com:444/x","file:///tmp/a.apk","https://evil.com/x","https://github.com/x#fragment")) check(!p.allowedRedirect(bad))
    check(p.allowedRedirect("https://release-assets.githubusercontent.com/github-production-release-asset?id=x"))
    check(p.allowedRedirect("https://objects.githubusercontent.com/a"))
    check(!p.validAsset(tag, name, "https://github.com/other/repo/releases/download/$tag/$name",100,digest))
    check(p.sha256("abc".toByteArray()) == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
    val pkg = "com.officepanel.kiosk"
    val signers = setOf("signer")
    fun accepts(code: Long=8, candidatePackage: String=pkg, version: String?="0.5.1", candidateSigners: Set<String> = signers, installedSigners: Set<String> = signers) =
        p.acceptsArchive(7,code,pkg,candidatePackage,"0.5.1",version,installedSigners,candidateSigners)
    check(accepts()); check(!accepts(7)); check(!accepts(6)); check(!accepts(candidatePackage="bad"))
    check(!accepts(version="0.3.0-rollback")); check(!accepts(candidateSigners=setOf("bad")))
    check(!accepts(candidateSigners=emptySet())); check(!accepts(installedSigners=emptySet(),candidateSigners=emptySet()))
    println("PASS update policy: stable tag, exact asset, size/digest, HTTPS redirect restrictions, SHA-256, package, versionCode, versionName and signer")
}
