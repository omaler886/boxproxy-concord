package com.box.app.data.backend

import java.io.File
import java.util.Locale

/** A runtime identity is also the exact name of its binary and private configuration directory. */
enum class RootProxyCore(
    val settingValue: String,
    val allowedSuffixes: Set<String> = setOf(".yaml", ".yml")
) {
    Mihomo("mihomo"),
    SingBox("sing-box", setOf(".json")),
    Xray("xray", setOf(".json")),
    V2fly("v2fly", setOf(".json")),
    Hysteria("hysteria"),
    Meow("meow"),
    Concord("concord"),
    ConcordSmart("concord-smart");

    val directoryName: String get() = settingValue
    val activeConfigKey: String get() = when (this) {
        SingBox -> "name_sing_config"
        else -> "name_${settingValue.replace('-', '_')}_config"
    }
    val isConcord: Boolean get() = this == Concord || this == ConcordSmart
    val localImport: Boolean get() = isConcord || this == Meow
    val menuEntry: RootProxyCore get() = if (isConcord) Concord else this

    fun acceptsConfig(name: String): Boolean =
        name.isNotBlank() && name == name.trim() && name.none { it == '/' || it == '\\' || it.isISOControl() } &&
            allowedSuffixes.any { name.endsWith(it, ignoreCase = true) }

    val startupRelativePath: String
        get() = if (localImport) "run/state/$settingValue/startup-config" else "run/state/startup-config"

    fun networkMode(requested: String): String = if (isConcord) {
        ProxySettingsRepository.RootProxyRunMode.fromSettingValue(requested)?.settingValue ?: "tun"
    } else requested

    fun binary(binDir: File): File = File(binDir, settingValue)
    fun directory(home: File): File = File(home, directoryName)
    fun configFile(home: File, name: String): File {
        require(acceptsConfig(name)) { "Invalid configuration name" }
        return File(directory(home), name)
    }

    companion object {
        val menuEntries = entries.filter { it.menuEntry == it }
        val concordEditions = listOf(Concord, ConcordSmart)

        /** Generic file actions must never bypass a confirmed binary import. */
        internal fun reservedBinary(home: File, target: File): Boolean {
            val bin = File(home, "bin")
            return target.parentFile == bin && (target.name.startsWith(".import-") ||
                entries.any { it.localImport && it.settingValue == target.name })
        }

        fun fromSettings(raw: String?): RootProxyCore? = when (val name = raw?.trim()?.lowercase(Locale.ROOT)) {
            "singbox", "sing-box_ref1nd" -> SingBox
            "mihomo_smart" -> Mihomo
            "concord_smart", "concordsmart" -> ConcordSmart
            else -> entries.firstOrNull { it.settingValue == name }
        }

        fun requireKnown(raw: String?): RootProxyCore = requireNotNull(fromSettings(raw)) { "Unsupported core" }
    }
}
