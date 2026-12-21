package com.lanchat.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.lanchat.app.databinding.ActivityHomeBinding
import com.lanchat.app.model.ChatGroup
import com.lanchat.app.model.ChatMessage
import com.lanchat.app.network.ChatClientManager
import com.lanchat.app.network.ImageUploader
import com.lanchat.app.ui.AppStrings
import com.lanchat.app.ui.ConversationAdapter
import com.lanchat.app.ui.ConversationItem
import kotlinx.coroutines.launch
import org.json.JSONObject

class HomeActivity : AppCompatActivity(), ChatClientManager.Listener {

    private lateinit var binding: ActivityHomeBinding
    private lateinit var adapter: ConversationAdapter
    private var isForeground = true
    private var searchQuery = ""
    private var currentTab = "chats" // "chats", "active", "contacts"

    private var pendingNewGroupAvatarUrl = ""
    private var incomingCallDialog: AlertDialog? = null
    private var pinLockDialog: AlertDialog? = null
    private val homeStatusHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var homeDotStep = 0
    private var homeStatusTicker: Runnable? = null
    private var pendingNewGroupPhotoLabel: TextView? = null
    private var pendingEditGroupId: String = ""
    private var pendingPinGroup: ChatGroup? = null
    private var groupPinDialog: AlertDialog? = null

    private val prefs by lazy { getSharedPreferences("chatlan_prefs", MODE_PRIVATE) }

