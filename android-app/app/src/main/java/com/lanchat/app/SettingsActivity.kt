package com.lanchat.app

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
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

    private val pickAvatarLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            ChatClientManager.avatarUriString = uri.toString()
            prefs.edit().putString("avatar_uri", uri.toString()).apply()
            binding.ivSettingsAvatar.setImageURI(uri)
            lifecycleScope.launch {
                val url = ImageUploader.uploadImageUri(this@SettingsActivity, ChatClientManager.serverBaseUrl, uri, 400)
                if (url != null) {
                    ChatClientManager.uploadedAvatarUrl = url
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
        AppStrings.applySavedTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnSettingsBack.setOnClickListener { finish() }

        // Account Description
        binding.tvAccountName.text = ChatClientManager.displayName
        binding.btnEditName.setOnClickListener { showRenameDialog() }
        if (ChatClientManager.avatarUriString.isNotBlank()) {
            runCatching { binding.ivSettingsAvatar.setImageURI(Uri.parse(ChatClientManager.avatarUriString)) }
        }
        binding.ivSettingsAvatar.setOnClickListener { pickAvatarLauncher.launch("image/*") }

        binding.tvBrowserUrl.text = ChatClientManager.shareWebUrl
        binding.btnCopyBrowserUrl.setOnClickListener {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Chat LAN URL", ChatClientManager.shareWebUrl))
            Toast.makeText(this, "Alamat Browser disalin!", Toast.LENGTH_SHORT).show()
        }

        // Theme Switch
        val isLight = AppStrings.isLightMode(this)
        binding.switchDarkMode.isChecked = !isLight
        binding.switchDarkMode.setOnCheckedChangeListener { _, isChecked ->
            val next = if (isChecked) "dark" else "light"
            prefs.edit().putString("theme_mode", next).apply()
            AppStrings.applySavedTheme(this)
            recreate()
        }

        // Language Buttons
        updateLanguageUi()
        binding.btnLangId.setOnClickListener {
            prefs.edit().putString("app_lang", "id").apply()
            recreate()
        }
        binding.btnLangEn.setOnClickListener {
            prefs.edit().putString("app_lang", "en").apply()
            recreate()
        }

        // Font Size Buttons
        updateFontSizeUi()
        binding.btnFontSmall.setOnClickListener { setFontSize("small") }
        binding.btnFontNormal.setOnClickListener { setFontSize("normal") }
        binding.btnFontLarge.setOnClickListener { setFontSize("large") }

        // WiFi & IP (Buka / Tutup)
        binding.btnToggleNetworkSection.setOnClickListener {
            val isOpen = binding.layoutNetworkBody.visibility == View.VISIBLE
            binding.layoutNetworkBody.visibility = if (isOpen) View.GONE else View.VISIBLE
            binding.tvNetworkChevron.text = if (isOpen) "▸" else "▾"
        }

        val localIp = UdpDiscovery.getLocalWifiIpAddress()
        val isLocked = prefs.getBoolean("is_ip_locked", false)
        val lockedIp = prefs.getString("locked_ip", localIp) ?: localIp
        binding.etIpAddress.setText(if (isLocked) lockedIp else localIp)
        binding.tvWifiModeInfo.text = "IP: $localIp • Mode: ${if (ChatClientManager.isHost) "Host WiFi" else "Client"}"
        binding.btnToggleLockIp.text = if (isLocked) "🔒 Locked" else "🔓 Auto IP"

        binding.btnRefreshWifi.setOnClickListener {
            val fresh = UdpDiscovery.getLocalWifiIpAddress()
            binding.etIpAddress.setText(fresh)
            ChatClientManager.isConnected = false
            ChatClientManager.autoConnectOrHost(this, null)
            Toast.makeText(this, "IP diperbarui: $fresh", Toast.LENGTH_SHORT).show()
        }

        binding.btnToggleLockIp.setOnClickListener {
            val newLock = !prefs.getBoolean("is_ip_locked", false)
            val ipVal = binding.etIpAddress.text.toString().trim().ifEmpty { localIp }
            prefs.edit().putBoolean("is_ip_locked", newLock).putString("locked_ip", ipVal).apply()
            binding.btnToggleLockIp.text = if (newLock) "🔒 Locked" else "🔓 Auto IP"
            Toast.makeText(this, if (newLock) "IP dikunci ke $ipVal" else "IP dibuka (Auto)", Toast.LENGTH_SHORT).show()
        }

        binding.btnBecomeHost.setOnClickListener {
            val ipVal = binding.etIpAddress.text.toString().trim().ifEmpty { localIp }
            ChatClientManager.startAsHost(this, ipVal)
            binding.tvBrowserUrl.text = "http://$ipVal:${ChatClientManager.port}"
            Toast.makeText(this, "Mode Host WiFi diaktifkan", Toast.LENGTH_SHORT).show()
        }

        binding.btnConnectIp.setOnClickListener {
            val ipVal = binding.etIpAddress.text.toString().trim()
            if (ipVal.isNotEmpty()) {
                ChatClientManager.connectToHost(this, ipVal, isHostMode = false, shareAddress = ipVal)
                binding.tvBrowserUrl.text = "http://$ipVal:${ChatClientManager.port}"
                Toast.makeText(this, "Menghubungkan ke $ipVal...", Toast.LENGTH_SHORT).show()
            }
        }

        // Version
        val ver = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "1.0"
        binding.tvAppVersion.text = "Chat LAN v$ver"

        applyLocalization()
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

    private fun setFontSize(mode: String) {
        prefs.edit().putString("font_size", mode).apply()
        updateFontSizeUi()
        Toast.makeText(this, "Ukuran font diperbarui", Toast.LENGTH_SHORT).show()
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
        binding.tvBrowserLabel.text = if (en) "Web Browser Address" else "Alamat Web Browser"
        binding.btnCopyBrowserUrl.text = if (en) "Copy" else "Salin"
        binding.tvAppearanceSection.text = if (en) "Appearance & Language" else "Tampilan & Bahasa"
        binding.tvDarkModeLabel.text = if (en) "Dark Mode" else "Mode Gelap (Dark Mode)"
        binding.tvLanguageLabel.text = if (en) "Language" else "Bahasa"
        binding.tvNetworkSection.text = if (en) "WiFi & LAN IP Network" else "Jaringan WiFi & IP LAN"
        binding.btnBecomeHost.text = if (en) "Set as WiFi Host" else "Jadi Host WiFi"
        binding.btnConnectIp.text = if (en) "Join This IP" else "Gabung IP Ini"
    }
}
