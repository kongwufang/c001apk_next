package com.example.c001apk.util

import android.app.Application
import com.example.c001apk.MyApplication
import com.example.c001apk.util.heartbeat.*
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class HeartbeatSzlmIdCommandTest {
    @Before fun reset() {
        MyApplication.context = RuntimeEnvironment.getApplication()
        MyApplication.context.getSharedPreferences("settings", 0).edit().clear().commit()
    }
    @Test fun savesSharedIdentifierAndDeviceFieldOnceWithoutChangingAccountOrAutoRefresh() {
        PrefManager.autoRefreshSzlmId = true
        val generation = PrefManager.messageAccountGeneration
        val old = "DU" + "a".repeat(34)
        assertTrue(PrefManager.saveSzlmId(old, generation))
        val oldTime = PrefManager.szlmIdLastObtainedAt
        val next = "DU" + "b".repeat(34)
        val command = HeartbeatCommand("replace-1", HeartbeatCommandType.SET_SZLMID, szlmid = next)
        assertTrue(HeartbeatSzlmIdCommand.apply(command))
        assertEquals(next, PrefManager.SZLMID)
        assertEquals(next, DeviceCode.decode(PrefManager.xAppDevice).substringBefore(';'))
        assertTrue(PrefManager.szlmIdConfigured)
        assertTrue(PrefManager.szlmIdLastObtainedAt > oldTime)
        assertEquals(generation, PrefManager.messageAccountGeneration)
        assertTrue(PrefManager.autoRefreshSzlmId)
        assertFalse(command.toString().contains(next))
        val timestamp = PrefManager.szlmIdLastObtainedAt
        assertTrue(HeartbeatSzlmIdCommand.apply(command.copy(szlmid = old)))
        assertEquals(next, PrefManager.SZLMID)
        assertEquals(timestamp, PrefManager.szlmIdLastObtainedAt)
    }
    @Test fun strictProtocolRejectsInvalidIdentifiersWithoutLeakingThem() {
        val good = "DU" + "c".repeat(34)
        val json = """{"code":0,"requestid":"next","commands":[{"id":"set-1","type":"set_szlmid","szlmid":"$good"}]}"""
        assertEquals(good, HeartbeatProtocol.parseHeartbeat(json).commands.single().szlmid)
        for (bad in listOf("", "a b", "a;b", "a\nb", "汉字", "a".repeat(4097))) {
            assertFalse(HeartbeatCommand.isValidSzlmId(bad))
        }
        assertTrue(HeartbeatCommand.isValidSzlmId("x".repeat(4096)))
        assertThrows(HeartbeatProtocolException::class.java) {
            HeartbeatProtocol.parseHeartbeat(json.replace("\"szlmid\":\"$good\"", "\"szlmid\":null"))
        }
    }
}
