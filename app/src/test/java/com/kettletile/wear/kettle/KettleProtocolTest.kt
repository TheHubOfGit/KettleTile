package com.kettletile.wear.kettle

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KettleProtocolTest {

    @Test
    fun packetRoundTripAndChecksum() {
        val payload = KettleProtocol.setTemperature(201)
        val packet = KettleProtocol.packet(sequence = 7, payload = payload)
        val frame = KettleProtocol.parseFrame(packet)
        assertNotNull(frame)
        assertEquals(0x22, frame!!.type)
        assertEquals(7, frame.sequence)
        assertArrayEquals(payload, frame.payload)

        // Corrupting a byte invalidates the checksum.
        val corrupted = packet.copyOf()
        corrupted[corrupted.lastIndex] = (corrupted.last().toInt() xor 0x01).toByte()
        assertNull(KettleProtocol.parseFrame(corrupted))
    }

    @Test
    fun frameAccumulatorReassemblesChunksWithPrefixNoise() {
        val hello = KettleProtocol.hello(ByteArray(16) { it.toByte() })
        val packet = KettleProtocol.packet(sequence = 3, payload = hello)
        val noisy = byteArrayOf(0x00, 0x11, 0x22) + packet
        val acc = FrameAccumulator()
        val collected = mutableListOf<ByteArray>()
        for (chunk in KettleProtocol.chunks(noisy)) {
            collected += acc.append(chunk)
        }
        assertEquals(1, collected.size)
        val parsed = KettleProtocol.parseFrame(collected.single())
        assertNotNull(parsed)
        assertEquals(3, parsed!!.sequence)
        assertArrayEquals(hello, parsed.payload)
    }

    @Test
    fun parseStatusExtractsKettleFields() {
        val payload = ByteArray(29)
        payload[1] = 0x40
        payload[4] = 2 // stage: holding
        payload[5] = 5 // mode
        payload[6] = 201.toByte() // setpointF
        payload[7] = 200.toByte() // temperatureF
        payload[8] = 195.toByte() // myBrewF
        payload[10] = (3600 and 0xff).toByte()
        payload[11] = (3600 shr 8).toByte()
        payload[12] = (1800 and 0xff).toByte()
        payload[13] = (1800 shr 8).toByte()
        payload[14] = 0 // onBase = true
        payload[26] = 0 // babyMode = false

        val status = KettleProtocol.parseStatus(KettleFrame(type = 0x12, sequence = 1, payload = payload))
        assertNotNull(status)
        assertEquals(201, status!!.setpointF)
        assertEquals(200, status.temperatureF)
        assertTrue(status.onBase)
        assertTrue(status.heating)
        assertTrue(status.holding)
        assertEquals(3600, status.configuredHoldSeconds)
        assertEquals(1800, status.remainingHoldSeconds)
    }

    @Test
    fun cyclePlannerAndKeyHexValidation() {
        val planner = CyclePlanner()
        val offBase = KettleStatus(0, 0, 200, 72, 200, onBase = false, babyMode = false)
        assertEquals(CycleAction.REJECT_OFF_BASE, planner.decide(offBase, desiredTarget = 200, activeTarget = null))

        val idle = offBase.copy(onBase = true)
        assertEquals(CycleAction.START, planner.decide(idle, desiredTarget = 200, activeTarget = null))
        assertEquals(CyclePlanner.MIN_POLL_INTERVAL_MS, CyclePlanner.pollIntervalMs(3))

        val decoded = KettleKeyStore.decodeHex("0123456789abcdef0123456789ABCDEF")
        assertEquals(16, decoded.size)
        assertFalse(KettleRetryPolicy.shouldRetry(KettleRetryPolicy.MAX_ATTEMPTS, recoverable = true))
        assertFalse(KettleRetryPolicy.shouldRetry(1, recoverable = false))
    }
}
