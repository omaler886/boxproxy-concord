package com.box.app.data.backend

import android.content.Context
import com.box.app.AppApplication
import com.box.app.R
import com.box.app.data.appText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit

object ProxySettingsRepository {
    private const val CORE_UPDATE_PREFS_NAME = "core_update_settings"
    private const val KEY_MIHOMO_STABLE = "mihomo_stable"
    private const val KEY_SING_BOX_STABLE = "sing_box_stable"

    data class Result<T>(
        val data: T? = null,
        val error: String? = null
    )

    enum class RootProxyRunMode(val settingValue: String) {
        Tun("tun"),
        TProxy("tproxy"),
        Redirect("redirect"),
        Mixed("mixed"),
        Enhance("enhance");

        companion object {
            fun fromSettingValue(value: String?): RootProxyRunMode? {
                return entries.firstOrNull { it.settingValue == value?.trim()?.lowercase(Locale.ROOT) }
            }
        }
    }

    enum class RootIpv6Mode(val settingValue: String) {
        Enable("enable"),
        Bypass("bypass"),
        Disable("disable");

        companion object {
            fun fromSettingValue(value: String?): RootIpv6Mode {
                val normalized = BoxRuntimeRepository.normalizeIpv6Mode(value)
                return entries.firstOrNull { it.settingValue == normalized } ?: Enable
            }
        }
    }

    enum class RootDnsHijackMode(val settingValue: String) {
        Disable("disable"),
        TProxy("tproxy"),
        Redirect("redirect");

        companion object {
            fun fromSettingValue(value: String?): RootDnsHijackMode? {
                return entries.firstOrNull { it.settingValue == value?.trim()?.lowercase(Locale.ROOT) }
            }
        }
    }

    data class ProxyConfigFile(
        val name: String,
        val isActive: Boolean
    )

    data class BasicProxyConfig(
        val core: RootProxyCore,
        val runMode: RootProxyRunMode,
        val ipv6Mode: RootIpv6Mode,
        val autoModifyConfigEnabled: Boolean,
        val activeConfigName: String?,
        val configFiles: List<ProxyConfigFile>,
        val configFilesError: String? = null
    )

    data class OtherProxyConfig(
        val tproxyPort: String,
        val redirPort: String,
        val mihomoDnsPort: String,
        val tunDevice: String,
        val fakeIpRange: String,
        val fakeIp6Range: String,
        val quicEnabled: Boolean,
        val performanceModeEnabled: Boolean,
        val cleanVendorFirewallEnabled: Boolean,
        val mihomoDnsForwardEnabled: Boolean,
        val proxyTcpEnabled: Boolean,
        val proxyUdpEnabled: Boolean,
        val dnsHijackTcpEnabled: Boolean,
        val dnsHijackUdpEnabled: Boolean,
        val dnsHijackMode: RootDnsHijackMode,
        val cgroupMemcgEnabled: Boolean,
        val memcgLimit: String,
        val tasksetCpuEnabled: Boolean,
        val allowCpu: String,
        val cgroupBlkioEnabled: Boolean,
        val weight: String
    )

    data class ServiceSettings(
        val bootAutoStartEnabled: Boolean
    )

    data class CoreUpdateSettings(
        val mihomoStableEnabled: Boolean,
        val singBoxStableEnabled: Boolean
    )

    suspend fun loadBasicProxyConfig(): Result<BasicProxyConfig> = withContext(Dispatchers.IO) {
        BoxRuntimeRepository.ensureDirs()
        val profile = BoxRuntimeRepository.loadProfile()
        val core = RootProxyCore.fromSettings(profile.coreName)
            ?: return@withContext Result(error = appText(R.string.common_unsupported_core))
        val activeConfigName = profile.configName.takeIf(core::acceptsConfig)
        val configFilesResult = listConfigFiles(core, activeConfigName)
        Result(
            data = BasicProxyConfig(
                core = core,
                runMode = RootProxyRunMode.fromSettingValue(core.networkMode(profile.mode)) ?: RootProxyRunMode.Tun,
                ipv6Mode = RootIpv6Mode.fromSettingValue(profile.ipv6Mode),
                autoModifyConfigEnabled = profile.autoSyncConfig,
                activeConfigName = activeConfigName,
                configFiles = configFilesResult.data.orEmpty(),
                configFilesError = configFilesResult.error
            )
        )
    }

