package com.box.app.data.backend

import java.io.File
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest

internal class ConcordDownload(core: RootProxyCore) {
    private val tag = when (core) {
        RootProxyCore.Concord -> "android-latest"
        RootProxyCore.ConcordSmart -> "smart-latest"
        else -> error("Not a Concord release")
    }
    val name = "${core.settingValue}-android-arm64"
    val base = "https://github.com/omaler886/concord-android-cli/releases/download/$tag"

    fun stage(input: InputStream, staged: File, sums: String): Boolean {
        val expected = sums.lineSequence().singleOrNull { it.endsWith("  $name") }
            ?.substringBefore("  ") ?: return false
        if (!expected.matches(Regex("[0-9a-f]{64}"))) return false
        val sha = MessageDigest.getInstance("SHA-256")
        if (!CoreBinary.stage(DigestInputStream(input, sha), staged, 128L * 1024 * 1024)) return false
        return sha.digest().joinToString("") { "%02x".format(it) } == expected
    }
}
