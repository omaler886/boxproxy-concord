package com.box.app.data.backend

internal object LauncherPolicy {
    // Keep in lockstep with boxctl/src/monitor/watcher.rs:monitor_required.
    fun noMonitor(mode: String, wifiControl: Boolean) = mode == "tun" && !wifiControl

    fun closeUi(eligible: Boolean, enabled: Boolean, notifications: Boolean) =
        eligible && enabled && !notifications
}
