package com.lanchat.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.lanchat.app.databinding.ActivitySettingsBinding
import com.lanchat.app.network.ChatClientManager
import com.lanchat.app.network.ImageUploader
import com.lanchat.app.network.UdpDiscovery
import com.lanchat.app.ui.AppStrings
import kotlinx.coroutines.launch
import org.json.JSONObject

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private val prefs by lazy { getSharedPreferences("chatlan_prefs", MODE_PRIVATE) }
    private val statusHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var dotStep = 0
    private var statusTicker: Runnable? = null

    private val pickRingtoneLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (res.resultCode == RESULT_OK) {
            val data = res.data ?: return@registerForActivityResult
            @Suppress("DEPRECATION")
            val pickedUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            } else {
                data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            }
            val uriStr = pickedUri?.toString() ?: ""
            val ringTitle = if (pickedUri != null) {
                runCatching { RingtoneManager.getRingtone(this, pickedUri)?.getTitle(this) }.getOrNull() ?: "Nada Dering HP"
            } else {
                "Default HP"
            }
            val en = AppStrings.isEnglish(this)
            val msg = if (en) "Set notification & call ringtone to \"$ringTitle\"?" else "Gunakan nada dering \"$ringTitle\" untuk notifikasi & panggilan?"
            confirmSettingChange(msg) {
                prefs.edit()
                    .putString("notif_ringtone_uri", uriStr)
                    .putString("notif_ringtone_name", ringTitle)
                    .apply()
                com.lanchat.app.network.NotificationHelper.ensureChannel(this)
                updateNotifPrefsUi()
                Toast.makeText(this, if (en) "Ringtone updated" else "Nada dering diperbarui", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val pickAvatarLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val localUri = ImageUploader.saveAvatarLocally(this, uri) ?: uri.toString()
            ChatClientManager.avatarUriString = localUri
            prefs.edit().putString("avatar_uri", localUri).apply()
            binding.ivSettingsAvatar.setImageURI(Uri.parse(localUri))
            lifecycleScope.launch {
                val url = ImageUploader.uploadImageUri(this@SettingsActivity, ChatClientManager.serverBaseUrl, Uri.parse(localUri), 400)
                if (url != null) {
                    ChatClientManager.uploadedAvatarUrl = url
                    prefs.edit().putString("uploaded_avatar_url", url).apply()
                    val payload = JSONObject().apply {
                        put("type", "update_profile")
                        put("userId", ChatClientManager.userId)
                        put("name", ChatClientManager.displayName)
                        put("avatarUrl", url)
                    }.toString()
                    ChatClientManager.sendRawJson(payload)
                    Toast.makeText(this@SettingsActivity, "Foto profil diperbarui", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnSettingsBack.setOnClickListener { finish() }

        val verName = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull() ?: "1.0"
        binding.tvAppVersion.text = "RDA Messenger v$verName"

        // Account Description
        binding.tvAccountName.text = ChatClientManager.displayName
        binding.btnEditName.setOnClickListener { showRenameDialog() }
        if (ChatClientManager.avatarUriString.isNotBlank()) {
            runCatching { binding.ivSettingsAvatar.setImageURI(Uri.parse(ChatClientManager.avatarUriString)) }
        } else {
            binding.ivSettingsAvatar.setImageResource(R.drawable.ic_default_avatar)
        }
        binding.ivSettingsAvatar.setOnClickListener { pickAvatarLauncher.launch("image/*") }
        binding.btnDeleteAvatar.setOnClickListener {
            val en = AppStrings.isEnglish(this)
            val msg = if (en) "Remove your profile photo?" else "Yakin ingin menghapus foto profil?"
            confirmSettingChange(msg) {
                runCatching {
                    java.io.File(filesDir, "my_avatar.jpg").delete()
                }
                ChatClientManager.avatarUriString = ""
                ChatClientManager.uploadedAvatarUrl = ""
                prefs.edit().remove("avatar_uri").remove("uploaded_avatar_url").apply()
                binding.ivSettingsAvatar.setImageResource(R.drawable.ic_default_avatar)
                val payload = JSONObject().apply {
                    put("type", "update_profile")
                    put("userId", ChatClientManager.userId)
                    put("name", ChatClientManager.displayName)
                    put("avatarUrl", "")
                }.toString()
                ChatClientManager.sendRawJson(payload)
                Toast.makeText(
                    this,
                    if (en) "Profile photo removed" else "Foto profil dihapus",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        binding.tvBrowserUrl.text = ChatClientManager.shareWebUrl
        binding.btnCopyBrowserUrl.setOnClickListener {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Chat LAN URL", ChatClientManager.shareWebUrl))
            Toast.makeText(this, AppStrings.tr(this, "copied_toast"), Toast.LENGTH_SHORT).show()
        }

        binding.tvAccountCode.text = ChatClientManager.userId
        binding.btnCopyAccountCode.setOnClickListener {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Chat LAN Code", ChatClientManager.userId))
            Toast.makeText(this, AppStrings.tr(this, "copied_toast"), Toast.LENGTH_SHORT).show()
        }

        // Collapsible Appearance & Guide Sections
        binding.btnToggleAppearanceSection.setOnClickListener {
            val isOpen = binding.layoutAppearanceBody.visibility == View.VISIBLE
            binding.layoutAppearanceBody.visibility = if (isOpen) View.GONE else View.VISIBLE
            binding.tvAppearanceChevron.text = if (isOpen) "▸" else "▾"
        }

        binding.tvGuideBody.text = getCompleteUsageGuide()
        binding.btnToggleGuideSection.setOnClickListener {
            val isOpen = binding.tvGuideBody.visibility == View.VISIBLE
            binding.tvGuideBody.visibility = if (isOpen) View.GONE else View.VISIBLE
            binding.tvGuideChevron.text = if (isOpen) "▸" else "▾"
        }

        val currentAppPin = prefs.getString("app_security_pin", "") ?: ""
        binding.btnSetAppPin.text = if (currentAppPin.isNotEmpty()) "PIN Aktif (Ubah/Hapus)" else "Atur PIN"
        binding.btnSetAppPin.setOnClickListener { showAppPinDialog() }

        // Theme Switch with Confirmation
        val isLight = AppStrings.isLightMode(this)
        binding.switchDarkMode.isChecked = !isLight
        binding.switchDarkMode.setOnCheckedChangeListener { _, isChecked ->
            val targetMode = if (isChecked) "dark" else "light"
            val currentMode = prefs.getString("theme_mode", "dark") ?: "dark"
            if (targetMode == currentMode) return@setOnCheckedChangeListener
            confirmSettingChange(
                if (isChecked) "Ubah tema ke Dark Mode?" else "Ubah tema ke Light Mode?",
                onConfirm = {
                    prefs.edit().putString("theme_mode", targetMode).apply()
                    AppStrings.applySavedTheme(this)
                    recreate()
                },
                onCancel = {
                    binding.switchDarkMode.isChecked = !isChecked
                }
            )
        }

        // Language Buttons with Confirmation
        updateLanguageUi()
        binding.btnLangId.setOnClickListener {
            if (AppStrings.isEnglish(this)) {
                confirmSettingChange("Ubah bahasa ke Bahasa Indonesia?") {
                    prefs.edit().putString("app_lang", "id").apply()
                    recreate()
                }
            }
        }
        binding.btnLangEn.setOnClickListener {
            if (!AppStrings.isEnglish(this)) {
                confirmSettingChange("Switch language to English?") {
                    prefs.edit().putString("app_lang", "en").apply()
                    recreate()
                }
            }
        }

        // Font Size Buttons with Confirmation
        updateFontSizeUi()
        binding.btnFontSmall.setOnClickListener { confirmSetFontSize("small", "Kecil") }
        binding.btnFontNormal.setOnClickListener { confirmSetFontSize("normal", "Sedang") }
        binding.btnFontLarge.setOnClickListener { confirmSetFontSize("large", "Besar") }

        // Bubble Color Buttons with Confirmation
        binding.btnBubbleDefault.setOnClickListener { confirmSetBubbleColor("default", "Biru Default") }
        binding.btnBubbleGreen.setOnClickListener { confirmSetBubbleColor("pastel_green", "Hijau Pastel") }
        binding.btnBubblePurple.setOnClickListener { confirmSetBubbleColor("pastel_purple", "Ungu Pastel") }
        binding.btnBubblePeach.setOnClickListener { confirmSetBubbleColor("pastel_peach", "Peach Pastel") }

        // Notification Sound & Vibrate Toggles with Confirmation
        updateNotifPrefsUi()
        binding.btnNotifSound.setOnClickListener {
            val current = prefs.getBoolean("notif_sound", true)
            val next = !current
            val en = AppStrings.isEnglish(this)
            val msg = if (en) {
                if (next) "Enable notification sound?" else "Disable notification sound?"
            } else {
                if (next) "Aktifkan nada dering notifikasi?" else "Nonaktifkan nada dering notifikasi?"
            }
            confirmSettingChange(msg) {
                prefs.edit().putBoolean("notif_sound", next).apply()
                updateNotifPrefsUi()
            }
        }
        binding.btnNotifVibrate.setOnClickListener {
            val current = prefs.getBoolean("notif_vibrate", true)
            val next = !current
            val en = AppStrings.isEnglish(this)
            val msg = if (en) {
                if (next) "Enable notification vibration?" else "Disable notification vibration?"
            } else {
                if (next) "Aktifkan getar notifikasi?" else "Nonaktifkan getar notifikasi?"
            }
            confirmSettingChange(msg) {
                prefs.edit().putBoolean("notif_vibrate", next).apply()
                updateNotifPrefsUi()
            }
        }
        binding.btnSelectRingtone.setOnClickListener {
            val existingStr = prefs.getString("notif_ringtone_uri", "") ?: ""
            val existingUri = if (existingStr.isNotBlank()) Uri.parse(existingStr)
            else RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL)
                putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Pilih Nada Dering Bawaan HP")
                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
            }
            pickRingtoneLauncher.launch(intent)
        }

        // WiFi & IP (Buka / Tutup)
        binding.btnToggleNetworkSection.setOnClickListener {
            val isOpen = binding.layoutNetworkBody.visibility == View.VISIBLE
            binding.layoutNetworkBody.visibility = if (isOpen) View.GONE else View.VISIBLE
            binding.tvNetworkChevron.text = if (isOpen) "▸" else "▾"
        }

        val localIp = UdpDiscovery.getLocalWifiIpAddress()
        val isLocked = prefs.getBoolean("is_ip_locked", false)
        val lockedIp = prefs.getString("locked_ip", "") ?: ""
        binding.etIpAddress.setText(if (isLocked && lockedIp.isNotBlank()) lockedIp else "")
        updateLockButtonState()
        startStatusTicker()

        binding.btnRefreshWifi.setOnClickListener {
            val fresh = UdpDiscovery.getLocalWifiIpAddress()
            val modeLbl = when {
                ChatClientManager.isHost -> "Host WiFi"
                ChatClientManager.isConnected -> "Client"
                else -> "Mencari Host..."
            }
            binding.tvWifiModeInfo.text = "IP: $fresh • Mode: $modeLbl"
            if (ChatClientManager.isHost) {
                ChatClientManager.shareIp = fresh
                binding.tvBrowserUrl.text = ChatClientManager.shareWebUrl
            }
            if (!ChatClientManager.isConnected && !ChatClientManager.isConnecting) {
                val locked = if (prefs.getBoolean("is_ip_locked", false)) prefs.getString("locked_ip", null) else null
                ChatClientManager.autoConnectOrHost(this, locked)
            }
            Toast.makeText(this, "IP diperbarui: $fresh", Toast.LENGTH_SHORT).show()
        }

        binding.btnToggleLockIp.setOnClickListener {
            if (ChatClientManager.isHost) {
                Toast.makeText(this, "Tombol Locked tidak tersedia saat menjadi Host WiFi", Toast.LENGTH_SHORT).show()
                updateLockButtonState()
                return@setOnClickListener
            }
            val newLock = !prefs.getBoolean("is_ip_locked", false)
            if (newLock) {
                val activeHost = if (!ChatClientManager.isHost && ChatClientManager.isConnected && ChatClientManager.hostIp != "127.0.0.1") {
                    ChatClientManager.hostIp
                } else {
                    UdpDiscovery.getLocalWifiIpAddress()
                }
                val ipVal = binding.etIpAddress.text.toString().trim().ifEmpty { activeHost }
                confirmSettingChange("Kunci koneksi ke IP Host $ipVal?") {
                    prefs.edit().putBoolean("is_ip_locked", true).putString("locked_ip", ipVal).apply()
                    binding.etIpAddress.setText(ipVal)
                    binding.btnToggleLockIp.text = "🔒 Locked"
                    if (!ChatClientManager.isHost && ipVal != ChatClientManager.hostIp) {
                        ChatClientManager.connectToHost(this, ipVal, isHostMode = false, shareAddress = ipVal, force = true)
                        binding.tvBrowserUrl.text = "http://$ipVal:${ChatClientManager.port}"
                    }
                    Toast.makeText(this, "IP dikunci ke $ipVal", Toast.LENGTH_SHORT).show()
                }
            } else {
                confirmSettingChange("Buka kunci IP dan kembali ke mode Auto IP?") {
                    prefs.edit().putBoolean("is_ip_locked", false).apply()
                    binding.etIpAddress.setText("")
                    binding.btnToggleLockIp.text = "🔓 Auto IP"
                    Toast.makeText(this, "IP dibuka (Auto IP)", Toast.LENGTH_SHORT).show()
                }
            }
        }

        binding.btnBecomeHost.setOnClickListener {
            val freshLocal = UdpDiscovery.getLocalWifiIpAddress()
            confirmSettingChange("Jadikan perangkat ini sebagai Host WiFi ($freshLocal)?") {
                prefs.edit().putBoolean("is_ip_locked", false).apply()
                binding.btnToggleLockIp.text = "🔓 Auto IP"
                ChatClientManager.startAsHost(this, freshLocal)
                updateLockButtonState()
                binding.tvBrowserUrl.text = "http://$freshLocal:${ChatClientManager.port}"
                Toast.makeText(this, "Mode Host WiFi diaktifkan", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnConnectIp.setOnClickListener {
            val ipVal = binding.etIpAddress.text.toString().trim()
            if (ipVal.isEmpty()) {
                Toast.makeText(this, "Masukkan IP Host WiFi terlebih dahulu", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            confirmSettingChange("Gabung ke IP Host $ipVal sebagai Client?") {
                ChatClientManager.connectToHost(this, ipVal, isHostMode = false, shareAddress = ipVal, force = true)
                binding.tvBrowserUrl.text = "http://$ipVal:${ChatClientManager.port}"
                Toast.makeText(this, "Menghubungkan ke $ipVal...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch {
                    var ok = false
                    repeat(16) {
                        if (ChatClientManager.isConnected && !ChatClientManager.isHost && ChatClientManager.hostIp == ipVal) {
                            ok = true
                            return@repeat
                        }
                        kotlinx.coroutines.delay(250)
                    }
                    if (!isFinishing && !isDestroyed) {
                        if (ok) {
                            AlertDialog.Builder(this@SettingsActivity)
                                .setTitle("✅ Tersambung ke Mode Client")
                                .setMessage("Berhasil terhubung ke Host WiFi $ipVal.")
                                .setPositiveButton("OK", null)
                                .setNeutralButton("🔒 Kunci IP Ini") { _, _ ->
                                    prefs.edit().putBoolean("is_ip_locked", true).putString("locked_ip", ipVal).apply()
                                    binding.btnToggleLockIp.text = "🔒 Locked"
                                    Toast.makeText(this@SettingsActivity, "IP dikunci ke $ipVal", Toast.LENGTH_SHORT).show()
                                }
                                .show()
                        } else {
                            AlertDialog.Builder(this@SettingsActivity)
                                .setTitle("❌ Gagal Tersambung")
                                .setMessage("Tidak dapat terhubung ke $ipVal. Pastikan IP Host benar dan berada di WiFi yang sama.")
                                .setPositiveButton("Tutup", null)
                                .show()
                        }
                    }
                }
            }
        }

        // Version
        val ver = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "1.0"
        binding.tvAppVersion.text = "RDA Messenger v$ver"

        applyLocalization()
    }

    private fun startStatusTicker() {
        statusTicker?.let { statusHandler.removeCallbacks(it) }
        val r = object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                val ipNow = UdpDiscovery.getLocalWifiIpAddress()
                val modeText = when {
                    ChatClientManager.isHost -> "Host WiFi"
                    ChatClientManager.isConnected -> "Client"
                    else -> {
                        dotStep = (dotStep + 1) % 3
                        val dots = ".".repeat(dotStep + 1)
                        "Mencari Host$dots"
                    }
                }
                binding.tvWifiModeInfo.text = "IP: $ipNow • Mode: $modeText"
                updateLockButtonState()
                statusHandler.postDelayed(this, 450L)
            }
        }
        statusTicker = r
        statusHandler.post(r)
    }

    private fun updateLockButtonState() {
        val isHost = ChatClientManager.isHost
        val isLocked = prefs.getBoolean("is_ip_locked", false)
        binding.btnToggleLockIp.isEnabled = !isHost
        binding.btnToggleLockIp.alpha = if (isHost) 0.45f else 1.0f
        binding.btnToggleLockIp.text = when {
            isHost -> "🚫 Locked (Host)"
            isLocked -> "🔒 Locked"
            else -> "🔓 Auto IP"
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        statusTicker?.let { statusHandler.removeCallbacks(it) }
    }

    private fun showRenameDialog() {
        val en = AppStrings.isEnglish(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val etFirst = EditText(this).apply {
            setText(prefs.getString("first_name", "") ?: "")
            hint = if (en) "First Name" else "Nama Depan"
        }
        val etLast = EditText(this).apply {
            setText(prefs.getString("last_name", "") ?: "")
            hint = if (en) "Last Name" else "Nama Belakang"
        }
        container.addView(etFirst)
        container.addView(etLast)

        AlertDialog.Builder(this)
            .setTitle(if (en) "Change Name" else "Ganti Nama User")
            .setView(container)
            .setPositiveButton(if (en) "Save" else "Simpan") { _, _ ->
                val fn = etFirst.text.toString().trim()
                val ln = etLast.text.toString().trim()
                if (fn.isEmpty()) return@setPositiveButton
                val newFull = "$fn $ln".trim()
                AlertDialog.Builder(this)
                    .setTitle(if (en) "Confirm Name Change" else "Konfirmasi Ganti Nama")
                    .setMessage(if (en) "Change your name to \"$newFull\"?" else "Yakin ingin mengganti nama menjadi \"$newFull\"?")
                    .setPositiveButton(if (en) "Yes" else "Ya") { _, _ ->
                        ChatClientManager.updateDisplayName(this, fn, ln)
                        binding.tvAccountName.text = newFull
                        Toast.makeText(this, if (en) "Name updated" else "Nama diperbarui", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(if (en) "Cancel" else "Batal", null)
                    .show()
            }
            .setNegativeButton(if (en) "Cancel" else "Batal", null)
            .show()
    }

    private fun showAppPinDialog() {
        val currentPin = prefs.getString("app_security_pin", "") ?: ""
        val input = EditText(this).apply {
            hint = "Masukkan PIN baru (4-6 angka, kosongkan untuk hapus)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        AlertDialog.Builder(this)
            .setTitle("🔒 Keamanan PIN Aplikasi")
            .setMessage(if (currentPin.isNotEmpty()) "PIN saat ini aktif. Masukkan PIN baru atau kosongkan untuk menonaktifkan." else "Buat PIN 4-6 angka untuk mengunci aplikasi saat dibuka.")
            .setView(input)
            .setPositiveButton("Simpan") { _, _ ->
                val newPin = input.text.toString().trim()
                confirmSettingChange(if (newPin.isEmpty()) "Nonaktifkan kunci PIN aplikasi?" else "Aktifkan kunci PIN aplikasi?") {
                    prefs.edit().putString("app_security_pin", newPin).apply()
                    ChatClientManager.isAppUnlocked = true
                    binding.btnSetAppPin.text = if (newPin.isNotEmpty()) "PIN Aktif (Ubah/Hapus)" else "Atur PIN"
                    Toast.makeText(this, if (newPin.isEmpty()) "PIN dinonaktifkan" else "PIN keamanan aktif", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(AppStrings.tr(this, "cancel"), null)
            .show()
    }

    private fun confirmSettingChange(
        message: String,
        onCancel: () -> Unit = {},
        onConfirm: () -> Unit
    ) {
        val en = AppStrings.isEnglish(this)
        AlertDialog.Builder(this)
            .setTitle(if (en) "Confirm Setting" else "Konfirmasi Pengaturan")
            .setMessage(message)
            .setPositiveButton(if (en) "Apply" else "Terapkan") { _, _ -> onConfirm() }
            .setNegativeButton(if (en) "Cancel" else "Batal") { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .show()
    }

    private fun confirmSetFontSize(mode: String, label: String) {
        confirmSettingChange("Ubah ukuran font chat ke $label?") {
            prefs.edit().putString("font_size", mode).apply()
            updateFontSizeUi()
            Toast.makeText(this, "Ukuran font diperbarui", Toast.LENGTH_SHORT).show()
        }
    }

    private fun confirmSetBubbleColor(mode: String, label: String) {
        confirmSettingChange("Ubah warna gelembung chat ke $label?") {
            prefs.edit().putString("bubble_color", mode).apply()
            Toast.makeText(this, "Warna gelembung diubah ke $label", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateFontSizeUi() {
        val mode = AppStrings.getFontSizeMode(this)
        val btns = listOf(binding.btnFontSmall to "small", binding.btnFontNormal to "normal", binding.btnFontLarge to "large")
        btns.forEach { (btn, key) ->
            if (key == mode) {
                btn.setBackgroundResource(R.drawable.bg_gradient_btn)
                btn.setTextColor(0xFFFFFFFF.toInt())
            } else {
                btn.setBackgroundResource(R.drawable.bg_input_field)
            }
        }
    }

    private fun getCompleteUsageGuide(): String {
        return if (AppStrings.isEnglish(this)) {
            """
            1. HOW TO USE ANDROID APP & CONNECT DEVICES (OFFLINE WIFI)
            • Connect all phones/laptops to the same WiFi or Hotspot (no internet quota needed).
            • Register once (First & Last Name + Profile Photo).
            • The first device becomes WiFi Host automatically; other devices connect automatically and contacts appear on the Home screen.
            • To connect via Browser on another phone/laptop, open the "Web Browser Address" shown above (e.g. http://192.168.1.10:8080 — never use 127.0.0.1 on other devices).

            2. NETWORK BUTTONS EXPLAINED (WIFI & LAN IP)
            • Refresh IP: Updates your device's latest WiFi IP display after switching WiFi without breaking active chats.
            • Auto IP / Locked IP: Auto IP finds the Host automatically; Locked IP locks connection to one fixed Host IP.
            • Set as WiFi Host: Makes this phone the main Host server for other devices to join.
            • Join This IP: Manually connects this phone as a Client to the Host IP typed in the box.

            3. PC / LAPTOP HOST (OPTIONAL)
            • Run pc-host/start-pc-host.bat (or: python pc-host/server.py) so all phones & browsers connect to the PC IP.

            4. CONTACTS, GROUPS, CALLS & CHAT FEATURES
            • Contacts appear automatically on the same WiFi, or tap "+ Add Contact" in Contacts tab.
            • Create Groups (Open or PIN-protected); tap group header/menu to view members, rename, change/remove photo, invite/remove members, change PIN, or promote Admin (with confirmation).
            • Tap + to take a live Camera photo or send Gallery photo/video. Type @ to pick a contact for @mention.
            • Unsent messages are auto-saved as Drafts. Tap 📞 for voice calls (unanswered calls log as missed call).
            • Swipe right to Reply; Long-press to React, Copy, or Delete ("This message was deleted" syncs across all devices).
            • You can also remove your profile photo, pick a built-in phone ringtone, and toggle Sound/Vibrate in Settings.
            """.trimIndent()
        } else {
            """
            1. CARA MEMAKAI APLIKASI ANDROID & MENYAMBUNGKAN KE PERANGKAT LAIN
            • Hubungkan semua HP/Laptop ke WiFi atau Hotspot yang sama (bisa tanpa kuota internet).
            • Daftar cukup 1 kali (Nama Depan, Nama Belakang & Foto Profil).
            • Perangkat pertama otomatis menjadi Host WiFi, perangkat lain otomatis tersambung dan daftar kontak langsung muncul.
            • Untuk menyambungkan perangkat lain lewat Browser (Chrome/Safari), buka "Alamat Web Browser" di kartu atas (misal http://10.116.119.6:8080 — jangan gunakan 127.0.0.1 di perangkat lain).

            2. KEGUNAAN TOMBOL JARINGAN (WIFI & IP LAN)
            • Refresh IP: Memperbarui tampilan angka IP WiFi terbaru saat pindah jaringan tanpa memutus chat aktif.
            • Auto IP / Locked IP: Auto IP otomatis mencari Host di WiFi aktif; Locked IP mengunci aplikasi ke 1 IP Host tertentu.
            • Jadikan Host WiFi: Menjadikan HP Anda sebagai server utama agar perangkat lain terhubung ke HP ini.
            • Gabung IP Ini: Menyambungkan HP Anda secara manual ke alamat IP milik perangkat yang sedang menjadi Host WiFi.

            3. PC / LAPTOP SEBAGAI HOST (OPSIONAL)
            • Jalankan file pc-host/start-pc-host.bat (atau: python pc-host/server.py) agar semua HP & Browser terhubung ke IP PC tersebut.

            4. KONTAK, GRUP, TELFON & FITUR CHAT
            • Kontak muncul otomatis di WiFi yang sama, atau tambah manual lewat tab Kontak -> "+ Kontak".
            • Buat Grup (Terbuka atau Pakai PIN); ketuk header/menu grup untuk lihat daftar anggota, edit nama/foto/hapus foto grup, undang/keluarkan anggota, ubah PIN, atau jadikan Admin (dengan konfirmasi).
            • Ketuk + untuk ambil foto langsung dari Kamera atau kirim foto/video Galeri. Ketik @ untuk pilih kontak @mention.
            • Pesan yang belum terkirim otomatis tersimpan sebagai Draft. Ketuk 📞 untuk telfon suara.
            • Geser kanan untuk Balas; Tekan lama untuk Reaksi, Salin, atau Hapus (berubah menjadi "Pesan ini telah dihapus" di semua perangkat).
            • Di Pengaturan Anda juga dapat menghapus foto profil, memilih nada dering bawaan HP, dan mengatur suara/getar notifikasi.
            """.trimIndent()
        }
    }

    private fun updateLanguageUi() {
        val en = AppStrings.isEnglish(this)
        if (en) {
            binding.btnLangEn.setBackgroundResource(R.drawable.bg_gradient_btn)
            binding.btnLangEn.setTextColor(0xFFFFFFFF.toInt())
            binding.btnLangId.setBackgroundResource(R.drawable.bg_input_field)
        } else {
            binding.btnLangId.setBackgroundResource(R.drawable.bg_gradient_btn)
            binding.btnLangId.setTextColor(0xFFFFFFFF.toInt())
            binding.btnLangEn.setBackgroundResource(R.drawable.bg_input_field)
        }
    }

    private fun applyLocalization() {
        val en = AppStrings.isEnglish(this)
        binding.tvSettingsHeader.text = if (en) "Settings & Account" else "Pengaturan & Akun"
        binding.tvAccountSub.text = if (en) "Tap photo to change avatar" else "Ketuk foto untuk ubah avatar"
        binding.btnEditName.text = if (en) "✏ Edit Name" else "✏ Ubah Nama"
        binding.tvBrowserLabel.text = if (en) "Web Browser Address" else "Alamat Web Browser"
        binding.btnCopyBrowserUrl.text = if (en) "Copy" else "Salin"
        binding.tvAccountCodeLabel.text = if (en) "My Account Code (for Adding Contact)" else "Kode Akun Saya (untuk Tambah Kontak)"
        binding.btnCopyAccountCode.text = if (en) "Copy Code" else "Salin Kode"
        binding.tvAppearanceSection.text = if (en) "Appearance, Language & Font" else "Tampilan, Bahasa & Font"
        binding.tvDarkModeLabel.text = if (en) "Dark Mode" else "Mode Gelap (Dark Mode)"
        binding.tvLanguageLabel.text = if (en) "Language" else "Bahasa"
        binding.tvFontSizeLabel.text = if (en) "Font Size" else "Ukuran Font"
        binding.tvBubbleColorLabel.text = if (en) "Chat Bubble Color" else "Warna Gelembung Chat"
        binding.btnFontSmall.text = AppStrings.tr(this, "font_small")
        binding.btnFontNormal.text = AppStrings.tr(this, "font_normal")
        binding.btnFontLarge.text = AppStrings.tr(this, "font_large")
        binding.btnBubbleDefault.text = AppStrings.tr(this, "bubble_default")
        binding.btnBubbleGreen.text = AppStrings.tr(this, "bubble_green")
        binding.btnBubblePurple.text = AppStrings.tr(this, "bubble_purple")
        binding.btnBubblePeach.text = AppStrings.tr(this, "bubble_peach")
        binding.tvNetworkSection.text = if (en) "WiFi & LAN IP Network" else "Jaringan WiFi & IP LAN"
        binding.btnBecomeHost.text = if (en) "Set as WiFi Host" else "Jadi Host WiFi"
        binding.btnConnectIp.text = if (en) "Join This IP" else "Gabung IP Ini"
        binding.tvGuideSection.text = if (en) "📖 Usage Guide (Android, Browser & PC)" else "📖 Panduan Penggunaan (Android, Browser & PC)"
        binding.tvSecurityLabel.text = if (en) "🔒 App PIN Lock" else "🔒 Kunci PIN Aplikasi"
        binding.tvNotifSoundLabel.text = if (en) "🔔 Notification Sound" else "🔔 Nada Dering Notifikasi"
        binding.tvNotifVibrateLabel.text = if (en) "📳 Notification Vibration" else "📳 Getar Notifikasi"
        binding.tvRingtoneLabel.text = if (en) "🎵 Phone Ringtone" else "🎵 Nada Dering HP"
        binding.btnDeleteAvatar.text = if (en) "🗑 Remove Photo" else "🗑 Hapus Foto Profil"
        updateNotifPrefsUi()
    }

    private fun updateNotifPrefsUi() {
        val en = AppStrings.isEnglish(this)
        val soundOn = prefs.getBoolean("notif_sound", true)
        val vibOn = prefs.getBoolean("notif_vibrate", true)
        val ringName = prefs.getString("notif_ringtone_name", "") ?: ""
        binding.btnNotifSound.text = if (soundOn) (if (en) "🔊 Yes" else "🔊 Ya") else (if (en) "🔇 No" else "🔇 Tidak")
        binding.btnNotifVibrate.text = if (vibOn) (if (en) "📳 Yes" else "📳 Ya") else (if (en) "📴 No" else "📴 Tidak")
        binding.btnSelectRingtone.text = ringName.ifBlank { if (en) "Default" else "Default HP" }
    }
}
