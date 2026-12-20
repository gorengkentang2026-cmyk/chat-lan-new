package com.lanchat.app.network

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class LocalChatServer(
    private val context: Context,
    private val port: Int = 8080
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var discoveryJob: Job? = null

    private val wsClients = CopyOnWriteArrayList<ClientSession>()
    private val messageHistory = CopyOnWriteArrayList<JSONObject>()
    private val deviceAccounts = ConcurrentHashMap<String, String>() // deviceId -> userId
    private val registeredAccounts = ConcurrentHashMap<String, JSONObject>() // userId -> {userId, name, avatarUrl, platform}
    private val groups = CopyOnWriteArrayList<JSONObject>()
    private val uploadsDir = File(context.cacheDir, "chatlan_uploads").apply { mkdirs() }
    private val serverHistoryFile = File(context.filesDir, "server_history.json")
    private val serverGroupsFile = File(context.filesDir, "server_groups.json")
    private val serverAccountsFile = File(context.filesDir, "server_accounts.json")

    init {
        loadServerState()
    }

    private fun loadServerState() {
        runCatching {
            if (serverHistoryFile.exists()) {
                val arr = JSONArray(serverHistoryFile.readText())
                for (i in 0 until arr.length()) {
                    arr.optJSONObject(i)?.let { messageHistory.add(it) }
                }
            }
        }
        runCatching {
            if (serverGroupsFile.exists()) {
                val arr = JSONArray(serverGroupsFile.readText())
                groups.clear()
                for (i in 0 until arr.length()) {
                    val g = arr.optJSONObject(i) ?: continue
                    if (g.optString("id") != "general") groups.add(g)
                }
            }
        }
        runCatching {
            if (serverAccountsFile.exists()) {
                val arr = JSONArray(serverAccountsFile.readText())
                for (i in 0 until arr.length()) {
                    val acc = arr.optJSONObject(i) ?: continue
                    val uid = acc.optString("userId")
                    if (uid.isNotEmpty()) registeredAccounts[uid] = acc
                }
            }
        }
    }

    private fun saveServerHistory() {
        runCatching {
            serverHistoryFile.writeText(JSONArray(messageHistory).toString())
        }
    }

    private fun saveServerGroups() {
        runCatching {
            serverGroupsFile.writeText(JSONArray(groups).toString())
        }
    }

    private fun saveServerAccounts() {
        runCatching {
            serverAccountsFile.writeText(JSONArray(registeredAccounts.values.toList()).toString())
        }
    }

    var hostName: String = "RDA Messenger"
        private set
    val hostStartedAt: Long = System.currentTimeMillis()

    data class ClientSession(
        val socket: Socket,
        val output: OutputStream,
        var userId: String = "",
        var deviceId: String = "",
        var name: String = "",
        var avatarUrl: String = "",
        var platform: String = "web",
        var msgWindowStart: Long = 0L,
        var msgCountInWindow: Int = 0
    )

    fun start(scope: CoroutineScope, roomName: String) {
        if (serverSocket != null) return
        hostName = roomName

        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                serverSocket = ServerSocket().apply {
                    reuseAddress = true
                    bind(java.net.InetSocketAddress(port))
                }
                while (isActive) {
                    val client = serverSocket?.accept() ?: break
                    launch(Dispatchers.IO) { handleConnection(client) }
                }
            } catch (_: Exception) {
            }
        }

        discoveryJob = UdpDiscovery.startHostResponder(
            context = context,
            scope = scope,
            hostNameProvider = { hostName },
            port = port,
            onlineCountProvider = { wsClients.count { it.userId.isNotEmpty() } }
        )
    }

    fun stop() {
        try {
            discoveryJob?.cancel()
            acceptJob?.cancel()
            wsClients.forEach { runCatching { it.socket.close() } }
            wsClients.clear()
            serverSocket?.close()
            serverSocket = null
        } catch (_: Exception) {
        }
    }

    private fun handleConnection(socket: Socket) {
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val headerBytes = readHttpHeaders(input) ?: run {
                socket.close()
                return
            }
            val headerText = String(headerBytes, Charsets.UTF_8)
            val lines = headerText.split("\r\n")
            if (lines.isEmpty()) {
                socket.close()
                return
            }

            val requestLine = lines[0].split(" ")
            if (requestLine.size < 2) {
                socket.close()
                return
            }

            val method = requestLine[0].uppercase()
            val fullTarget = requestLine[1]
            val path = fullTarget.substringBefore("?")
            val query = fullTarget.substringAfter("?", "")
            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    val k = lines[i].substring(0, idx).trim().lowercase()
                    val v = lines[i].substring(idx + 1).trim()
                    headers[k] = v
                }
            }

            // WebSocket Upgrade
            if (path == "/ws" && headers["upgrade"]?.lowercase() == "websocket") {
                val wsKey = headers["sec-websocket-key"] ?: run {
                    socket.close()
                    return
                }
                val acceptKey = computeWebSocketAccept(wsKey)
                val handshake = buildString {
                    append("HTTP/1.1 101 Switching Protocols\r\n")
                    append("Upgrade: websocket\r\n")
                    append("Connection: Upgrade\r\n")
                    append("Sec-WebSocket-Accept: $acceptKey\r\n\r\n")
                }
                output.write(handshake.toByteArray(Charsets.UTF_8))
                output.flush()

                val session = ClientSession(socket, output)
                wsClients.add(session)
                runWebSocketLoop(session, input)
                return
            }

            when {
                method == "OPTIONS" -> {
                    writeHttpResponse(output, 200, "text/plain", ByteArray(0))
                }
                method == "GET" && (path == "/" || path == "/index.html") -> {
                    serveAsset(output, "web/index.html", "text/html; charset=utf-8")
                }
                method == "GET" && path == "/styles.css" -> {
                    serveAsset(output, "web/styles.css", "text/css; charset=utf-8")
                }
                method == "GET" && path == "/app.js" -> {
                    serveAsset(output, "web/app.js", "application/javascript; charset=utf-8")
                }
                method == "GET" && path == "/favicon.png" -> {
                    serveAsset(output, "web/favicon.png", "image/png")
                }
                method == "GET" && path == "/download/chat-lan.apk" -> {
                    val apkFile = File(context.applicationInfo.sourceDir)
                    if (apkFile.exists() && apkFile.canRead()) {
                        val header = buildString {
                            append("HTTP/1.1 200 OK\r\n")
                            append("Content-Type: application/vnd.android.package-archive\r\n")
                            append("Content-Disposition: attachment; filename=\"RDAMessenger.apk\"\r\n")
                            append("Content-Length: ${apkFile.length()}\r\n")
                            append("Access-Control-Allow-Origin: *\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        output.write(header.toByteArray(Charsets.UTF_8))
                        apkFile.inputStream().use { fis ->
                            val buf = ByteArray(32768)
                            while (true) {
                                val n = fis.read(buf)
                                if (n == -1) break
                                output.write(buf, 0, n)
                            }
                        }
                        output.flush()
                    } else {
                        writeHttpResponse(output, 404, "text/plain", "APK not available".toByteArray())
                    }
                }
                method == "GET" && path == "/api/ping" -> {
                    val pkgInfo = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
                    @Suppress("DEPRECATION")
                    val vCode = if (pkgInfo != null) {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) pkgInfo.longVersionCode.toInt() else pkgInfo.versionCode
                    } else 1
                    val vName = pkgInfo?.versionName ?: "1.0"
                    val resp = JSONObject().apply {
                        put("app", "RDAMessenger")
                        put("hostName", hostName)
                        put("online", wsClients.count { it.userId.isNotEmpty() })
                        put("versionCode", vCode)
                        put("versionName", vName)
                        put("hostStartedAt", hostStartedAt)
                    }.toString()
                    writeHttpResponse(output, 200, "application/json", resp.toByteArray(Charsets.UTF_8))
                }
                method == "GET" && path.startsWith("/uploads/") -> {
                    val fileName = File(path.removePrefix("/uploads/")).name
                    val file = File(uploadsDir, fileName)
                    if (file.canonicalPath.startsWith(uploadsDir.canonicalPath) && file.exists() && file.isFile) {
                        val ctype = when {
                            fileName.endsWith(".mp4", true) -> "video/mp4"
                            fileName.endsWith(".webm", true) -> "video/webm"
                            fileName.endsWith(".png", true) -> "image/png"
                            fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true) -> "image/jpeg"
                            fileName.endsWith(".webp", true) -> "image/webp"
                            fileName.endsWith(".pdf", true) -> "application/pdf"
                            fileName.endsWith(".txt", true) -> "text/plain"
                            fileName.endsWith(".csv", true) -> "text/csv"
                            fileName.endsWith(".zip", true) -> "application/zip"
                            else -> "application/octet-stream"
                        }
                        val bytes = file.readBytes()
                        writeHttpResponse(output, 200, ctype, bytes)
                    } else {
                        writeHttpResponse(output, 404, "text/plain", "Not found".toByteArray())
                    }
                }
                method == "POST" && path == "/api/p2p-msg" -> {
                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    if (contentLength <= 0 || contentLength > 2 * 1024 * 1024) {
                        writeHttpResponse(output, 400, "application/json", """{"error":"invalid"}""".toByteArray())
                        socket.close()
                        return
                    }
                    val bodyBytes = readExactBytes(input, contentLength)
                    val json = JSONObject(String(bodyBytes, Charsets.UTF_8))
                    ChatClientManager.onIncomingP2pMessage(context, json)
                    writeHttpResponse(output, 200, "application/json", """{"ok":true}""".toByteArray(Charsets.UTF_8))
                }
                method == "POST" && path == "/api/upload" -> {
                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    if (contentLength <= 0 || contentLength > 20 * 1024 * 1024) {
                        writeHttpResponse(output, 400, "application/json", """{"error":"invalid size"}""".toByteArray())
                        socket.close()
                        return
                    }
                    val bodyBytes = readExactBytes(input, contentLength)
                    val json = JSONObject(String(bodyBytes, Charsets.UTF_8))
                    val b64 = json.optString("data", "")
                    val ext = json.optString("ext", "jpg").replace(Regex("[^a-zA-Z0-9]"), "").ifBlank { "jpg" }
                    if (b64.isEmpty()) {
                        writeHttpResponse(output, 400, "application/json", """{"error":"empty"}""".toByteArray())
                    } else {
                        val fileBytes = Base64.decode(b64, Base64.DEFAULT)
                        val fileName = "${UUID.randomUUID().toString().take(12)}.$ext"
                        File(uploadsDir, fileName).writeBytes(fileBytes)
                        val resp = JSONObject().put("url", "/uploads/$fileName").toString()
                        writeHttpResponse(output, 200, "application/json", resp.toByteArray(Charsets.UTF_8))
                    }
                }
                method == "POST" && path == "/api/upload-raw" -> {
                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    if (contentLength <= 0 || contentLength > 50 * 1024 * 1024) {
                        writeHttpResponse(output, 400, "application/json", """{"error":"invalid size"}""".toByteArray())
                        socket.close()
                        return
                    }
                    val ext = query.substringAfter("ext=", "mp4")
                        .substringBefore("&")
                        .replace(Regex("[^a-zA-Z0-9]"), "")
                        .ifBlank { "mp4" }
                    val fileName = "${UUID.randomUUID().toString().take(12)}.$ext"
                    val outFile = File(uploadsDir, fileName)
                    outFile.outputStream().use { fos ->
                        val buf = ByteArray(16384)
                        var remaining = contentLength
                        while (remaining > 0) {
                            val n = input.read(buf, 0, minOf(buf.size, remaining))
                            if (n == -1) break
                            fos.write(buf, 0, n)
                            remaining -= n
                        }
                    }
                    val resp = JSONObject().put("url", "/uploads/$fileName").toString()
                    writeHttpResponse(output, 200, "application/json", resp.toByteArray(Charsets.UTF_8))
                }
                else -> {
                    writeHttpResponse(output, 404, "text/plain", "Not found".toByteArray())
                }
            }
            socket.close()
        } catch (_: Throwable) {
            runCatching { socket.close() }
        }
    }

    private fun runWebSocketLoop(session: ClientSession, input: InputStream) {
        try {
            while (true) {
                val frame = readWebSocketFrame(input) ?: break
                when (frame.opcode) {
                    0x8 -> break
                    0x9 -> sendWebSocketFrame(session.output, 0xA, frame.payload)
                    0x1 -> {
                        val text = String(frame.payload, Charsets.UTF_8)
                        handleWsMessage(session, text)
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            val hadUser = session.name.isNotEmpty()
            val leftName = session.name
            wsClients.remove(session)
            runCatching { session.socket.close() }
            if (hadUser) {
                broadcastSystem("$leftName keluar dari room")
                broadcastUsers()
            }
        }
    }

    private fun handleWsMessage(session: ClientSession, raw: String) {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (json.optString("type")) {
            "join" -> {
                val uid = json.optString("userId", UUID.randomUUID().toString())
                val devId = json.optString("deviceId", uid)
                val existingUid = deviceAccounts[devId]
                if (existingUid != null && existingUid != uid) {
                    val err = JSONObject().apply {
                        put("type", "error")
                        put("message", "1 perangkat hanya diizinkan membuat 1 akun.")
                    }
                    sendText(session, err.toString())
                    return
                }
                deviceAccounts[devId] = uid

                session.userId = uid
                session.deviceId = devId
                session.name = json.optString("name", "User")
                session.avatarUrl = json.optString("avatarUrl", "")
                session.platform = json.optString("platform", "web")

                registeredAccounts[uid] = JSONObject().apply {
                    put("userId", uid)
                    put("name", session.name)
                    put("avatarUrl", session.avatarUrl)
                    put("platform", session.platform)
                }
                saveServerAccounts()

                val visibleHistory = JSONArray()
                messageHistory.forEach { msg ->
                    val rId = msg.optString("roomId", "")
                    val canSee = when {
                        rId.startsWith("dm_") -> isDmParticipant(rId, session.userId)
                        rId.startsWith("grp_") -> isGroupMember(rId, session.userId)
                        else -> true
                    }
                    if (canSee) {
                        visibleHistory.put(msg)
                    }
                }

                val historyObj = JSONObject().apply {
                    put("type", "history")
                    put("messages", visibleHistory)
                    put("groups", buildPublicGroupsArray())
                    put("users", buildUsersArray())
                    put("allAccounts", JSONArray(registeredAccounts.values.toList()))
                }
                sendText(session, historyObj.toString())

                broadcastUsers()
                broadcastAllAccounts()
            }
            "create_group" -> {
                val gId = json.optString("id", "").ifBlank { "grp_${UUID.randomUUID().toString().take(8)}" }
                val gName = json.optString("name", "").trim()
                val gAvatar = json.optString("avatarUrl", "")
                val gPin = json.optString("pin", "").trim()
                if (gName.isNotEmpty()) {
                    val existing = groups.firstOrNull { it.optString("id") == gId || it.optString("name").equals(gName, ignoreCase = true) }
                    if (existing == null) {
                        val membersArr = JSONArray().put(session.userId)
                        val newGroup = JSONObject().apply {
                            put("id", gId)
                            put("name", gName)
                            put("avatarUrl", gAvatar)
                            put("adminId", session.userId)
                            put("pin", gPin)
                            put("hasPin", gPin.isNotEmpty())
                            put("members", membersArr)
                        }
                        groups.add(newGroup)
                        saveServerGroups()
                    }
                    broadcastGroups()
                }
            }
            "verify_group_pin" -> {
                val gId = json.optString("groupId", "")
                val pinAttempt = json.optString("pin", "").trim()
                val target = groups.firstOrNull { it.optString("id") == gId }
                if (target != null) {
                    val realPin = target.optString("pin", "")
                    if (realPin.isEmpty() || realPin == pinAttempt) {
                        addMemberToGroup(target, session.userId)
                        saveServerGroups()
                        sendText(session, JSONObject().apply {
                            put("type", "pin_verified")
                            put("groupId", gId)
                            put("ok", true)
                        }.toString())
                        broadcastGroups()
                    } else {
                        sendText(session, JSONObject().apply {
                            put("type", "pin_verified")
                            put("groupId", gId)
                            put("ok", false)
                        }.toString())
                    }
                }
            }
            "invite_to_group" -> {
                val gId = json.optString("groupId", "")
                val targetUid = json.optString("targetUserId", "")
                val gName = json.optString("groupName", "").trim()
                var target = groups.firstOrNull { it.optString("id") == gId }
                if (target == null && gName.isNotEmpty()) {
                    target = groups.firstOrNull { it.optString("name").equals(gName, ignoreCase = true) }
                }
                if (target == null && gId.isNotEmpty() && gName.isNotEmpty()) {
                    target = JSONObject().apply {
                        put("id", gId)
                        put("name", gName)
                        put("avatarUrl", json.optString("avatarUrl", ""))
                        put("adminId", session.userId)
                        put("pin", "")
                        put("hasPin", json.optBoolean("hasPin", false))
                        put("members", JSONArray().put(session.userId))
                    }
                    groups.add(target)
                }
                if (target != null && (target.optString("adminId") == session.userId || isGroupMember(target.optString("id"), session.userId)) && targetUid.isNotEmpty()) {
                    addMemberToGroup(target, targetUid)
                    saveServerGroups()
                    broadcastGroups()
                    val actualId = target.optString("id")
                    val inviteNotice = JSONObject().apply {
                        put("type", "system")
                        put("roomId", actualId)
                        put("text", "${session.name} mengundang anggota baru ke grup")
                        put("timestamp", System.currentTimeMillis())
                    }.toString()
                    sendToRoom(actualId, inviteNotice)
                }
            }
            "remove_from_group" -> {
                val gId = json.optString("groupId", "")
                val targetUid = json.optString("targetUserId", "")
                val target = groups.firstOrNull { it.optString("id") == gId }
                if (target != null && target.optString("adminId") == session.userId && targetUid.isNotEmpty() && targetUid != session.userId) {
                    val members = target.optJSONArray("members")
                    if (members != null) {
                        for (i in members.length() - 1 downTo 0) {
                            if (members.optString(i) == targetUid) {
                                members.remove(i)
                            }
                        }
                    }
                    saveServerGroups()
                    broadcastGroups()
                }
            }
            "update_group" -> {
                val gId = json.optString("groupId", "")
                val gName = json.optString("name", "").trim()
                val gAvatar = json.optString("avatarUrl", "")
                val clearAvatar = json.optBoolean("clearAvatar", false)
                val updatePin = json.optBoolean("updatePin", false)
                val newPin = json.optString("pin", "").trim()
                val target = groups.firstOrNull { it.optString("id") == gId }
                if (target != null && target.optString("adminId") == session.userId) {
                    if (gName.isNotEmpty()) target.put("name", gName)
                    if (clearAvatar) {
                        target.put("avatarUrl", "")
                    } else if (gAvatar.isNotEmpty()) {
                        target.put("avatarUrl", gAvatar)
                    }
                    if (updatePin) {
                        target.put("pin", newPin)
                        target.put("hasPin", newPin.isNotEmpty())
                        if (newPin.isNotEmpty()) {
                            target.put("members", JSONArray().apply { put(target.optString("adminId")) })
                        }
                    }
                    saveServerGroups()
                    broadcastGroups()
                }
            }
            "promote_group_admin" -> {
                val gId = json.optString("groupId", "")
                val newAdminId = json.optString("targetUserId", "")
                val target = groups.firstOrNull { it.optString("id") == gId }
                if (target != null && target.optString("adminId") == session.userId && newAdminId.isNotEmpty()) {
                    target.put("adminId", newAdminId)
                    addMemberToGroup(target, newAdminId)
                    saveServerGroups()
                    broadcastGroups()
                }
            }
            "delete_group" -> {
                val gId = json.optString("groupId", "")
                val target = groups.firstOrNull { it.optString("id") == gId }
                if (gId.isNotEmpty() && target != null && target.optString("adminId") == session.userId) {
                    val remGroups = groups.filter { it.optString("id") == gId }
                    groups.removeAll(remGroups)
                    val remMsgs = messageHistory.filter { it.optString("roomId") == gId }
                    messageHistory.removeAll(remMsgs)
                    saveServerGroups()
                    saveServerHistory()
                    broadcastGroups()
                    val resp = JSONObject().apply {
                        put("type", "delete_group")
                        put("groupId", gId)
                    }.toString()
                    broadcastAll(resp)
                }
            }
            "update_profile" -> {
                session.name = json.optString("name", session.name)
                session.avatarUrl = json.optString("avatarUrl", session.avatarUrl)
                registeredAccounts[session.userId] = JSONObject().apply {
                    put("userId", session.userId)
                    put("name", session.name)
                    put("avatarUrl", session.avatarUrl)
                    put("platform", session.platform)
                }
                saveServerAccounts()
                broadcastUsers()
                broadcastAllAccounts()
            }
            "chat" -> {
                val now = System.currentTimeMillis()
                if (now - session.msgWindowStart > 3000L) {
                    session.msgWindowStart = now
                    session.msgCountInWindow = 0
                }
                session.msgCountInWindow++
                if (session.msgCountInWindow > 15) return

                val roomId = json.optString("roomId", "general").ifBlank { "general" }
                val targetUserId = json.optString("targetUserId", "")
                val msgId = json.optString("id", "").ifBlank { UUID.randomUUID().toString().take(10) }
                val msg = JSONObject().apply {
                    put("type", "chat")
                    put("id", msgId)
                    put("roomId", roomId)
                    put("targetUserId", targetUserId)
                    put("userId", json.optString("userId", session.userId))
                    put("name", json.optString("name", session.name))
                    put("avatarUrl", json.optString("avatarUrl", session.avatarUrl))
                    put("text", json.optString("text", ""))
                    put("imageUrl", json.optString("imageUrl", ""))
                    put("videoUrl", json.optString("videoUrl", ""))
                    put("fileUrl", json.optString("fileUrl", ""))
                    put("fileName", json.optString("fileName", ""))
                    put("sticker", json.optString("sticker", ""))
                    put("replyToId", json.optString("replyToId", ""))
                    put("replyToName", json.optString("replyToName", ""))
                    put("replyToText", json.optString("replyToText", ""))
                    put("reactions", JSONObject())
                    put("readBy", JSONArray())
                    put("status", "sent")
                    put("timestamp", json.optLong("timestamp", System.currentTimeMillis()))
                }
                messageHistory.add(msg)
                while (messageHistory.size > 500) {
                    messageHistory.removeAt(0)
                }
                saveServerHistory()
                sendToRoom(roomId, msg.toString())
            }
            "mark_read" -> {
                val roomId = json.optString("roomId", "")
                val readerId = session.userId
                if (roomId.isNotEmpty() && readerId.isNotEmpty()) {
                    val readIds = JSONArray()
                    messageHistory.filter { it.optString("roomId") == roomId && it.optString("userId") != readerId }
                        .forEach { msg ->
                            val rb = msg.optJSONArray("readBy") ?: JSONArray().also { msg.put("readBy", it) }
                            var exists = false
                            for (i in 0 until rb.length()) {
                                if (rb.optString(i) == readerId) { exists = true; break }
                            }
                            if (!exists) {
                                rb.put(readerId)
                                readIds.put(msg.optString("id"))
                            }
                        }
                    if (readIds.length() > 0) {
                        saveServerHistory()
                        val resp = JSONObject().apply {
                            put("type", "messages_read")
                            put("roomId", roomId)
                            put("readerId", readerId)
                            put("messageIds", readIds)
                        }.toString()
                        sendToRoom(roomId, resp)
                    }
                }
            }
            "delete_message" -> {
                val msgId = json.optString("messageId", "")
                val roomId = json.optString("roomId", "general")
                val target = messageHistory.firstOrNull { it.optString("id") == msgId }
                val grp = groups.firstOrNull { it.optString("id") == roomId }
                val isGroupAdmin = grp != null && grp.optString("adminId") == session.userId
                val canDelete = target == null ||
                    target.optString("userId") == session.userId ||
                    isGroupAdmin
                if (canDelete && msgId.isNotEmpty()) {
                    if (target != null) {
                        target.put("text", "🚫 Pesan ini telah dihapus")
                        target.put("imageUrl", "")
                        target.put("videoUrl", "")
                        target.put("fileUrl", "")
                        target.put("fileName", "")
                        target.put("sticker", "")
                        target.put("replyToId", "")
                        target.put("replyToName", "")
                        target.put("replyToText", "")
                        target.put("reactions", JSONObject())
                        saveServerHistory()
                    }
                    val resp = JSONObject().apply {
                        put("type", "delete_message")
                        put("messageId", msgId)
                        put("roomId", roomId)
                    }.toString()
                    sendToRoom(roomId, resp)
                }
            }
            "react_message" -> {
                val msgId = json.optString("messageId", "")
                val roomId = json.optString("roomId", "general")
                val emoji = json.optString("emoji", "")
                val uid = session.userId
                val target = messageHistory.firstOrNull { it.optString("id") == msgId }
                if (target != null && emoji.isNotEmpty() && uid.isNotEmpty()) {
                    synchronized(target) {
                        val reactions = target.optJSONObject("reactions") ?: JSONObject().also {
                            target.put("reactions", it)
                        }
                        val arr = reactions.optJSONArray(emoji) ?: JSONArray().also {
                            reactions.put(emoji, it)
                        }
                        var foundIdx = -1
                        for (i in 0 until arr.length()) {
                            if (arr.optString(i) == uid) {
                                foundIdx = i
                                break
                            }
                        }
                        if (foundIdx >= 0) {
                            arr.remove(foundIdx)
                            if (arr.length() == 0) reactions.remove(emoji)
                        } else {
                            arr.put(uid)
                        }
                        saveServerHistory()
                        val resp = JSONObject().apply {
                            put("type", "react_message")
                            put("messageId", msgId)
                            put("roomId", roomId)
                            put("reactions", reactions)
                        }.toString()
                        sendToRoom(roomId, resp)
                    }
                }
            }
            "typing" -> {
                val roomId = json.optString("roomId", "general")
                sendToRoom(roomId, json.toString())
            }
            "call_signal" -> {
                val targetUid = json.optString("targetUserId", "")
                val roomId = json.optString("roomId", "")
                json.put("fromUserId", session.userId)
                json.put("fromName", session.name)
                if (targetUid.isNotEmpty()) {
                    wsClients.filter { it.userId == targetUid }.forEach { sendText(it, json.toString()) }
                } else if (roomId.isNotEmpty()) {
                    sendToRoom(roomId, json.toString())
                }
            }
            "call_audio" -> {
                val targetUid = json.optString("targetUserId", "")
                val roomId = json.optString("roomId", "")
                json.put("fromUserId", session.userId)
                val payload = json.toString()
                if (targetUid.isNotEmpty()) {
                    wsClients.filter { it.userId == targetUid }.forEach { sendText(it, payload) }
                } else if (roomId.isNotEmpty()) {
                    wsClients.filter { it.userId != session.userId && (!roomId.startsWith("grp_") || isGroupMember(roomId, it.userId)) }
                        .forEach { sendText(it, payload) }
                }
            }
        }
    }

    private fun isGroupMember(groupId: String, uid: String): Boolean {
        if (uid.isBlank()) return false
        val grp = groups.firstOrNull { it.optString("id") == groupId } ?: return false
        if (grp.optString("adminId") == uid) return true
        val members = grp.optJSONArray("members") ?: return false
        for (i in 0 until members.length()) {
            if (members.optString(i) == uid) return true
        }
        return false
    }

    private fun sendToRoom(roomId: String, payload: String) {
        when {
            roomId.startsWith("dm_") -> sendToDmParticipants(roomId, payload)
            roomId.startsWith("grp_") -> {
                wsClients.filter { isGroupMember(roomId, it.userId) }.forEach { sendText(it, payload) }
            }
            else -> broadcastAll(payload)
        }
    }

    private fun isDmParticipant(dmRoomId: String, userId: String): Boolean {
        if (!dmRoomId.startsWith("dm_") || userId.isBlank()) return false
        val pair = dmRoomId.removePrefix("dm_").split("__")
        return pair.contains(userId)
    }

    private fun sendToDmParticipants(dmRoomId: String, payload: String) {
        wsClients.filter { isDmParticipant(dmRoomId, it.userId) }.forEach {
            sendText(it, payload)
        }
    }

    private fun addMemberToGroup(group: JSONObject, uid: String) {
        val members = group.optJSONArray("members") ?: JSONArray().also { group.put("members", it) }
        for (i in 0 until members.length()) {
            if (members.optString(i) == uid) return
        }
        members.put(uid)
    }

    private fun buildPublicGroupsArray(): JSONArray {
        val arr = JSONArray()
        groups.forEach { g ->
            val copy = JSONObject(g.toString())
            copy.remove("pin") // Never leak raw PIN to clients
            arr.put(copy)
        }
        return arr
    }

    private fun broadcastGroups() {
        val obj = JSONObject().apply {
            put("type", "groups")
            put("groups", buildPublicGroupsArray())
        }
        broadcastAll(obj.toString())
    }

    private fun broadcastAllAccounts() {
        val obj = JSONObject().apply {
            put("type", "all_accounts")
            put("accounts", JSONArray(registeredAccounts.values.toList()))
        }
        broadcastAll(obj.toString())
    }

    private fun buildUsersArray(): JSONArray {
        val arr = JSONArray()
        wsClients.filter { it.userId.isNotEmpty() }.forEach { c ->
            arr.put(JSONObject().apply {
                put("userId", c.userId)
                put("name", c.name)
                put("avatarUrl", c.avatarUrl)
                put("platform", c.platform)
            })
        }
        return arr
    }

    private fun broadcastUsers() {
        val obj = JSONObject().apply {
            put("type", "users")
            put("users", buildUsersArray())
        }
        broadcastAll(obj.toString())
    }

    private fun broadcastSystem(text: String) {
        val obj = JSONObject().apply {
            put("type", "system")
            put("text", text)
            put("timestamp", System.currentTimeMillis())
        }
        broadcastAll(obj.toString())
    }

    private fun broadcastAll(text: String) {
        wsClients.forEach { sendText(it, text) }
    }

    private fun sendText(session: ClientSession, text: String) {
        synchronized(session.output) {
            runCatching {
                sendWebSocketFrame(session.output, 0x1, text.toByteArray(Charsets.UTF_8))
            }
        }
    }

    private fun serveAsset(output: OutputStream, assetPath: String, contentType: String) {
        val bytes = context.assets.open(assetPath).use { it.readBytes() }
        writeHttpResponse(output, 200, contentType, bytes)
    }

    private fun writeHttpResponse(output: OutputStream, status: Int, contentType: String, body: ByteArray) {
        val statusText = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            else -> "Not Found"
        }
        val header = buildString {
            append("HTTP/1.1 $status $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: ${body.size}\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(Charsets.UTF_8))
        output.write(body)
        output.flush()
    }

    private fun readHttpHeaders(input: InputStream): ByteArray? {
        val baos = ByteArrayOutputStream()
        var prev3 = 0
        var prev2 = 0
        var prev1 = 0
        while (true) {
            val b = input.read()
            if (b == -1) return null
            baos.write(b)
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) {
                return baos.toByteArray()
            }
            prev3 = prev2
            prev2 = prev1
            prev1 = b
            if (baos.size() > 16384) return null
        }
    }

    private fun readExactBytes(input: InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(buf, read, length - read)
            if (n == -1) break
            read += n
        }
        return if (read == length) buf else buf.copyOf(read)
    }

    private fun computeWebSocketAccept(key: String): String {
        val magic = key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        val sha1 = MessageDigest.getInstance("SHA-1").digest(magic.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(sha1, Base64.NO_WRAP)
    }

    private data class WsFrame(val opcode: Int, val payload: ByteArray)

    private fun readWebSocketFrame(input: InputStream): WsFrame? {
        val b1 = input.read()
        if (b1 == -1) return null
        val b2 = input.read()
        if (b2 == -1) return null

        val opcode = b1 and 0x0F
        val masked = (b2 and 0x80) != 0
        var length = (b2 and 0x7F).toLong()

        if (length == 126L) {
            val hi = input.read()
            val lo = input.read()
            if (hi == -1 || lo == -1) return null
            length = ((hi shl 8) or lo).toLong()
        } else if (length == 127L) {
            var l = 0L
            repeat(8) {
                val b = input.read()
                if (b == -1) return null
                l = (l shl 8) or b.toLong()
            }
            length = l
        }

        val maskKey = if (masked) {
            val m = ByteArray(4)
            for (i in 0..3) {
                val b = input.read()
                if (b == -1) return null
                m[i] = b.toByte()
            }
            m
        } else null

        val payload = if (length in 0..8_388_608) {
            readExactBytes(input, length.toInt())
        } else {
            return null
        }
        if (maskKey != null) {
            for (i in payload.indices) {
                payload[i] = (payload[i].toInt() xor maskKey[i % 4].toInt()).toByte()
            }
        }
        return WsFrame(opcode, payload)
    }

    private fun sendWebSocketFrame(output: OutputStream, opcode: Int, payload: ByteArray) {
        val header = ByteArrayOutputStream()
        header.write(0x80 or (opcode and 0x0F))
        val len = payload.size
        when {
            len <= 125 -> header.write(len)
            len <= 65535 -> {
                header.write(126)
                header.write((len shr 8) and 0xFF)
                header.write(len and 0xFF)
            }
            else -> {
                header.write(127)
                for (i in 7 downTo 0) {
                    header.write(((len.toLong() shr (i * 8)) and 0xFF).toInt())
                }
            }
        }
        output.write(header.toByteArray())
        output.write(payload)
        output.flush()
    }
}