    private val pickAvatarLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val localUri = ImageUploader.saveAvatarLocally(this, uri) ?: uri.toString()
            ChatClientManager.avatarUriString = localUri
            prefs.edit().putString("avatar_uri", localUri).apply()
            binding.ivMyAvatar.setImageURI(Uri.parse(localUri))
            lifecycleScope.launch {
                val url = ImageUploader.uploadImageUri(this@HomeActivity, ChatClientManager.serverBaseUrl, Uri.parse(localUri), 400)
                if (url != null) {
                    ChatClientManager.uploadedAvatarUrl = url
                    val payload = JSONObject().apply {
                        put("type", "update_profile")
                        put("userId", ChatClientManager.userId)
                        put("name", ChatClientManager.displayName)
                        put("avatarUrl", url)
                    }.toString()
                    ChatClientManager.sendRawJson(payload)
                    Toast.makeText(this@HomeActivity, "Foto profil diperbarui", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private val pickGroupPhotoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            pendingNewGroupPhotoLabel?.text = "⏳ Uploading..."
            lifecycleScope.launch {
                val url = ImageUploader.uploadImageUri(this@HomeActivity, ChatClientManager.serverBaseUrl, uri, 400)
                if (url != null) {
                    pendingNewGroupAvatarUrl = url
                    pendingNewGroupPhotoLabel?.text = AppStrings.tr(this@HomeActivity, "group_photo_ready")
                } else {
                    pendingNewGroupPhotoLabel?.text = AppStrings.tr(this@HomeActivity, "pick_group_photo")
                }
            }
        }
    }

    private val pickEditGroupPhotoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null && pendingEditGroupId.isNotEmpty()) {
            val gId = pendingEditGroupId
            lifecycleScope.launch {
                val url = ImageUploader.uploadImageUri(this@HomeActivity, ChatClientManager.serverBaseUrl, uri, 400)
                if (url != null) {
                    ChatClientManager.updateGroupAvatar(this@HomeActivity, gId, url)
                    Toast.makeText(this@HomeActivity, "Foto grup diperbarui", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)
        createNotificationChannel()

        val uid = prefs.getString("user_id", "") ?: ""
        val devId = prefs.getString("device_id", uid) ?: uid
        val fn = prefs.getString("first_name", "") ?: ""
        val ln = prefs.getString("last_name", "") ?: ""
        val fullName = "$fn $ln".trim().ifEmpty { "User" }
        val avatarUri = prefs.getString("avatar_uri", "") ?: ""

        ChatClientManager.initFromStorage(this, uid, devId, fullName, avatarUri)
        ChatClientManager.addListener(this)

        refreshMyAvatar()
        binding.ivMyAvatar.setOnClickListener { pickAvatarLauncher.launch("image/*") }

        adapter = ConversationAdapter(
            serverBaseUrlProvider = { ChatClientManager.serverBaseUrl },
            scope = lifecycleScope,
            onClick = { item -> handleConversationClick(item) },
            onLongClick = { item -> showConversationOptionsDialog(item) }
        )
        binding.rvConversations.layoutManager = LinearLayoutManager(this)
        binding.rvConversations.adapter = adapter

        binding.etSearchChat.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim()?.lowercase() ?: ""
                rebuildConversations()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.tabChats.setOnClickListener { selectTab("chats") }
        binding.tabActive.setOnClickListener { selectTab("active") }
        binding.tabAllContacts.setOnClickListener { selectTab("contacts") }

        binding.fabNewGroup.setOnClickListener {
            if (currentTab == "contacts") showAddContactDialog() else showCreateGroupDialog()
        }
        binding.btnAddContactHeader.setOnClickListener { showAddContactDialog() }
        binding.btnWifiSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        selectTab("chats")

        val isIpLocked = prefs.getBoolean("is_ip_locked", false)
        val lockedIp = if (isIpLocked) prefs.getString("locked_ip", null) else null
        ChatClientManager.autoConnectOrHost(this, lockedIp)

        checkAppSecurityPin()
    }

    private fun checkAppSecurityPin() {
        val savedPin = prefs.getString("app_security_pin", "") ?: ""
        if (savedPin.isEmpty() || ChatClientManager.isAppUnlocked) {
            binding.pinLockPrivacyOverlay.visibility = View.GONE
            return
        }
        binding.pinLockPrivacyOverlay.visibility = View.VISIBLE
        if (pinLockDialog?.isShowing == true) return
        val input = EditText(this).apply {
            hint = "Masukkan PIN Keamanan"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        pinLockDialog = AlertDialog.Builder(this)
            .setTitle("🔒 Keamanan RDA Messenger")
            .setMessage("Masukkan PIN aplikasi untuk melanjutkan.")
            .setView(input)
            .setCancelable(false)
            .setPositiveButton("Buka") { _, _ ->
                pinLockDialog = null
                if (input.text.toString().trim() == savedPin) {
                    ChatClientManager.isAppUnlocked = true
                    binding.pinLockPrivacyOverlay.visibility = View.GONE
                    showWhatsNewIfUpdated()
                } else {
                    Toast.makeText(this, "PIN salah!", Toast.LENGTH_SHORT).show()
                    checkAppSecurityPin()
                }
            }
            .show()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleCallNotificationIntent(intent)
    }

    private fun handleCallNotificationIntent(intent: Intent?) {
        val act = intent?.getStringExtra("call_notif_action") ?: return
        val fromUid = intent.getStringExtra("call_from_uid") ?: ""
        val fromName = intent.getStringExtra("call_from_name") ?: "User"
        val sigRoom = intent.getStringExtra("call_room_id") ?: ""
        intent.removeExtra("call_notif_action")
        ChatClientManager.pendingIncomingCall = null
        com.lanchat.app.network.NotificationHelper.cancelIncomingCallNotification(this)
        incomingCallDialog?.dismiss()
        incomingCallDialog = null
        if (act == "accept" && fromUid.isNotEmpty()) {
            val acc = JSONObject().apply {
                put("type", "call_signal")
                put("action", "accept")
                put("roomId", sigRoom)
                put("targetUserId", fromUid)
            }.toString()
            ChatClientManager.sendRawJson(acc)
            val targetRoom = sigRoom.ifBlank { ChatClientManager.getDmRoomId(ChatClientManager.userId, fromUid) }
            startActivity(Intent(this, ChatActivity::class.java).apply {
                putExtra("room_id", targetRoom)
                putExtra("room_title", fromName)
                putExtra("target_user_id", fromUid)
                putExtra("auto_start_call", true)
                putExtra("call_peer_name", fromName)
                putExtra("call_peer_uid", fromUid)
            })
        } else if (act == "reject" && fromUid.isNotEmpty()) {
            val rej = JSONObject().apply {
                put("type", "call_signal")
                put("action", "reject")
                put("roomId", sigRoom)
                put("targetUserId", fromUid)
            }.toString()
            ChatClientManager.sendRawJson(rej)
        }
    }

    override fun onResume() {
        super.onResume()
        isForeground = true
        ChatClientManager.isAppInForeground = true
        ChatClientManager.activeChatRoomId = null
        checkAppSecurityPin()
        if (prefs.getString("app_security_pin", "").isNullOrEmpty() || ChatClientManager.isAppUnlocked) {
            showWhatsNewIfUpdated()
        }
        handleCallNotificationIntent(intent)
        ChatClientManager.pendingIncomingCall?.let { onCallSignal(it) }
        binding.etSearchChat.hint = AppStrings.tr(this, "search_hint")
        binding.fabNewGroup.text = if (currentTab == "contacts") {
            if (AppStrings.isEnglish(this)) "+ Add Contact" else "+ Kontak"
        } else {
            AppStrings.tr(this, "new_group_btn")
        }
        refreshMyAvatar()
        startHomeStatusTicker()
        rebuildConversations()
    }

    private fun refreshMyAvatar() {
        val localUri = prefs.getString("avatar_uri", "") ?: ""
        val source = localUri.ifBlank { ChatClientManager.avatarUriString }.ifBlank { ChatClientManager.uploadedAvatarUrl }
        if (source.isBlank()) {
            binding.ivMyAvatar.setImageResource(R.drawable.ic_default_avatar)
        } else if (source.startsWith("content://") || source.startsWith("file://")) {
            val ok = runCatching {
                binding.ivMyAvatar.setImageURI(null)
                binding.ivMyAvatar.setImageURI(Uri.parse(source))
                true
            }.getOrDefault(false)
            if (!ok) binding.ivMyAvatar.setImageResource(R.drawable.ic_default_avatar)
        } else {
            ImageUploader.loadInto(lifecycleScope, ChatClientManager.serverBaseUrl, source, binding.ivMyAvatar, R.drawable.ic_default_avatar)
        }
    }

    private fun showWhatsNewIfUpdated() {
        val pkgInfo = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull() ?: return
        @Suppress("DEPRECATION")
        val vCode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode.toInt()
        } else {
            pkgInfo.versionCode
        }
        val vName = pkgInfo.versionName ?: "1.0"
        val lastSeen = prefs.getInt("last_seen_version_code", 0)
        if (vCode <= lastSeen) return
        prefs.edit().putInt("last_seen_version_code", vCode).apply()
        if (isFinishing || isDestroyed) return
        AlertDialog.Builder(this)
            .setTitle("🎉 Update RDA Messenger v$vName")
            .setMessage(
                "Apa yang baru di versi ini:\n\n" +
                    "• Auto-kirim ulang pesan tertunda (🕒) otomatis saat WiFi tersambung kembali\n" +
                    "• Fitur Kirim & Download Dokumen/File + Download Foto & Video ke Galeri\n" +
                    "• Status Mode Host/Client & animasi Mencari Host di beranda (+ simbol 🔒 jika dikunci)\n" +
                    "• Tombol Locked IP otomatis dinonaktifkan saat mode Host WiFi\n" +
                    "• Layar gelap privasi saat aplikasi dikunci PIN\n" +
                    "• Perbaikan Locked IP, anti double Host, & konfirmasi tersambung ke mode Client"
            )
            .setPositiveButton("Mengerti", null)
            .show()
    }

    override fun onPause() {
        super.onPause()
        isForeground = false
        ChatClientManager.isAppInForeground = false
        homeStatusTicker?.let { homeStatusHandler.removeCallbacks(it) }
    }

    override fun onDestroy() {
        super.onDestroy()
        homeStatusTicker?.let { homeStatusHandler.removeCallbacks(it) }
        ChatClientManager.removeListener(this)
    }

    private fun startHomeStatusTicker() {
        homeStatusTicker?.let { homeStatusHandler.removeCallbacks(it) }
        val r = object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                updateHomeStatusLabel()
                homeStatusHandler.postDelayed(this, 450L)
            }
        }
        homeStatusTicker = r
        homeStatusHandler.post(r)
    }