    suspend fun loadOtherProxyConfig(): Result<OtherProxyConfig> = withContext(Dispatchers.IO) {
        val profile = BoxRuntimeRepository.loadProfile()
        Result(
            data = OtherProxyConfig(
                tproxyPort = profile.tproxyPort,
                redirPort = profile.redirPort,
                mihomoDnsPort = profile.mihomoDnsPort,
                tunDevice = profile.tunDevice,
                fakeIpRange = profile.fakeIpRange,
                fakeIp6Range = profile.fakeIp6Range,
                quicEnabled = profile.quic == "enable",
                performanceModeEnabled = profile.performanceMode,
                cleanVendorFirewallEnabled = profile.cleanVendorFirewall,
                mihomoDnsForwardEnabled = profile.mihomoDnsForward == "enable",
                proxyTcpEnabled = profile.proxyTcp,
                proxyUdpEnabled = profile.proxyUdp,
                dnsHijackTcpEnabled = profile.dnsHijackTcp,
                dnsHijackUdpEnabled = profile.dnsHijackUdp,
                dnsHijackMode = RootDnsHijackMode.fromSettingValue(profile.dnsHijackMode)
                    ?: RootDnsHijackMode.TProxy,
                cgroupMemcgEnabled = profile.cgroupMemcg,
                memcgLimit = profile.memcgLimit,
                tasksetCpuEnabled = profile.tasksetCpu,
                allowCpu = profile.allowCpu,
                cgroupBlkioEnabled = profile.cgroupBlkio,
                weight = profile.weight
            )
        )
    }

    suspend fun loadServiceSettings(): Result<ServiceSettings> = withContext(Dispatchers.IO) {
        val profile = BoxRuntimeRepository.loadProfile()
        Result(data = ServiceSettings(bootAutoStartEnabled = profile.bootAutoStart))
    }

    suspend fun loadCoreUpdateSettings(): Result<CoreUpdateSettings> = withContext(Dispatchers.IO) {
        Result(data = loadCoreUpdateSettingsSync())
    }

    fun loadCoreUpdateSettingsSync(): CoreUpdateSettings {
        val prefs = AppApplication.appContext
            .getSharedPreferences(CORE_UPDATE_PREFS_NAME, Context.MODE_PRIVATE)
        return CoreUpdateSettings(
            mihomoStableEnabled = prefs.getBoolean(KEY_MIHOMO_STABLE, true),
            singBoxStableEnabled = prefs.getBoolean(KEY_SING_BOX_STABLE, true)
        )
    }

    suspend fun updateCurrentCore(core: RootProxyCore): Result<Unit> = withContext(Dispatchers.IO) {
        val previous = RootProxyCore.fromSettings(BoxRuntimeRepository.loadProfile().coreName)
        if (previous == core) return@withContext Result(data = Unit)
        if ((previous?.localImport == true || core.localImport) && BoxServiceStatusReader.currentCorePid() != null) {
            return@withContext Result(error = appText(R.string.proxy_core_stop_first))
        }
        val prefs = AppApplication.appContext.getSharedPreferences(CORE_UPDATE_PREFS_NAME, Context.MODE_PRIVATE)
        val saved = prefs.getString(core.activeConfigKey, null)
            ?.takeIf { core.acceptsConfig(it) && configFile(core, it).isFile }.orEmpty()
        val result = BoxRuntimeRepository.updateProfile(expectedCore = previous) { profile ->
            // Keep each core’s own selection when switching away, including an explicit deselection.
            previous?.let { prefs.edit().putString(it.activeConfigKey, profile.configName).apply() }
            profile.copy(coreName = core.settingValue, configName = saved, mode = core.networkMode(profile.mode))
        }
        if (result.data == null) return@withContext Result(error = result.error)
        ClashApiClient.invalidateConfigCache()
        Result(data = Unit)
    }

    suspend fun updateRunMode(mode: RootProxyRunMode): Result<Unit> {
        return updateProfile { it.copy(mode = mode.settingValue) }
    }

    suspend fun updateIpv6Mode(mode: RootIpv6Mode): Result<Unit> {
        return updateProfile { it.copy(ipv6Mode = mode.settingValue) }
    }

    suspend fun updateAutoModifyConfig(enabled: Boolean): Result<Unit> {
        return updateProfile { it.copy(autoSyncConfig = enabled) }
    }

    suspend fun updateActiveConfigFile(
        core: RootProxyCore,
        fileName: String
    ): Result<Unit> {
        val trimmed = fileName.trim()
        if (trimmed.isNotEmpty()) {
            validateConfigFileName(core, trimmed)?.let { return Result(error = it) }
        }
        return updateProfile(expectedCore = core) { it.copy(configName = trimmed) }
    }

