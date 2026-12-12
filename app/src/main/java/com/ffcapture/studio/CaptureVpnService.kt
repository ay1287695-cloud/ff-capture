package com.ffcapture.studio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class CaptureVpnService : VpnService() {
    companion object {
        const val ACTION_START = "START_VPN"
        const val ACTION_STOP = "STOP_VPN"
        const val EXTRA_TARGET_PKG = "target_pkg"
    }

    private var vpnInterface: ParcelFileDescriptor? = null
    private var tunOut: FileOutputStream? = null
    private val tunWriteLock = Any()
    private var pcapWriter: PcapFileWriter? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ipIdGen = AtomicInteger(1)

    private val tcpConns = ConcurrentHashMap<String, TcpSession>()
    private val udpSockets = ConcurrentHashMap<String, UdpSession>()

    private data class TcpSession(
        val key: String,
        val srcIp: ByteArray,
        val srcPort: Int,
        val dstIp: ByteArray,
        val dstPort: Int,
        val socket: Socket,
        val outChannel: Channel<ByteArray> = Channel(Channel.UNLIMITED),
        @Volatile var clientNextSeq: Long,
        @Volatile var serverSeq: Long,
        @Volatile var firstTxSeen: Boolean = false,
        @Volatile var closed: Boolean = false
    )

    private data class UdpSession(
        val srcIp: ByteArray,
        val srcPort: Int,
        val dstIp: ByteArray,
        val dstPort: Int,
        val socket: DatagramSocket
    )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            return START_NOT_STICKY
        }
        val targetPkg = intent?.getStringExtra(EXTRA_TARGET_PKG) ?: "com.dts.freefireth"
        startCapture(targetPkg)
        return START_STICKY
    }

    private fun startCapture(targetPkg: String) {
        if (CaptureRepository.vpnRunning.value) return
        CaptureRepository.clear()
        startAsForeground()

        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(getExternalFilesDir(null), "captures/FF_$ts.pcap")
        pcapWriter = PcapFileWriter(outFile)
        CaptureRepository.setSavedPath(outFile.absolutePath)

        val builder = Builder()
            .setSession("FF Capture VIP · Ayan Bro")
            .addAddress("10.1.10.1", 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer("8.8.8.8")
            .setMtu(1500)

        try {
            builder.addAllowedApplication(targetPkg)
        } catch (_: Exception) {
            try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
        }

        val pfd = builder.establish() ?: run { stopSelf(); return }
        vpnInterface = pfd
        tunOut = FileOutputStream(pfd.fileDescriptor)
        CaptureRepository.setVpnRunning(true)

        scope.launch {
            val tunIn = FileInputStream(pfd.fileDescriptor)
            val buf = ByteArray(32767)
            while (isActive && CaptureRepository.vpnRunning.value) {
                val len = try { tunIn.read(buf) } catch (_: Exception) { -1 }
                if (len < 0) break
                if (len < 20) continue
                val pkt = buf.copyOf(len)
                pcapWriter?.writeIpPacket(pkt, len)
                handleTunIpPacket(pkt)
            }
        }
    }

    private fun handleTunIpPacket(pkt: ByteArray) {
        val ver = (pkt[0].toInt() ushr 4) and 0x0F
        if (ver != 4) return
        val ihl = (pkt[0].toInt() and 0x0F) * 4
        if (ihl < 20 || pkt.size < ihl) return
        val ipTotalLen = ((pkt[2].toInt() and 0xFF) shl 8) or (pkt[3].toInt() and 0xFF)
        val safeEnd = minOf(pkt.size, if (ipTotalLen >= ihl) ipTotalLen else pkt.size)
        val proto = pkt[9].toInt() and 0xFF
        val srcIp = pkt.copyOfRange(12, 16)
        val dstIp = pkt.copyOfRange(16, 20)

        when (proto) {
            6 -> handleTunTcp(pkt, ihl, safeEnd, srcIp, dstIp)
            17 -> handleTunUdp(pkt, ihl, safeEnd, srcIp, dstIp)
        }
    }

    private fun handleTunUdp(pkt: ByteArray, ihl: Int, safeEnd: Int, srcIp: ByteArray, dstIp: ByteArray) {
        if (safeEnd < ihl + 8) return
        val sp = ((pkt[ihl].toInt() and 0xFF) shl 8) or (pkt[ihl + 1].toInt() and 0xFF)
        val dp = ((pkt[ihl + 2].toInt() and 0xFF) shl 8) or (pkt[ihl + 3].toInt() and 0xFF)
        val payload = pkt.copyOfRange(ihl + 8, safeEnd)
        val dstStr = InetAddress.getByAddress(dstIp).hostAddress ?: ""
        val key = "$sp->$dstStr:$dp"

        if (dp == 53) {
            CaptureRepository.inspectDnsPacket(payload)
        } else {
            CaptureRepository.addUdpDatagram("App:$sp", "$dstStr:$dp", payload)
        }

        val sess = udpSockets.getOrPut(key) {
            val ds = DatagramSocket()
            protect(ds)
            val us = UdpSession(srcIp, sp, dstIp, dp, ds)
            scope.launch {
                val rBuf = ByteArray(4096)
                val dpkt = DatagramPacket(rBuf, rBuf.size)
                while (isActive && !ds.isClosed) {
                    try {
                        ds.receive(dpkt)
                        val rData = dpkt.data.copyOf(dpkt.length)
                        if (dp == 53) {
                            CaptureRepository.inspectDnsPacket(rData)
                        } else {
                            CaptureRepository.addUdpDatagram("$dstStr:$dp", "App:$sp", rData)
                        }
                        writeToTun(buildIpv4UdpPacket(dstIp, dp, srcIp, sp, rData))
                    } catch (_: Exception) { break }
                }
            }
            us
        }

        try {
            val addr = InetAddress.getByAddress(dstIp)
            sess.socket.send(DatagramPacket(payload, payload.size, addr, dp))
        } catch (_: Exception) {}
    }

    private fun handleTunTcp(pkt: ByteArray, ihl: Int, safeEnd: Int, srcIp: ByteArray, dstIp: ByteArray) {
        if (safeEnd < ihl + 20) return
        val bb = ByteBuffer.wrap(pkt, ihl, safeEnd - ihl)
        val sp = bb.short.toInt() and 0xFFFF
        val dp = bb.short.toInt() and 0xFFFF
        val seq = bb.int.toLong() and 0xFFFFFFFFL
        bb.int
        val doff = ((bb.get().toInt() ushr 4) and 0x0F) * 4
        val flags = bb.get().toInt() and 0xFF
        val hdrEnd = ihl + doff
        if (hdrEnd > safeEnd) return
        val payload = pkt.copyOfRange(hdrEnd, safeEnd)
        val dstStr = InetAddress.getByAddress(dstIp).hostAddress ?: ""
        val key = "$sp->$dstStr:$dp"

        val isSyn = (flags and 0x02) != 0
        val isFin = (flags and 0x01) != 0
        val isRst = (flags and 0x04) != 0

        if (isRst) {
            tcpConns.remove(key)?.let {
                it.closed = true
                it.outChannel.close()
                try { it.socket.close() } catch (_: Exception) {}
            }
            return
        }

        if (isSyn) {
            if (tcpConns.containsKey(key)) return
            val sock = Socket()
            val sess = TcpSession(key, srcIp, sp, dstIp, dp, sock, clientNextSeq = (seq + 1L) and 0xFFFFFFFFL, serverSeq = 10000L)
            tcpConns[key] = sess

            scope.launch {
                try {
                    protect(sock)
                    sock.tcpNoDelay = true
                    sock.connect(InetSocketAddress(InetAddress.getByAddress(dstIp), dp), 8000)

                    synchronized(sess) {
                        writeToTun(buildIpv4TcpPacket(dstIp, dp, srcIp, sp, sess.serverSeq, sess.clientNextSeq, 0x12, ByteArray(0), true))
                        sess.serverSeq = (sess.serverSeq + 1L) and 0xFFFFFFFFL
                    }

                    val writerJob = launch {
                        val os = sock.getOutputStream()
                        for (chunk in sess.outChannel) {
                            os.write(chunk)
                            os.flush()
                        }
                    }

                    val inStream = sock.getInputStream()
                    val rBuf = ByteArray(1360)
                    while (isActive && !sess.closed) {
                        val n = inStream.read(rBuf)
                        if (n <= 0) break
                        val chunk = rBuf.copyOf(n)
                        if (dp == 80) CaptureRepository.inspectHttpPlain("RX", "$dstStr:$dp", "App:$sp", chunk)
                        else if (dp != 443) CaptureRepository.addTcpData("RX", "$dstStr:$dp", "App:$sp", chunk)
                        synchronized(sess) {
                            writeToTun(buildIpv4TcpPacket(dstIp, dp, srcIp, sp, sess.serverSeq, sess.clientNextSeq, 0x18, chunk, false))
                            sess.serverSeq = (sess.serverSeq + n) and 0xFFFFFFFFL
                        }
                    }
                    writerJob.cancel()
                    if (!sess.closed) {
                        synchronized(sess) {
                            writeToTun(buildIpv4TcpPacket(dstIp, dp, srcIp, sp, sess.serverSeq, sess.clientNextSeq, 0x11, ByteArray(0), false))
                        }
                    }
                } catch (_: Exception) {
                    synchronized(sess) {
                        writeToTun(buildIpv4TcpPacket(dstIp, dp, srcIp, sp, sess.serverSeq, sess.clientNextSeq, 0x14, ByteArray(0), false))
                    }
                } finally {
                    sess.closed = true
                    sess.outChannel.close()
                    tcpConns.remove(key)
                    try { sock.close() } catch (_: Exception) {}
                }
            }
            return
        }

        val sess = tcpConns[key] ?: return
        if (payload.isNotEmpty()) {
            synchronized(sess) {
                val diff = (seq - sess.clientNextSeq) and 0xFFFFFFFFL
                if (diff == 0L) {
                    sess.clientNextSeq = (sess.clientNextSeq + payload.size) and 0xFFFFFFFFL
                    sess.outChannel.trySend(payload)
                    writeToTun(buildIpv4TcpPacket(dstIp, dp, srcIp, sp, sess.serverSeq, sess.clientNextSeq, 0x10, ByteArray(0), false))
                    val first = !sess.firstTxSeen
                    sess.firstTxSeen = true
                    scope.launch {
                        when {
                            dp == 443 && first -> CaptureRepository.inspectTlsSni(payload, "$dstStr:$dp")
                            dp == 80 -> CaptureRepository.inspectHttpPlain("TX", "App:$sp", "$dstStr:$dp", payload)
                            dp != 443 -> CaptureRepository.addTcpData("TX", "App:$sp", "$dstStr:$dp", payload)
                        }
                    }
                } else if (diff > 0x80000000L) {
                    writeToTun(buildIpv4TcpPacket(dstIp, dp, srcIp, sp, sess.serverSeq, sess.clientNextSeq, 0x10, ByteArray(0), false))
                }
                Unit
            }
        }
        if (isFin) {
            synchronized(sess) {
                sess.clientNextSeq = (sess.clientNextSeq + 1L) and 0xFFFFFFFFL
                writeToTun(buildIpv4TcpPacket(dstIp, dp, srcIp, sp, sess.serverSeq, sess.clientNextSeq, 0x11, ByteArray(0), false))
            }
            sess.closed = true
            sess.outChannel.close()
            tcpConns.remove(key)
            try { sess.socket.close() } catch (_: Exception) {}
        }
    }

    private fun writeToTun(ipPacket: ByteArray) {
        pcapWriter?.writeIpPacket(ipPacket)
        synchronized(tunWriteLock) {
            try { tunOut?.write(ipPacket) } catch (_: Exception) {}
        }
    }

    private fun buildIpv4TcpPacket(srcIp: ByteArray, sp: Int, dstIp: ByteArray, dp: Int, seq: Long, ack: Long, flags: Int, payload: ByteArray, withMss: Boolean): ByteArray {
        val tcpHdrLen = if (withMss) 24 else 20
        val total = 20 + tcpHdrLen + payload.size
        val pkt = ByteArray(total)
        val bb = ByteBuffer.wrap(pkt)
        bb.put(0x45.toByte()); bb.put(0); bb.putShort(total.toShort())
        bb.putShort(ipIdGen.incrementAndGet().toShort()); bb.putShort(0x4000.toShort())
        bb.put(64.toByte()); bb.put(6.toByte()); bb.putShort(0)
        bb.put(srcIp); bb.put(dstIp)
        bb.putShort(10, ipChecksum(pkt, 0, 20))

        bb.position(20)
        bb.putShort(sp.toShort()); bb.putShort(dp.toShort())
        bb.putInt(seq.toInt()); bb.putInt(ack.toInt())
        bb.put(((tcpHdrLen / 4) shl 4).toByte()); bb.put(flags.toByte())
        bb.putShort(65535.toShort()); bb.putShort(0); bb.putShort(0)
        if (withMss) { bb.put(2); bb.put(4); bb.putShort(1360) }
        if (payload.isNotEmpty()) bb.put(payload)
        bb.putShort(36, transportChecksum(srcIp, dstIp, 6, pkt, 20, tcpHdrLen + payload.size))
        return pkt
    }

    private fun buildIpv4UdpPacket(srcIp: ByteArray, sp: Int, dstIp: ByteArray, dp: Int, payload: ByteArray): ByteArray {
        val udpLen = 8 + payload.size
        val total = 20 + udpLen
        val pkt = ByteArray(total)
        val bb = ByteBuffer.wrap(pkt)
        bb.put(0x45.toByte()); bb.put(0); bb.putShort(total.toShort())
        bb.putShort(ipIdGen.incrementAndGet().toShort()); bb.putShort(0x4000.toShort())
        bb.put(64.toByte()); bb.put(17.toByte()); bb.putShort(0)
        bb.put(srcIp); bb.put(dstIp)
        bb.putShort(10, ipChecksum(pkt, 0, 20))

        bb.position(20)
        bb.putShort(sp.toShort()); bb.putShort(dp.toShort())
        bb.putShort(udpLen.toShort()); bb.putShort(0)
        bb.put(payload)
        var csum = transportChecksum(srcIp, dstIp, 17, pkt, 20, udpLen)
        if (csum == 0.toShort()) csum = 0xFFFF.toShort()
        bb.putShort(26, csum)
        return pkt
    }

    private fun ipChecksum(buf: ByteArray, off: Int, len: Int): Short {
        var sum = 0L; var i = off
        while (i < off + len) {
            sum += ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF); i += 2
        }
        while ((sum ushr 16) != 0L) sum = (sum and 0xFFFFL) + (sum ushr 16)
        return (sum.inv() and 0xFFFFL).toShort()
    }

    private fun transportChecksum(srcIp: ByteArray, dstIp: ByteArray, proto: Int, buf: ByteArray, off: Int, len: Int): Short {
        var sum = 0L
        for (i in 0 until 4 step 2) sum += ((srcIp[i].toInt() and 0xFF) shl 8) or (srcIp[i + 1].toInt() and 0xFF)
        for (i in 0 until 4 step 2) sum += ((dstIp[i].toInt() and 0xFF) shl 8) or (dstIp[i + 1].toInt() and 0xFF)
        sum += proto.toLong() + len.toLong()
        var i = off
        while (i + 1 < off + len) {
            sum += ((buf[i].toInt() and 0xFF) shl 8) or (buf[i + 1].toInt() and 0xFF); i += 2
        }
        if (i < off + len) sum += (buf[i].toInt() and 0xFF) shl 8
        while ((sum ushr 16) != 0L) sum = (sum and 0xFFFFL) + (sum ushr 16)
        return (sum.inv() and 0xFFFFL).toShort()
    }

    private fun startAsForeground() {
        val chId = "ff_vpn_ch"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(chId, "FF Capture VPN", NotificationManager.IMPORTANCE_LOW)
        )
        val notif = Notification.Builder(this, chId)
            .setContentTitle("FF Capture VIP · Ayan Bro")
            .setContentText("Capturing Free Fire traffic...")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(101, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(101, notif)
        }
    }

    private fun stopCapture() {
        CaptureRepository.setVpnRunning(false)
        tcpConns.values.forEach { it.closed = true; it.outChannel.close(); try { it.socket.close() } catch (_: Exception) {} }
        tcpConns.clear()
        udpSockets.values.forEach { try { it.socket.close() } catch (_: Exception) {} }
        udpSockets.clear()
        try { vpnInterface?.close() } catch (_: Exception) {}
        vpnInterface = null
        pcapWriter?.flushAndClose()
        pcapWriter = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopCapture()
        scope.cancel()
        super.onDestroy()
    }
}
