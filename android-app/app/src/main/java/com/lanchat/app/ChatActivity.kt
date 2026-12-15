package com.lanchat.app

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lanchat.app.databinding.ActivityChatBinding
import com.lanchat.app.model.ChatMessage
import com.lanchat.app.network.ChatClientManager
import com.lanchat.app.network.ImageUploader
import com.lanchat.app.ui.AppStrings
import com.lanchat.app.ui.ChatAdapter
import kotlinx.coroutines.launch
import org.json.JSONObject

class ChatActivity : AppCompatActivity(), ChatClientManager.Listener {

    private lateinit var binding: ActivityChatBinding
    private lateinit var chatAdapter: ChatAdapter

    private var roomId: String = "general"
    private var roomTitle: String = "ALL USER ROOM"
    private var targetUserId: String = ""

    private var pendingPhotoUrl: String = ""
    private var pendingVideoUrl: String = ""
    private var replyToMessage: ChatMessage? = null

    private val stickers = arrayOf("😎", "🥳", "🔥", "🚀", "❤️", "😂", "😭", "🤯", "👍", "👏", "🙌", "💯", "🤩", "😴", "🤖", "🎉")
    private val reactionsList = arrayOf("👍", "❤️", "😂", "😮", "😢", "🔥")

    private val pickChatPhotoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            pendingVideoUrl = ""
            binding.pendingPhotoBar.visibility = View.VISIBLE
            binding.ivPendingPhoto.setImageURI(uri)
            binding.tvPendingMediaLabel.text = "Mengunggah foto..."
            lifecycleScope.launch {
                val url = ImageUploader.uploadImageUri(this@ChatActivity, ChatClientManager.serverBaseUrl, uri, 1080)
                if (url != null) {
                    pendingPhotoUrl = url
                    binding.tvPendingMediaLabel.text = "Foto siap dikirim"
                } else {
                    Toast.makeText(this@ChatActivity, "Gagal upload foto", Toast.LENGTH_SHORT).show()
                    binding.pendingPhotoBar.visibility = View.GONE
                }
            }
        }
    }

    private val pickChatVideoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            pendingPhotoUrl = ""
            binding.pendingPhotoBar.visibility = View.VISIBLE
            binding.ivPendingPhoto.setImageResource(android.R.drawable.ic_media_play)
            binding.tvPendingMediaLabel.text = "Mengunggah video..."
            lifecycleScope.launch {
                val url = ImageUploader.uploadVideoUri(this@ChatActivity, ChatClientManager.serverBaseUrl, uri)
                if (url != null) {
                    pendingVideoUrl = url
                    binding.tvPendingMediaLabel.text = "Video siap dikirim"
                } else {
                    Toast.makeText(this@ChatActivity, "Gagal upload video", Toast.LENGTH_SHORT).show()
                    binding.pendingPhotoBar.visibility = View.GONE
                }
            }
        }
    }

    private val pickGroupAvatarLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null && roomId.startsWith("grp_")) {
            lifecycleScope.launch {
                val url = ImageUploader.uploadImageUri(this@ChatActivity, ChatClientManager.serverBaseUrl, uri, 400)
                if (url != null) {
                    ChatClientManager.updateGroupAvatar(this@ChatActivity, roomId, url)
                    Toast.makeText(this@ChatActivity, "Foto grup diperbarui", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityChatBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.etMessage.hint = AppStrings.tr(this, "type_msg_hint")

        roomId = intent.getStringExtra("room_id") ?: "general"
        roomTitle = intent.getStringExtra("room_title") ?: "chatroomalluser"
        targetUserId = intent.getStringExtra("target_user_id") ?: ""

        ChatClientManager.activeChatRoomId = roomId
        ChatClientManager.clearUnread(roomId)
        ChatClientManager.addListener(this)
        ChatClientManager.markRoomAsRead(roomId)

        binding.tvRoomTitle.text = roomTitle
        binding.tvSubtitleInfo.text = if (roomId.startsWith("dm_")) "🔒 Chat Privat 1-on-1" else "● Terhubung WiFi LAN • Ketuk ikon untuk pengaturan grup"
        binding.btnOnlineUsers.text = "👥 ${ChatClientManager.onlineUsers.size}"

        refreshHeaderAvatar()
        val openGroupSettingsListener = View.OnClickListener {
            if (roomId.startsWith("grp_")) showGroupSettingsDialog()
        }
        binding.ivHeaderAvatar.setOnClickListener(openGroupSettingsListener)
        binding.layoutHeaderTitle.setOnClickListener(openGroupSettingsListener)

        chatAdapter = ChatAdapter(
            myUserId = ChatClientManager.userId,
            serverBaseUrl = ChatClientManager.serverBaseUrl,
            scope = lifecycleScope,
            onPhotoClick = { imageUrl -> showFullscreenPhoto(imageUrl) },
            onVideoClick = { videoUrl -> showFullscreenVideo(videoUrl) },
            onMessageLongClick = { msg -> showMessageActionsDialog(msg) }
        )
        binding.rvMessages.layoutManager = LinearLayoutManager(this).apply {
            stackFromEnd = true
        }
        binding.rvMessages.adapter = chatAdapter

        // Gulir chat ke kanan untuk Reply (Swipe-to-Reply)
        val swipeHandler = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.RIGHT) {
            override fun onMove(
                rv: RecyclerView,
                vh: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean = false

            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                val pos = vh.bindingAdapterPosition
                val msg = chatAdapter.getMessageAt(pos)
                if (msg != null && msg.type != "system") {
                    triggerReply(msg)
                }
                chatAdapter.notifyItemChanged(pos)
            }
        }
        ItemTouchHelper(swipeHandler).attachToRecyclerView(binding.rvMessages)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnAttachPlus.setOnClickListener { showAttachmentMenu() }
        binding.etMessage.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (count == 1 && s != null && start < s.length && s[start] == '@') {
                    if (start == 0 || s[start - 1] == ' ') {
                        showMentionPickerDialog(removeTrailingAt = true)
                    }
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.btnRemovePhoto.setOnClickListener {
            pendingPhotoUrl = ""
            pendingVideoUrl = ""
            binding.pendingPhotoBar.visibility = View.GONE
        }
        binding.btnCancelReply.setOnClickListener {
            replyToMessage = null
            binding.replyBar.visibility = View.GONE
        }
        binding.btnSend.setOnClickListener { sendMessage() }
        binding.btnChatMenu.setOnClickListener { showChatMenuDialog() }
        binding.btnOnlineUsers.visibility = View.VISIBLE

        refreshMessages()
    }

    override fun onResume() {
        super.onResume()
        ChatClientManager.isAppInForeground = true
        ChatClientManager.activeChatRoomId = roomId
        ChatClientManager.markRoomAsRead(roomId)
    }

    override fun onPause() {
        super.onPause()
        ChatClientManager.isAppInForeground = false
    }

    override fun onDestroy() {
        super.onDestroy()
        if (ChatClientManager.activeChatRoomId == roomId) {
            ChatClientManager.activeChatRoomId = null
        }
        ChatClientManager.removeListener(this)
    }

    override fun onStateUpdated() {
        runOnUiThread {
            binding.btnOnlineUsers.text = "👥 ${ChatClientManager.onlineUsers.size}"
            if (roomId.startsWith("grp_")) {
                ChatClientManager.groupsList.firstOrNull { it.id == roomId }?.let {
                    roomTitle = it.name
                    binding.tvRoomTitle.text = it.name
                }
            }
            refreshHeaderAvatar()
            refreshMessages()
        }
    }

    private fun refreshHeaderAvatar() {
        val avatarUrl = if (roomId.startsWith("grp_")) {
            ChatClientManager.groupsList.firstOrNull { it.id == roomId }?.avatarUrl ?: ""
        } else {
            ChatClientManager.knownUsers.firstOrNull { it.userId == targetUserId }?.avatarUrl ?: ""
        }
        if (avatarUrl.isNotBlank()) {
            ImageUploader.loadInto(lifecycleScope, ChatClientManager.serverBaseUrl, avatarUrl, binding.ivHeaderAvatar)
        }
    }

    override fun onNewMessage(msg: ChatMessage) {
        if (msg.roomId == roomId) {
            runOnUiThread {
                refreshMessages()
            }
        }
    }

    override fun onStatusChanged(statusText: String) {
        runOnUiThread {
            binding.tvSubtitleInfo.text = if (roomId.startsWith("dm_")) "🔒 Chat Privat • $statusText" else statusText
        }
    }

    override fun onError(message: String) {
        runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
    }

    private fun refreshMessages() {
        val list = ChatClientManager.messagesByRoom[roomId].orEmpty().toList()
        chatAdapter.setMessages(list)
        if (list.isNotEmpty()) {
            binding.rvMessages.scrollToPosition(list.size - 1)
        }
    }

    private fun showAttachmentMenu() {
        val en = AppStrings.isEnglish(this)
        val opts = arrayOf(
            if (en) "📷 Send Photo" else "📷 Kirim Foto",
            if (en) "🎥 Send Video" else "🎥 Kirim Video",
            if (en) "😊 Send Sticker" else "😊 Kirim Stiker",
            if (en) "@ Tag User" else "@ Tag Akun"
        )
        AlertDialog.Builder(this)
            .setTitle(if (en) "Attach" else "Kirim Lampiran")
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> pickChatPhotoLauncher.launch("image/*")
                    1 -> pickChatVideoLauncher.launch("video/*")
                    2 -> showStickerPickerDialog()
                    3 -> showMentionPickerDialog(removeTrailingAt = false)
                }
            }
            .show()
    }

    private fun showStickerPickerDialog() {
        AlertDialog.Builder(this)
            .setTitle("Pilih Stiker")
            .setItems(stickers) { _, which ->
                sendMessage(sticker = stickers[which])
            }
            .setNegativeButton("Tutup", null)
            .show()
    }

    private fun showMentionPickerDialog(removeTrailingAt: Boolean) {
        val users = (ChatClientManager.onlineUsers + ChatClientManager.knownUsers)
            .distinctBy { it.userId }
            .filter { it.userId != ChatClientManager.userId && it.name.isNotBlank() }

        if (users.isEmpty()) {
            Toast.makeText(this, "Belum ada user lain untuk ditandai", Toast.LENGTH_SHORT).show()
            return
        }

        val labels = users.map { "@${it.name}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Tag Akun di Chat")
            .setItems(labels) { _, which ->
                val tag = "@${users[which].name} "
                val current = binding.etMessage.text.toString()
                val base = if (removeTrailingAt && current.endsWith("@")) {
                    current.dropLast(1)
                } else {
                    current
                }
                val updated = "$base$tag"
                binding.etMessage.setText(updated)
                binding.etMessage.setSelection(updated.length)
            }
            .setNegativeButton("Batal", null)
            .show()
    }

    private fun showChatMenuDialog() {
        if (roomId.startsWith("grp_")) {
            showGroupSettingsDialog()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(roomTitle)
            .setItems(arrayOf(AppStrings.tr(this, "clear_chat_action"))) { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle(AppStrings.tr(this, "delete_chat_title"))
                    .setMessage(AppStrings.tr(this, "delete_chat_msg"))
                    .setPositiveButton(AppStrings.tr(this, "delete")) { _, _ ->
                        ChatClientManager.clearRoomHistory(this, roomId)
                    }
                    .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                    .show()
            }
            .show()
    }

    private fun showGroupSettingsDialog() {
        val groupObj = ChatClientManager.groupsList.firstOrNull { it.id == roomId }
        val isAdmin = groupObj?.adminId == ChatClientManager.userId
        val actions = mutableListOf<String>()
        val callbacks = mutableListOf<() -> Unit>()

        actions.add(AppStrings.tr(this, "rename_group_action"))
        callbacks.add { showRenameGroupDialog() }

        actions.add(AppStrings.tr(this, "change_group_photo"))
        callbacks.add { pickGroupAvatarLauncher.launch("image/*") }

        if (isAdmin) {
            actions.add(AppStrings.tr(this, "invite_member_action"))
            callbacks.add { showAdminInviteDialog() }

            actions.add(AppStrings.tr(this, "promote_admin_action"))
            callbacks.add { showPromoteAdminDialog() }
        }

        actions.add(AppStrings.tr(this, "clear_chat_action"))
        callbacks.add {
            AlertDialog.Builder(this)
                .setTitle(AppStrings.tr(this, "delete_chat_title"))
                .setMessage(AppStrings.tr(this, "delete_chat_msg"))
                .setPositiveButton(AppStrings.tr(this, "delete")) { _, _ ->
                    ChatClientManager.clearRoomHistory(this, roomId)
                }
                .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                .show()
        }

        actions.add("🗑 " + AppStrings.tr(this, "delete_group_title").removeSuffix("?"))
        callbacks.add {
            AlertDialog.Builder(this)
                .setTitle(AppStrings.tr(this, "delete_group_title"))
                .setMessage(AppStrings.tr(this, "delete_group_msg"))
                .setPositiveButton(AppStrings.tr(this, "delete")) { _, _ ->
                    ChatClientManager.deleteGroup(this, roomId)
                    finish()
                }
                .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                .show()
        }

        AlertDialog.Builder(this)
            .setTitle("Pengaturan Grup • $roomTitle")
            .setItems(actions.toTypedArray()) { _, which -> callbacks[which].invoke() }
            .show()
    }

    private fun showRenameGroupDialog() {
        val input = EditText(this).apply {
            setText(roomTitle)
            hint = "Nama grup baru"
        }
        AlertDialog.Builder(this)
            .setTitle("Ubah Nama Grup")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("Konfirmasi")
                        .setMessage("Yakin mengubah nama grup menjadi \"$newName\"?")
                        .setPositiveButton("Ya") { _, _ ->
                            ChatClientManager.updateGroupName(this, roomId, newName)
                            roomTitle = newName
                            binding.tvRoomTitle.text = newName
                        }
                        .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                        .show()
                }
            }
            .setNegativeButton(AppStrings.tr(this, "cancel"), null)
            .show()
    }

    private fun showPromoteAdminDialog() {
        val candidates = (ChatClientManager.onlineUsers + ChatClientManager.knownUsers)
            .distinctBy { it.userId }
            .filter { it.userId != ChatClientManager.userId }
        if (candidates.isEmpty()) {
            Toast.makeText(this, "Belum ada user lain", Toast.LENGTH_SHORT).show()
            return
        }
        val names = candidates.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Pilih Admin Grup Baru")
            .setItems(names) { _, which ->
                val chosen = candidates[which]
                AlertDialog.Builder(this)
                    .setTitle("Konfirmasi Admin")
                    .setMessage("Jadikan ${chosen.name} sebagai Admin grup ini?")
                    .setPositiveButton("Ya") { _, _ ->
                        ChatClientManager.promoteGroupAdmin(this, roomId, chosen.userId)
                        Toast.makeText(this, "${chosen.name} sekarang Admin grup", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                    .show()
            }
            .setNegativeButton(AppStrings.tr(this, "cancel"), null)
            .show()
    }

    private fun showAdminInviteDialog() {
        val groupObj = ChatClientManager.groupsList.firstOrNull { it.id == roomId } ?: return
        val candidates = (ChatClientManager.onlineUsers + ChatClientManager.knownUsers)
            .distinctBy { it.userId }
            .filter { it.userId != ChatClientManager.userId && !groupObj.members.contains(it.userId) }

        if (candidates.isEmpty()) {
            Toast.makeText(this, "Semua kontak sudah tergabung di grup ini", Toast.LENGTH_SHORT).show()
            return
        }

        val names = candidates.map { it.name }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Undang Anggota ke Grup")
            .setItems(names) { _, which ->
                ChatClientManager.inviteToGroup(roomId, candidates[which].userId)
                Toast.makeText(this, "${candidates[which].name} ditambahkan ke grup", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(AppStrings.tr(this, "cancel"), null)
            .show()
    }

    private fun triggerReply(msg: ChatMessage) {
        replyToMessage = msg
        binding.replyBar.visibility = View.VISIBLE
        binding.tvReplyTargetName.text = msg.name.ifBlank { "User" }
        binding.tvReplyTargetText.text = when {
            msg.sticker.isNotBlank() -> "Stiker ${msg.sticker}"
            msg.videoUrl.isNotBlank() -> "🎥 Video"
            msg.imageUrl.isNotBlank() -> "📷 Foto"
            else -> msg.text
        }
    }

    private fun showMessageActionsDialog(msg: ChatMessage) {
        val options = mutableListOf(
            AppStrings.tr(this, "react_action"),
            AppStrings.tr(this, "reply_action"),
            AppStrings.tr(this, "copy_action")
        )
        if (msg.userId == ChatClientManager.userId) {
            options.add(AppStrings.tr(this, "delete_action"))
        }
        AlertDialog.Builder(this)
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> showReactionPicker(msg)
                    1 -> triggerReply(msg)
                    2 -> {
                        val textToCopy = msg.text.ifBlank { msg.sticker }
                        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Chat LAN", textToCopy))
                        Toast.makeText(this, "Pesan disalin!", Toast.LENGTH_SHORT).show()
                    }
                    3 -> {
                        AlertDialog.Builder(this)
                            .setTitle(AppStrings.tr(this, "delete_msg_title"))
                            .setMessage(AppStrings.tr(this, "delete_msg_confirm"))
                            .setPositiveButton(AppStrings.tr(this, "delete")) { _, _ ->
                                val payload = JSONObject().apply {
                                    put("type", "delete_message")
                                    put("messageId", msg.id)
                                    put("roomId", roomId)
                                }.toString()
                                ChatClientManager.sendRawJson(payload)
                            }
                            .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                            .show()
                    }
                }
            }
            .show()
    }

    private fun showReactionPicker(msg: ChatMessage) {
        AlertDialog.Builder(this)
            .setTitle("Pilih Reaksi")
            .setItems(reactionsList) { _, which ->
                val payload = JSONObject().apply {
                    put("type", "react_message")
                    put("messageId", msg.id)
                    put("roomId", roomId)
                    put("emoji", reactionsList[which])
                }.toString()
                ChatClientManager.sendRawJson(payload)
            }
            .show()
    }

    private fun sendMessage(sticker: String = "") {
        val text = if (sticker.isEmpty()) binding.etMessage.text.toString().trim() else ""
        if (text.isEmpty() && pendingPhotoUrl.isEmpty() && pendingVideoUrl.isEmpty() && sticker.isEmpty()) return

        val rep = replyToMessage
        val repSnippet = when {
            rep == null -> ""
            rep.sticker.isNotBlank() -> "Stiker ${rep.sticker}"
            rep.videoUrl.isNotBlank() -> "🎥 Video"
            rep.imageUrl.isNotBlank() -> "📷 Foto"
            else -> rep.text
        }

        val msg = ChatMessage(
            id = "msg_${System.currentTimeMillis()}_${(100..999).random()}",
            roomId = roomId,
            type = "chat",
            userId = ChatClientManager.userId,
            name = ChatClientManager.displayName,
            avatarUrl = ChatClientManager.uploadedAvatarUrl,
            text = text,
            imageUrl = pendingPhotoUrl,
            videoUrl = pendingVideoUrl,
            sticker = sticker,
            replyToId = rep?.id ?: "",
            replyToName = rep?.name ?: "",
            replyToText = repSnippet,
            status = "pending",
            timestamp = System.currentTimeMillis()
        )
        ChatClientManager.sendChatMessage(this, msg, targetUserId)
        if (sticker.isEmpty()) {
            binding.etMessage.setText("")
            pendingPhotoUrl = ""
            pendingVideoUrl = ""
            binding.pendingPhotoBar.visibility = View.GONE
        }
        replyToMessage = null
        binding.replyBar.visibility = View.GONE
    }

    private fun showFullscreenPhoto(imageUrl: String) {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val iv = ImageView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnClickListener { dialog.dismiss() }
        }
        ImageUploader.loadInto(lifecycleScope, ChatClientManager.serverBaseUrl, imageUrl, iv)
        dialog.setContentView(iv)
        dialog.show()
    }

    private fun showFullscreenVideo(videoUrl: String) {
        runCatching {
            val fullUrl = if (videoUrl.startsWith("http")) videoUrl else "${ChatClientManager.serverBaseUrl}$videoUrl"
            val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
            val vv = VideoView(this).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                setVideoURI(Uri.parse(fullUrl))
                val mc = MediaController(this@ChatActivity)
                mc.setAnchorView(this)
                setMediaController(mc)
                setOnPreparedListener { start() }
                setOnErrorListener { _, _, _ ->
                    Toast.makeText(this@ChatActivity, "Video tidak dapat diputar", Toast.LENGTH_SHORT).show()
                    true
                }
            }
            dialog.setContentView(vv)
            dialog.show()
        }
    }
}
