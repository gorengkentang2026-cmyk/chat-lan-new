package com.lanchat.app.network

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.core.content.ContextCompat
import com.lanchat.app.model.ChatGroup
import com.lanchat.app.model.ChatMessage
import com.lanchat.app.model.ChatUser
import com.lanchat.app.storage.ChatStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

object ChatClientManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wsClient: WebSocketClient? = null
    private var scanJob: Job? = null
    private var peerBeaconJob: Job? = null
    private var peerListenerJob: Job? = null
    val peerIpByUserId = java.util.concurrent.ConcurrentHashMap<String, String>()

    var userId: String = ""
    var deviceId: String = ""
    var displayName: String = ""
    var avatarUriString: String = ""
    var uploadedAvatarUrl: String = ""

    var hostIp: String = "127.0.0.1"
    var shareIp: String = "127.0.0.1"
    var port: Int = 8080
    var isHost: Boolean = false
    @Volatile var isConnected: Boolean = false
    @Volatile var isConnecting: Boolean = false
    @Volatile var isAppInForeground: Boolean = false
    var isAppUnlocked: Boolean = false
    var activeChatRoomId: String? = null
    @Volatile var pendingIncomingCall: JSONObject? = null

    val onlineUsers = java.util.concurrent.CopyOnWriteArrayList<ChatUser>()
    val knownUsers = java.util.concurrent.CopyOnWriteArrayList<ChatUser>()
    val hiddenContactIds = java.util.concurrent.CopyOnWriteArraySet<String>()
    val groupsList = java.util.concurrent.CopyOnWriteArrayList<ChatGroup>()
    val unlockedGroupIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val localGroupPins = java.util.concurrent.ConcurrentHashMap<String, String>()
    val messagesByRoom = java.util.concurrent.ConcurrentHashMap<String, MutableList<ChatMessage>>()
    val unreadByRoom = java.util.concurrent.ConcurrentHashMap<String, Int>()

    interface Listener {
        fun onStateUpdated()
        fun onNewMessage(msg: ChatMessage)
        fun onStatusChanged(statusText: String)
        fun onError(message: String)
        fun onPinResult(groupId: String, ok: Boolean) {}
        fun onCallSignal(json: JSONObject) {}
        fun onCallAudio(fromUserId: String, base64Pcm: String) {}
    }

    fun isMemberOfGroup(groupId: String): Boolean {
        if (!groupId.startsWith("grp_")) return true
        val grp = groupsList.firstOrNull { it.id == groupId } ?: return false
        return grp.adminId == userId || grp.members.contains(userId)
    }

    fun saveDraft(context: Context, roomId: String, text: String) {
        val prefs = context.getSharedPreferences("chatlan_drafts", Context.MODE_PRIVATE)
        if (text.isBlank()) {
            prefs.edit().remove("draft_$roomId").apply()
        } else {
            prefs.edit().putString("draft_$roomId", text).apply()
        }
    }

    fun getDraft(context: Context, roomId: String): String {
        val prefs = context.getSharedPreferences("chatlan_drafts", Context.MODE_PRIVATE)
        return prefs.getString("draft_$roomId", "") ?: ""
    }

    fun sendDeleteMessage(context: Context, roomId: String, messageId: String) {
        if (messageId.isBlank()) return
        markMessageDeletedLocally(context, roomId, messageId)
        val payload = JSONObject().apply {
            put("type", "delete_message")
            put("messageId", messageId)
            put("roomId", roomId)
        }.toString()
        sendRawJson(payload)
    }

    private fun markMessageDeletedLocally(context: Context, roomId: String, messageId: String) {
        val list = messagesByRoom[roomId]
        if (list != null) {
            val idx = list.indexOfFirst { it.id == messageId }
            if (idx >= 0) {
                list[idx] = list[idx].copy(
                    text = "🚫 Pesan ini telah dihapus",
                    imageUrl = "",
                    videoUrl = "",
                    fileUrl = "",
                    fileName = "",
                    sticker = "",
                    replyToId = "",
                    replyToName = "",
                    replyToText = "",
                    reactions = emptyMap()
                )
            }
        }
        ChatStorage.saveMessages(context, messagesByRoom)
        listeners.forEach { it.onStateUpdated() }
    }

    private val listeners = java.util.concurrent.CopyOnWriteArraySet<Listener>()

    fun addListener(l: Listener) {
        listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    val serverBaseUrl: String
        get() = "http://$hostIp:$port"

    val shareWebUrl: String
        get() = "http://$shareIp:$port"

    fun initFromStorage(
        context: Context,
        uid: String,
        devId: String,
        name: String,
        avatarUri: String
    ) {
        userId = uid
        deviceId = devId
        displayName = name
        avatarUriString = avatarUri
        if (uploadedAvatarUrl.isBlank()) {
            uploadedAvatarUrl = context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
                .getString("uploaded_avatar_url", "") ?: ""
        }

        if (messagesByRoom.isEmpty()) {
            messagesByRoom.putAll(ChatStorage.loadMessages(context))
        }
        if (groupsList.isEmpty()) {
            groupsList.addAll(ChatStorage.loadGroups(context))
        }
        if (knownUsers.isEmpty()) {
            knownUsers.addAll(ChatStorage.loadKnownUsers(context))
        }
        val savedHidden = context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
            .getStringSet("hidden_contacts", emptySet()) ?: emptySet()
        hiddenContactIds.addAll(savedHidden)

        bindProcessToWifi(context.applicationContext)
        startPeerSync(context.applicationContext)
        NotificationHelper.ensureChannel(context.applicationContext)
    }

    private var wifiCallbackRegistered = false
    @Volatile private var wifiWasLost = false
    private var reconnectFailCount = 0

    private fun bindProcessToWifi(appCtx: Context) {
        runCatching {
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            @Suppress("DEPRECATION")
            val wifiNet = cm.allNetworks.firstOrNull { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            }
            if (wifiNet != null) {
                cm.bindProcessToNetwork(wifiNet)
            }
            if (wifiCallbackRegistered) return
            wifiCallbackRegistered = true
            val req = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    runCatching { cm.bindProcessToNetwork(network) }
                    if (wifiWasLost) {
                        wifiWasLost = false
                        scope.launch {
                            delay(1500)
                            val myIp = UdpDiscovery.getLocalWifiIpAddress()
                            if (isHost && onlineUsers.size <= 1) {
                                var switched = false
                                val job = UdpDiscovery.scanRooms(appCtx, scope, port) { room ->
                                    if (!switched && room.ipAddress != myIp && room.ipAddress != "127.0.0.1") {
                                        switched = true
                                        scope.launch {
                                            connectToHost(appCtx, room.ipAddress, isHostMode = false, shareAddress = room.ipAddress, force = true)
                                        }
                                    }
                                }
                                job.join()
                                if (!switched && isHost) {
                                    shareIp = myIp
                                    notifyStatus("● Host WiFi ($shareIp)")
                                }
                            } else if (!isConnected && !isConnecting) {
                                val prefs = appCtx.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
                                val locked = if (prefs.getBoolean("is_ip_locked", false)) prefs.getString("locked_ip", null) else null
                                autoConnectOrHost(appCtx, locked)
                            }
                        }
                    }
                }
                override fun onLost(network: Network) {
                    wifiWasLost = true
                    runCatching { cm.bindProcessToNetwork(null) }
                }
            })
        }
    }

    fun ensureBackgroundServerRunning(context: Context) {
        val appCtx = context.applicationContext
        if (ServerHolder.localServer == null) {
            runCatching {
                val svcIntent = Intent(appCtx, ChatHostService::class.java).apply {
                    action = ChatHostService.ACTION_START
                    putExtra(ChatHostService.EXTRA_ROOM_NAME, "RDA Messenger ($displayName)")
                    putExtra(ChatHostService.EXTRA_PORT, port)
                }
                ContextCompat.startForegroundService(appCtx, svcIntent)
            }
        }
    }

    private fun startPeerSync(appCtx: Context) {
        if (peerBeaconJob?.isActive != true) {
            peerBeaconJob = UdpDiscovery.startPeerBeacon(
                scope = scope,
                userIdProvider = { userId },
                nameProvider = { displayName },
                avatarProvider = { uploadedAvatarUrl },
                port = port
            )
        }
        if (peerListenerJob?.isActive != true) {
            peerListenerJob = UdpDiscovery.startPeerListener(appCtx, scope) { uid, name, avatarUrl, ip, _ ->
                if (uid == userId || uid.isBlank()) return@startPeerListener
                peerIpByUserId[uid] = ip
                val u = ChatUser(userId = uid, name = name, avatarUrl = avatarUrl, platform = "android")
                val oIdx = onlineUsers.indexOfFirst { it.userId == uid }
                if (oIdx >= 0) onlineUsers[oIdx] = u else onlineUsers.add(u)
                val kIdx = knownUsers.indexOfFirst { it.userId == uid }
                if (kIdx >= 0) {
                    val prevAv = knownUsers[kIdx].avatarUrl
                    knownUsers[kIdx] = if (avatarUrl.isBlank() && prevAv.isNotBlank()) {
                        u.copy(avatarUrl = prevAv)
                    } else u
                } else {
                    knownUsers.add(u)
                }
                ChatStorage.saveKnownUsers(appCtx, knownUsers)
                scope.launch { listeners.forEach { it.onStateUpdated() } }
            }
        }
    }

    fun onIncomingP2pMessage(context: Context, json: JSONObject) {
        scope.launch {
            handleServerMessage(context.applicationContext, json.toString())
        }
    }

    fun autoConnectOrHost(context: Context, lockedIp: String? = null) {
        if (isConnected || isConnecting) return
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)

        if (!lockedIp.isNullOrBlank()) {
            connectToHost(appCtx, lockedIp, isHostMode = false, shareAddress = lockedIp)
            return
        }

        val lastMode = prefs.getString("last_mode", "") ?: ""
        val lastHostIp = prefs.getString("last_host_ip", "") ?: ""

        notifyStatus("Mencari perangkat di WiFi...")
        scanJob?.cancel()
        val found = java.util.concurrent.atomic.AtomicBoolean(false)
        scanJob = scope.launch(Dispatchers.IO) {
            if (lastMode == "client" && lastHostIp.isNotBlank() && lastHostIp != "127.0.0.1") {
                val quickOk = runCatching {
                    val conn = (java.net.URL("http://$lastHostIp:$port/api/ping").openConnection() as java.net.HttpURLConnection).apply {
                        connectTimeout = 1500
                        readTimeout = 1500
                    }
                    if (conn.responseCode == 200) {
                        val appTag = JSONObject(conn.inputStream.bufferedReader().readText()).optString("app")
                        appTag == "RDAMessenger"
                    } else false
                }.getOrDefault(false)
                if (quickOk && found.compareAndSet(false, true) && !isConnected && !isConnecting) {
                    connectToHost(appCtx, lastHostIp, isHostMode = false, shareAddress = lastHostIp, force = true)
                    return@launch
                }
            }

            val innerScan = UdpDiscovery.scanRooms(appCtx, this, port) { room ->
                if (found.compareAndSet(false, true) && !isConnected && !isConnecting) {
                    isConnecting = true
                    prefs.edit()
                        .putString("last_mode", "client")
                        .putString("last_host_ip", room.ipAddress)
                        .apply()
                    scope.launch {
                        connectToHost(appCtx, room.ipAddress, isHostMode = false, shareAddress = room.ipAddress, force = true)
                    }
                }
            }
            innerScan.join()
            if (!found.get() && !isConnected && !isConnecting) {
                // Cek juga IP peer yang sudah terdengar lewat UDP beacon sebelum memutuskan jadi Host
                for (peerIp in peerIpByUserId.values.distinct()) {
                    val ok = runCatching {
                        val conn = (java.net.URL("http://$peerIp:$port/api/ping").openConnection() as java.net.HttpURLConnection).apply {
                            connectTimeout = 1000
                            readTimeout = 1000
                        }
                        if (conn.responseCode == 200) {
                            val appTag = JSONObject(conn.inputStream.bufferedReader().readText()).optString("app")
                            appTag == "RDAMessenger"
                        } else false
                    }.getOrDefault(false)
                    if (ok && found.compareAndSet(false, true) && !isConnected && !isConnecting) {
                        connectToHost(appCtx, peerIp, isHostMode = false, shareAddress = peerIp, force = true)
                        return@launch
                    }
                }
            }
            if (!found.get() && !isConnected && !isConnecting) {
                startAsHost(appCtx)
            }
        }
    }

    fun startAsHost(context: Context, customShareIp: String? = null) {
        val appCtx = context.applicationContext
        val localIp = customShareIp?.takeIf { it.isNotBlank() } ?: UdpDiscovery.getLocalWifiIpAddress()

        val svcIntent = Intent(appCtx, ChatHostService::class.java).apply {
            action = ChatHostService.ACTION_START
            putExtra(ChatHostService.EXTRA_ROOM_NAME, "chatroomalluser ($displayName)")
            putExtra(ChatHostService.EXTRA_PORT, port)
        }
        ContextCompat.startForegroundService(appCtx, svcIntent)

        appCtx.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE).edit()
            .putString("last_mode", "host")
            .putString("last_host_ip", "127.0.0.1")
            .apply()

        scope.launch {
            delay(350)
            connectToHost(appCtx, "127.0.0.1", isHostMode = true, shareAddress = localIp, force = true)
        }
    }

    fun connectToHost(context: Context, targetIp: String, isHostMode: Boolean, shareAddress: String, force: Boolean = false) {
        if (!force && (isConnected || isConnecting)) return
        isConnecting = true
        val appCtx = context.applicationContext
        if (!isHostMode) {
            runCatching { appCtx.stopService(Intent(appCtx, ChatHostService::class.java)) }
            if (targetIp != "127.0.0.1") {
                appCtx.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE).edit()
                    .putString("last_mode", "client")
                    .putString("last_host_ip", targetIp)
                    .apply()
            }
        }
        hostIp = targetIp
        isHost = isHostMode
        shareIp = shareAddress
        wsClient?.disconnect()

        notifyStatus(if (isHostMode) "Menyiapkan Host WiFi..." else "Menghubungkan ke $targetIp...")

        wsClient = WebSocketClient(
            host = hostIp,
            port = port,
            onConnected = {
                isConnecting = false
                isConnected = true
                reconnectFailCount = 0
                scope.launch {
                    notifyStatus(if (isHost) "● Host WiFi ($shareIp)" else "● Terhubung ke $hostIp")
                    if (avatarUriString.isNotBlank() && uploadedAvatarUrl.isBlank()) {
                        val uploaded = ImageUploader.uploadImageUri(
                            appCtx,
                            serverBaseUrl,
                            android.net.Uri.parse(avatarUriString),
                            400
                        )
                        if (uploaded != null) uploadedAvatarUrl = uploaded
                    }
                    val joinJson = JSONObject().apply {
                        put("type", "join")
                        put("userId", userId)
                        put("deviceId", deviceId)
                        put("name", displayName)
                        put("avatarUrl", uploadedAvatarUrl)
                        put("platform", "android")
                    }.toString()
                    wsClient?.send(scope, joinJson)
                    flushPendingMessages(appCtx)
                    if (isHost) {
                        scope.launch {
                            delay(3500)
                            var checks = 0
                            while (isHost && isConnected && (onlineUsers.size <= 2 || checks < 15)) {
                                checks++
                                val myLocalIp = UdpDiscovery.getLocalWifiIpAddress()
                                val myStartedAt = ServerHolder.localServer?.hostStartedAt ?: System.currentTimeMillis()
                                var switched = false
                                val job = UdpDiscovery.scanRooms(appCtx, scope, port) { room ->
                                    if (!switched && room.ipAddress != myLocalIp && room.ipAddress != "127.0.0.1") {
                                        val myCount = onlineUsers.size
                                        val shouldStepDown = room.onlineCount > myCount ||
                                            (room.onlineCount == myCount && room.hostStartedAt < myStartedAt) ||
                                            (room.onlineCount == myCount && room.hostStartedAt == myStartedAt && room.ipAddress < myLocalIp)
                                        if (shouldStepDown) {
                                            switched = true
                                            scope.launch {
                                                connectToHost(appCtx, room.ipAddress, isHostMode = false, shareAddress = room.ipAddress, force = true)
                                            }
                                        }
                                    }
                                }
                                job.join()
                                if (switched || !isHost) break
                                delay(15000)
                            }
                        }
                    }
                }
            },
            onMessage = { raw ->
                scope.launch { handleServerMessage(appCtx, raw) }
            },
            onDisconnected = {
                isConnecting = false
                isConnected = false
                reconnectFailCount++
                scope.launch {
                    notifyStatus(if (isHost) "Menjaga Host WiFi..." else "Menyambung ulang...")
                    delay(2000)
                    if (!isConnected && !isConnecting) {
                        val prefs = appCtx.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
                        val locked = if (prefs.getBoolean("is_ip_locked", false)) {
                            prefs.getString("locked_ip", null)
                        } else null
                        if (isHost) {
                            startAsHost(appCtx, shareIp)
                        } else if (!locked.isNullOrBlank()) {
                            connectToHost(appCtx, locked, isHostMode = false, shareAddress = locked)
                        } else if (hostIp != "127.0.0.1" && reconnectFailCount <= 6) {
                            connectToHost(appCtx, hostIp, isHostMode = false, shareAddress = hostIp)
                        } else {
                            reconnectFailCount = 0
                            autoConnectOrHost(appCtx, null)
                        }
                    }
                }
            }
        )
        wsClient?.connect(scope)
    }

    fun sendRawJson(jsonString: String) {
        wsClient?.send(scope, jsonString)
    }

    private fun buildChatPayload(msg: ChatMessage, targetUserId: String): String {
        return JSONObject().apply {
            put("type", "chat")
            put("id", msg.id)
            put("roomId", msg.roomId)
            put("targetUserId", targetUserId)
            put("userId", msg.userId)
            put("name", msg.name)
            put("avatarUrl", msg.avatarUrl)
            put("text", msg.text)
            put("imageUrl", msg.imageUrl)
            put("videoUrl", msg.videoUrl)
            put("fileUrl", msg.fileUrl)
            put("fileName", msg.fileName)
            put("sticker", msg.sticker)
            put("replyToId", msg.replyToId)
            put("replyToName", msg.replyToName)
            put("replyToText", msg.replyToText)
            put("timestamp", msg.timestamp)
        }.toString()
    }

    private fun flushPendingMessages(appCtx: Context) {
        scope.launch {
            delay(1200)
            if (!isConnected) return@launch
            var updated = false
            val snapshot = messagesByRoom.entries.toList()
            for ((roomId, list) in snapshot) {
                val targetUserId = if (roomId.startsWith("dm_")) {
                    roomId.removePrefix("dm_").split("__").firstOrNull { it != userId } ?: ""
                } else {
                    ""
                }
                val size = list.size
                for (i in 0 until size) {
                    if (!isConnected || i >= list.size) break
                    val msg = list[i]
                    if (msg.userId == userId && msg.status == "pending") {
                        val payload = buildChatPayload(msg, targetUserId)
                        wsClient?.send(scope, payload)
                        list[i] = msg.copy(status = "sent")
                        updated = true
                    }
                }
            }
            if (updated) {
                ChatStorage.saveMessages(appCtx, messagesByRoom)
                listeners.forEach { it.onStateUpdated() }
            }
        }
    }

    fun sendChatMessage(context: Context, msg: ChatMessage, targetUserId: String) {
        val list = messagesByRoom.getOrPut(msg.roomId) { mutableListOf() }
        if (list.any { it.id == msg.id }) return
        val pendingMsg = msg.copy(status = "pending")
        list.add(pendingMsg)
        ChatStorage.saveMessages(context.applicationContext, messagesByRoom)
        listeners.forEach { it.onNewMessage(pendingMsg); it.onStateUpdated() }

        val payload = buildChatPayload(msg, targetUserId)
        if (isConnected) {
            sendRawJson(payload)
        }

        // Direct P2P delivery to peer IP(s) so DM and Group messages deliver reliably even if Host changed
        val targetIps = if (targetUserId.isNotBlank()) {
            listOfNotNull(peerIpByUserId[targetUserId])
        } else {
            peerIpByUserId.values.toList()
        }
        if (targetIps.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                targetIps.forEach { peerIp ->
                    runCatching {
                        val conn = (java.net.URL("http://$peerIp:$port/api/p2p-msg").openConnection() as java.net.HttpURLConnection).apply {
                            requestMethod = "POST"
                            doOutput = true
                            connectTimeout = 4000
                            readTimeout = 4000
                            setRequestProperty("Content-Type", "application/json")
                        }
                        conn.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                        if (conn.responseCode in 200..299) {
                            val idx = list.indexOfFirst { it.id == msg.id }
                            if (idx >= 0 && list[idx].status == "pending") {
                                list[idx] = list[idx].copy(status = "sent")
                                ChatStorage.saveMessages(context.applicationContext, messagesByRoom)
                                scope.launch { listeners.forEach { it.onStateUpdated() } }
                            }
                        }
                    }
                }
            }
        }
    }

    fun markRoomAsRead(roomId: String) {
        if (!isConnected || roomId.isBlank()) return
        val payload = JSONObject().apply {
            put("type", "mark_read")
            put("roomId", roomId)
        }.toString()
        sendRawJson(payload)
    }

    fun createGroupManually(context: Context, groupName: String, avatarUrl: String = "", pin: String = "") {
        val clean = groupName.trim()
        if (clean.isEmpty()) return
        val existing = groupsList.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        val groupId = existing?.id ?: "grp_${java.util.UUID.randomUUID().toString().take(8)}"
        if (existing == null) {
            groupsList.add(ChatGroup(groupId, clean, avatarUrl, adminId = userId, hasPin = pin.isNotEmpty(), members = listOf(userId)))
            if (pin.isNotEmpty()) {
                localGroupPins[groupId] = pin.trim()
                unlockedGroupIds.remove(groupId)
            }
            ChatStorage.saveGroups(context.applicationContext, groupsList)
            listeners.forEach { it.onStateUpdated() }
        }
        val payload = JSONObject().apply {
            put("type", "create_group")
            put("id", groupId)
            put("name", clean)
            put("avatarUrl", avatarUrl)
            put("pin", pin)
        }.toString()
        sendRawJson(payload)
    }

    fun verifyGroupPin(groupId: String, pin: String) {
        val clean = pin.trim()
        val localPin = localGroupPins[groupId]
        if (!isConnected && !localPin.isNullOrEmpty() && localPin == clean) {
            unlockedGroupIds.add(groupId)
            listeners.forEach { it.onPinResult(groupId, true) }
            return
        }
        val payload = JSONObject().apply {
            put("type", "verify_group_pin")
            put("groupId", groupId)
            put("pin", clean)
        }.toString()
        sendRawJson(payload)
    }

    fun inviteToGroup(groupId: String, targetUserId: String) {
        val idx = groupsList.indexOfFirst { it.id == groupId }
        val grp = if (idx >= 0) groupsList[idx] else null
        if (idx >= 0 && grp != null) {
            if (!grp.members.contains(targetUserId)) {
                groupsList[idx] = grp.copy(members = grp.members + targetUserId)
                listeners.forEach { it.onStateUpdated() }
            }
        }
        val payload = JSONObject().apply {
            put("type", "invite_to_group")
            put("groupId", groupId)
            put("targetUserId", targetUserId)
            if (grp != null) {
                put("groupName", grp.name)
                put("avatarUrl", grp.avatarUrl)
                put("hasPin", grp.hasPin)
            }
        }.toString()
        sendRawJson(payload)
    }

    fun updateDisplayName(context: Context, firstName: String, lastName: String) {
        val fullName = "$firstName $lastName".trim()
        if (fullName.isEmpty()) return
        displayName = fullName
        context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE).edit()
            .putString("first_name", firstName)
            .putString("last_name", lastName)
            .apply()
        val payload = JSONObject().apply {
            put("type", "update_profile")
            put("userId", userId)
            put("name", displayName)
            put("avatarUrl", uploadedAvatarUrl)
        }.toString()
        sendRawJson(payload)
        listeners.forEach { it.onStateUpdated() }
    }

    fun updateGroupAvatar(context: Context, groupId: String, avatarUrl: String) {
        val idx = groupsList.indexOfFirst { it.id == groupId }
        if (idx >= 0) {
            groupsList[idx] = groupsList[idx].copy(avatarUrl = avatarUrl)
            ChatStorage.saveGroups(context.applicationContext, groupsList)
            listeners.forEach { it.onStateUpdated() }
        }
        val payload = JSONObject().apply {
            put("type", "update_group")
            put("groupId", groupId)
            put("avatarUrl", avatarUrl)
            if (avatarUrl.isEmpty()) put("clearAvatar", true)
        }.toString()
        sendRawJson(payload)
    }

    fun removeFromGroup(context: Context, groupId: String, targetUserId: String) {
        val idx = groupsList.indexOfFirst { it.id == groupId }
        if (idx >= 0) {
            val g = groupsList[idx]
            groupsList[idx] = g.copy(members = g.members.filter { it != targetUserId })
            ChatStorage.saveGroups(context.applicationContext, groupsList)
            listeners.forEach { it.onStateUpdated() }
        }
        val payload = JSONObject().apply {
            put("type", "remove_from_group")
            put("groupId", groupId)
            put("targetUserId", targetUserId)
        }.toString()
        sendRawJson(payload)
    }

    fun updateGroupAccessPin(context: Context, groupId: String, pin: String) {
        val cleanPin = pin.trim()
        if (cleanPin.isNotEmpty()) {
            localGroupPins[groupId] = cleanPin
            unlockedGroupIds.remove(groupId)
        } else {
            localGroupPins.remove(groupId)
            unlockedGroupIds.remove(groupId)
        }
        val idx = groupsList.indexOfFirst { it.id == groupId }
        if (idx >= 0) {
            val g = groupsList[idx]
            groupsList[idx] = g.copy(
                hasPin = cleanPin.isNotEmpty(),
                members = if (cleanPin.isNotEmpty()) listOf(g.adminId) else g.members
            )
            ChatStorage.saveGroups(context.applicationContext, groupsList)
            listeners.forEach { it.onStateUpdated() }
        }
        val payload = JSONObject().apply {
            put("type", "update_group")
            put("groupId", groupId)
            put("updatePin", true)
            put("pin", cleanPin)
        }.toString()
        sendRawJson(payload)
    }

    fun updateGroupName(context: Context, groupId: String, newName: String) {
        val clean = newName.trim()
        if (clean.isEmpty()) return
        val idx = groupsList.indexOfFirst { it.id == groupId }
        if (idx >= 0) {
            groupsList[idx] = groupsList[idx].copy(name = clean)
            ChatStorage.saveGroups(context.applicationContext, groupsList)
            listeners.forEach { it.onStateUpdated() }
        }
        val payload = JSONObject().apply {
            put("type", "update_group")
            put("groupId", groupId)
            put("name", clean)
        }.toString()
        sendRawJson(payload)
    }

    fun promoteGroupAdmin(context: Context, groupId: String, targetUserId: String) {
        val idx = groupsList.indexOfFirst { it.id == groupId }
        if (idx >= 0) {
            val g = groupsList[idx]
            val newMembers = if (g.members.contains(targetUserId)) g.members else (g.members + targetUserId)
            groupsList[idx] = g.copy(adminId = targetUserId, members = newMembers)
            ChatStorage.saveGroups(context.applicationContext, groupsList)
            listeners.forEach { it.onStateUpdated() }
        }
        val payload = JSONObject().apply {
            put("type", "promote_group_admin")
            put("groupId", groupId)
            put("targetUserId", targetUserId)
        }.toString()
        sendRawJson(payload)
    }

    fun deleteGroup(context: Context, groupId: String) {
        if (groupId == "general") return
        groupsList.removeAll { it.id == groupId }
        messagesByRoom.remove(groupId)
        unreadByRoom.remove(groupId)
        ChatStorage.saveGroups(context.applicationContext, groupsList)
        ChatStorage.saveMessages(context.applicationContext, messagesByRoom)
        listeners.forEach { it.onStateUpdated() }

        val payload = JSONObject().apply {
            put("type", "delete_group")
            put("groupId", groupId)
        }.toString()
        sendRawJson(payload)
    }

    fun clearRoomHistory(context: Context, roomId: String) {
        messagesByRoom.remove(roomId)
        unreadByRoom[roomId] = 0
        ChatStorage.saveMessages(context.applicationContext, messagesByRoom)
        listeners.forEach { it.onStateUpdated() }
    }

    fun deleteContact(context: Context, targetUserId: String) {
        hiddenContactIds.add(targetUserId)
        context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE).edit()
            .putStringSet("hidden_contacts", hiddenContactIds.toSet())
            .apply()
        onlineUsers.removeAll { it.userId == targetUserId }
        knownUsers.removeAll { it.userId == targetUserId }
        val dmId = getDmRoomId(userId, targetUserId)
        messagesByRoom.remove(dmId)
        unreadByRoom.remove(dmId)
        ChatStorage.overwriteKnownUsers(context.applicationContext, knownUsers)
        ChatStorage.saveMessages(context.applicationContext, messagesByRoom)
        listeners.forEach { it.onStateUpdated() }
    }

    fun addManualContact(context: Context, contactName: String, contactIdOrIp: String) {
        val cleanName = contactName.trim()
        val cleanId = contactIdOrIp.trim().ifEmpty { "manual_${System.currentTimeMillis()}" }
        if (cleanName.isEmpty()) return
        if (hiddenContactIds.remove(cleanId)) {
            context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE).edit()
                .putStringSet("hidden_contacts", hiddenContactIds.toSet())
                .apply()
        }
        val newUser = ChatUser(userId = cleanId, name = cleanName, avatarUrl = "", platform = "manual")
        val idx = knownUsers.indexOfFirst { it.userId == cleanId }
        if (idx >= 0) knownUsers[idx] = newUser else knownUsers.add(newUser)
        ChatStorage.overwriteKnownUsers(context.applicationContext, knownUsers)
        listeners.forEach { it.onStateUpdated() }
    }

    fun clearUnread(roomId: String) {
        unreadByRoom[roomId] = 0
        listeners.forEach { it.onStateUpdated() }
    }

    private fun notifyStatus(status: String) {
        scope.launch {
            listeners.forEach { it.onStatusChanged(status) }
        }
    }

    private fun handleServerMessage(context: Context, raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (json.optString("type")) {
            "error" -> {
                val msg = json.optString("message")
                listeners.forEach { it.onError(msg) }
            }
            "history" -> {
                parseGroups(context, json.optJSONArray("groups"))
                parseUsers(context, json.optJSONArray("users"))
                parseAllAccounts(context, json.optJSONArray("allAccounts"))
                val arr = json.optJSONArray("messages")
                if (arr != null) {
                    val touchedRooms = mutableSetOf<String>()
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val msg = ChatStorage.jsonToMessage(o)
                        if (msg.roomId.startsWith("grp_") && !isMemberOfGroup(msg.roomId)) continue
                        val list = messagesByRoom.getOrPut(msg.roomId) { mutableListOf() }
                        val idx = if (msg.id.isNotBlank()) list.indexOfFirst { it.id == msg.id } else -1
                        if (idx >= 0) {
                            list[idx] = msg
                        } else {
                            list.add(msg)
                        }
                        touchedRooms.add(msg.roomId)
                    }
                    touchedRooms.forEach { rId ->
                        messagesByRoom[rId]?.sortBy { it.timestamp }
                    }
                    ChatStorage.saveMessages(context, messagesByRoom)
                }
                listeners.forEach { it.onStateUpdated() }
            }
            "all_accounts" -> {
                parseAllAccounts(context, json.optJSONArray("accounts"))
                listeners.forEach { it.onStateUpdated() }
            }
            "pin_verified" -> {
                val gId = json.optString("groupId", "")
                val ok = json.optBoolean("ok", false)
                if (ok && gId.isNotBlank()) unlockedGroupIds.add(gId)
                listeners.forEach { it.onPinResult(gId, ok) }
            }
            "groups" -> {
                parseGroups(context, json.optJSONArray("groups"))
                listeners.forEach { it.onStateUpdated() }
            }
            "delete_group" -> {
                val gId = json.optString("groupId", "")
                if (gId.isNotEmpty() && gId != "general") {
                    groupsList.removeAll { it.id == gId }
                    messagesByRoom.remove(gId)
                    ChatStorage.saveGroups(context, groupsList)
                    ChatStorage.saveMessages(context, messagesByRoom)
                    listeners.forEach { it.onStateUpdated() }
                }
            }
            "users" -> {
                parseUsers(context, json.optJSONArray("users"))
                listeners.forEach { it.onStateUpdated() }
            }
            "chat" -> {
                val msg = ChatStorage.jsonToMessage(json).copy(status = "sent")
                if (msg.roomId.startsWith("grp_") && !isMemberOfGroup(msg.roomId)) {
                    return
                }
                val list = messagesByRoom.getOrPut(msg.roomId) { mutableListOf() }
                val existingIdx = if (msg.id.isNotBlank()) list.indexOfFirst { it.id == msg.id } else -1
                val isBrandNewIncoming = existingIdx < 0 && msg.userId != userId
                if (existingIdx >= 0) {
                    val prev = list[existingIdx]
                    val mergedReadBy = if (msg.readBy.isNotEmpty()) msg.readBy else prev.readBy
                    list[existingIdx] = msg.copy(
                        readBy = mergedReadBy,
                        status = if (mergedReadBy.isNotEmpty()) "read" else "sent"
                    )
                } else {
                    list.add(msg)
                }
                ChatStorage.saveMessages(context, messagesByRoom)
                if (msg.roomId == activeChatRoomId && msg.userId != userId && isAppInForeground) {
                    markRoomAsRead(msg.roomId)
                } else if (isBrandNewIncoming) {
                    if (msg.roomId != activeChatRoomId) {
                        unreadByRoom[msg.roomId] = (unreadByRoom[msg.roomId] ?: 0) + 1
                    }
                    if (!isAppInForeground || msg.roomId != activeChatRoomId) {
                        NotificationHelper.showChatNotification(context, msg)
                    }
                }
                listeners.forEach {
                    it.onNewMessage(msg)
                    it.onStateUpdated()
                }
            }
            "messages_read" -> {
                val rId = json.optString("roomId", "")
                val readerId = json.optString("readerId", "")
                val idsArr = json.optJSONArray("messageIds")
                val idSet = mutableSetOf<String>()
                if (idsArr != null) {
                    for (i in 0 until idsArr.length()) idSet.add(idsArr.optString(i))
                }
                val list = messagesByRoom[rId]
                if (list != null && readerId.isNotEmpty()) {
                    var changed = false
                    for (i in list.indices) {
                        val m = list[i]
                        if ((idSet.isEmpty() || idSet.contains(m.id)) && !m.readBy.contains(readerId)) {
                            list[i] = m.copy(readBy = m.readBy + readerId, status = "read")
                            changed = true
                        }
                    }
                    if (changed) {
                        ChatStorage.saveMessages(context, messagesByRoom)
                        listeners.forEach { it.onStateUpdated() }
                    }
                }
            }
            "delete_message" -> {
                val rId = json.optString("roomId", "general")
                val msgId = json.optString("messageId", "")
                markMessageDeletedLocally(context, rId, msgId)
            }
            "call_signal" -> {
                val action = json.optString("action", "")
                val fromName = json.optString("fromName", "User")
                val fromUid = json.optString("fromUserId", "")
                val sigRoom = json.optString("roomId", "general")
                if (fromUid != userId) {
                    when (action) {
                        "invite" -> {
                            pendingIncomingCall = json
                            NotificationHelper.showIncomingCallNotification(context, fromName, fromUid, sigRoom)
                        }
                        "accept", "reject", "end" -> {
                            pendingIncomingCall = null
                            NotificationHelper.cancelIncomingCallNotification(context)
                        }
                    }
                }
                listeners.forEach { it.onCallSignal(json) }
            }
            "call_audio" -> {
                val fromUid = json.optString("fromUserId", "")
                val pcmB64 = json.optString("data", "")
                if (fromUid != userId && pcmB64.isNotEmpty()) {
                    listeners.forEach { it.onCallAudio(fromUid, pcmB64) }
                }
            }
            "react_message" -> {
                val rId = json.optString("roomId", "general")
                val msgId = json.optString("messageId", "")
                val rObj = json.optJSONObject("reactions")
                val reactMap = mutableMapOf<String, List<String>>()
                if (rObj != null) {
                    val keys = rObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val arr = rObj.optJSONArray(k) ?: continue
                        val uids = mutableListOf<String>()
                        for (i in 0 until arr.length()) uids.add(arr.optString(i))
                        if (uids.isNotEmpty()) reactMap[k] = uids
                    }
                }
                val list = messagesByRoom[rId]
                val idx = list?.indexOfFirst { it.id == msgId } ?: -1
                if (list != null && idx >= 0) {
                    list[idx] = list[idx].copy(reactions = reactMap)
                    ChatStorage.saveMessages(context, messagesByRoom)
                    listeners.forEach { it.onStateUpdated() }
                }
            }
            "system" -> {
                val msg = ChatMessage(
                    roomId = "general",
                    type = "system",
                    text = json.optString("text"),
                    timestamp = json.optLong("timestamp", System.currentTimeMillis())
                )
                messagesByRoom.getOrPut("general") { mutableListOf() }.add(msg)
                ChatStorage.saveMessages(context, messagesByRoom)
                listeners.forEach {
                    it.onNewMessage(msg)
                    it.onStateUpdated()
                }
            }
        }
    }

    private fun parseGroups(context: Context, arr: JSONArray?) {
        if (arr == null) return
        val incoming = mutableListOf<ChatGroup>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val mArr = o.optJSONArray("members")
            val mList = mutableListOf<String>()
            if (mArr != null) {
                for (j in 0 until mArr.length()) mList.add(mArr.optString(j))
            }
            incoming.add(
                ChatGroup(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    avatarUrl = o.optString("avatarUrl", ""),
                    adminId = o.optString("adminId", ""),
                    hasPin = o.optBoolean("hasPin", false),
                    members = mList
                )
            )
        }
        incoming.forEach { g ->
            val idx = groupsList.indexOfFirst { it.id == g.id || it.name.equals(g.name, ignoreCase = true) }
            if (idx >= 0) {
                groupsList[idx] = g
            } else {
                groupsList.add(g)
            }
        }
        ChatStorage.saveGroups(context, groupsList)
    }

    private fun parseAllAccounts(context: Context, arr: JSONArray?) {
        if (arr == null) return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val u = ChatUser(
                userId = o.optString("userId"),
                name = o.optString("name"),
                avatarUrl = o.optString("avatarUrl"),
                platform = o.optString("platform", "web")
            )
            val idx = knownUsers.indexOfFirst { it.userId == u.userId }
            if (idx >= 0) knownUsers[idx] = u else knownUsers.add(u)
        }
        ChatStorage.saveKnownUsers(context, knownUsers)
    }

    private fun parseUsers(context: Context, arr: JSONArray?) {
        onlineUsers.clear()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = ChatUser(
                    userId = o.optString("userId"),
                    name = o.optString("name"),
                    avatarUrl = o.optString("avatarUrl"),
                    platform = o.optString("platform", "web")
                )
                onlineUsers.add(u)
                val kIdx = knownUsers.indexOfFirst { it.userId == u.userId }
                if (kIdx >= 0) knownUsers[kIdx] = u else knownUsers.add(u)
            }
            ChatStorage.saveKnownUsers(context, knownUsers)
        }
    }

    fun getDmRoomId(u1: String, u2: String): String {
        val sorted = listOf(u1, u2).sorted()
        return "dm_${sorted[0]}__${sorted[1]}"
    }
}