    suspend fun createConfigFile(
        core: RootProxyCore,
        fileName: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        validateConfigFileName(core, fileName)?.let { return@withContext Result(error = it) }
        val result = ModuleFilesRepository.createItem(
            currentRelativeDir = core.directoryName,
            name = fileName,
            isDirectory = false
        )
        if (result.data != null) Result(data = Unit) else Result(error = result.error)
    }

    suspend fun importConfigFile(
        core: RootProxyCore,
        fileName: String,
        content: ByteArray
    ): Result<Unit> = withContext(Dispatchers.IO) {
        validateConfigFileName(core, fileName)?.let { return@withContext Result(error = it) }
        val result = ModuleFilesRepository.importFile(
            currentRelativeDir = core.directoryName,
            fileName = fileName,
            content = content
        )
        if (result.data != null) Result(data = Unit) else Result(error = result.error)
    }

    suspend fun downloadConfigFile(
        core: RootProxyCore,
        url: String,
        fileName: String,
        userAgent: String = ModuleFilesRepository.DEFAULT_DOWNLOAD_USER_AGENT
    ): Result<Unit> = withContext(Dispatchers.IO) {
        validateConfigFileName(core, fileName)?.let { return@withContext Result(error = it) }

        try {
            val client = OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()

            val req = Request.Builder()
                .url(DownloadUrlAccelerator.accelerate(url))
                .header("User-Agent", userAgent.trim().ifBlank { ModuleFilesRepository.DEFAULT_DOWNLOAD_USER_AGENT })
                .get()
                .build()
            val body = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext Result(error = appText(R.string.proxy_config_download_http_failed, resp.code, resp.message))
                }
                resp.body.string()
            }

