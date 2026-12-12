package com.ffcapture.studio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class CapturedPacketItem(
    val id: Int,
    val timeStr: String,
    val category: String,     // auth, team, match, ffanti_gin, udp, http_url, other
    val originalName: String, // e.g. CreateTeam_Squad, BR_MatchSearch, MatchFound_ServerInfo
    val purposeNote: String,  // Clear explanation of what this hex does
    val dir: String,          // TX, RX, UDP, DNS, TLS
    val prefix: String,       // 0x0519, 0x0319, SNI, DNS, CMD:100
    val src: String,
    val dst: String,
    val verified: Boolean,
    val wireHex: String,
    val payloadHex: String,
    val decodedPy: String,
    val replayPy: String,
    val constName: String
)

data class DiscoveredHostInfo(
    val host: String,
    val source: String,
    val mappedIp: String,
    val purpose: String,
    val timeStr: String
)

data class SquadSnapshotInfo(
    val teamCode: String,
    val groupKey: String,
    val leaderUid: String,
    val members: List<String>
)

data class MatchFoundInfo(
    val serverIpPort: String,
    val udpKey: String,
    val matchCode: String,
    val tokenPreview: String
)

object CaptureRepository {
    const val OWNER_CREDIT = "Ayan Bro"

    private val _packets = MutableStateFlow<List<CapturedPacketItem>>(emptyList())
    val packets: StateFlow<List<CapturedPacketItem>> = _packets.asStateFlow()

    private val _hosts = MutableStateFlow<List<DiscoveredHostInfo>>(emptyList())
    val hosts: StateFlow<List<DiscoveredHostInfo>> = _hosts.asStateFlow()

    private val _terminalLogs = MutableStateFlow<List<String>>(listOf("[BOOT] FF Capture VIP Studio | Owner: Ayan Bro"))
    val terminalLogs: StateFlow<List<String>> = _terminalLogs.asStateFlow()

    private val _squad = MutableStateFlow<SquadSnapshotInfo?>(null)
    val squad: StateFlow<SquadSnapshotInfo?> = _squad.asStateFlow()

    private val _matchInfo = MutableStateFlow<MatchFoundInfo?>(null)
    val matchInfo: StateFlow<MatchFoundInfo?> = _matchInfo.asStateFlow()

    private val _vpnRunning = MutableStateFlow(false)
    val vpnRunning: StateFlow<Boolean> = _vpnRunning.asStateFlow()

    private val _savedPath = MutableStateFlow("")
    val savedPath: StateFlow<String> = _savedPath.asStateFlow()

    @Volatile var sessionKey: ByteArray? = null
    @Volatile var sessionIv: ByteArray? = null
    @Volatile var udpKeyBytes: ByteArray? = null
    @Volatile var udpMatchCode: String = ""

    private var seqId = 0
    private val lock = Any()
    private val tcpBuffers = ConcurrentHashMap<String, ByteArrayOutputStream>()
    private val ipToDomain = ConcurrentHashMap<String, String>()
    private val seenHosts = LinkedHashSet<String>()

    fun setVpnRunning(running: Boolean) {
        _vpnRunning.value = running
        logTerminal(if (running) "[VPN] Capture started (Target filtered)" else "[VPN] Capture stopped")
    }

    fun setSavedPath(path: String) { _savedPath.value = path }

    fun logTerminal(line: String) {
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(lock) {
            val cur = _terminalLogs.value
            val next = ArrayList<String>(minOf(cur.size + 1, 300))
            next.add("[$ts] $line")
            val take = minOf(cur.size, 299)
            for (i in 0 until take) next.add(cur[i])
            _terminalLogs.value = next
        }
    }

    fun clear() {
        synchronized(lock) {
            seqId = 0
            _packets.value = emptyList()
            _hosts.value = emptyList()
            _terminalLogs.value = listOf("[CLEAR] Logs cleared | Owner: $OWNER_CREDIT")
            _squad.value = null
            _matchInfo.value = null
            udpKeyBytes = null
            udpMatchCode = ""
            tcpBuffers.clear()
            ipToDomain.clear()
            seenHosts.clear()
        }
    }

    fun resolveHostLabel(ipPort: String): String {
        val ip = ipPort.substringBefore(":")
        val dom = ipToDomain[ip]
        return if (dom != null) "$ipPort ($dom)" else ipPort
    }

    private fun recordHost(host: String, source: String, ip: String = "") {
        val clean = host.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return
        if (ip.isNotEmpty()) ipToDomain[ip] = clean
        val purpose = when {
            "login" in clean || "major" in clean || "garena" in clean || "oauth" in clean -> "MajorLogin / Auth Server URL"
            "client" in clean || "freefire" in clean || "ppmainecoonghj" in clean -> "Game API / Profile / Clan Server URL"
            "version" in clean || "ggwhitehawk" in clean -> "Version Check / Config URL"
            "dl-" in clean || "cdn" in clean -> "Asset / Resource Download URL"
            else -> "Discovered Server Domain"
        }
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        synchronized(lock) {
            val key = "$clean|$source|$ip"
            if (seenHosts.add(key)) {
                val cur = _hosts.value
                val next = ArrayList<DiscoveredHostInfo>(cur.size + 1)
                next.add(DiscoveredHostInfo(clean, source, ip, purpose, ts))
                next.addAll(cur)
                _hosts.value = next
                logTerminal("[URL] https://$clean ($purpose) [$source]")
            }
        }
    }

