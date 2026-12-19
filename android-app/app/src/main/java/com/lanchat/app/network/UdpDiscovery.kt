package com.lanchat.app.network

import android.content.Context
import android.net.wifi.WifiManager
import com.lanchat.app.model.DiscoveredRoom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URL

object UdpDiscovery {
    const val DISCOVERY_PORT = 8888
    const val PEER_BEACON_PORT = 8889
    private const val MAGIC_PREFIX = "LANCHAT_HOST|"
    private const val PEER_PREFIX = "CHATLAN_PEER|"
    private const val QUERY_MSG = "LANCHAT_DISCOVER"

    fun getLocalWifiIpAddress(): String {
        val candidates = mutableListOf<Pair<Int, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                if (!intf.isUp || intf.isLoopback) continue
                val name = intf.name.lowercase()
                val addrs = intf.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        if (ip.startsWith("127.")) continue
                        val priority = when {
                            name.startsWith("wlan") || name.startsWith("ap") -> 0
                            ip.startsWith("192.168.") -> 1
                            ip.startsWith("172.") -> 2
                            else -> 3
                        }
                        candidates.add(priority to ip)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return candidates.minByOrNull { it.first }?.second ?: "127.0.0.1"
    }

    private fun getBroadcastAddresses(): List<InetAddress> {
        val list = mutableSetOf<InetAddress>()
        try {
            list.add(InetAddress.getByName("255.255.255.255"))
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val intf = interfaces.nextElement()
                if (!intf.isUp || intf.isLoopback) continue
                for (ia in intf.interfaceAddresses) {
                    ia.broadcast?.let { list.add(it) }
                }
            }
        } catch (_: Exception) {
        }
        return list.toList()
    }

    fun acquireMulticastLock(context: Context): WifiManager.MulticastLock? {
        return try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wm?.createMulticastLock("chatlan_multicast")?.apply {
                setReferenceCounted(true)
                acquire()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun startHostResponder(
        context: Context,
        scope: CoroutineScope,
        hostNameProvider: () -> String,
        port: Int,
        onlineCountProvider: () -> Int
    ): Job {
        return scope.launch(Dispatchers.IO) {
            val lock = acquireMulticastLock(context)
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(DISCOVERY_PORT))
                }
                val buf = ByteArray(1024)
                while (isActive) {
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                    if (msg == QUERY_MSG) {
                        val reply = "$MAGIC_PREFIX${hostNameProvider()}|$port|${onlineCountProvider()}"
                        val replyBytes = reply.toByteArray(Charsets.UTF_8)
                        val replyPacket = DatagramPacket(
                            replyBytes,
                            replyBytes.size,
                            packet.address,
                            packet.port
                        )
                        socket.send(replyPacket)
                    }
                }
            } catch (_: Exception) {
            } finally {
                socket?.close()
                runCatching { if (lock?.isHeld == true) lock.release() }
            }
        }
    }

    fun scanRooms(
        context: Context,
        scope: CoroutineScope,
        port: Int = 8080,
        onRoomFound: (DiscoveredRoom) -> Unit
    ): Job {
        return scope.launch(Dispatchers.IO) {
            val lock = acquireMulticastLock(context)
            // 1. Jalankan UDP Broadcast (global + subnet broadcast)
            val udpJob = launch {
                var socket: DatagramSocket? = null
                try {
                    socket = DatagramSocket()
                    socket.broadcast = true
                    socket.soTimeout = 1000
                    val queryBytes = QUERY_MSG.toByteArray(Charsets.UTF_8)
                    val broadcasts = getBroadcastAddresses()

                    repeat(2) {
                        if (!isActive) return@launch
                        for (bAddr in broadcasts) {
                            runCatching {
                                socket.send(DatagramPacket(queryBytes, queryBytes.size, bAddr, DISCOVERY_PORT))
                            }
                        }
                        val start = System.currentTimeMillis()
                        while (System.currentTimeMillis() - start < 1000 && isActive) {
                            try {
                                val buf = ByteArray(1024)
                                val recv = DatagramPacket(buf, buf.size)
                                socket.receive(recv)
                                val text = String(recv.data, 0, recv.length, Charsets.UTF_8).trim()
                                if (text.startsWith(MAGIC_PREFIX)) {
                                    val parts = text.removePrefix(MAGIC_PREFIX).split("|")
                                    if (parts.size >= 3) {
                                        onRoomFound(
                                            DiscoveredRoom(
                                                hostName = parts[0],
                                                ipAddress = recv.address.hostAddress ?: continue,
                                                port = parts[1].toIntOrNull() ?: port,
                                                onlineCount = parts[2].toIntOrNull() ?: 0
                                            )
                                        )
                                    }
                                }
                            } catch (_: Exception) {
                                break
                            }
                        }
                        delay(250)
                    }
                } catch (_: Exception) {
                } finally {
                    socket?.close()
                }
            }

            // 2. Jalankan TCP Subnet Scan (/24) pada port 8080 sebagai fallback jika router memblokir UDP
            val tcpJob = launch {
                scanTcpSubnet(port, onRoomFound)
            }

            udpJob.join()
            tcpJob.join()
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
    }

    private suspend fun scanTcpSubnet(port: Int, onRoomFound: (DiscoveredRoom) -> Unit) = coroutineScope {
        val localIp = getLocalWifiIpAddress()
        if (localIp == "127.0.0.1") return@coroutineScope
        val parts = localIp.split(".")
        if (parts.size != 4) return@coroutineScope

        val prefixes = mutableListOf("${parts[0]}.${parts[1]}.${parts[2]}")
        if (parts[0] == "10" || parts[0] == "172") {
            val third = parts[2].toIntOrNull()
            if (third != null) {
                for (delta in listOf(-1, 1, -2, 2, -3, 3, -4, 4)) {
                    val t = third + delta
                    if (t in 0..255) prefixes.add("${parts[0]}.${parts[1]}.$t")
                }
            }
        }

        val semaphore = Semaphore(128)
        for (prefix in prefixes) {
            if (!isActive) break
            (1..254).map { lastOctet ->
                async(Dispatchers.IO) {
                    val targetIp = "$prefix.$lastOctet"
                    if (targetIp == localIp) return@async
                    semaphore.withPermit {
                        var sock: Socket? = null
                        try {
                            sock = Socket()
                            sock.connect(InetSocketAddress(targetIp, port), 550)
                            sock.close()

                            val conn = (URL("http://$targetIp:$port/api/ping").openConnection() as HttpURLConnection).apply {
                                connectTimeout = 800
                                readTimeout = 800
                            }
                            if (conn.responseCode == 200) {
                                val body = conn.inputStream.bufferedReader().readText()
                                val json = JSONObject(body)
                                val appTag = json.optString("app")
                                if (appTag == "RDAMessenger" || appTag == "ChatLAN") {
                                    onRoomFound(
                                        DiscoveredRoom(
                                            hostName = json.optString("hostName", "RDA Messenger"),
                                            ipAddress = targetIp,
                                            port = port,
                                            onlineCount = json.optInt("online", 0),
                                            hostStartedAt = json.optLong("hostStartedAt", Long.MAX_VALUE)
                                        )
                                    )
                                }
                            }
                        } catch (_: Exception) {
                        } finally {
                            runCatching { sock?.close() }
                        }
                    }
                }
            }.awaitAll()
        }
    }

    fun startPeerBeacon(
        scope: CoroutineScope,
        userIdProvider: () -> String,
        nameProvider: () -> String,
        avatarProvider: () -> String,
        port: Int = 8080
    ): Job {
        return scope.launch(Dispatchers.IO) {
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket().apply { broadcast = true }
                while (isActive) {
                    val uid = userIdProvider()
                    val uname = nameProvider().replace("|", " ")
                    val uav = avatarProvider().replace("|", "")
                    if (uid.isNotBlank() && uname.isNotBlank()) {
                        val payload = "$PEER_PREFIX$uid|$uname|$uav|$port".toByteArray(Charsets.UTF_8)
                        for (bAddr in getBroadcastAddresses()) {
                            runCatching {
                                socket.send(DatagramPacket(payload, payload.size, bAddr, PEER_BEACON_PORT))
                            }
                        }
                    }
                    delay(4000)
                }
            } catch (_: Exception) {
            } finally {
                socket?.close()
            }
        }
    }

    fun startPeerListener(
        context: Context,
        scope: CoroutineScope,
        onPeerSeen: (userId: String, name: String, avatarUrl: String, ip: String, port: Int) -> Unit
    ): Job {
        return scope.launch(Dispatchers.IO) {
            val lock = acquireMulticastLock(context)
            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(PEER_BEACON_PORT))
                }
                val buf = ByteArray(2048)
                while (isActive) {
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val text = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                    if (text.startsWith(PEER_PREFIX)) {
                        val parts = text.removePrefix(PEER_PREFIX).split("|")
                        if (parts.size >= 4) {
                            val ip = packet.address.hostAddress ?: continue
                            val port = parts[3].toIntOrNull() ?: 8080
                            onPeerSeen(parts[0], parts[1], parts[2], ip, port)
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                socket?.close()
                runCatching { if (lock?.isHeld == true) lock.release() }
            }
        }
    }
}
