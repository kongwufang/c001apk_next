package com.example.c001apk.util

import android.content.Context
import com.example.c001apk.MyApplication
import com.example.c001apk.util.heartbeat.HeartbeatCommand
import com.example.c001apk.util.heartbeat.HeartbeatCommandType

/** One local atomic commit; never log or stringify the replacement identifier. */
internal object HeartbeatSzlmIdCommand {
    fun apply(command: HeartbeatCommand): Boolean = synchronized(PrefManager) {
        require(command.type == HeartbeatCommandType.SET_SZLMID)
        val value = command.szlmid
        require(HeartbeatCommand.isValidSzlmId(value))
        val prefs = MyApplication.context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val delivered = prefs.getStringSet("heartbeatSzlmCommands", emptySet()).orEmpty()
        if (command.id in delivered) return@synchronized true
        SzlmIdAutoRefresh.cancelPending()
        val ids = delivered.toList().takeLast(255).toMutableSet().apply { add(command.id) }
        // Update the acquisition timestamp even if the value is unchanged: a refresh already
        // in flight compares both old ID and timestamp and cannot overwrite this assignment.
        val timestamp = maxOf(System.currentTimeMillis(), PrefManager.szlmIdLastObtainedAt + 1)
        prefs.edit().putString("SZLMID", value)
            .putString("xAppDevice", TokenDeviceUtils.deviceCodeWithSzlmId(value!!))
            .putLong("szlmIdLastObtainedAt", timestamp)
            .putBoolean("szlmIdConfigured", true).putBoolean("szlmIdNoticed", true)
            .putStringSet("heartbeatSzlmCommands", ids).commit()
    }
}