            val result = ModuleFilesRepository.importFile(
                currentRelativeDir = core.directoryName,
                fileName = fileName,
                content = body.toByteArray()
            )
            if (result.data != null) Result(data = Unit) else Result(error = result.error)
        } catch (e: Exception) {
            Result(error = e.message?.takeIf { it.isNotBlank() } ?: appText(R.string.proxy_config_download_failed))
        }
    }

    suspend fun updateTproxyPort(value: String): Result<Unit> {
        return updateProfile { it.copy(tproxyPort = value.trim()) }
    }

    suspend fun updateRedirPort(value: String): Result<Unit> {
        return updateProfile { it.copy(redirPort = value.trim()) }
    }

    suspend fun updateMihomoDnsPort(value: String): Result<Unit> {
        return updateProfile { it.copy(mihomoDnsPort = value.trim()) }
    }

    suspend fun updateTunDevice(value: String): Result<Unit> {
        return updateProfile { it.copy(tunDevice = value.trim()) }
    }

    suspend fun updateFakeIpRange(value: String): Result<Unit> {
        return updateProfile { it.copy(fakeIpRange = value.trim()) }
    }

    suspend fun updateFakeIp6Range(value: String): Result<Unit> {
        return updateProfile { it.copy(fakeIp6Range = value.trim()) }
    }

    suspend fun updateQuicEnabled(enabled: Boolean): Result<Unit> {
        return updateProfile { it.copy(quic = if (enabled) "enable" else "disable") }
    }

    suspend fun updatePerformanceModeEnabled(enabled: Boolean): Result<Unit> {
        return updateProfile { it.copy(performanceMode = enabled) }
    }

    suspend fun updateCleanVendorFirewallEnabled(enabled: Boolean): Result<Unit> {
        return updateProfile { it.copy(cleanVendorFirewall = enabled) }
    }

    suspend fun updateMihomoDnsForwardEnabled(enabled: Boolean): Result<Unit> {
        return updateProfile { it.copy(mihomoDnsForward = if (enabled) "enable" else "disable") }
    }

    suspend fun updateProxyTcpEnabled(enabled: Boolean): Result<Unit> {
        return updateProfile { it.copy(proxyTcp = enabled) }
    }

    suspend fun updateProxyUdpEnabled(enabled: Boolean): Result<Unit> {
        return updateProfile { it.copy(proxyUdp = enabled) }
    }

    suspend fun updateDnsHijackTcpEnabled(enabled: Boolean): Result<Unit> {
        return updateProfile { it.copy(dnsHijackTcp = enabled) }
    }

    suspend fun updateDnsHijackUdpEnabled(enabled: Boolean): Result<Unit> {
        return updateProfile { it.copy(dnsHijackUdp = enabled) }
    }

    suspend fun updateDnsHijackMode(mode: RootDnsHijackMode): Result<Unit> {
        return updateProfile { it.copy(dnsHijackMode = mode.settingValue) }
    }

    suspend fun updateCgroupMemcgEnabled(enabled: Boolean): Result<Unit> {
        return updateResourceProfile { it.copy(cgroupMemcg = enabled) }
    }

    suspend fun updateMemcgLimit(value: String): Result<Unit> {
        return updateResourceProfile { it.copy(memcgLimit = value.trim()) }
    }

    suspend fun updateTasksetCpuEnabled(enabled: Boolean): Result<Unit> {
        return updateResourceProfile { it.copy(tasksetCpu = enabled) }
    }

    suspend fun updateAllowCpu(value: String): Result<Unit> {
        return updateResourceProfile { it.copy(allowCpu = value.trim()) }
    }

    suspend fun updateCgroupBlkioEnabled(enabled: Boolean): Result<Unit> {
        return updateResourceProfile { it.copy(cgroupBlkio = enabled) }
    }

    suspend fun updateWeight(value: String): Result<Unit> {
        return updateResourceProfile { it.copy(weight = value.trim()) }
    }

    suspend fun updateBootAutoStartEnabled(enabled: Boolean): Result<Unit> {
        val result = BoxRuntimeRepository.setBootAutoStartEnabled(enabled)
        return if (result.data != null) Result(data = Unit) else Result(error = result.error)
    }

    suspend fun updateMihomoStableEnabled(enabled: Boolean): Result<Unit> {
        AppApplication.appContext
            .getSharedPreferences(CORE_UPDATE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MIHOMO_STABLE, enabled)
            .apply()
        return Result(data = Unit)
    }

    suspend fun updateSingBoxStableEnabled(enabled: Boolean): Result<Unit> {
        AppApplication.appContext
            .getSharedPreferences(CORE_UPDATE_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SING_BOX_STABLE, enabled)
            .apply()
        return Result(data = Unit)
    }

    private suspend fun updateProfile(
        expectedCore: RootProxyCore? = null,
        transform: (BoxRuntimeRepository.Profile) -> BoxRuntimeRepository.Profile
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val result = BoxRuntimeRepository.updateProfile(expectedCore, transform)
        if (result.data != null) Result(data = Unit) else Result(error = result.error)
    }

    private suspend fun updateResourceProfile(
        transform: (BoxRuntimeRepository.Profile) -> BoxRuntimeRepository.Profile
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val result = BoxRuntimeRepository.updateProfile(transform = transform)
        if (result.data == null) {
            return@withContext Result(error = result.error)
        }
        applyResourceLimitsIfRunning()
        Result(data = Unit)
    }

    private suspend fun applyResourceLimitsIfRunning() {
        val boxctl = BoxRuntimeRepository.prepareBoxctl()
        if (boxctl.data == null) {
            return
        }
        RootShellExecutor.execute(
            BoxRuntimeRepository.command("resource apply"),
            timeoutMs = 10_000L
        )
    }

    private suspend fun listConfigFiles(
        core: RootProxyCore,
        activeConfigName: String?
    ): Result<List<ProxyConfigFile>> = withContext(Dispatchers.IO) {
        val dir = configDir(core)
        dir.mkdirs()
        val files = dir.listFiles()
            .orEmpty()
            .asSequence()
            .filter { it.isFile }
            .map { it.name }
            .filter(core::acceptsConfig)
            .distinct()
            .sortedBy { it.lowercase(Locale.ROOT) }
            .map { fileName ->
                ProxyConfigFile(
                    name = fileName,
                    isActive = fileName == activeConfigName
                )
            }
            .toMutableList()

        if (!activeConfigName.isNullOrBlank() && files.none { it.name == activeConfigName }) {
            files.add(
                0,
                ProxyConfigFile(
                    name = activeConfigName,
                    isActive = true
                )
            )
        }

        Result(data = files)
    }

    private fun configDir(core: RootProxyCore): File {
        return BoxRuntimeRepository.paths().coreDir(core.settingValue)
    }

    private fun configFile(core: RootProxyCore, fileName: String): File {
        return File(configDir(core), fileName.trim())
    }

    private fun validateConfigFileName(core: RootProxyCore, fileName: String): String? {
        val trimmed = fileName.trim()
        if (trimmed.isEmpty()) return appText(R.string.common_invalid_name)
        if (!core.acceptsConfig(trimmed)) return appText(R.string.common_unsupported_config_file_type)
        return null
    }
}