    fun inspectDnsPacket(data: ByteArray) {
        try {
            if (data.size < 14) return
            val flags = ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
            val qdCount = ((data[4].toInt() and 0xFF) shl 8) or (data[5].toInt() and 0xFF)
            val anCount = ((data[6].toInt() and 0xFF) shl 8) or (data[7].toInt() and 0xFF)
            if (qdCount <= 0) return
            var pos = 12
            val sb = StringBuilder()
            while (pos < data.size) {
                val len = data[pos++].toInt() and 0xFF
                if (len == 0) break
                if ((len and 0xC0) != 0 || pos + len > data.size) return
                if (sb.isNotEmpty()) sb.append('.')
                sb.append(String(data, pos, len, Charsets.UTF_8))
                pos += len
            }
            val domain = sb.toString()
            if (domain.isEmpty()) return
            pos += 4 // QTYPE + QCLASS
            var mappedIp = ""
            if ((flags and 0x8000) != 0 && anCount > 0) {
                for (i in 0 until anCount) {
                    if (pos + 12 > data.size) break
                    val tag = data[pos].toInt() and 0xFF
                    if ((tag and 0xC0) == 0xC0) {
                        pos += 2
                    } else {
                        while (pos < data.size) {
                            val l = data[pos++].toInt() and 0xFF
                            if (l == 0) break
                            if ((l and 0xC0) != 0) { pos++; break }
                            pos += l
                        }
                    }
                    if (pos + 10 > data.size) break
                    val rType = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
                    val rdLen = ((data[pos + 8].toInt() and 0xFF) shl 8) or (data[pos + 9].toInt() and 0xFF)
                    pos += 10
                    if (pos + rdLen > data.size) break
                    if (rType == 1 && rdLen == 4) {
                        mappedIp = "${data[pos].toInt() and 0xFF}.${data[pos+1].toInt() and 0xFF}.${data[pos+2].toInt() and 0xFF}.${data[pos+3].toInt() and 0xFF}"
                        ipToDomain[mappedIp] = domain
                    }
                    pos += rdLen
                }
            }
            recordHost(domain, if ((flags and 0x8000) == 0) "DNS Query" else "DNS Answer", mappedIp)
        } catch (_: Exception) {}
    }

