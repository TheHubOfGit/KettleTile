package com.kettletile.wear.kettle

data class KettleStatus(
    val stage: Int,
    val mode: Int,
    val setpointF: Int,
    val temperatureF: Int,
    val myBrewF: Int,
    val onBase: Boolean,
    val babyMode: Boolean,
    val configuredHoldSeconds: Int = 0,
    val remainingHoldSeconds: Int = 0,
) {
    val heating: Boolean get() = stage != 0
    val holding: Boolean get() = stage in 2..3 && configuredHoldSeconds > 0
}

data class KettleFrame(val type: Int, val sequence: Int, val payload: ByteArray)

object KettleProtocol {
    val POLL = byteArrayOf(0x01, 0x40, 0x40, 0x00)
    val STOP = byteArrayOf(0x01, 0xF4.toByte(), 0xA3.toByte(), 0x00)

    fun hello(key: ByteArray): ByteArray {
        require(key.size == 16) { "The registration key must be 16 bytes." }
        return byteArrayOf(0x01, 0x81.toByte(), 0xD1.toByte(), 0x00) +
            key.joinToString("") { "%02x".format(it) }.encodeToByteArray()
    }

    fun setTemperature(targetF: Int): ByteArray {
        require(targetF in 104..212)
        return byteArrayOf(0x01, 0xF3.toByte(), 0xA3.toByte(), 0x00, targetF.toByte())
    }

    fun start(targetF: Int, holdSeconds: Int): ByteArray {
        require(targetF in 104..212)
        require(holdSeconds in 0..3600)
        return byteArrayOf(
            0x01, 0xF0.toByte(), 0xA3.toByte(), 0x00,
            0x05, targetF.toByte(),
            if (holdSeconds > 0) 0x01 else 0x00,
            (holdSeconds shr 8).toByte(), holdSeconds.toByte(),
        )
    }

    fun packet(sequence: Int, payload: ByteArray): ByteArray {
        val packet = byteArrayOf(
            0xA5.toByte(), 0x22, sequence.toByte(),
            (payload.size and 0xff).toByte(), (payload.size shr 8).toByte(), 0x01,
        ) + payload
        var checksum = 0
        packet.forEachIndexed { index, byte ->
            checksum = (checksum - if (index == 5) 1 else byte.toUByte().toInt()) and 0xff
        }
        packet[5] = checksum.toByte()
        return packet
    }

    fun chunks(packet: ByteArray): List<ByteArray> =
        packet.asList().chunked(20).map { it.toByteArray() }

    fun parseFrame(packet: ByteArray): KettleFrame? {
        if (packet.size < 6 || packet[0].toUByte().toInt() != 0xA5) return null
        val length = packet[3].toUByte().toInt() or (packet[4].toUByte().toInt() shl 8)
        if (packet.size != length + 6) return null
        val checksum = packet.fold(0) { total, byte -> (total + byte.toUByte().toInt()) and 0xff }
        if (checksum != 0xff) return null
        return KettleFrame(
            packet[1].toUByte().toInt(),
            packet[2].toUByte().toInt(),
            packet.copyOfRange(6, packet.size),
        )
    }

    fun parseStatus(frame: KettleFrame): KettleStatus? {
        val payload = frame.payload
        if (frame.type != 0x12 || payload.size < 29 || payload[1].toUByte().toInt() != 0x40) return null
        return KettleStatus(
            stage = payload[4].toUByte().toInt(),
            mode = payload[5].toUByte().toInt(),
            setpointF = payload[6].toUByte().toInt(),
            temperatureF = payload[7].toUByte().toInt(),
            myBrewF = payload[8].toUByte().toInt(),
            onBase = payload[14].toInt() == 0,
            babyMode = payload[26].toInt() == 1,
            configuredHoldSeconds = payload[10].toUByte().toInt() or
                (payload[11].toUByte().toInt() shl 8),
            remainingHoldSeconds = payload[12].toUByte().toInt() or
                (payload[13].toUByte().toInt() shl 8),
        )
    }

    fun isSuccessfulAck(frame: KettleFrame, sequence: Int, command: ByteArray): Boolean {
        if (frame.type != 0x12 || frame.sequence != sequence || frame.payload.size < 4) return false
        if (!frame.payload.copyOfRange(0, 4).contentEquals(command.copyOfRange(0, 4))) return false
        return frame.payload.size == 4 || frame.payload[4].toInt() == 0
    }
}

class FrameAccumulator {
    private var buffer = ByteArray(0)

    @Synchronized
    fun append(chunk: ByteArray): List<ByteArray> {
        buffer += chunk
        val frames = mutableListOf<ByteArray>()
        while (buffer.size >= 6) {
            val start = buffer.indexOf(0xA5.toByte())
            if (start < 0) {
                buffer = ByteArray(0)
                break
            }
            if (start > 0) buffer = buffer.copyOfRange(start, buffer.size)
            if (buffer.size < 6) break
            val size = 6 + buffer[3].toUByte().toInt() + (buffer[4].toUByte().toInt() shl 8)
            if (buffer.size < size) break
            frames += buffer.copyOfRange(0, size)
            buffer = buffer.copyOfRange(size, buffer.size)
        }
        return frames
    }
}
