package com.lanchat.app.network

import android.content.Context
import android.content.Intent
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

    var userId: String = ""
    var deviceId: String = ""
    var displayName: String = ""
    var avatarUriString: String = ""
    var uploadedAvatarUrl: String = ""

    var hostIp: String = "127.0.0.1"
    var shareIp: String = "127.0.0.1"
    var port: Int = 8080
    var isHost: Boolean = false
    var isConnected: Boolean = false
    var activeChatRoomId: String? = null

    val onlineUsers = mutableListOf<ChatUser>()
    val knownUsers = mutableListOf<ChatUser>()
    val groupsList = mutableListOf<ChatGroup>()
    val messagesByRoom = mutableMapOf<String, MutableList<ChatMessage>>()
    val unreadByRoom = mutableMapOf<String, Int>()

    interface Listener {
        fun onStateUpdated()
        fun onNewMessage(msg: ChatMessage)
        fun onStatusChanged(statusText: String)
        fun onError(message: String)
        fun onPinResult(groupId: String, ok: Boolean) {}
    }

    private val listeners = mutableSetOf<Listener>()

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

        if (messagesByRoom.isEmpty()) {
            messagesByRoom.putAll(ChatStorage.loadMessages(context))
        }
        if (groupsList.isEmpty()) {
            groupsList.addAll(ChatStorage.loadGroups(context))
        }
        if (knownUsers.isEmpty()) {
            knownUsers.addAll(ChatStorage.loadKnownUsers(context))
        }
    }

    fun autoConnectOrHost(context: Context, lockedIp: String? = null) {
        if (isConnected) return
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)

        if (!lockedIp.isNullOrBlank()) {
            connectToHost(appCtx, lockedIp, isHostMode = false, shareAddress = lockedIp)
            return
        }

        notifyStatus("Mencari perangkat di WiFi...")
        scanJob?.cancel()
        var found = false
        scanJob = UdpDiscovery.scanRooms(appCtx, scope, port) { room ->
            if (!found && !isConnected) {
                found = true
                prefs.edit()
                    .putString("last_mode", "client")
                    .putString("last_host_ip", room.ipAddress)
                    .apply()
                scope.launch {
                    connectToHost(appCtx, room.ipAddress, isHostMode = false, shareAddress = room.ipAddress)
                }
            }
        }

        // After scan finishes, if no host was found on WiFi, start as Host automatically
        scanJob?.invokeOnCompletion {
            if (!found && !isConnected) {
                scope.launch {
                    startAsHost(appCtx)
                }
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
            connectToHost(appCtx, "127.0.0.1", isHostMode = true, shareAddress = localIp)
        }
    }

    fun connectToHost(context: Context, targetIp: String, isHostMode: Boolean, shareAddress: String) {
        val appCtx = context.applicationContext
        hostIp = targetIp
        isHost = isHostMode
        shareIp = shareAddress
        wsClient?.disconnect()

        notifyStatus(if (isHostMode) "Menyiapkan Host WiFi..." else "Menghubungkan ke $targetIp...")

        wsClient = WebSocketClient(
            host = hostIp,
            port = port,
            onConnected = {
                isConnected = true
                scope.launch {
                    notifyStatus(if (isHost) "● Online (Host WiFi)" else "● Terhubung ke WiFi")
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
                }
            },
            onMessage = { raw ->
                scope.launch { handleServerMessage(appCtx, raw) }
            },
            onDisconnected = {
                isConnected = false
                scope.launch {
                    notifyStatus("Menyambungkan ulang WiFi...")
                    delay(2000)
                    if (!isConnected) {
                        val prefs = appCtx.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
                        val locked = if (prefs.getBoolean("is_ip_locked", false)) {
                            prefs.getString("locked_ip", null)
                        } else null
                        if (isHost) {
                            startAsHost(appCtx, shareIp)
                        } else {
                            autoConnectOrHost(appCtx, locked)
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

    fun createGroupManually(context: Context, groupName: String, avatarUrl: String = "", pin: String = "") {
        val clean = groupName.trim()
        if (clean.isEmpty()) return
        if (groupsList.none { it.name.equals(clean, ignoreCase = true) }) {
            val tempId = "grp_${java.util.UUID.randomUUID().toString().take(8)}"
            groupsList.add(ChatGroup(tempId, clean, avatarUrl, adminId = userId, hasPin = pin.isNotEmpty(), members = listOf(userId)))
            ChatStorage.saveGroups(context.applicationContext, groupsList)
            listeners.forEach { it.onStateUpdated() }
        }
        val payload = JSONObject().apply {
            put("type", "create_group")
            put("name", clean)
            put("avatarUrl", avatarUrl)
            put("pin", pin)
        }.toString()
        sendRawJson(payload)
    }

    fun verifyGroupPin(groupId: String, pin: String) {
        val payload = JSONObject().apply {
            put("type", "verify_group_pin")
            put("groupId", groupId)
            put("pin", pin)
        }.toString()
        sendRawJson(payload)
    }

    fun inviteToGroup(groupId: String, targetUserId: String) {
        val payload = JSONObject().apply {
            put("type", "invite_to_group")
            put("groupId", groupId)
            put("targetUserId", targetUserId)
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
                val arr = json.optJSONArray("messages")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val msg = ChatStorage.jsonToMessage(o)
                        val list = messagesByRoom.getOrPut(msg.roomId) { mutableListOf() }
                        if (msg.id.isBlank() || list.none { it.id == msg.id }) {
                            list.add(msg)
                        }
                    }
                    ChatStorage.saveMessages(context, messagesByRoom)
                }
                parseGroups(context, json.optJSONArray("groups"))
                parseUsers(context, json.optJSONArray("users"))
                parseAllAccounts(context, json.optJSONArray("allAccounts"))
                listeners.forEach { it.onStateUpdated() }
            }
            "all_accounts" -> {
                parseAllAccounts(context, json.optJSONArray("accounts"))
                listeners.forEach { it.onStateUpdated() }
            }
            "pin_verified" -> {
                val gId = json.optString("groupId", "")
                val ok = json.optBoolean("ok", false)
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
                val msg = ChatStorage.jsonToMessage(json)
                val list = messagesByRoom.getOrPut(msg.roomId) { mutableListOf() }
                if (msg.id.isBlank() || list.none { it.id == msg.id }) {
                    list.add(msg)
                    ChatStorage.saveMessages(context, messagesByRoom)
                }
                if (msg.roomId != activeChatRoomId && msg.userId != userId) {
                    unreadByRoom[msg.roomId] = (unreadByRoom[msg.roomId] ?: 0) + 1
                }
                listeners.forEach {
                    it.onNewMessage(msg)
                    it.onStateUpdated()
                }
            }
            "delete_message" -> {
                val rId = json.optString("roomId", "general")
                val msgId = json.optString("messageId", "")
                messagesByRoom[rId]?.removeAll { it.id == msgId }
                ChatStorage.saveMessages(context, messagesByRoom)
                listeners.forEach { it.onStateUpdated() }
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
