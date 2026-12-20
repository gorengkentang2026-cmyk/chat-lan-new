package com.lanchat.app.model

data class ChatUser(
    val userId: String,
    val name: String,
    val avatarUrl: String,
    val platform: String = "android"
)

data class ChatGroup(
    val id: String,
    val name: String,
    val avatarUrl: String = "",
    val adminId: String = "",
    val hasPin: Boolean = false,
    val members: List<String> = emptyList()
)

data class ChatMessage(
    val id: String = "",
    val roomId: String = "general",
    val type: String = "chat", // "chat" or "system"
    val userId: String = "",
    val name: String = "",
    val avatarUrl: String = "",
    val text: String = "",
    val imageUrl: String = "",
    val videoUrl: String = "",
    val fileUrl: String = "",
    val fileName: String = "",
    val sticker: String = "",
    val replyToId: String = "",
    val replyToName: String = "",
    val replyToText: String = "",
    val reactions: Map<String, List<String>> = emptyMap(),
    val readBy: List<String> = emptyList(),
    val status: String = "sent", // "pending", "sent", "read"
    val timestamp: Long = System.currentTimeMillis()
)

data class DiscoveredRoom(
    val hostName: String,
    val ipAddress: String,
    val port: Int,
    val onlineCount: Int,
    val hostStartedAt: Long = Long.MAX_VALUE
)
