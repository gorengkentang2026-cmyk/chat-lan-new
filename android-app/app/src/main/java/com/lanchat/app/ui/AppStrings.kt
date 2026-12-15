package com.lanchat.app.ui

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

object AppStrings {
    fun applySavedTheme(context: Context) {
        val prefs = context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
        val isLight = prefs.getString("theme_mode", "dark") == "light"
        AppCompatDelegate.setDefaultNightMode(
            if (isLight) AppCompatDelegate.MODE_NIGHT_NO else AppCompatDelegate.MODE_NIGHT_YES
        )
    }

    fun isEnglish(context: Context): Boolean {
        val prefs = context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
        return prefs.getString("app_lang", "id") == "en"
    }

    fun isLightMode(context: Context): Boolean {
        val prefs = context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
        return prefs.getString("theme_mode", "dark") == "light"
    }

    fun getFontSizeMode(context: Context): String {
        val prefs = context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
        return prefs.getString("font_size", "normal") ?: "normal"
    }

    fun getFontSizeSp(context: Context): Float {
        return when (getFontSizeMode(context)) {
            "small" -> 9.5f
            "large" -> 16.5f
            else -> 13f
        }
    }

    fun tr(context: Context, key: String): String {
        val en = isEnglish(context)
        return when (key) {
            "search_hint" -> if (en) "🔍 Search chats, groups, or users..." else "🔍 Cari obrolan, grup, atau pengguna..."
            "new_group_btn" -> if (en) "+ New Group" else "+ Grup Baru"
            "add_contact_btn" -> if (en) "+ Contact" else "+ Kontak"
            "settings_btn" -> if (en) "⚙ Settings" else "⚙ Pengaturan"
            "settings_title" -> if (en) "Settings & WiFi" else "Pengaturan & WiFi"
            "create_group_title" -> if (en) "Create New Group" else "Buat Grup Baru"
            "create_group_hint" -> if (en) "Group name..." else "Nama grup baru..."
            "pick_group_photo" -> if (en) "📷 Choose Group Photo (Optional)" else "📷 Pilih Foto Profil Grup (Opsional)"
            "group_photo_ready" -> if (en) "✅ Group photo selected" else "✅ Foto grup dipilih"
            "group_open" -> if (en) "🌐 Open (Anyone can join)" else "🌐 Terbuka (Siapa saja bisa masuk)"
            "group_pin" -> if (en) "🔒 PIN Protected (PIN / Admin Invite)" else "🔒 Pakai PIN (Hanya via PIN / Undangan Admin)"
            "group_pin_hint" -> if (en) "Enter group PIN (4-8 digits)" else "Masukkan PIN grup (4-8 angka)"
            "create" -> if (en) "Create" else "Buat"
            "cancel" -> if (en) "Cancel" else "Batal"
            "close" -> if (en) "Close" else "Tutup"
            "save" -> if (en) "Save" else "Simpan"
            "yes" -> if (en) "Yes" else "Ya"
            "delete_group_title" -> if (en) "Delete Group?" else "Hapus Grup?"
            "delete_group_msg" -> if (en) "Are you sure you want to delete this group and all its messages?" else "Yakin ingin menghapus grup ini beserta seluruh riwayat chatnya?"
            "delete_chat_title" -> if (en) "Clear Chat History?" else "Hapus Riwayat Chat?"
            "delete_chat_msg" -> if (en) "Are you sure you want to clear all messages in this chat?" else "Yakin ingin menghapus semua pesan di obrolan ini?"
            "delete_msg_title" -> if (en) "Delete Message?" else "Hapus Pesan?"
            "delete_msg_confirm" -> if (en) "Are you sure you want to delete this message?" else "Yakin ingin menghapus pesan ini?"
            "delete_contact_title" -> if (en) "Delete Contact?" else "Hapus Kontak?"
            "delete_contact_action" -> if (en) "🗑 Delete Contact" else "🗑 Hapus Kontak"
            "delete" -> if (en) "Delete" else "Hapus"
            "reply_action" -> if (en) "↩ Reply" else "↩ Balas Pesan"
            "react_action" -> if (en) "😊 Add Reaction" else "😊 Kasih Reaksi"
            "copy_action" -> if (en) "📋 Copy Message" else "📋 Salin Pesan"
            "copied_toast" -> if (en) "Copied!" else "Disalin!"
            "delete_action" -> if (en) "🗑 Delete Message" else "🗑 Hapus Pesan"
            "clear_chat_action" -> if (en) "🧹 Clear Chat History" else "🧹 Hapus Riwayat Chat"
            "change_group_photo" -> if (en) "📷 Change Group Photo" else "📷 Ganti Foto Profil Grup"
            "rename_group_action" -> if (en) "✏ Rename Group" else "✏ Ubah Nama Grup"
            "invite_member_action" -> if (en) "➕ Invite Member (Admin)" else "➕ Undang Anggota (Admin)"
            "promote_admin_action" -> if (en) "👑 Make Another User Admin" else "👑 Jadikan User Lain Admin"
            "type_msg_hint" -> if (en) "Type a message..." else "Ketik pesan..."
            "first_name" -> if (en) "First Name" else "Nama Depan"
            "last_name" -> if (en) "Last Name (optional)" else "Nama Belakang (opsional)"
            "continue_btn" -> if (en) "Continue" else "Lanjutkan"
            "font_small" -> if (en) "Small" else "Kecil"
            "font_normal" -> if (en) "Normal" else "Sedang"
            "font_large" -> if (en) "Large" else "Besar"
            "bubble_default" -> if (en) "Blue" else "Biru"
            "bubble_green" -> if (en) "Pastel Green" else "Hijau Pastel"
            "bubble_purple" -> if (en) "Purple" else "Ungu"
            "bubble_peach" -> if (en) "Peach" else "Peach"
            else -> key
        }
    }
}