    fun inspectTlsSni(data: ByteArray, dstIpPort: String) {
        try {
            if (data.size <= 44 || data[0] != 0x16.toByte() || data[5] != 0x01.toByte()) return
            var pos = 43
            val sidLen = data[pos++].toInt() and 0xFF
            pos += sidLen
            if (pos + 2 > data.size) return
            val csLen = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
            pos += 2 + csLen
            if (pos + 1 > data.size) return
            val compLen = data[pos++].toInt() and 0xFF
            pos += compLen
            if (pos + 2 > data.size) return
            val extTotal = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
            pos += 2
            val end = minOf(data.size, pos + extTotal)
            while (pos + 4 <= end) {
                val extType = ((data[pos].toInt() and 0xFF) shl 8) or (data[pos + 1].toInt() and 0xFF)
                val extLen = ((data[pos + 2].toInt() and 0xFF) shl 8) or (data[pos + 3].toInt() and 0xFF)
                pos += 4
                if (pos + extLen > end) break
                if (extType == 0 && extLen >= 5) {
                    val nameType = data[pos + 2].toInt() and 0xFF
                    val nameLen = ((data[pos + 3].toInt() and 0xFF) shl 8) or (data[pos + 4].toInt() and 0xFF)
                    if (nameType == 0 && pos + 5 + nameLen <= end) {
                        val sni = String(data, pos + 5, nameLen, Charsets.UTF_8)
                        val ip = dstIpPort.substringBefore(":")
                        recordHost(sni, "HTTPS/TLS SNI", ip)
                        val isLogin = "login" in sni.lowercase(Locale.ROOT) || "garena" in sni.lowercase(Locale.ROOT)
                        val item = synchronized(lock) {
                            seqId++
                            CapturedPacketItem(
                                id = seqId,
                                timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()),
                                category = if (isLogin) "auth" else "http_url",
                                originalName = if (isLogin) "HTTPS_Login_SNI" else "HTTPS_Server_URL",
                                purposeNote = "TLS Handshake to https://$sni (Body encrypted by Android TLS)",
                                dir = "TLS",
                                prefix = "443",
                                src = "Client",
                                dst = "$sni ($dstIpPort)",
                                verified = true,
                                wireHex = PacketCryptoProto.toHex(data.copyOf(minOf(data.size, 64))),
                                payloadHex = "",
                                decodedPy = "{\n    \"url\": \"https://$sni\",\n    \"ip\": \"$dstIpPort\",\n    \"note\": \"TLS encrypted HTTPS connection\"\n}",
                                replayPy = "# Server URL discovered\nSERVER_URL = \"https://$sni\"",
                                constName = "URL_${sni.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9]+"), "_")}"
                            )
                        }
                        pushItem(item)
                        return
                    }
                }
                pos += extLen
            }
        } catch (_: Exception) {}
    }

    fun inspectHttpPlain(dir: String, src: String, dst: String, data: ByteArray) {
        try {
            val txt = String(data, Charsets.UTF_8)
            val lines = txt.split("\r\n")
            val first = lines.firstOrNull() ?: return
            if (!first.startsWith("GET ") && !first.startsWith("POST ") && !first.startsWith("HTTP/1.")) return
            var host = ""
            for (ln in lines.drop(1)) {
                if (ln.isEmpty()) break
                if (ln.startsWith("Host:", ignoreCase = true)) host = ln.substringAfter(":").trim()
            }
            val hdrEnd = txt.indexOf("\r\n\r\n")
            val bodyBytes = if (hdrEnd != -1 && hdrEnd + 4 < data.size) data.copyOfRange(hdrEnd + 4, data.size) else ByteArray(0)
            val dec = if (bodyBytes.isNotEmpty()) PacketCryptoProto.tryDecryptProto(bodyBytes, sessionKey, sessionIv) else null
            val path = first.split(" ").getOrNull(1) ?: "/"
            val origName = when {
                "majorlogin" in path.lowercase(Locale.ROOT) -> "HTTP_MajorLogin"
                "updatesocialbasicinfo" in path.lowercase(Locale.ROOT) -> "HTTP_BioUpdate"
                "guild" in path.lowercase(Locale.ROOT) || "clan" in path.lowercase(Locale.ROOT) -> "HTTP_ClanAPI"
                "ping" in path.lowercase(Locale.ROOT) -> "HTTP_Ping"
                else -> "HTTP_${path.trim('/').replace(Regex("[^a-zA-Z0-9]+"), "_").ifEmpty { "API" }}"
            }
            if (host.isNotEmpty()) recordHost(host, "HTTP Port 80", dst.substringBefore(":"))
            val item = synchronized(lock) {
                seqId++
                CapturedPacketItem(
                    id = seqId,
                    timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()),
                    category = if ("login" in path.lowercase(Locale.ROOT)) "auth" else "http_url",
                    originalName = origName,
                    purposeNote = "Plain HTTP Request: $first (Host: $host)",
                    dir = dir,
                    prefix = "HTTP",
                    src = src,
                    dst = if (host.isNotEmpty()) "$host$path" else dst,
                    verified = dec?.verified ?: true,
                    wireHex = PacketCryptoProto.toHex(bodyBytes),
                    payloadHex = PacketCryptoProto.toHex(bodyBytes),
                    decodedPy = dec?.decodedPy ?: txt.take(800),
                    replayPy = PacketCryptoProto.buildReplayPy(origName, "HTTP", dec, bodyBytes),
                    constName = "${origName.uppercase(Locale.ROOT)}_HEX"
                )
            }
            logTerminal("[HTTP] $origName -> http://$host$path (${bodyBytes.size}B)")
            pushItem(item)
        } catch (_: Exception) {}
    }

    fun addTcpData(dir: String, src: String, dst: String, raw: ByteArray) {
        val streamKey = "$dir|$src|$dst"
        val acc = tcpBuffers.getOrPut(streamKey) { ByteArrayOutputStream() }
        val frames: List<PacketCryptoProto.TcpFrame>
        synchronized(acc) {
            acc.write(raw)
            val current = acc.toByteArray()
            val (extracted, remaining) = PacketCryptoProto.extractCompleteTcpFrames(current, dir)
            acc.reset()
            if (remaining.isNotEmpty() && remaining.size <= 262144) {
                acc.write(remaining)
            }
            frames = extracted
        }

        val resolvedDst = resolveHostLabel(dst)
        for (fr in frames) {
            val dec = if (fr.payload.isNotEmpty()) {
                PacketCryptoProto.tryDecryptProto(fr.payload, sessionKey, sessionIv)
            } else null
            val cl = PacketCryptoProto.classifyTcpFrame(fr, dec)

            cl.matchFound?.let { mf ->
                _matchInfo.value = mf
                val kb = PacketCryptoProto.hexToBytes(mf.udpKey)
                if (kb.isNotEmpty()) udpKeyBytes = kb
                udpMatchCode = mf.matchCode
                logTerminal("[MATCH FOUND] Server=${mf.serverIpPort} | Code=${mf.matchCode} | Key=${mf.udpKey}")
            }
            cl.squad?.let { sq ->
                _squad.value = sq
                logTerminal("[SQUAD] Code=${sq.teamCode} | Members=${sq.members.joinToString(",")}")
            }

            val item = synchronized(lock) {
                seqId++
                CapturedPacketItem(
                    id = seqId,
                    timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()),
                    category = cl.category,
                    originalName = cl.originalName,
                    purposeNote = cl.purposeNote,
                    dir = fr.dir,
                    prefix = "0x${fr.prefix}",
                    src = src,
                    dst = resolvedDst,
                    verified = (dec?.verified == true) || fr.type == "KEEPALIVE" || fr.type == "STARTUP",
                    wireHex = PacketCryptoProto.toHex(fr.raw),
                    payloadHex = PacketCryptoProto.toHex(fr.payload),
                    decodedPy = dec?.decodedPy ?: "# Encrypted/Binary (${fr.payload.size}B) - Paste Session Key/IV if dynamic\nbytes.fromhex(\"${PacketCryptoProto.toHex(fr.payload).lowercase(Locale.ROOT)}\")",
                    replayPy = PacketCryptoProto.buildReplayPy(cl.originalName, fr.prefix, dec, fr.raw),
                    constName = "${cl.originalName.uppercase(Locale.ROOT).replace(Regex("[^A-Z0-9]+"), "_")}_HEX"
                )
            }
            logTerminal("[${fr.dir} 0x${fr.prefix}] ${cl.originalName} (${fr.raw.size}B) -> ${dec?.label ?: "Raw/Session"}")
            pushItem(item)
        }
    }

    fun addUdpDatagram(src: String, dst: String, data: ByteArray) {
        if (data.size < 2) return
        val crcOk = data.size >= 8 && ((data[1].toInt() and 0x7F) == PacketCryptoProto.crc7Buff(0, data, 2, data.size))
        val uk = udpKeyBytes
        val mc = udpMatchCode
        val decoded = if (uk != null && uk.isNotEmpty() && mc.isNotEmpty() && data.size >= 8) {
            PacketCryptoProto.decodeUdp(data, uk, mc)
        } else null

        val cmdNames = mapOf(
            1 to "UDP_HELLO_Handshake", 2 to "UDP_ACK_Reply", 3 to "UDP_PING_Latency",
            100 to "UDP_JOIN_MATCH", 101 to "UDP_PLAYER_JOIN", 103 to "UDP_MATCH_END",
            107 to "UDP_PLAYER_DEAD", 447 to "UDP_STARTUP_447", 448 to "UDP_STARTUP_448",
            2000 to "UDP_PHASE_TICK", 2001 to "UDP_STATE_SYNC_MOVE"
        )
        val origName = if (decoded != null) cmdNames[decoded.cmd] ?: "UDP_CMD_${decoded.cmd}" else if (crcOk) "UDP_GamePacket_CRC7" else "UDP_Raw"
        val purpose = if (decoded != null) "Live Match UDP (${decoded.kind}, CMD=${decoded.cmd}, TEA=${decoded.teaOk})" else if (crcOk) "Verified Game UDP Frame (CRC7 OK, needs UDP Key to decrypt body)" else "Generic UDP Datagram"

        val bodyPy = if (decoded != null) {
            "{\n    \"name\": \"$origName\",\n    \"kind\": \"${decoded.kind}\",\n    \"cmd\": ${decoded.cmd},\n    \"flags\": ${decoded.flags},\n    \"crc_ok\": ${decoded.crcOk},\n    \"tea_ok\": ${decoded.teaOk},\n    \"content\": bytes.fromhex(\"${PacketCryptoProto.toHex(decoded.content).lowercase(Locale.ROOT)}\")\n}"
        } else {
            "{\n    \"name\": \"$origName\",\n    \"crc7_ok\": $crcOk,\n    \"len\": ${data.size},\n    \"raw\": bytes.fromhex(\"${PacketCryptoProto.toHex(data).lowercase(Locale.ROOT)}\")\n}"
        }

        val item = synchronized(lock) {
            seqId++
            CapturedPacketItem(
                id = seqId,
                timeStr = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()),
                category = "udp",
                originalName = origName,
                purposeNote = purpose,
                dir = "UDP",
                prefix = if (decoded != null) "CMD:${decoded.cmd}" else if (crcOk) "CRC7" else "UDP",
                src = src,
                dst = resolveHostLabel(dst),
                verified = crcOk,
                wireHex = PacketCryptoProto.toHex(data),
                payloadHex = PacketCryptoProto.toHex(decoded?.content ?: data),
                decodedPy = bodyPy,
                replayPy = "# $origName - $purpose\n${origName.uppercase(Locale.ROOT)}_HEX = \"${PacketCryptoProto.toHex(data)}\"",
                constName = "${origName.uppercase(Locale.ROOT)}_HEX"
            )
        }
        if (decoded != null || crcOk) {
            logTerminal("[UDP] $origName (${data.size}B) -> $dst")
        }
        pushItem(item)
    }

    private fun pushItem(item: CapturedPacketItem) {
        synchronized(lock) {
            val cur = _packets.value
            val next = ArrayList<CapturedPacketItem>(minOf(cur.size + 1, 600))
            next.add(item)
            val take = minOf(cur.size, 599)
            for (i in 0 until take) next.add(cur[i])
            _packets.value = next
        }
    }
}

