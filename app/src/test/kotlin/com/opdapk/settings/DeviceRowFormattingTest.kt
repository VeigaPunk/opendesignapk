package com.opdapk.settings

import com.opdapk.core.model.BudgetStatus
import com.opdapk.core.model.Device
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The formatting decisions the settings surface makes. These run on the plain JVM and exercise the
 * same functions the Compose rows call, so a regression in "which row is this phone" or in the paid
 * allowance copy fails the build.
 */
class DeviceRowFormattingTest {

    @Test
    fun `the gateway current flag marks this phone`() {
        val device = Device(id = "other-id", name = "Pixel", current = true)

        assertTrue(isCurrentDevice(device, pairedDeviceId = "stored-id"))
        assertTrue(isCurrentDevice(device, pairedDeviceId = null))
    }

    @Test
    fun `a stored pairing id marks this phone when the gateway omits the flag`() {
        val device = Device(id = "stored-id", name = "Pixel", current = null)

        assertTrue(isCurrentDevice(device, pairedDeviceId = "stored-id"))
    }

    @Test
    fun `the stored id still wins when an old gateway sends current false`() {
        val device = Device(id = "stored-id", name = "Pixel", current = false)

        assertTrue(isCurrentDevice(device, pairedDeviceId = "stored-id"))
    }

    @Test
    fun `a different device is not this phone`() {
        val device = Device(id = "laptop-id", name = "Laptop", current = false)

        assertFalse(isCurrentDevice(device, pairedDeviceId = "stored-id"))
        assertFalse(isCurrentDevice(device, pairedDeviceId = null))
        assertFalse(isCurrentDevice(device, pairedDeviceId = "  "))
    }

    @Test
    fun `device names fall back when the gateway stored nothing`() {
        assertEquals("Studio tablet", deviceDisplayName(Device(name = "  Studio tablet ")))
        assertEquals("Unnamed device", deviceDisplayName(Device(name = "")))
        assertEquals("Unnamed device", deviceDisplayName(Device(name = "   ")))
    }

    @Test
    fun `daily allowance with a cap says what is left`() {
        assertEquals("28 of 40 left today", formatDailyAllowance(BudgetStatus(paidPerDay = 40, usedToday = 12)))
        assertEquals("20 of 20 left today", formatDailyAllowance(BudgetStatus(paidPerDay = 20, usedToday = 0)))
    }

    @Test
    fun `daily allowance never goes below zero or above the cap`() {
        assertEquals("0 of 20 left today", formatDailyAllowance(BudgetStatus(paidPerDay = 20, usedToday = 25)))
        assertEquals("20 of 20 left today", formatDailyAllowance(BudgetStatus(paidPerDay = 20, usedToday = -3)))
    }

    @Test
    fun `daily allowance without a cap`() {
        assertEquals("12 used today", formatDailyAllowance(BudgetStatus(paidPerDay = null, usedToday = 12)))
    }

    @Test
    fun `a zero cap stays visible`() {
        assertEquals("0 of 0 left today", formatDailyAllowance(BudgetStatus(paidPerDay = 0, usedToday = 0)))
    }

    @Test
    fun `paired device subtitle follows the known count`() {
        assertEquals("Manage who can reach this gateway", pairedDevicesSubtitle(null))
        assertEquals("No paired devices", pairedDevicesSubtitle(0))
        assertEquals("1 device can reach this gateway", pairedDevicesSubtitle(1))
        assertEquals("3 devices can reach this gateway", pairedDevicesSubtitle(3))
    }
}