    private fun updateHomeStatusLabel() {
        val isLocked = prefs.getBoolean("is_ip_locked", false)
        val lockSuffix = if (isLocked) " 🔒" else ""
        val txt = when {
            ChatClientManager.isHost -> "Mode: Host$lockSuffix"
            ChatClientManager.isConnected -> "Mode: Client$lockSuffix"
            else -> {
                homeDotStep = (homeDotStep + 1) % 3
                "Mencari Host" + ".".repeat(homeDotStep + 1) + lockSuffix
            }
        }
        binding.tvWifiStatus.text = txt
    }

    override fun onStateUpdated() {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) rebuildConversations()
        }
    }

    override fun onStatusChanged(statusText: String) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) updateHomeStatusLabel()
        }
    }

    override fun onError(message: String) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onNewMessage(msg: ChatMessage) {
        // Handled globally by NotificationHelper inside ChatClientManager
    }

    override fun onPinResult(groupId: String, ok: Boolean) {
        runOnUiThread {
            val grp = pendingPinGroup
            if (grp == null || grp.id != groupId) return@runOnUiThread
            if (ok) {
                ChatClientManager.unlockedGroupIds.add(groupId)
                groupPinDialog?.dismiss()
                groupPinDialog = null
                pendingPinGroup = null
                openChatScreen(grp.id, grp.name, "")
            } else {
                Toast.makeText(this, "❌ PIN grup salah!", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCallSignal(json: JSONObject) {
        if (ChatClientManager.activeChatRoomId != null) return
        val action = json.optString("action", "")
        val fromUid = json.optString("fromUserId", "")
        val fromName = json.optString("fromName", "User")
        val sigRoom = json.optString("roomId", "")
        if (fromUid == ChatClientManager.userId) return
        if (action == "end" || action == "reject") {
            ChatClientManager.pendingIncomingCall = null
            runOnUiThread {
                incomingCallDialog?.dismiss()
                incomingCallDialog = null
            }
            return
        }
        if (action != "invite") return
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            if (incomingCallDialog?.isShowing == true) return@runOnUiThread
            incomingCallDialog = AlertDialog.Builder(this)
                .setTitle("📞 Panggilan Masuk")
                .setMessage("$fromName sedang menelepon Anda...")
                .setCancelable(false)
                .setPositiveButton("Terima") { _, _ ->
                    ChatClientManager.pendingIncomingCall = null
                    com.lanchat.app.network.NotificationHelper.cancelIncomingCallNotification(this)
                    val acc = JSONObject().apply {
                        put("type", "call_signal")
                        put("action", "accept")
                        put("roomId", sigRoom)
                        put("targetUserId", fromUid)
                    }.toString()
                    ChatClientManager.sendRawJson(acc)
                    val targetRoom = sigRoom.ifBlank { ChatClientManager.getDmRoomId(ChatClientManager.userId, fromUid) }
                    val intent = android.content.Intent(this, ChatActivity::class.java).apply {
                        putExtra("room_id", targetRoom)
                        putExtra("room_title", fromName)
                        putExtra("target_user_id", fromUid)
                        putExtra("auto_start_call", true)
                        putExtra("call_peer_name", fromName)
                        putExtra("call_peer_uid", fromUid)
                    }
                    startActivity(intent)
                }
                .setNegativeButton("Tolak") { _, _ ->
                    ChatClientManager.pendingIncomingCall = null
                    com.lanchat.app.network.NotificationHelper.cancelIncomingCallNotification(this)
                    val rej = JSONObject().apply {
                        put("type", "call_signal")
                        put("action", "reject")
                        put("roomId", sigRoom)
                        put("targetUserId", fromUid)
                    }.toString()
                    ChatClientManager.sendRawJson(rej)
                }
                .show()
        }
    }

    private fun selectTab(tab: String) {
        currentTab = tab
        binding.fabNewGroup.text = if (tab == "contacts") {
            if (AppStrings.isEnglish(this)) "+ Add Contact" else "+ Kontak"
        } else {
            AppStrings.tr(this, "new_group_btn")
        }
        val tabs = listOf(binding.tabChats to "chats", binding.tabActive to "active", binding.tabAllContacts to "contacts")
        tabs.forEach { (view, key) ->
            if (key == tab) {
                view.setBackgroundResource(R.drawable.bg_gradient_btn)
                view.setTextColor(0xFFFFFFFF.toInt())
            } else {
                view.setBackgroundResource(R.drawable.bg_input_field)
                view.setTextColor(0xFF98A3C7.toInt())
            }
        }
        rebuildConversations()
    }

    private fun handleConversationClick(item: ConversationItem) {
        if (item.isGroup) {
            val grp = ChatClientManager.groupsList.firstOrNull { it.id == item.roomId }
            if (grp != null && grp.hasPin && !ChatClientManager.unlockedGroupIds.contains(grp.id)) {
                showEnterGroupPinDialog(grp)
                return
            }
        }
        openChatScreen(item.roomId, item.title, item.targetUserId)
    }

    private fun openChatScreen(roomId: String, title: String, targetUserId: String) {
        val intent = Intent(this, ChatActivity::class.java).apply {
            putExtra("room_id", roomId)
            putExtra("room_title", title)
            putExtra("target_user_id", targetUserId)
        }
        startActivity(intent)
    }

    private fun showEnterGroupPinDialog(grp: ChatGroup) {
        if (groupPinDialog?.isShowing == true) return
        pendingPinGroup = grp
        val input = EditText(this).apply {
            hint = "Masukkan PIN grup"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("🔒 Grup Terkunci (${grp.name})")
            .setMessage("Masukkan PIN grup yang benar untuk membuka obrolan.")
            .setView(input)
            .setCancelable(false)
            .setPositiveButton("Masuk", null)
            .setNegativeButton(AppStrings.tr(this, "cancel")) { _, _ ->
                pendingPinGroup = null
                groupPinDialog = null
            }
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                val pin = input.text.toString().trim()
                if (pin.isEmpty()) {
                    Toast.makeText(this, "Masukkan PIN terlebih dahulu", Toast.LENGTH_SHORT).show()
                } else {
                    ChatClientManager.verifyGroupPin(grp.id, pin)
                }
            }
        }
        groupPinDialog = dlg
        dlg.show()
    }

    private fun rebuildConversations() {
        val en = AppStrings.isEnglish(this)
        val onlineIds = ChatClientManager.onlineUsers.map { it.userId }.toSet()
        val otherOnline = ChatClientManager.onlineUsers.filter {
            it.userId != ChatClientManager.userId && !ChatClientManager.hiddenContactIds.contains(it.userId)
        }
        val allContacts = (ChatClientManager.onlineUsers + ChatClientManager.knownUsers)
            .distinctBy { it.userId }
            .filter {
                it.userId != ChatClientManager.userId &&
                    it.userId.isNotBlank() &&
                    !ChatClientManager.hiddenContactIds.contains(it.userId)
            }

        binding.tabChats.text = if (en) "Chats" else "Obrolan"
        binding.tabActive.text = if (en) "Active (${otherOnline.size})" else "Aktif (${otherOnline.size})"
        binding.tabAllContacts.text = if (en) "Contacts (${allContacts.size})" else "Kontak (${allContacts.size})"

        val list = mutableListOf<ConversationItem>()

        if (currentTab == "chats") {
            ChatClientManager.groupsList
                .filter { it.adminId == ChatClientManager.userId || it.members.contains(ChatClientManager.userId) }
                .forEach { g ->
                val msgs = ChatClientManager.messagesByRoom[g.id].orEmpty()
                val last = msgs.lastOrNull()
                val lockMark = if (g.hasPin) "🔒 " else ""
                val defaultSub = if (g.hasPin) "Grup Pakai PIN" else "Grup Terbuka"
                val draft = ChatClientManager.getDraft(this, g.id)
                val sub = if (draft.isNotBlank()) "📝 [Draft] $draft" else formatLastMessage(last, defaultSub)
                list.add(
                    ConversationItem(
                        roomId = g.id,
                        title = "$lockMark${g.name}",
                        subtitle = sub,
                        avatarUrl = g.avatarUrl,
                        isGroup = true,
                        isOnline = true,
                        targetUserId = "",
                        unreadCount = ChatClientManager.unreadByRoom[g.id] ?: 0,
                        lastTimestamp = last?.timestamp ?: 0L
                    )
                )
            }

            allContacts.forEach { u ->
                val dmId = ChatClientManager.getDmRoomId(ChatClientManager.userId, u.userId)
                val msgs = ChatClientManager.messagesByRoom[dmId].orEmpty()
                if (msgs.isNotEmpty() || onlineIds.contains(u.userId)) {
                    val last = msgs.lastOrNull()
                    val isOnline = onlineIds.contains(u.userId)
                    val defaultSub = if (isOnline) "● Online (${u.platform})" else "Ketuk untuk chat privat"
                    val draft = ChatClientManager.getDraft(this, dmId)
                    val sub = if (draft.isNotBlank()) "📝 [Draft] $draft" else formatLastMessage(last, defaultSub)
                    list.add(
                        ConversationItem(
                            roomId = dmId,
                            title = u.name,
                            subtitle = sub,
                            avatarUrl = u.avatarUrl,
                            isGroup = false,
                            isOnline = isOnline,
                            targetUserId = u.userId,
                            unreadCount = ChatClientManager.unreadByRoom[dmId] ?: 0,
                            lastTimestamp = last?.timestamp ?: 0L
                        )
                    )
                }
            }
        } else {
            val source = if (currentTab == "active") otherOnline else allContacts
            source.forEach { u ->
                val dmId = ChatClientManager.getDmRoomId(ChatClientManager.userId, u.userId)
                val isOnline = onlineIds.contains(u.userId)
                list.add(
                    ConversationItem(
                        roomId = dmId,
                        title = u.name,
                        subtitle = if (isOnline) "● Sedang Aktif (${u.platform})" else "Offline • Akun terdaftar",
                        avatarUrl = u.avatarUrl,
                        isGroup = false,
                        isOnline = isOnline,
                        targetUserId = u.userId,
                        unreadCount = ChatClientManager.unreadByRoom[dmId] ?: 0,
                        lastTimestamp = 0L
                    )
                )
            }
        }

        val sorted = list.sortedWith(
            compareByDescending<ConversationItem> { it.lastTimestamp }
                .thenByDescending { it.isOnline }
        ).filter {
            searchQuery.isEmpty() ||
                it.title.lowercase().contains(searchQuery) ||
                it.subtitle.lowercase().contains(searchQuery)
        }

        adapter.submitList(sorted)
    }

    private fun formatLastMessage(msg: ChatMessage?, fallback: String): String {
        if (msg == null) return fallback
        val prefix = if (msg.userId == ChatClientManager.userId) "Anda: " else if (msg.name.isNotBlank()) "${msg.name}: " else ""
        return when {
            msg.type == "system" -> msg.text
            msg.sticker.isNotBlank() -> "${prefix}Stiker ${msg.sticker}"
            msg.videoUrl.isNotBlank() -> "${prefix}🎥 Video"
            msg.fileUrl.isNotBlank() -> "${prefix}📄 ${msg.fileName.ifBlank { "Dokumen" }}"
            msg.imageUrl.isNotBlank() -> "${prefix}📷 Foto"
            else -> "$prefix${msg.text}"
        }
    }

    private fun showConversationOptionsDialog(item: ConversationItem) {
        val actions = mutableListOf<String>()
        val callbacks = mutableListOf<() -> Unit>()

        if (item.isGroup) {
            actions.add(AppStrings.tr(this, "change_group_photo"))
            callbacks.add {
                pendingEditGroupId = item.roomId
                pickEditGroupPhotoLauncher.launch("image/*")
            }
        }

        actions.add(AppStrings.tr(this, "clear_chat_action"))
        callbacks.add {
            AlertDialog.Builder(this)
                .setTitle(AppStrings.tr(this, "delete_chat_title"))
                .setMessage(AppStrings.tr(this, "delete_chat_msg"))
                .setPositiveButton(AppStrings.tr(this, "delete")) { _, _ ->
                    ChatClientManager.clearRoomHistory(this, item.roomId)
                }
                .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                .show()
        }

        if (item.isGroup) {
            actions.add("🗑 " + AppStrings.tr(this, "delete_group_title").removeSuffix("?"))
            callbacks.add {
                AlertDialog.Builder(this)
                    .setTitle(AppStrings.tr(this, "delete_group_title"))
                    .setMessage(AppStrings.tr(this, "delete_group_msg"))
                    .setPositiveButton(AppStrings.tr(this, "delete")) { _, _ ->
                        ChatClientManager.deleteGroup(this, item.roomId)
                    }
                    .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                    .show()
            }
        } else if (item.targetUserId.isNotEmpty()) {
            actions.add("🗑 Hapus Kontak")
            callbacks.add {
                AlertDialog.Builder(this)
                    .setTitle("Hapus Kontak?")
                    .setMessage("Yakin ingin menghapus kontak \"${item.title}\" beserta riwayat chatnya?")
                    .setPositiveButton(AppStrings.tr(this, "delete")) { _, _ ->
                        ChatClientManager.deleteContact(this, item.targetUserId)
                    }
                    .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                    .show()
            }
        }

        AlertDialog.Builder(this)
            .setTitle(item.title)
            .setItems(actions.toTypedArray()) { _, which -> callbacks[which].invoke() }
            .show()
    }

    private fun showAddContactDialog() {
        val en = AppStrings.isEnglish(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etName = EditText(this).apply { hint = if (en) "Contact Name" else "Nama Kontak" }
        val etId = EditText(this).apply { hint = if (en) "Friend's Account Code (from Settings)" else "Kode Akun Teman (lihat di Pengaturan teman)" }
        container.addView(etName)
        container.addView(etId)

        AlertDialog.Builder(this)
            .setTitle(if (en) "Add Contact" else "Tambah Kontak Baru")
            .setMessage(if (en) "Enter your friend's Account Code (shown in their Settings -> Account Description) for exact 1-on-1 chat." else "Masukkan Kode Akun teman (tertera di Pengaturan -> Deskripsi Akun HP teman) agar chat langsung tepat sasaran.")
            .setView(container)
            .setPositiveButton(if (en) "Save" else "Simpan") { _, _ ->
                val n = etName.text.toString().trim()
                if (n.isNotEmpty()) {
                    ChatClientManager.addManualContact(this, n, etId.text.toString().trim())
                    Toast.makeText(this, if (en) "Contact saved" else "Kontak ditambahkan", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(AppStrings.tr(this, "cancel"), null)
            .show()
    }

    private fun showCreateGroupDialog() {
        pendingNewGroupAvatarUrl = ""
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val input = EditText(this).apply {
            hint = AppStrings.tr(this@HomeActivity, "create_group_hint")
        }
        val btnPickPhoto = Button(this).apply {
            text = AppStrings.tr(this@HomeActivity, "pick_group_photo")
            isAllCaps = false
            setOnClickListener { pickGroupPhotoLauncher.launch("image/*") }
        }
        pendingNewGroupPhotoLabel = btnPickPhoto

        val rg = RadioGroup(this)
        val rbOpen = RadioButton(this).apply {
            text = AppStrings.tr(this@HomeActivity, "group_open")
            isChecked = true
        }
        val rbPin = RadioButton(this).apply {
            text = AppStrings.tr(this@HomeActivity, "group_pin")
        }
        rg.addView(rbOpen)
        rg.addView(rbPin)

        val etPin = EditText(this).apply {
            hint = AppStrings.tr(this@HomeActivity, "group_pin_hint")
            inputType = InputType.TYPE_CLASS_NUMBER
            visibility = View.GONE
        }
        rg.setOnCheckedChangeListener { _, checkedId ->
            etPin.visibility = if (checkedId == rbPin.id) View.VISIBLE else View.GONE
        }

        container.addView(input)
        container.addView(btnPickPhoto)
        container.addView(rg)
        container.addView(etPin)

        AlertDialog.Builder(this)
            .setTitle(AppStrings.tr(this, "create_group_title"))
            .setView(container)
            .setPositiveButton(AppStrings.tr(this, "create")) { _, _ ->
                val gName = input.text.toString().trim()
                val pinVal = if (rbPin.isChecked) etPin.text.toString().trim() else ""
                if (gName.isNotEmpty()) {
                    if (rbPin.isChecked && pinVal.isEmpty()) {
                        Toast.makeText(this, "Masukkan PIN grup terlebih dahulu", Toast.LENGTH_SHORT).show()
                        return@setPositiveButton
                    }
                    ChatClientManager.createGroupManually(this, gName, pendingNewGroupAvatarUrl, pinVal)
                }
            }
            .setNegativeButton(AppStrings.tr(this, "cancel"), null)
            .show()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel("chatlan_messages", "Pesan Chat LAN", NotificationManager.IMPORTANCE_HIGH)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun showWindowNotification(msg: ChatMessage) {
        val body = when {
            msg.sticker.isNotBlank() -> "Mengirim stiker ${msg.sticker}"
            msg.videoUrl.isNotBlank() -> "Mengirim video"
            msg.fileUrl.isNotBlank() -> "Mengirim dokumen"
            msg.imageUrl.isNotBlank() -> "Mengirim foto"
            else -> msg.text
        }
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, HomeActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notif = NotificationCompat.Builder(this, "chatlan_messages")
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Chat LAN • ${msg.name}")
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        getSystemService(NotificationManager::class.java)
            .notify((System.currentTimeMillis() % 10000).toInt(), notif)
    }
}