object PacketCryptoProto {
    val DEFAULT_AES_KEY = byteArrayOf(89, 103, 38, 116, 99, 37, 68, 69, 117, 104, 54, 37, 90, 99, 94, 56)
    val DEFAULT_AES_IV = byteArrayOf(54, 111, 121, 90, 68, 114, 50, 50, 69, 51, 121, 99, 104, 106, 77, 37)
    private const val TEA_DELTA = 2654435769L
    private val FIELD_SIZES = intArrayOf(1, 2, 2, 1, 2)

    private val CRC7_TABLE = intArrayOf(
        0, 9, 18, 27, 36, 45, 54, 63, 72, 65, 90, 83, 108, 101, 126, 119,
        25, 16, 11, 2, 61, 52, 47, 38, 81, 88, 67, 74, 117, 124, 103, 110,
        50, 59, 32, 41, 22, 31, 4, 13, 122, 115, 104, 97, 94, 87, 76, 69,
        43, 34, 57, 48, 15, 6, 29, 20, 99, 106, 113, 120, 71, 78, 85, 92,
        100, 109, 118, 127, 64, 73, 82, 91, 44, 37, 62, 55, 8, 1, 26, 19,
        125, 116, 111, 102, 89, 80, 75, 66, 53, 60, 39, 46, 17, 24, 3, 10,
        86, 95, 68, 77, 114, 123, 96, 105, 30, 23, 12, 5, 58, 51, 40, 33,
        79, 70, 93, 84, 107, 98, 121, 112, 7, 14, 21, 28, 35, 42, 49, 56,
        65, 72, 83, 90, 101, 108, 119, 126, 9, 0, 27, 18, 45, 36, 63, 54,
        88, 81, 74, 67, 124, 117, 110, 103, 16, 25, 2, 11, 52, 61, 38, 47,
        115, 122, 97, 104, 87, 94, 69, 76, 59, 50, 41, 32, 31, 22, 13, 4,
        106, 99, 120, 113, 78, 71, 92, 85, 34, 43, 48, 57, 6, 15, 20, 29,
        37, 44, 55, 62, 1, 8, 19, 26, 109, 100, 127, 118, 73, 64, 91, 82,
        60, 53, 46, 39, 24, 17, 10, 3, 116, 125, 102, 111, 80, 89, 66, 75,
        23, 30, 5, 12, 51, 58, 33, 40, 95, 86, 77, 68, 123, 114, 105, 96,
        14, 7, 28, 21, 42, 35, 56, 49, 70, 79, 84, 93, 98, 107, 112, 121
    )

    fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append("0123456789ABCDEF"[v ushr 4])
            sb.append("0123456789ABCDEF"[v and 0x0F])
        }
        return sb.toString()
    }

    fun hexToBytes(hex: String): ByteArray {
        val c = hex.replace(" ", "").trim()
        if (c.length < 2 || c.length % 2 != 0) return ByteArray(0)
        val out = ByteArray(c.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(c[i * 2], 16)
            val lo = Character.digit(c[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return ByteArray(0)
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    data class TcpFrame(val type: String, val dir: String, val prefix: String, val payload: ByteArray, val raw: ByteArray)

    fun extractCompleteTcpFrames(stream: ByteArray, dir: String): Pair<List<TcpFrame>, ByteArray> {
        val out = ArrayList<TcpFrame>()
        var pos = 0
        val n = stream.size
        while (pos < n) {
            val rem = n - pos
            if (stream[pos] == 0x02.toByte()) {
                if (rem < 2) break
                if ((stream[pos + 1].toInt() and 0xFF) in listOf(0x14, 0x15, 0x19)) {
                    val raw = stream.copyOfRange(pos, pos + 2)
                    out.add(TcpFrame("KEEPALIVE", dir, toHex(raw), ByteArray(0), raw))
                    pos += 2
                    continue
                }
            }
            if (stream[pos] == 0x72.toByte() || stream[pos] == 0x92.toByte()) {
                if (rem < 22) break
                if ((stream[pos + 1].toInt() and 0xFF) in listOf(0x14, 0x15, 0x19)) {
                    val encOff = if (stream[pos] == 0x72.toByte()) 18 else 14
                    val encLen = ByteBuffer.wrap(stream, pos + encOff, 4).order(ByteOrder.BIG_ENDIAN).int
                    val total = encOff + 4 + encLen
                    if (encLen in 16..16384) {
                        if (rem < total) break
                        out.add(TcpFrame("STARTUP", dir, toHex(stream.copyOfRange(pos, pos + 2)), stream.copyOfRange(pos + encOff + 4, pos + total), stream.copyOfRange(pos, pos + total)))
                        pos += total
                        continue
                    }
                }
            }
            if (rem >= 2 && (stream[pos + 1].toInt() and 0xFF) in listOf(0x14, 0x15, 0x19)) {
                if (rem < 6) break
                if (stream[pos + 2] == 0x00.toByte()) {
                    val flen = ByteBuffer.wrap(stream, pos + 2, 4).order(ByteOrder.BIG_ENDIAN).int
                    if (flen in 1..65536) {
                        if (pos + 6 + flen > n) break
                        out.add(TcpFrame("TX_6B", "TX", toHex(stream.copyOfRange(pos, pos + 2)), stream.copyOfRange(pos + 6, pos + 6 + flen), stream.copyOfRange(pos, pos + 6 + flen)))
                        pos += 6 + flen
                        continue
                    }
                }
            }
            if (rem >= 2 && stream[pos + 1] == 0x00.toByte()) {
                if (rem < 5) break
                val flen = ((stream[pos + 2].toInt() and 0xFF) shl 16) or ((stream[pos + 3].toInt() and 0xFF) shl 8) or (stream[pos + 4].toInt() and 0xFF)
                if (flen in 1..131072) {
                    if (pos + 5 + flen > n) break
                    out.add(TcpFrame("RX_5B", "RX", toHex(stream.copyOfRange(pos, pos + 2)), stream.copyOfRange(pos + 5, pos + 5 + flen), stream.copyOfRange(pos, pos + 5 + flen)))
                    pos += 5 + flen
                    continue
                }
            }
            if (rem == 1) break
            val rest = stream.copyOfRange(pos, n)
            out.add(TcpFrame("RAW", dir, toHex(stream.copyOfRange(pos, minOf(pos + 2, n))), rest, rest))
            pos = n
            break
        }
        return Pair(out, if (pos < n) stream.copyOfRange(pos, n) else ByteArray(0))
    }

    data class DecodedResult(val verified: Boolean, val label: String, val fields: Map<Int, Any>, val decodedPy: String)

    fun tryDecryptProto(blob: ByteArray, sessKey: ByteArray?, sessIv: ByteArray?): DecodedResult? {
        val candidates = ArrayList<Triple<String, ByteArray, ByteArray>>()
        if (sessKey != null && sessIv != null && sessKey.size == 16 && sessIv.size == 16) {
            candidates.add(Triple("Session AES", sessKey, sessIv))
        }
        candidates.add(Triple("Default AES", DEFAULT_AES_KEY, DEFAULT_AES_IV))

        if (blob.size >= 16 && blob.size % 16 == 0) {
            for ((lbl, k, iv) in candidates) {
                try {
                    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), IvParameterSpec(iv))
                    val plain = cipher.doFinal(blob)
                    val parsed = parseProtoStrict(plain)
                    if (parsed != null) {
                        return DecodedResult(true, "$lbl + Proto", parsed, formatPyDict(parsed, 0))
                    }
                } catch (_: Exception) {}
            }
        }
        val rawParsed = parseProtoStrict(blob)
        if (rawParsed != null) {
            return DecodedResult(true, "Plain Proto", rawParsed, formatPyDict(rawParsed, 0))
        }
        return null
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int>? {
        var r = 0L; var s = 0; var off = start
        while (off < data.size) {
            val b = data[off++].toInt() and 0xFF
            r = r or ((b and 0x7F).toLong() shl s)
            if ((b and 0x80) == 0) return Pair(r, off)
            s += 7
            if (s > 63) return null
        }
        return null
    }

    fun parseProtoStrict(data: ByteArray, depth: Int = 0): Map<Int, Any>? {
        if (data.isEmpty() || depth > 7) return null
        val out = LinkedHashMap<Int, Any>()
        var off = 0
        while (off < data.size) {
            val hp = readVarint(data, off) ?: return null
            val h = hp.first; off = hp.second
            if (h == 0L) return null
            val fn = (h ushr 3).toInt(); val wt = (h and 7L).toInt()
            if (fn <= 0) return null
            val value: Any = when (wt) {
                0 -> { val vp = readVarint(data, off) ?: return null; off = vp.second; vp.first }
                1 -> { if (off + 8 > data.size) return null; val b = data.copyOfRange(off, off + 8); off += 8; b }
                2 -> {
                    val lp = readVarint(data, off) ?: return null
                    val ln = lp.first.toInt(); off = lp.second
                    if (ln < 0 || off + ln > data.size) return null
                    val b = data.copyOfRange(off, off + ln); off += ln
                    if (b.isEmpty()) ByteArray(0)
                    else {
                        val txt = b.toString(Charsets.UTF_8)
                        val printable = txt.toByteArray(Charsets.UTF_8).contentEquals(b) &&
                            txt.all { it == '\n' || it == '\r' || it == '\t' || it.code in 32..126 || it.code >= 160 }
                        if (printable) txt else parseProtoStrict(b, depth + 1) ?: b
                    }
                }
                5 -> { if (off + 4 > data.size) return null; val b = data.copyOfRange(off, off + 4); off += 4; b }
                else -> return null
            }
            val prev = out[fn]
            if (prev != null) {
                if (prev is MutableList<*>) {
                    @Suppress("UNCHECKED_CAST")
                    (prev as MutableList<Any>).add(value)
                } else out[fn] = mutableListOf(prev, value)
            } else out[fn] = value
        }
        return if (out.isEmpty()) null else out
    }

    fun formatPyDict(v: Any, indent: Int): String {
        val pad = "    ".repeat(indent)
        val padIn = "    ".repeat(indent + 1)
        return when (v) {
            is Map<*, *> -> {
                if (v.isEmpty()) return "{}"
                val sb = StringBuilder("{\n")
                for ((k, item) in v) {
                    if (item != null) sb.append(padIn).append(k).append(": ").append(formatPyDict(item, indent + 1)).append(",\n")
                }
                sb.append(pad).append("}").toString()
            }
            is List<*> -> {
                val sb = StringBuilder("[\n")
                for (item in v) {
                    if (item != null) sb.append(padIn).append(formatPyDict(item, indent + 1)).append(",\n")
                }
                sb.append(pad).append("]").toString()
            }
            is ByteArray -> "bytes.fromhex(\"${toHex(v).lowercase(Locale.ROOT)}\")"
            is String -> "\"${v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")}\""
            else -> v.toString()
        }
    }

    data class TcpClassification(
        val category: String,
        val originalName: String,
        val purposeNote: String,
        val matchFound: MatchFoundInfo?,
        val squad: SquadSnapshotInfo?
    )

    fun classifyTcpFrame(fr: TcpFrame, dec: DecodedResult?): TcpClassification {
        val pfx = fr.prefix
        if (fr.type == "KEEPALIVE") {
            return TcpClassification("other", "KeepAlive_Heartbeat", "2-byte TCP keepalive pulse (connection active rakhe)", null, null)
        }
        if (fr.type == "STARTUP") {
            val uid = if (fr.raw.size >= 10) ByteBuffer.wrap(fr.raw, 2, 8).order(ByteOrder.BIG_ENDIAN).long else 0L
            val isOn = fr.raw.isNotEmpty() && fr.raw[0] == 0x72.toByte()
            val name = if (isOn) "Auth_Online_Startup" else "Auth_Session_Startup"
            return TcpClassification("auth", name, "TCP Game Login / Auth Packet (UID: $uid + Encrypted JWT Token)", null, null)
        }

        val fields = dec?.fields ?: emptyMap()
        val f5 = fields[5] as? Map<*, *>
        if (f5 != null) {
            val ipPort = f5[2] as? String
            val udpKey = f5[3] as? String
            val tok = f5[4] as? String
            val mc = (f5[42] as? String) ?: (fields[42] as? String)
            if (!ipPort.isNullOrBlank() && !udpKey.isNullOrBlank() && !tok.isNullOrBlank() && !mc.isNullOrBlank()) {
                val preview = if (tok.length > 24) "${tok.take(14)}...${tok.takeLast(8)}" else tok
                return TcpClassification(
                    "match",
                    "MatchFound_ServerInfo",
                    "Matchmaking server assignment (UDP Server=$ipPort, MatchCode=$mc, UDP Key=$udpKey)",
                    MatchFoundInfo(ipPort, udpKey, mc, preview),
                    null
                )
            }
        }

        var squad: SquadSnapshotInfo? = null
        if (pfx.startsWith("05") && fields.isNotEmpty()) {
            var code = ""; var key = ""; val members = LinkedHashSet<String>()
            fun scan(obj: Any) {
                when (obj) {
                    is Map<*, *> -> for ((_, v) in obj) if (v != null) scan(v)
                    is List<*> -> for (v in obj) if (v != null) scan(v)
                    is String -> {
                        val s = obj.trim()
                        if (s.length == 7 && s.all { it.isDigit() } && code.isEmpty()) code = s
                        else if (s.length in 16..48 && !s.startsWith("a_") && !s.startsWith("http") && key.isEmpty()) key = s
                    }
                    is Long -> if (obj > 100000L) members.add(obj.toString())
                }
            }
            scan(fields)
            if (code.isNotEmpty() || members.isNotEmpty()) {
                squad = SquadSnapshotInfo(code, key, members.firstOrNull() ?: "", members.toList())
            }
        }

        if (pfx.startsWith("05")) {
            val fn1 = (fields[1] as? Long)?.toInt()
            val (name, note) = when (fn1) {
                1 -> "CreateTeam_Squad" to "Create new 4-player Squad packet (Mode, Region, OB55 Map Resources)"
                2 -> "InvitePlayer_Squad" to "Send Squad invite to target UID"
                4 -> "AcceptInvite_Squad" to "Accept Squad invite with GroupID"
                9 -> "StartMatch_Squad" to "Squad Leader Start Matchmaking request"
                15 -> "ReadyForGame_Squad" to "Squad Member Ready signal"
                72 -> "TeamFresh_Squad" to "Refresh Squad / Group state"
                else -> if (fr.dir == "RX") "SquadRoster_Update" to "Server Squad snapshot / member update" else "Group_Packet_0x$pfx" to "Lobby Group / Squad encrypted packet"
            }
            return TcpClassification("team", name, note, null, squad)
        }

        if (pfx.startsWith("03")) {
            val name = if (fr.dir == "TX") "BR_MatchSearch_Start" else "Match_Server_Response"
            val note = if (fr.dir == "TX") "Battle Royale / CS Match Search packet (BR_HEX format)" else "Match server reply packet"
            return TcpClassification("match", name, note, null, squad)
        }
        if (pfx.startsWith("08")) return TcpClassification("match", "Matchmaking_Queue_0800", "Server matchmaking status / queue protobuf", null, squad)
        if (pfx.startsWith("28")) return TcpClassification("ffanti_gin", "GIN_Channel_2800", "Game In-Lobby Notification / Guild info channel", null, squad)
        if (pfx.startsWith("1D")) return TcpClassification("ffanti_gin", "FFANTI_Telemetry_1D", "Free Fire Anti-Cheat / Client integrity packet", null, squad)
        if (pfx.startsWith("12") || pfx.startsWith("0C")) return TcpClassification("team", "Lobby_Proto_$pfx", "Lobby action / emote / equip packet", null, squad)
        return TcpClassification("other", "TCP_Frame_$pfx", "Other game TCP packet (${fr.dir})", null, squad)
    }

    fun buildReplayPy(origName: String, prefix: String, dec: DecodedResult?, raw: ByteArray): String {
        val fnName = origName.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "pkt" }
        return if (dec != null && dec.fields.isNotEmpty()) {
            listOf(
                "# Replay Function: $origName (prefix=$prefix)",
                "def build_$fnName(key=AES_KEY, iv=AES_IV, prefix=\"$prefix\"):",
                "    fields = ${formatPyDict(dec.fields, 1)}",
                "    raw_proto = pb(fields)",
                "    return create_packet(raw_proto, prefix, key, iv)"
            ).joinToString("\n")
        } else {
            "# $origName (Raw Hex)\n${fnName.uppercase(Locale.ROOT)}_HEX = \"${toHex(raw)}\""
        }
    }

    fun crc7Buff(crcInit: Int, buf: ByteArray, start: Int, end: Int): Int {
        var crc = crcInit and 0x7F
        for (i in start until end) crc = CRC7_TABLE[((crc shl 1) xor (buf[i].toInt() and 0xFF)) and 0xFF]
        return crc and 0x7F
    }

    data class DecodedUdp(val kind: String, val cmd: Int, val flags: Int, val crcOk: Boolean, val teaOk: Boolean, val content: ByteArray)

    fun decodeUdp(data: ByteArray, key: ByteArray, mask: String): DecodedUdp? {
        if (data.size < 8 || key.isEmpty() || mask.length != 5) return null
        val ru = try { mask.map { it.digitToInt() }.toIntArray() } catch (_: Exception) { return null }
        if (ru.any { it !in 0..4 }) return null
        val k = key[0].toInt() and 0xFF
        val v80 = ((k shl 8) or k) and 0xFFFF
        val nr = ru.filter { it != 2 }.toIntArray()
        val crcOk = (data[1].toInt() and 0x7F) == crc7Buff(0, data, 2, data.size)

        for ((kind, layout) in listOf("RUDP" to ru, "nonRUDP" to nr)) {
            var off = 2; var so = 0; var cmd = 0; var flags = 0; var len = 0; var valid = true
            for (code in layout) {
                val sz = FIELD_SIZES[code]
                if (off + sz > data.size) { valid = false; break }
                val valDec = if (sz == 1) (data[off].toInt() and 0xFF) xor k else ((data[off].toInt() and 0xFF) or ((data[off + 1].toInt() and 0xFF) shl 8)) xor v80
                when (code) { 0 -> so = valDec; 1 -> cmd = valDec; 3 -> flags = valDec; 4 -> len = valDec }
                off += sz
            }
            if (!valid || flags > 7 || so > 7) continue
            val ext = if ((flags and 4) != 0) { if (off + 3 > data.size) continue; ((data[off + 2].toInt() and 0xFF) xor k) + 3 } else 0
            val hdrEnd = off + ext
            if (hdrEnd + len != data.size) continue
            val body = data.copyOfRange(hdrEnd, hdrEnd + len)
            var teaOk = false; var content = body
            if ((flags and 1) != 0) {
                if (body.size < 8 || body.size % 8 != 0) continue
                val unp = oicqUnpad(teaCbcDecrypt(body, key)) ?: continue
                teaOk = true; content = unp
            }
            return DecodedUdp(kind, cmd, flags, crcOk, teaOk, content)
        }
        return null
    }

    private fun teaCbcDecrypt(body: ByteArray, keyBytes: ByteArray): ByteArray {
        val kBytes = ByteArray(16)
        System.arraycopy(keyBytes, 0, kBytes, 0, minOf(16, keyBytes.size))
        val bb = ByteBuffer.wrap(kBytes).order(ByteOrder.LITTLE_ENDIAN)
        val k = longArrayOf(bb.int.toLong() and 0xFFFFFFFFL, bb.int.toLong() and 0xFFFFFFFFL, bb.int.toLong() and 0xFFFFFFFFL, bb.int.toLong() and 0xFFFFFFFFL)
        val out = ByteArray(body.size)
        var pc0 = 0L; var pc1 = 0L; var pi0 = 0L; var pi1 = 0L
        val outBb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        val inBb = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        for (pos in 0 until body.size step 8) {
            val b0 = inBb.getInt(pos).toLong() and 0xFFFFFFFFL
            val b1 = inBb.getInt(pos + 4).toLong() and 0xFFFFFFFFL
            var v0 = (b0 xor pi0) and 0xFFFFFFFFL
            var v1 = (b1 xor pi1) and 0xFFFFFFFFL
            var s = 3816266640L
            for (r in 0 until 16) {
                v1 = (v1 - (((((v0 shl 4) + k[2]) and 0xFFFFFFFFL) xor ((v0 + s) and 0xFFFFFFFFL)) xor (((v0 ushr 5) + k[3]) and 0xFFFFFFFFL))) and 0xFFFFFFFFL
                v0 = (v0 - (((((v1 shl 4) + k[0]) and 0xFFFFFFFFL) xor ((v1 + s) and 0xFFFFFFFFL)) xor (((v1 ushr 5) + k[1]) and 0xFFFFFFFFL))) and 0xFFFFFFFFL
                s = (s - TEA_DELTA) and 0xFFFFFFFFL
            }
            outBb.putInt(pos, (v0 xor pc0).toInt())
            outBb.putInt(pos + 4, (v1 xor pc1).toInt())
            pc0 = b0; pc1 = b1; pi0 = v0; pi1 = v1
        }
        return out
    }

    private fun oicqUnpad(padded: ByteArray): ByteArray? {
        if (padded.size < 8) return null
        for (i in padded.size - 7 until padded.size) if (padded[i] != 0.toByte()) return null
        val s = (padded[0].toInt() and 7) + 3
        val e = padded.size - 7
        return if (s < e) padded.copyOfRange(s, e) else ByteArray(0)
    }
}
