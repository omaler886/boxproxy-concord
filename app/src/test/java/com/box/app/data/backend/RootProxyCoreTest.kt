package com.box.app.data.backend

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RootProxyCoreTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun oneConcordEntryTwoEditions() {
        assertEquals(1, RootProxyCore.menuEntries.count { it.isConcord })
        assertEquals(RootProxyCore.Concord, RootProxyCore.ConcordSmart.menuEntry)
        assertEquals(listOf("concord", "concord-smart"), RootProxyCore.concordEditions.map { it.settingValue })
        assertEquals(setOf("meow", "concord", "concord-smart"), RootProxyCore.entries.filter { it.localImport }.map { it.settingValue }.toSet())
    }

    @Test fun uniqueDirectoriesAndPerCoreConfig() {
        val cores = RootProxyCore.entries
        val home = temp.root
        val bin = File(home, "bin")
        assertEquals(cores.size, cores.map { it.activeConfigKey }.distinct().size)
        for (core in cores) {
            assertEquals(File(bin, core.settingValue), core.binary(bin))
            assertEquals(File(home, core.settingValue), core.directory(home))
            assertEquals(core, RootProxyCore.requireKnown(core.settingValue))
            assertEquals(if (core.localImport) "run/state/${core.settingValue}/startup-config" else "run/state/startup-config", core.startupRelativePath)
        }
        val yaml = cores.filter { it.acceptsConfig("config.yaml") }
        repeat(2) {
            for (core in yaml) {
                core.directory(home).mkdirs()
                core.configFile(home, "config.yaml").writeText(core.settingValue)
            }
            for (core in yaml) assertEquals(core.settingValue, core.configFile(home, "config.yaml").readText())
        }
    }

    @Test fun legacyAndSmartNamesStayDistinct() {
        assertEquals(RootProxyCore.SingBox, RootProxyCore.requireKnown("singbox"))
        assertEquals(RootProxyCore.SingBox, RootProxyCore.requireKnown("sing-box_ref1nd"))
        assertEquals(RootProxyCore.Mihomo, RootProxyCore.requireKnown("mihomo_smart"))
        for (name in listOf(" Concord-Smart ", "concord_smart", "concordsmart")) {
            assertEquals(RootProxyCore.ConcordSmart, RootProxyCore.requireKnown(name))
        }
    }

    @Test fun unknownNamesNeverTargetMihomo() {
        for (name in listOf(null, "", " ", "unknown", "../mihomo", "smart", "concord/../mihomo")) {
            assertNull(RootProxyCore.fromSettings(name))
            assertThrows(IllegalArgumentException::class.java) { RootProxyCore.requireKnown(name) }
        }
    }

    @Test fun rejectPathsAndWrongConfigTypes() {
        for (core in RootProxyCore.entries.filter { it.localImport }) {
            assertTrue(core.acceptsConfig("demo.YML"))
            for (name in listOf("", "..", " ../config.yaml", "../config.yml", "..\\config.yml", "bad\u0000.yaml", "config.json", "config.yaml.exe")) {
                assertThrows(IllegalArgumentException::class.java) { core.configFile(temp.root, name) }
            }
        }
        assertTrue(RootProxyCore.SingBox.acceptsConfig("config.json"))
        assertFalse(RootProxyCore.SingBox.acceptsConfig("config.yaml"))
    }

    @Test fun genericFileImportsCannotReplaceLocalBinaries() {
        for (core in RootProxyCore.entries) {
            val file = core.binary(File(temp.root, "bin"))
            assertEquals(core.localImport, RootProxyCore.reservedBinary(temp.root, file))
            assertFalse(RootProxyCore.reservedBinary(temp.root, File(temp.root, core.settingValue)))
        }
        assertTrue(RootProxyCore.reservedBinary(temp.root, File(temp.root, "bin/.import-123.tmp")))
    }

    @Test fun bothConcordEditionsPreserveAllFiveModes() {
        for (core in RootProxyCore.entries) {
            for (mode in listOf("tun", "tproxy", "redirect", "mixed", "enhance")) {
                assertEquals(mode, core.networkMode(mode))
            }
            if (core.isConcord) assertEquals("tun", core.networkMode("ebpf"))
        }
    }

    @Test fun launcherOnlyExitsForConfirmedUnattendedTun() {
        for (mode in listOf("tun", "redirect", "mixed", "tproxy", "enhance", "")) {
            for (wifi in listOf(false, true)) {
                val eligible = LauncherPolicy.noMonitor(mode, wifi)
                assertEquals(mode == "tun" && !wifi, eligible)
                assertFalse(LauncherPolicy.closeUi(eligible, false, false))
                assertFalse(LauncherPolicy.closeUi(eligible, true, true))
                assertEquals(eligible, LauncherPolicy.closeUi(eligible, true, false))
            }
        }
        assertFalse(LauncherPolicy.closeUi(false, true, false))
    }

    @Test fun externalReleaseIsEditionSpecificAndVerified() {
        val normal = ConcordDownload(RootProxyCore.Concord)
        val smart = ConcordDownload(RootProxyCore.ConcordSmart)
        assertTrue(normal.base.endsWith("/android-latest"))
        assertTrue(smart.base.endsWith("/smart-latest"))
        assertEquals("concord-android-arm64", normal.name)
        assertEquals("concord-smart-android-arm64", smart.name)
        val stage = temp.newFile()
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(sample()).joinToString("") { "%02x".format(it) }
        val sums = "$hash  ${normal.name}\n$hash  ${normal.name}.zip\n"
        assertTrue(normal.stage(sample().inputStream(), stage, sums))
        assertFalse(smart.stage(sample().inputStream(), stage, sums))
        assertFalse(normal.stage(sample().inputStream(), stage, sums + sums))
        assertFalse(normal.stage(sample().inputStream(), stage, ""))
        assertFalse(normal.stage(sample().apply { this[121] = 1 }.inputStream(), stage, sums))
    }

    // Synthetic bytes for format validation only. Nothing is executed.
    private fun sample(): ByteArray = ByteBuffer.allocate(128).order(ByteOrder.LITTLE_ENDIAN).apply {
        putInt(0, 0x464c457f); put(4, 2); put(5, 1); put(6, 1)
        putShort(16, 3); putShort(18, 183); putInt(20, 1); putLong(24, 120)
        putLong(32, 64); putShort(52, 64); putShort(54, 56); putShort(56, 1)
        putInt(64, 1); putInt(68, 5); putLong(96, 128); putLong(104, 128)
    }.array()

    @Test fun rejectInvalidElfAndOversizeBeforeInstall() {
        val file = temp.newFile()
        assertTrue(CoreBinary.stage(sample().inputStream(), file, 128))
        assertFalse(CoreBinary.stage(sample().inputStream(), file, 127))
        for (bytes in listOf(byteArrayOf(), sample().copyOf(127), sample().apply { this[18] = 62 },
            sample().apply { this[4] = 1 }, sample().apply { this[68] = 4 }, sample().apply { this[0] = 0 })) {
            assertFalse(CoreBinary.stage(bytes.inputStream(), file))
        }
    }
}
