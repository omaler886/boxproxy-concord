package com.box.app.ui.screen.settings
import android.content.Context
import android.net.Uri
import com.box.app.data.backend.RootProxyCore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.box.app.R
import com.box.app.data.backend.BoxRuntimeRepository
import com.box.app.data.backend.CoreUpdateRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.widget.Toast

import java.io.File
import java.util.Locale

data class ProxyConfigEntry(
    val name: String
)

internal fun loadProxyConfigEntries(directory: File): List<ProxyConfigEntry> {
    return directory.listFiles()
        ?.filter(File::isFile)
        ?.sortedWith(
            compareBy<File> { it.name.lowercase(Locale.getDefault()) }
        )
        ?.map { file ->
            ProxyConfigEntry(
                name = file.name
            )
        }
        .orEmpty()
}

internal fun RootProxyCore.configMimeTypes(): Array<String> =
    if (".json" in allowedSuffixes) arrayOf("application/json", "text/json") else arrayOf("*/*")

internal fun RootProxyCore.defaultConfigFileNameHint(): String =
    if (".json" in allowedSuffixes) "config.json" else "config.yaml"

internal val RootProxyCore.labelResource: Int get() = when (this) {
    RootProxyCore.Mihomo -> R.string.proxy_core_mihomo
    RootProxyCore.SingBox -> R.string.proxy_core_sing_box
    RootProxyCore.Xray -> R.string.proxy_core_xray
    RootProxyCore.V2fly -> R.string.proxy_core_v2fly
    RootProxyCore.Hysteria -> R.string.proxy_core_hysteria
    RootProxyCore.Meow -> R.string.proxy_core_meow
    RootProxyCore.Concord -> R.string.proxy_core_concord
    RootProxyCore.ConcordSmart -> R.string.proxy_core_concord_smart
}

@Composable
internal fun RootProxyCore.label(): String = stringResource(labelResource)

internal data class CoreImportAction(val title: String, val details: String, val request: () -> Unit)

@Composable
internal fun rememberCoreImport(core: RootProxyCore): CoreImportAction {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val installed by produceState(false, core, revision) {
        value = withContext(Dispatchers.IO) {
            val binary = BoxRuntimeRepository.paths().coreFile(core.settingValue)
            core.localImport && binary.isFile && binary.length() > 0
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val slot = RootProxyCore.fromSettings(pending)
        pending = null
        if (uri != null && slot != null && slot.localImport && !busy) {
            busy = true
            scope.launch {
                try {
                    val result = CoreUpdateRepository.importLocalCore(slot, uri)
                    Toast.makeText(context, result.output, Toast.LENGTH_LONG).show()
                    revision++
                } finally {
                    busy = false
                }
            }
        }
    }
    val status = stringResource(when {
        busy -> R.string.concord_working
        installed -> R.string.tools_update_core_status_installed
        else -> R.string.tools_update_core_status_not_installed
    })
    val title = stringResource(if (core.isConcord) R.string.concord_external else R.string.proxy_core_import, core.label())
    val details = stringResource(R.string.proxy_core_import_details, status, core.settingValue)
    return CoreImportAction(title, details) {
        if (core.localImport && !busy && pending == null) {
            android.app.AlertDialog.Builder(context)
                .setTitle(title)
                .setMessage(context.getString(if (core.isConcord) R.string.concord_confirm else R.string.proxy_core_import_confirm, core.settingValue))
                .apply {
                    if (core.isConcord) setNeutralButton(R.string.concord_download) { _, _ ->
                        if (!busy && pending == null) {
                            busy = true
                            scope.launch {
                                try {
                                    val result = CoreUpdateRepository.downloadConcord(core)
                                    Toast.makeText(context, result.output, Toast.LENGTH_LONG).show()
                                    revision++
                                } finally {
                                    busy = false
                                }
                            }
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(if (core.isConcord) R.string.concord_local else android.R.string.ok) { _, _ ->
                    pending = core.settingValue
                    launcher.launch(arrayOf("*/*"))
                }.show()
        }
    }
}

internal fun proxyConfigFileNameFromUri(context: Context, uri: Uri): String {
    val displayName = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            val index = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
            if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
        }
    }.getOrNull()
    return displayName
        ?.substringAfterLast('/')
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment
            ?.substringAfterLast('/')
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        ?: "config.yaml"
}
