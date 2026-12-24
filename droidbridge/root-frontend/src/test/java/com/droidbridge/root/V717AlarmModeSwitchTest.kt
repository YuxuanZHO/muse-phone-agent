package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v7.1.7 S10 模式切换回滚纯逻辑钉：同模式无动作、全成功、中间失败回滚、首个失败。 */
class V717AlarmModeSwitchTest {

    @Test
    fun sameMode_noAction() {
        val calls = mutableListOf<String>()
        val result = switchAlarmMode(
            oldMode = AlarmMode.CALL,
            newMode = AlarmMode.CALL,
            alarmIds = listOf("a", "b"),
            cancelOld = { calls.add("cancel:$it"); true },
            registerNew = { calls.add("register:$it"); true },
            rollbackOld = { calls.add("rollback:$it"); true },
        )

        assertTrue(result.success)
        assertEquals(AlarmMode.CALL, result.activeMode)
        assertFalse(result.rolledBack)
        assertEquals(emptyList<String>(), result.failedAlarmIds)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun allSuccess_switchesToNewMode() {
        val calls = mutableListOf<String>()
        val result = switchAlarmMode(
            oldMode = AlarmMode.SYSTEM_CLOCK,
            newMode = AlarmMode.CALL,
            alarmIds = listOf("a", "b"),
            cancelOld = { calls.add("cancel:$it"); true },
            registerNew = { calls.add("register:$it"); true },
            rollbackOld = { calls.add("rollback:$it"); true },
        )

        assertTrue(result.success)
        assertEquals(AlarmMode.CALL, result.activeMode)
        assertFalse(result.rolledBack)
        assertEquals(emptyList<String>(), result.failedAlarmIds)
        assertEquals(
            listOf("cancel:a", "register:a", "cancel:b", "register:b"),
            calls,
        )
    }

    @Test
    fun middleFailure_rollsBackAlreadySwitched() {
        val calls = mutableListOf<String>()
        val result = switchAlarmMode(
            oldMode = AlarmMode.SYSTEM_CLOCK,
            newMode = AlarmMode.CALL,
            alarmIds = listOf("a", "b", "c"),
            cancelOld = { calls.add("cancel:$it"); true },
            registerNew = {
                calls.add("register:$it")
                it != "b"
            },
            rollbackOld = { calls.add("rollback:$it"); true },
        )

        assertFalse(result.success)
        assertEquals(AlarmMode.SYSTEM_CLOCK, result.activeMode)
        assertTrue(result.rolledBack)
        assertEquals(listOf("b"), result.failedAlarmIds)
        assertEquals(
            listOf(
                "cancel:a",
                "register:a",
                "cancel:b",
                "register:b",
                "rollback:b",
                "rollback:a",
            ),
            calls,
        )
    }

    @Test
    fun firstFailure_rollsBackCurrent() {
        val calls = mutableListOf<String>()
        val result = switchAlarmMode(
            oldMode = AlarmMode.CALL,
            newMode = AlarmMode.SYSTEM_CLOCK,
            alarmIds = listOf("x", "y"),
            cancelOld = { calls.add("cancel:$it"); true },
            registerNew = {
                calls.add("register:$it")
                false
            },
            rollbackOld = { calls.add("rollback:$it"); true },
        )

        assertFalse(result.success)
        assertEquals(AlarmMode.CALL, result.activeMode)
        assertTrue(result.rolledBack)
        assertEquals(listOf("x"), result.failedAlarmIds)
        assertEquals(listOf("cancel:x", "register:x", "rollback:x"), calls)
    }
}
