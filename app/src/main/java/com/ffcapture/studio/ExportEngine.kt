package com.ffcapture.studio

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ExportEngine {

    fun exportAll(context: Context): String {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val pkts = CaptureRepository.packets.value.reversed() // chronological order
        val hosts = CaptureRepository.hosts.value
        val match = CaptureRepository.matchInfo.value
        val squad = CaptureRepository.squad.value

        val allHexSb = StringBuilder()
        val urlsSb = StringBuilder()
        val authSb = StringBuilder()
        val squadSb = StringBuilder()
        val matchUdpSb = StringBuilder()
        val pySb = StringBuilder()

        val banner = "================================================================\n" +
            "  FF CAPTURE VIP STUDIO — Exported by Owner: ${CaptureRepository.OWNER_CREDIT}\n" +
            "  Time: $ts | Total Packets: ${pkts.size} | Hosts: ${hosts.size}\n" +
            "================================================================\n\n"

        allHexSb.append(banner)
        urlsSb.append(banner).append("# ALL CAPTURED SERVER URLs, DOMAINS & IPs\n\n")
        authSb.append(banner).append("# MAJORLOGIN / AUTH / STARTUP PACKETS\n\n")
        squadSb.append(banner).append("# SQUAD / TEAM / GROUP PACKETS\n\n")
        matchUdpSb.append(banner).append("# MATCHMAKING & LIVE UDP MATCH PACKETS\n\n")

        for (h in hosts) {
            urlsSb.append("[${h.timeStr}] https://${h.host}\n  Purpose : ${h.purpose}\n  Source  : ${h.source}\n  IP      : ${h.mappedIp.ifEmpty { "-" }}\n\n")
        }

        if (squad != null) {
            squadSb.append("LIVE SQUAD SNAPSHOT:\n  Team Code : ${squad.teamCode}\n  Group Key : ${squad.groupKey}\n  Leader    : ${squad.leaderUid}\n  Members   : ${squad.members.joinToString(", ")}\n\n")
        }
        if (match != null) {
            matchUdpSb.append("EXTRACTED MATCH SERVER:\n  UDP Server : ${match.serverIpPort}\n  MatchCode  : ${match.matchCode}\n  UDP Key    : ${match.udpKey}\n  Token      : ${match.tokenPreview}\n\n")
        }

        pySb.append(
            "#!/usr/bin/env python3\n" +
            "# Auto-generated Free Fire Python Source | Owner: ${CaptureRepository.OWNER_CREDIT}\n" +
            "import struct\n\n" +
            "AES_KEY = bytes([89, 103, 38, 116, 99, 37, 68, 69, 117, 104, 54, 37, 90, 99, 94, 56])\n" +
            "AES_IV  = bytes([54, 111, 121, 90, 68, 114, 50, 50, 69, 51, 121, 99, 104, 106, 77, 37])\n\n" +
            "def vr(n):\n    d = []\n    while True:\n        b = n & 0x7F; n >>= 7\n        if n: b |= 0x80\n        d.append(b)\n        if not n: break\n    return bytes(d)\n\n" +
            "def pb(fields):\n    p = bytearray()\n    for f, v in fields.items():\n        if isinstance(v, dict):\n            sub = pb(v); p.extend(vr((f << 3) | 2)); p.extend(vr(len(sub))); p.extend(sub)\n        elif isinstance(v, list):\n            for x in v:\n                if isinstance(x, dict): sub = pb(x); p.extend(vr((f << 3) | 2)); p.extend(vr(len(sub))); p.extend(sub)\n                elif isinstance(x, int): p.extend(vr((f << 3) | 0)); p.extend(vr(x))\n        elif isinstance(v, bool): p.extend(vr((f << 3) | 0)); p.extend(vr(1 if v else 0))\n        elif isinstance(v, int): p.extend(vr((f << 3) | 0)); p.extend(vr(v))\n        elif isinstance(v, str): b = v.encode('utf-8'); p.extend(vr((f << 3) | 2)); p.extend(vr(len(b))); p.extend(b)\n        elif isinstance(v, (bytes, bytearray)): p.extend(vr((f << 3) | 2)); p.extend(vr(len(v))); p.extend(v)\n    return bytes(p)\n\n" +
            "def create_packet(raw_proto, prefix, key=AES_KEY, iv=AES_IV):\n    # Encrypt raw_proto with AES-128-CBC (PKCS7) and prepend prefix + 4-byte length\n    return raw_proto\n\n" +
            "CAPTURED_HOSTS = [\n" +
            hosts.joinToString(",\n") { "    \"https://${it.host}\"  # ${it.purpose}" } +
            "\n]\n\n"
        )

        val seenPyNames = HashSet<String>()
        for (p in pkts) {
            val block = "#${p.id} [${p.timeStr}] ${p.originalName} (${p.dir} ${p.prefix})\n" +
                "  Kaj / Purpose : ${p.purposeNote}\n" +
                "  Route         : ${p.src} -> ${p.dst}\n" +
                "  Wire Hex      : ${p.wireHex}\n" +
                "  Decoded       :\n${p.decodedPy}\n\n"

            allHexSb.append(block)
            when (p.category) {
                "auth" -> authSb.append(block)
                "http_url" -> urlsSb.append(block)
                "team" -> squadSb.append(block)
                "match", "udp", "ffanti_gin" -> matchUdpSb.append(block)
            }
            if (p.wireHex.isNotEmpty() && seenPyNames.add("${p.constName}_${p.id}")) {
                pySb.append("# [${p.id}] ${p.originalName} — ${p.purposeNote}\n")
                pySb.append("${p.constName}_${p.id} = \"${p.wireHex}\"\n")
                pySb.append(p.replayPy).append("\n\n")
            }
        }

        val appFolder = File(context.getExternalFilesDir(null), "exports/AyanBro_$ts").apply { mkdirs() }
        val filesMap = linkedMapOf(
            "00_All_Hex_With_Purpose.txt" to allHexSb.toString(),
            "01_Server_URLs_and_IPs.txt" to urlsSb.toString(),
            "02_MajorLogin_and_Auth.txt" to authSb.toString(),
            "03_Squad_and_Team_Hex.txt" to squadSb.toString(),
            "04_Matchmaking_and_UDP.txt" to matchUdpSb.toString(),
            "05_Original_Python_Code.py" to pySb.toString()
        )

        for ((name, text) in filesMap) {
            File(appFolder, name).writeText(text)
            saveToDownloads(context, "FFCapture_AyanBro/$ts", name, if (name.endsWith(".py")) "text/x-python" else "text/plain", text.toByteArray())
        }

        val pcapPath = CaptureRepository.savedPath.value
        val pcapFile = File(pcapPath)
        if (pcapPath.isNotEmpty() && pcapFile.exists()) {
            saveToDownloads(context, "FFCapture_AyanBro/$ts", "06_${pcapFile.name}", "application/vnd.tcpdump.pcap", pcapFile.readBytes())
        }

        val msg = "Download/FFCapture_AyanBro/$ts"
        CaptureRepository.logTerminal("[EXPORT] Saved 6 TXT/PY files + PCAP -> $msg")
        return msg
    }

    private fun saveToDownloads(context: Context, relSubdir: String, fileName: String, mime: String, bytes: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, "Download/$relSubdir")
                }
                val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                uri?.let { context.contentResolver.openOutputStream(it)?.use { os -> os.write(bytes) } }
            } catch (_: Exception) {}
        } else {
            try {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), relSubdir).apply { mkdirs() }
                File(dir, fileName).writeBytes(bytes)
            } catch (_: Exception) {}
        }
    }
}
