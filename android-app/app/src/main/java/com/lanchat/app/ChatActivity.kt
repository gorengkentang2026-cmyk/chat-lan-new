package com.lanchat.app

import android.Manifest
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Base64
import java.util.concurrent.LinkedBlockingQueue
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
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
import java.io.File

class ChatActivity : AppCompatActivity(), ChatClientManager.Listener {

    private lateinit var binding: ActivityChatBinding
    private lateinit var chatAdapter: ChatAdapter

    private var roomId: String = "general"
    private var roomTitle: String = "ALL USER ROOM"
    private var targetUserId: String = ""

    private var pendingPhotoUrl: String = ""
    private var pendingVideoUrl: String = ""
    private var pendingFileUrl: String = ""
    private var pendingFileName: String = ""
    private var isGroupPinUnlocked: Boolean = false
    private var groupPinDialog: AlertDialog? = null
    private var replyToMessage: ChatMessage? = null
    private var cameraPhotoUri: Uri? = null

    private var activeCallDialog: AlertDialog? = null
    private var callToneGenerator: ToneGenerator? = null
    private val callHandler = Handler(Looper.getMainLooper())
    private var callAccepted = false
    private var callSeconds = 0
    private var callTimerRunnable: Runnable? = null
    @Volatile private var isAudioStreaming = false
    @Volatile private var isMicMuted = false
    private var audioTrack: AudioTrack? = null
    private var audioRecordThread: Thread? = null
    private var audioPlayThread: Thread? = null
    private val audioPlayQueue = LinkedBlockingQueue<ByteArray>(50)
    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null
    private var pendingCallAction: (() -> Unit)? = null

