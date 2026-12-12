package com.ffcapture.studio

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcapFileWriter(val file: File) {
    private val out: BufferedOutputStream
    private val lock = Any()

    init {
        file.parentFile?.mkdirs()
        out = BufferedOutputStream(FileOutputStream(file))
        val hdr = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putInt(0xA1B2C3D4.toInt())
        hdr.putShort(2)
        hdr.putShort(4)
        hdr.putInt(0)
        hdr.putInt(0)
        hdr.putInt(65535)
        hdr.putInt(101)
        out.write(hdr.array())
        out.flush()
    }

    fun writeIpPacket(ipPacket: ByteArray, length: Int = ipPacket.size) {
        val nowMs = System.currentTimeMillis()
        val rec = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        rec.putInt((nowMs / 1000L).toInt())
        rec.putInt(((nowMs % 1000L) * 1000L).toInt())
        rec.putInt(length)
        rec.putInt(length)
        synchronized(lock) {
            try {
                out.write(rec.array())
                out.write(ipPacket, 0, length)
            } catch (_: Exception) {}
        }
    }

    fun flushAndClose() {
        synchronized(lock) {
            try { out.flush(); out.close() } catch (_: Exception) {}
        }
    }
}
