package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V717NotificationStatusTest {

    @Test
    fun permissionOnAndChannelAvailable_returnsOk() {
        assertEquals(NotificationStatus.OK, notificationStatus(true, 4))
        assertEquals(NotificationStatus.OK, notificationStatus(true, 1))
        assertTrue(notificationStatusHint(NotificationStatus.OK).isNotBlank())
    }

    @Test
    fun permissionOff_returnsPermissionOff() {
        assertEquals(NotificationStatus.PERMISSION_OFF, notificationStatus(false, 4))
        assertTrue(notificationStatusHint(NotificationStatus.PERMISSION_OFF).isNotBlank())
    }

    @Test
    fun channelImportanceNone_returnsChannelOff() {
        assertEquals(NotificationStatus.CHANNEL_OFF, notificationStatus(true, 0))
        assertTrue(notificationStatusHint(NotificationStatus.CHANNEL_OFF).isNotBlank())
    }

    @Test
    fun channelMissing_returnsChannelOff() {
        assertEquals(NotificationStatus.CHANNEL_OFF, notificationStatus(true, null))
    }

    @Test
    fun permissionOffTakesPriorityOverChannelOff() {
        assertEquals(NotificationStatus.PERMISSION_OFF, notificationStatus(false, 0))
        assertEquals(NotificationStatus.PERMISSION_OFF, notificationStatus(false, null))
        assertFalse(
            notificationStatusHint(NotificationStatus.PERMISSION_OFF)
                .contentEquals(notificationStatusHint(NotificationStatus.CHANNEL_OFF)),
        )
    }
}