    private val recordAudioPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            pendingCallAction?.invoke()
            pendingCallAction = null
        } else {
            Toast.makeText(this, "Izin mikrofon diperlukan untuk suara panggilan", Toast.LENGTH_SHORT).show()
            pendingCallAction?.invoke()
            pendingCallAction = null
        }
    }

    private val reactionsList = arrayOf("👍", "❤️", "😂", "😮", "😢", "🔥")

    private val takeCameraPhotoLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok: Boolean ->
        val uri = cameraPhotoUri
        if (ok && uri != null) {
            pendingVideoUrl = ""
            pendingFileUrl = ""
            pendingFileName = ""
            binding.pendingPhotoBar.visibility = View.VISIBLE
            binding.ivPendingPhoto.setImageURI(uri)
            binding.tvPendingMediaLabel.text = "Mengunggah foto kamera..."
            lifecycleScope.launch {
                val url = ImageUploader.uploadImageUri(this@ChatActivity, ChatClientManager.serverBaseUrl, uri, 1080)
                if (url != null) {
                    pendingPhotoUrl = url
                    binding.tvPendingMediaLabel.text = "Foto kamera siap dikirim"
                } else {
                    Toast.makeText(this@ChatActivity, "Gagal upload foto", Toast.LENGTH_SHORT).show()
                    binding.pendingPhotoBar.visibility = View.GONE
                }
            }
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted: Boolean ->
        if (granted) {
            openCameraForPhoto()
        } else {
            Toast.makeText(this, "Izin kamera diperlukan untuk mengambil foto", Toast.LENGTH_SHORT).show()
        }
    }

    private val pickChatPhotoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            pendingVideoUrl = ""
            pendingFileUrl = ""
            pendingFileName = ""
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
            pendingFileUrl = ""
            pendingFileName = ""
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

    private val pickDocumentLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            pendingPhotoUrl = ""
            pendingVideoUrl = ""
            val fname = ImageUploader.getFileName(this, uri)
            binding.pendingPhotoBar.visibility = View.VISIBLE
            binding.ivPendingPhoto.setImageResource(android.R.drawable.ic_menu_save)
            binding.tvPendingMediaLabel.text = "Mengunggah $fname..."
            lifecycleScope.launch {
                val url = ImageUploader.uploadDocumentUri(this@ChatActivity, ChatClientManager.serverBaseUrl, uri, fname)
                if (url != null) {
                    pendingFileUrl = url
                    pendingFileName = fname
                    binding.tvPendingMediaLabel.text = "📄 $fname siap dikirim"
                } else {
                    Toast.makeText(this@ChatActivity, "Gagal upload dokumen (maks 50MB)", Toast.LENGTH_SHORT).show()
                    binding.pendingPhotoBar.visibility = View.GONE
                }
            }
        }
    }

    private val pickGroupAvatarLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null && roomId.startsWith("grp_")) {
            AlertDialog.Builder(this)
                .setTitle("Konfirmasi Foto Grup")
                .setMessage("Yakin mengubah foto profil grup ini?")
                .setPositiveButton("Ya") { _, _ ->
                    lifecycleScope.launch {
                        val url = ImageUploader.uploadImageUri(this@ChatActivity, ChatClientManager.serverBaseUrl, uri, 400)
                        if (url != null) {
                            ChatClientManager.updateGroupAvatar(this@ChatActivity, roomId, url)
                            Toast.makeText(this@ChatActivity, "Foto grup diperbarui", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                .show()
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
        binding.tvSubtitleInfo.text = if (roomId.startsWith("dm_")) "🔒 Chat Privat" else "● Ketuk ikon untuk pengaturan grup"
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
            onFileClick = { fileUrl, fileName -> downloadDocument(fileUrl, fileName) },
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
        val savedDraft = ChatClientManager.getDraft(this, roomId)
        if (savedDraft.isNotEmpty()) {
            binding.etMessage.setText(savedDraft)
            binding.etMessage.setSelection(savedDraft.length)
        }

        binding.etMessage.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val fullText = s?.toString() ?: ""
                ChatClientManager.saveDraft(this@ChatActivity, roomId, fullText)
                val cursor = binding.etMessage.selectionStart.coerceIn(0, fullText.length)
                val beforeCursor = fullText.substring(0, cursor)
                val match = Regex("(?:^|\\s)@([^\\s@]*)$").find(beforeCursor)
                if (match != null) {
                    showInlineMentionSuggestions(match.groupValues[1], match.range.first + (if (match.value.startsWith(" ")) 1 else 0), cursor)
                } else {
                    binding.mentionPopupContainer.visibility = View.GONE
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.btnCall.setOnClickListener { startVoiceCall() }

        if (intent.getBooleanExtra("auto_start_call", false)) {
            callAccepted = true
            val pName = intent.getStringExtra("call_peer_name") ?: roomTitle
            val pUid = intent.getStringExtra("call_peer_uid") ?: targetUserId
            showConnectedCallDialog(pName, pUid)
        }
        binding.btnRemovePhoto.setOnClickListener {
            pendingPhotoUrl = ""
            pendingVideoUrl = ""
            pendingFileUrl = ""
            pendingFileName = ""
            binding.pendingPhotoBar.visibility = View.GONE
        }
        binding.btnCancelReply.setOnClickListener {
            replyToMessage = null
            binding.replyBar.visibility = View.GONE
        }
        binding.btnSend.setOnClickListener { sendMessage() }
        binding.btnChatMenu.setOnClickListener { showChatMenuDialog() }
        binding.btnOnlineUsers.visibility = View.VISIBLE

        checkAndEnforceGroupPinLock()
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
        stopAudioStreaming()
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
        } else if (!roomId.startsWith("grp_")) {
            binding.ivHeaderAvatar.setImageResource(R.drawable.ic_default_avatar)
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
            binding.tvSubtitleInfo.text = if (roomId.startsWith("dm_")) "🔒 Chat Privat" else "● Ketuk ikon untuk pengaturan grup"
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
            if (en) "📸 Take Photo (Camera)" else "📸 Ambil Foto (Kamera)",
            if (en) "🖼️ Choose Photo (Gallery)" else "🖼️ Pilih Foto (Galeri)",
            if (en) "🎥 Send Video" else "🎥 Kirim Video",
            if (en) "📄 Send Document / File" else "📄 Kirim Dokumen / File"
        )
        AlertDialog.Builder(this)
            .setTitle(if (en) "Attach" else "Kirim Lampiran")
            .setItems(opts) { _, which ->
                when (which) {
                    0 -> launchCameraCapture()
                    1 -> pickChatPhotoLauncher.launch("image/*")
                    2 -> pickChatVideoLauncher.launch("video/*")
                    3 -> pickDocumentLauncher.launch(arrayOf("*/*"))
                }
            }
            .show()
    }

    private fun launchCameraCapture() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            openCameraForPhoto()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun openCameraForPhoto() {
        runCatching {
            val file = File(cacheDir, "cam_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            cameraPhotoUri = uri
            takeCameraPhotoLauncher.launch(uri)
        }.onFailure {
            Toast.makeText(this, "Kamera tidak tersedia di perangkat ini", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showInlineMentionSuggestions(query: String, atIndex: Int, cursorIndex: Int) {
        val grp = if (roomId.startsWith("grp_")) {
            ChatClientManager.groupsList.firstOrNull { it.id == roomId }
        } else null
        val users = (ChatClientManager.onlineUsers + ChatClientManager.knownUsers)
            .distinctBy { it.userId }
            .filter {
                it.userId != ChatClientManager.userId &&
                    it.name.isNotBlank() &&
                    (grp == null || grp.adminId == it.userId || grp.members.contains(it.userId)) &&
                    (query.isBlank() || it.name.contains(query, ignoreCase = true))
            }

        if (users.isEmpty()) {
            binding.mentionPopupContainer.visibility = View.GONE
            return
        }

        val labels = users.map { "@${it.name}" }
        binding.lvMentionSuggestions.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        binding.lvMentionSuggestions.setOnItemClickListener { _, _, position, _ ->
            val chosen = users[position]
            val current = binding.etMessage.text.toString()
            val safeStart = atIndex.coerceIn(0, current.length)
            val safeEnd = cursorIndex.coerceIn(safeStart, current.length)
            val tag = "@${chosen.name} "
            val updated = current.substring(0, safeStart) + tag + current.substring(safeEnd)
            binding.etMessage.setText(updated)
            binding.etMessage.setSelection((safeStart + tag.length).coerceAtMost(updated.length))
            binding.mentionPopupContainer.visibility = View.GONE
        }
        binding.mentionPopupContainer.visibility = View.VISIBLE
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

        val memberCount = (groupObj?.members.orEmpty() + listOfNotNull(groupObj?.adminId)).filter { it.isNotBlank() }.distinct().size
        actions.add("👥 Lihat Anggota Grup ($memberCount)")
        callbacks.add { showGroupMembersDialog() }

        actions.add(AppStrings.tr(this, "rename_group_action"))
        callbacks.add { showRenameGroupDialog() }

        actions.add(AppStrings.tr(this, "change_group_photo"))
        callbacks.add { pickGroupAvatarLauncher.launch("image/*") }

        if (isAdmin || groupObj?.members?.contains(ChatClientManager.userId) == true) {
            actions.add(AppStrings.tr(this, "invite_member_action"))
            callbacks.add { showAdminInviteDialog() }
        }

        if (isAdmin) {
            actions.add("🗑 Hapus Foto Profil Grup")
            callbacks.add {
                AlertDialog.Builder(this)
                    .setTitle("Konfirmasi")
                    .setMessage("Yakin ingin menghapus foto profil grup \"$roomTitle\"?")
                    .setPositiveButton("Ya, Hapus") { _, _ ->
                        ChatClientManager.updateGroupAvatar(this, roomId, "")
                        Toast.makeText(this, "Foto profil grup dihapus", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                    .show()
            }

            actions.add("🚫 Keluarkan Anggota")
            callbacks.add { showRemoveMemberDialog() }

            actions.add("🔐 Ubah Akses Grup (Terbuka / PIN)")
            callbacks.add { showEditGroupPinDialog() }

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
        val names = candidates.map { u ->
            val badge = if (u.platform == "android") "📱 Android" else "🌐 Browser/PC"
            "${u.name} ($badge)"
        }.toTypedArray()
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

        val names = candidates.map { u ->
            val badge = if (u.platform == "android") "📱 Android" else "🌐 Browser/PC"
            "${u.name} ($badge)"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Undang Anggota ke Grup")
            .setItems(names) { _, which ->
                val chosen = candidates[which]
                AlertDialog.Builder(this)
                    .setTitle("Konfirmasi Undangan")
                    .setMessage("Tambahkan ${chosen.name} ke grup \"$roomTitle\"?")
                    .setPositiveButton("Ya") { _, _ ->
                        ChatClientManager.inviteToGroup(roomId, chosen.userId)
                        Toast.makeText(this, "${chosen.name} ditambahkan ke grup", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                    .show()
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
        val groupObj = ChatClientManager.groupsList.firstOrNull { it.id == roomId }
        val isAdmin = groupObj?.adminId == ChatClientManager.userId
        if (msg.userId == ChatClientManager.userId || isAdmin) {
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
                                ChatClientManager.sendDeleteMessage(this, roomId, msg.id)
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
        if (text.isEmpty() && pendingPhotoUrl.isEmpty() && pendingVideoUrl.isEmpty() && pendingFileUrl.isEmpty() && sticker.isEmpty()) return

        val rep = replyToMessage
        val repSnippet = when {
            rep == null -> ""
            rep.sticker.isNotBlank() -> "Stiker ${rep.sticker}"
            rep.videoUrl.isNotBlank() -> "🎥 Video"
            rep.fileUrl.isNotBlank() -> "📄 ${rep.fileName.ifBlank { "Dokumen" }}"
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
            fileUrl = pendingFileUrl,
            fileName = pendingFileName,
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
            ChatClientManager.saveDraft(this, roomId, "")
            binding.mentionPopupContainer.visibility = View.GONE
            pendingPhotoUrl = ""
            pendingVideoUrl = ""
            pendingFileUrl = ""
            pendingFileName = ""
            binding.pendingPhotoBar.visibility = View.GONE
        }
        replyToMessage = null
        binding.replyBar.visibility = View.GONE
    }

    private fun downloadDocument(fileUrl: String, fileName: String) {
        Toast.makeText(this, "Mengunduh $fileName...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val ok = ImageUploader.saveDocumentToDownloads(this@ChatActivity, ChatClientManager.serverBaseUrl, fileUrl, fileName)
            Toast.makeText(
                this@ChatActivity,
                if (ok) "✅ $fileName tersimpan di Downloads/RDA Messenger" else "Gagal mengunduh dokumen",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    @Suppress("ClickableViewAccessibility")
    private fun showFullscreenPhoto(imageUrl: String) {
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        dialog.setCancelable(true)
        val root = android.widget.FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(0xFF000000.toInt())
        }
        val iv = ImageView(this).apply {
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
        }

        var currentScale = 1f
        var lastTouchX = 0f
        var lastTouchY = 0f
        var activePointerId = MotionEvent.INVALID_POINTER_ID

        val scaleDetector = android.view.ScaleGestureDetector(this, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: android.view.ScaleGestureDetector): Boolean {
                currentScale = (currentScale * detector.scaleFactor).coerceIn(1f, 5f)
                iv.scaleX = currentScale
                iv.scaleY = currentScale
                if (currentScale <= 1.01f) {
                    iv.translationX = 0f
                    iv.translationY = 0f
                }
                return true
            }
        })

        val tapDetector = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (currentScale > 1.2f) {
                    currentScale = 1f
                    iv.scaleX = 1f
                    iv.scaleY = 1f
                    iv.translationX = 0f
                    iv.translationY = 0f
                } else {
                    currentScale = 2.5f
                    iv.scaleX = currentScale
                    iv.scaleY = currentScale
                }
                return true
            }
        })

        iv.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            tapDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                    activePointerId = event.getPointerId(0)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!scaleDetector.isInProgress && currentScale > 1.01f && event.pointerCount == 1) {
                        val dx = event.rawX - lastTouchX
                        val dy = event.rawY - lastTouchY
                        val maxTx = (iv.width * (currentScale - 1f)) / 2f
                        val maxTy = (iv.height * (currentScale - 1f)) / 2f
                        iv.translationX = (iv.translationX + dx).coerceIn(-maxTx, maxTx)
                        iv.translationY = (iv.translationY + dy).coerceIn(-maxTy, maxTy)
                    }
                    lastTouchX = event.rawX
                    lastTouchY = event.rawY
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                }
            }
            true
        }

        val btnDownload = android.widget.TextView(this).apply {
            text = "⬇️ Download Foto"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
            setTypeface(null, android.graphics.Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_gradient_btn)
            setPadding(44, 22, 44, 22)
            layoutParams = android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL
            ).apply {
                bottomMargin = 64
            }
            setOnClickListener {
                Toast.makeText(this@ChatActivity, "Menyimpan foto...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    val ok = ImageUploader.savePhotoToGallery(this@ChatActivity, ChatClientManager.serverBaseUrl, imageUrl)
                    Toast.makeText(
                        this@ChatActivity,
                        if (ok) "✅ Foto tersimpan di Galeri" else "Gagal menyimpan foto",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
        ImageUploader.loadInto(lifecycleScope, ChatClientManager.serverBaseUrl, imageUrl, iv)
        root.addView(iv)
        root.addView(btnDownload)
        dialog.setContentView(root)
        dialog.show()
    }

    private fun showFullscreenVideo(videoUrl: String) {
        runCatching {
            val fullUrl = if (videoUrl.startsWith("http")) videoUrl else "${ChatClientManager.serverBaseUrl}$videoUrl"
            val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
            val root = android.widget.FrameLayout(this).apply {
                setBackgroundColor(0xFF000000.toInt())
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            val vv = VideoView(this).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.Gravity.CENTER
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
            val btnDownload = android.widget.Button(this).apply {
                text = "⬇ Simpan Video"
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 14f
                setBackgroundResource(R.drawable.bg_gradient_btn)
                setPadding(40, 18, 40, 18)
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.Gravity.TOP or android.view.Gravity.END
                ).apply {
                    topMargin = 48
                    rightMargin = 32
                }
                setOnClickListener {
                    Toast.makeText(this@ChatActivity, "Menyimpan video...", Toast.LENGTH_SHORT).show()
                    lifecycleScope.launch {
                        val ok = ImageUploader.saveVideoToGallery(this@ChatActivity, ChatClientManager.serverBaseUrl, videoUrl)
                        Toast.makeText(
                            this@ChatActivity,
                            if (ok) "✅ Video tersimpan di Galeri" else "Gagal menyimpan video",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            root.addView(vv)
            root.addView(btnDownload)
            dialog.setContentView(root)
            dialog.show()
        }
    }

    private fun startVoiceCall() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingCallAction = { startVoiceCall() }
            recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        callAccepted = false
        callSeconds = 0
        val payload = JSONObject().apply {
            put("type", "call_signal")
            put("action", "invite")
            put("roomId", roomId)
            put("targetUserId", targetUserId)
        }.toString()
        ChatClientManager.sendRawJson(payload)
        logCallEvent("📞 Memanggil...")

        runCatching {
            callToneGenerator?.release()
            callToneGenerator = ToneGenerator(AudioManager.STREAM_RING, 60)
            callToneGenerator?.startTone(ToneGenerator.TONE_SUP_RINGTONE, 1800)
        }

        activeCallDialog?.dismiss()
        activeCallDialog = AlertDialog.Builder(this)
            .setTitle("📞 Memanggil $roomTitle")
            .setMessage("Berdering... Menunggu jawaban")
            .setCancelable(false)
            .setNegativeButton("Batalkan") { _, _ ->
                endCallAndCleanup(sendMissedCall = !callAccepted)
            }
            .show()

        callHandler.postDelayed({
            if (!callAccepted && activeCallDialog?.isShowing == true) {
                endCallAndCleanup(sendMissedCall = true)
            }
        }, 25000L)
    }

    private fun endCallAndCleanup(sendMissedCall: Boolean) {
        stopAudioStreaming()
        callHandler.removeCallbacksAndMessages(null)
        callTimerRunnable?.let { callHandler.removeCallbacks(it) }
        runCatching {
            callToneGenerator?.stopTone()
            callToneGenerator?.release()
            callToneGenerator = null
        }
        activeCallDialog?.dismiss()
        activeCallDialog = null
        val endPayload = JSONObject().apply {
            put("type", "call_signal")
            put("action", "end")
            put("roomId", roomId)
            put("targetUserId", targetUserId)
        }.toString()
        ChatClientManager.sendRawJson(endPayload)

        if (sendMissedCall) {
            logCallEvent("📞 Panggilan tak terjawab")
        } else if (callAccepted && callSeconds > 0) {
            val m = callSeconds / 60
            val s = callSeconds % 60
            logCallEvent(String.format("📞 Panggilan suara selesai (%02d:%02d)", m, s))
        }
    }

    private fun logCallEvent(text: String) {
        val callMsg = ChatMessage(
            id = "msg_${System.currentTimeMillis()}_${(100..999).random()}",
            roomId = roomId,
            type = "chat",
            userId = ChatClientManager.userId,
            name = ChatClientManager.displayName,
            avatarUrl = ChatClientManager.uploadedAvatarUrl,
            text = text,
            status = "pending",
            timestamp = System.currentTimeMillis()
        )
        ChatClientManager.sendChatMessage(this, callMsg, targetUserId)
    }

    override fun onCallSignal(json: JSONObject) {
        val action = json.optString("action", "")
        val fromUid = json.optString("fromUserId", "")
        val fromName = json.optString("fromName", "User")
        val sigRoom = json.optString("roomId", "")
        if (fromUid == ChatClientManager.userId) return
        if (action != "invite" && sigRoom.isNotEmpty() && sigRoom != roomId && targetUserId != fromUid) return

        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            when (action) {
                "invite" -> {
                    if (activeCallDialog?.isShowing == true) return@runOnUiThread
                    activeCallDialog = AlertDialog.Builder(this)
                        .setTitle("📞 Panggilan Masuk")
                        .setMessage("$fromName sedang menelepon Anda...")
                        .setCancelable(false)
                        .setPositiveButton("Terima") { _, _ ->
                            callAccepted = true
                            ChatClientManager.pendingIncomingCall = null
                            com.lanchat.app.network.NotificationHelper.cancelIncomingCallNotification(this)
                            runCatching { callToneGenerator?.stopTone() }
                            val replyRoom = sigRoom.ifBlank { roomId }
                            val acc = JSONObject().apply {
                                put("type", "call_signal")
                                put("action", "accept")
                                put("roomId", replyRoom)
                                put("targetUserId", fromUid)
                            }.toString()
                            ChatClientManager.sendRawJson(acc)
                            showConnectedCallDialog(fromName, fromUid)
                        }
                        .setNegativeButton("Tolak") { _, _ ->
                            ChatClientManager.pendingIncomingCall = null
                            com.lanchat.app.network.NotificationHelper.cancelIncomingCallNotification(this)
                            runCatching { callToneGenerator?.stopTone() }
                            val replyRoom = sigRoom.ifBlank { roomId }
                            val rej = JSONObject().apply {
                                put("type", "call_signal")
                                put("action", "reject")
                                put("roomId", replyRoom)
                                put("targetUserId", fromUid)
                            }.toString()
                            ChatClientManager.sendRawJson(rej)
                        }
                        .show()
                }
                "accept" -> {
                    callAccepted = true
                    runCatching { callToneGenerator?.stopTone() }
                    showConnectedCallDialog(fromName, fromUid)
                }
                "reject" -> {
                    endCallAndCleanup(sendMissedCall = true)
                    Toast.makeText(this, "$fromName menolak panggilan", Toast.LENGTH_SHORT).show()
                }
                "end" -> {
                    stopAudioStreaming()
                    callHandler.removeCallbacksAndMessages(null)
                    runCatching { callToneGenerator?.stopTone() }
                    activeCallDialog?.dismiss()
                    activeCallDialog = null
                    Toast.makeText(this, "Panggilan berakhir", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showGroupMembersDialog() {
        val groupObj = ChatClientManager.groupsList.firstOrNull { it.id == roomId } ?: return
        val allUsers = (ChatClientManager.onlineUsers + ChatClientManager.knownUsers).distinctBy { it.userId }
        val memberIds = (groupObj.members + groupObj.adminId).filter { it.isNotBlank() }.distinct()
        if (memberIds.isEmpty()) {
            Toast.makeText(this, "Belum ada anggota di grup ini", Toast.LENGTH_SHORT).show()
            return
        }
        val items = memberIds.map { uid ->
            val u = allUsers.firstOrNull { it.userId == uid }
            val name = when {
                uid == ChatClientManager.userId -> "${ChatClientManager.displayName} (Saya)"
                u != null -> u.name
                else -> uid
            }
            val role = if (uid == groupObj.adminId) " 👑 Admin" else ""
            val plat = when {
                uid == ChatClientManager.userId -> " • 📱 Android"
                u?.platform == "android" -> " • 📱 Android"
                u != null -> " • 🌐 Browser/PC"
                else -> ""
            }
            "$name$role$plat"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Anggota Grup (${items.size})")
            .setItems(items, null)
            .setPositiveButton("Tutup", null)
            .show()
    }

    private fun showRemoveMemberDialog() {
        val groupObj = ChatClientManager.groupsList.firstOrNull { it.id == roomId } ?: return
        val allUsers = (ChatClientManager.onlineUsers + ChatClientManager.knownUsers).distinctBy { it.userId }
        val members = groupObj.members
            .filter { it != ChatClientManager.userId }
            .map { uid ->
                val found = allUsers.firstOrNull { it.userId == uid }
                uid to (found?.name ?: uid)
            }
        if (members.isEmpty()) {
            Toast.makeText(this, "Belum ada anggota lain di grup ini", Toast.LENGTH_SHORT).show()
            return
        }
        val names = members.map { it.second }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Keluarkan Anggota Grup")
            .setItems(names) { _, which ->
                val (uid, name) = members[which]
                AlertDialog.Builder(this)
                    .setTitle("Konfirmasi")
                    .setMessage("Yakin ingin mengeluarkan $name dari grup \"$roomTitle\"?")
                    .setPositiveButton("Ya, Keluarkan") { _, _ ->
                        ChatClientManager.removeFromGroup(this, roomId, uid)
                        Toast.makeText(this, "$name dikeluarkan dari grup", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                    .show()
            }
            .setNegativeButton(AppStrings.tr(this, "cancel"), null)
            .show()
    }

    private fun showEditGroupPinDialog() {
        val opts = arrayOf("🌐 Grup Terbuka (Tanpa PIN)", "🔒 Grup Pakai PIN")
        AlertDialog.Builder(this)
            .setTitle("Akses Masuk Grup")
            .setItems(opts) { _, which ->
                if (which == 0) {
                    AlertDialog.Builder(this)
                        .setTitle("Konfirmasi")
                        .setMessage("Ubah grup \"$roomTitle\" menjadi Grup Terbuka tanpa PIN?")
                        .setPositiveButton("Ya") { _, _ ->
                            ChatClientManager.updateGroupAccessPin(this, roomId, "")
                            Toast.makeText(this, "Grup sekarang Terbuka", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                        .show()
                } else {
                    val input = EditText(this).apply {
                        hint = "Masukkan PIN baru (min 4 angka)"
                        inputType = android.text.InputType.TYPE_CLASS_NUMBER
                    }
                    AlertDialog.Builder(this)
                        .setTitle("Atur PIN Grup")
                        .setView(input)
                        .setPositiveButton("Simpan") { _, _ ->
                            val newPin = input.text.toString().trim()
                            if (newPin.isEmpty()) {
                                Toast.makeText(this, "PIN tidak boleh kosong", Toast.LENGTH_SHORT).show()
                                return@setPositiveButton
                            }
                            AlertDialog.Builder(this)
                                .setTitle("Konfirmasi")
                                .setMessage("Kunci grup \"$roomTitle\" dengan PIN baru?")
                                .setPositiveButton("Ya") { _, _ ->
                                    ChatClientManager.updateGroupAccessPin(this, roomId, newPin)
                                    Toast.makeText(this, "PIN grup diperbarui", Toast.LENGTH_SHORT).show()
                                }
                                .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                                .show()
                        }
                        .setNegativeButton(AppStrings.tr(this, "cancel"), null)
                        .show()
                }
            }
            .setNegativeButton(AppStrings.tr(this, "cancel"), null)
            .show()
    }

    private fun showConnectedCallDialog(peerName: String, peerUid: String) {
        callSeconds = 0
        isMicMuted = false
        activeCallDialog?.dismiss()
        val dlg = AlertDialog.Builder(this)
            .setTitle("📞 Terhubung • $peerName")
            .setMessage("Durasi: 00:00\n🎤 Mikrofon & Speaker Aktif")
            .setCancelable(false)
            .setPositiveButton("🔇 Mute") { _, _ -> }
            .setNegativeButton("Akhiri Panggilan") { _, _ ->
                endCallAndCleanup(sendMissedCall = false)
            }
            .show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            isMicMuted = !isMicMuted
            dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.text = if (isMicMuted) "🎤 Unmute" else "🔇 Mute"
        }
        activeCallDialog = dlg
        startAudioStreaming(peerUid)
        callTimerRunnable = object : Runnable {
            override fun run() {
                if (dlg.isShowing) {
                    callSeconds++
                    val m = callSeconds / 60
                    val s = callSeconds % 60
                    val micState = if (isMicMuted) "🔇 Mic Mati" else "🎤 Mic & Speaker Aktif"
                    dlg.setMessage(String.format("Durasi: %02d:%02d\n%s", m, s, micState))
                    callHandler.postDelayed(this, 1000L)
                }
            }
        }
        callHandler.postDelayed(callTimerRunnable!!, 1000L)
    }

    private fun startAudioStreaming(peerUid: String) {
        stopAudioStreaming()
        isAudioStreaming = true
        audioPlayQueue.clear()
        runCatching {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            am.isSpeakerphoneOn = true
        }
        val sampleRate = 16000
        val outMin = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(5120)
        runCatching {
            audioTrack = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(outMin)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                AudioTrack(
                    AudioManager.STREAM_VOICE_CALL,
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    outMin,
                    AudioTrack.MODE_STREAM
                )
            }.apply {
                setVolume(AudioTrack.getMaxVolume())
                play()
            }
        }
        audioPlayThread = Thread {
            try {
                while (isAudioStreaming) {
                    val pkt = audioPlayQueue.take()
                    if (!isAudioStreaming) break
                    audioTrack?.write(pkt, 0, pkt.size)
                }
            } catch (_: InterruptedException) {
            } catch (_: Throwable) {
            }
        }.apply { start() }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingCallAction = { startAudioStreaming(peerUid) }
            recordAudioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        audioRecordThread = Thread {
            val inMin = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(5120)
            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    inMin
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    recorder.release()
                    recorder = AudioRecord(
                        MediaRecorder.AudioSource.MIC,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        inMin
                    )
                }
                if (recorder.state != AudioRecord.STATE_INITIALIZED) return@Thread
                runCatching {
                    if (AcousticEchoCanceler.isAvailable()) {
                        echoCanceler = AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
                    }
                    if (NoiseSuppressor.isAvailable()) {
                        noiseSuppressor = NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
                    }
                }
                recorder.startRecording()
                val buf = ByteArray(2560)
                while (isAudioStreaming) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0 && !isMicMuted) {
                        val b64 = Base64.encodeToString(buf, 0, read, Base64.NO_WRAP)
                        val payload = JSONObject().apply {
                            put("type", "call_audio")
                            put("roomId", roomId)
                            put("targetUserId", peerUid)
                            put("data", b64)
                        }.toString()
                        ChatClientManager.sendRawJson(payload)
                    }
                }
            } catch (_: SecurityException) {
            } catch (_: Throwable) {
            } finally {
                runCatching { echoCanceler?.release(); echoCanceler = null }
                runCatching { noiseSuppressor?.release(); noiseSuppressor = null }
                runCatching { recorder?.stop() }
                runCatching { recorder?.release() }
            }
        }.apply { start() }
    }

    private fun stopAudioStreaming() {
        isAudioStreaming = false
        runCatching { audioRecordThread?.interrupt() }
        audioRecordThread = null
        runCatching { audioPlayThread?.interrupt() }
        audioPlayThread = null
        audioPlayQueue.clear()
        runCatching { echoCanceler?.release(); echoCanceler = null }
        runCatching { noiseSuppressor?.release(); noiseSuppressor = null }
        runCatching { audioTrack?.stop() }
        runCatching { audioTrack?.release() }
        audioTrack = null
        runCatching {
            val am = getSystemService(AUDIO_SERVICE) as AudioManager
            am.mode = AudioManager.MODE_NORMAL
        }
    }

    override fun onPinResult(groupId: String, ok: Boolean) {
        if (groupId != roomId) return
        runOnUiThread {
            if (ok) {
                ChatClientManager.unlockedGroupIds.add(groupId)
                isGroupPinUnlocked = true
                binding.groupPinLockOverlay.visibility = View.GONE
                groupPinDialog?.dismiss()
                groupPinDialog = null
            } else {
                Toast.makeText(this, "❌ PIN grup salah", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun checkAndEnforceGroupPinLock() {
        if (!roomId.startsWith("grp_") || isGroupPinUnlocked || ChatClientManager.unlockedGroupIds.contains(roomId)) {
            isGroupPinUnlocked = true
            binding.groupPinLockOverlay.visibility = View.GONE
            return
        }
        val grp = ChatClientManager.groupsList.firstOrNull { it.id == roomId }
        if (grp == null || !grp.hasPin) {
            isGroupPinUnlocked = true
            binding.groupPinLockOverlay.visibility = View.GONE
            return
        }
        binding.groupPinLockOverlay.visibility = View.VISIBLE
        if (groupPinDialog?.isShowing == true) return

        val input = EditText(this).apply {
            hint = "Masukkan PIN grup"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("🔒 Grup Terkunci (${grp.name})")
            .setMessage("Masukkan PIN grup yang benar untuk membuka obrolan.")
            .setView(input)
            .setCancelable(false)
            .setPositiveButton("Masuk", null)
            .setNegativeButton("Kembali") { _, _ ->
                groupPinDialog = null
                finish()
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

    override fun onCallAudio(fromUserId: String, base64Pcm: String) {
        if (!isAudioStreaming) return
        runCatching {
            val bytes = Base64.decode(base64Pcm, Base64.NO_WRAP)
            if (audioPlayQueue.remainingCapacity() == 0) audioPlayQueue.poll()
            audioPlayQueue.offer(bytes)
        }
    }
}
