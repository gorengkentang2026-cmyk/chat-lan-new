package com.lanchat.app.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.lanchat.app.R
import com.lanchat.app.model.ChatMessage
import com.lanchat.app.network.ImageUploader
import kotlinx.coroutines.CoroutineScope
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChatAdapter(
    private val myUserId: String,
    private val serverBaseUrl: String,
    private val scope: CoroutineScope,
    private val onPhotoClick: (String) -> Unit,
    private val onVideoClick: (String) -> Unit,
    private val onFileClick: (String, String) -> Unit,
    private val onMessageLongClick: (ChatMessage) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val items = mutableListOf<ChatMessage>()
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    companion object {
        private const val TYPE_SENT = 1
        private const val TYPE_RECEIVED = 2
        private const val TYPE_SYSTEM = 3
    }

    fun setMessages(list: List<ChatMessage>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    fun addMessage(msg: ChatMessage) {
        items.add(msg)
        notifyItemInserted(items.size - 1)
    }

    fun getMessageAt(position: Int): ChatMessage? = items.getOrNull(position)

    override fun getItemViewType(position: Int): Int {
        val m = items[position]
        return when {
            m.type == "system" -> TYPE_SYSTEM
            m.userId == myUserId -> TYPE_SENT
            else -> TYPE_RECEIVED
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_SENT -> SentVH(inf.inflate(R.layout.item_message_sent, parent, false))
            TYPE_RECEIVED -> ReceivedVH(inf.inflate(R.layout.item_message_received, parent, false))
            else -> SystemVH(inf.inflate(R.layout.item_message_system, parent, false))
        }
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val msg = items[position]
        when (holder) {
            is SystemVH -> holder.tvSystem.text = msg.text
            is SentVH -> bindChatBubble(
                msg = msg,
                tvSender = null,
                layoutQuote = holder.layoutQuote,
                tvQuoteName = holder.tvQuoteName,
                tvQuoteText = holder.tvQuoteText,
                tvSticker = holder.tvSticker,
                tvText = holder.tvText,
                ivPhoto = holder.ivPhoto,
                tvVideoBadge = holder.tvVideoBadge,
                tvFileBadge = holder.tvFileBadge,
                tvTime = holder.tvTime,
                tvTick = holder.tvTick,
                tvReactions = holder.tvReactions,
                ivAvatar = holder.ivAvatar,
                bubbleContainer = holder.bubbleContainer
            )
            is ReceivedVH -> bindChatBubble(
                msg = msg,
                tvSender = holder.tvSender,
                layoutQuote = holder.layoutQuote,
                tvQuoteName = holder.tvQuoteName,
                tvQuoteText = holder.tvQuoteText,
                tvSticker = holder.tvSticker,
                tvText = holder.tvText,
                ivPhoto = holder.ivPhoto,
                tvVideoBadge = holder.tvVideoBadge,
                tvFileBadge = holder.tvFileBadge,
                tvTime = holder.tvTime,
                tvTick = null,
                tvReactions = holder.tvReactions,
                ivAvatar = holder.ivAvatar,
                bubbleContainer = holder.bubbleContainer
            )
        }
    }

    private fun bindChatBubble(
        msg: ChatMessage,
        tvSender: TextView?,
        layoutQuote: LinearLayout,
        tvQuoteName: TextView,
        tvQuoteText: TextView,
        tvSticker: TextView,
        tvText: TextView,
        ivPhoto: ImageView,
        tvVideoBadge: TextView,
        tvFileBadge: TextView,
        tvTime: TextView,
        tvTick: TextView?,
        tvReactions: TextView,
        ivAvatar: ImageView,
        bubbleContainer: View
    ) {
        tvSender?.text = msg.name.ifBlank { "Anonim" }

        if (tvSender == null) {
            applySentBubbleTheme(bubbleContainer, tvText, tvTime)
        }

        if (msg.replyToId.isNotBlank() && msg.replyToText.isNotBlank()) {
            layoutQuote.visibility = View.VISIBLE
            tvQuoteName.text = msg.replyToName.ifBlank { "User" }
            tvQuoteText.text = msg.replyToText
        } else {
            layoutQuote.visibility = View.GONE
        }

        if (msg.sticker.isNotBlank()) {
            tvSticker.visibility = View.VISIBLE
            tvSticker.text = msg.sticker
        } else {
            tvSticker.visibility = View.GONE
        }

        tvText.visibility = if (msg.text.isNotBlank()) View.VISIBLE else View.GONE
        tvText.textSize = AppStrings.getFontSizeSp(tvText.context)
        tvText.text = formatMentions(msg.text)
        tvTime.text = timeFormat.format(Date(msg.timestamp))
        if (tvSender == null && tvTick != null) {
            val isRead = msg.status == "read" || msg.readBy.isNotEmpty()
            val isPending = msg.status == "pending"
            tvTick.text = if (isPending) "🕒" else "✓✓"
            if (!isPending && isRead) {
                tvTick.setTextColor(Color.parseColor("#22C55E"))
            } else {
                tvTick.setTextColor(tvTime.currentTextColor)
            }
        }
        ImageUploader.loadInto(scope, serverBaseUrl, msg.avatarUrl, ivAvatar, com.lanchat.app.R.drawable.ic_default_avatar)

        if (msg.imageUrl.isNotBlank()) {
            ivPhoto.visibility = View.VISIBLE
            ImageUploader.loadInto(scope, serverBaseUrl, msg.imageUrl, ivPhoto)
            ivPhoto.setOnClickListener { onPhotoClick(msg.imageUrl) }
        } else {
            ivPhoto.visibility = View.GONE
        }

        if (msg.videoUrl.isNotBlank()) {
            tvVideoBadge.visibility = View.VISIBLE
            tvVideoBadge.setOnClickListener { onVideoClick(msg.videoUrl) }
        } else {
            tvVideoBadge.visibility = View.GONE
        }

        if (msg.fileUrl.isNotBlank()) {
            tvFileBadge.visibility = View.VISIBLE
            val fname = msg.fileName.ifBlank { "Dokumen" }
            tvFileBadge.text = "📄 $fname\n⬇ Ketuk untuk unduh"
            tvFileBadge.setOnClickListener { onFileClick(msg.fileUrl, fname) }
        } else {
            tvFileBadge.visibility = View.GONE
        }

        val reactSummary = msg.reactions.entries
            .filter { it.value.isNotEmpty() }
            .joinToString("  ") { "${it.key} ${it.value.size}" }
        if (reactSummary.isNotEmpty()) {
            tvReactions.visibility = View.VISIBLE
            tvReactions.text = reactSummary
            tvReactions.setOnClickListener { onMessageLongClick(msg) }
        } else {
            tvReactions.visibility = View.GONE
        }

        bubbleContainer.setOnLongClickListener {
            onMessageLongClick(msg)
            true
        }
    }

    private fun applySentBubbleTheme(bubble: View, tvText: TextView, tvTime: TextView) {
        val prefs = bubble.context.getSharedPreferences("chatlan_prefs", Context.MODE_PRIVATE)
        val colorMode = prefs.getString("bubble_color", "default") ?: "default"
        val (bgColors, textColor) = when (colorMode) {
            "pastel_green" -> intArrayOf(Color.parseColor("#A7F3D0"), Color.parseColor("#6EE7B7")) to Color.parseColor("#064E3B")
            "pastel_purple" -> intArrayOf(Color.parseColor("#DDD6FE"), Color.parseColor("#C4B5FD")) to Color.parseColor("#3B0764")
            "pastel_peach" -> intArrayOf(Color.parseColor("#FED7AA"), Color.parseColor("#FDBA74")) to Color.parseColor("#7C2D12")
            else -> intArrayOf(Color.parseColor("#5B52F5"), Color.parseColor("#3B82F6")) to Color.WHITE
        }
        val d = GradientDrawable(GradientDrawable.Orientation.TL_BR, bgColors).apply {
            val r = 18f * bubble.context.resources.displayMetrics.density
            val rSmall = 4f * bubble.context.resources.displayMetrics.density
            cornerRadii = floatArrayOf(r, r, r, r, rSmall, rSmall, r, r)
        }
        bubble.background = d
        tvText.setTextColor(textColor)
        tvTime.setTextColor(textColor)
    }

    private fun formatMentions(text: String): CharSequence {
        if (!text.contains("@")) return text
        val spannable = SpannableString(text)
        val regex = Regex("@[^\\s@#]+(?:\\s+[^\\s@#]+)?")
        regex.findAll(text).forEach { match ->
            spannable.setSpan(
                ForegroundColorSpan(Color.parseColor("#00E5FF")),
                match.range.first,
                match.range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            spannable.setSpan(
                StyleSpan(Typeface.BOLD),
                match.range.first,
                match.range.last + 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return spannable
    }

    class SentVH(v: View) : RecyclerView.ViewHolder(v) {
        val bubbleContainer: View = v.findViewById(R.id.bubbleContainer)
        val layoutQuote: LinearLayout = v.findViewById(R.id.layoutQuote)
        val tvQuoteName: TextView = v.findViewById(R.id.tvQuoteName)
        val tvQuoteText: TextView = v.findViewById(R.id.tvQuoteText)
        val tvSticker: TextView = v.findViewById(R.id.tvSticker)
        val tvText: TextView = v.findViewById(R.id.tvText)
        val ivPhoto: ImageView = v.findViewById(R.id.ivPhoto)
        val tvVideoBadge: TextView = v.findViewById(R.id.tvVideoBadge)
        val tvFileBadge: TextView = v.findViewById(R.id.tvFileBadge)
        val tvTime: TextView = v.findViewById(R.id.tvTime)
        val tvTick: TextView = v.findViewById(R.id.tvTick)
        val tvReactions: TextView = v.findViewById(R.id.tvReactions)
        val ivAvatar: ImageView = v.findViewById(R.id.ivAvatar)
    }

    class ReceivedVH(v: View) : RecyclerView.ViewHolder(v) {
        val bubbleContainer: View = v.findViewById(R.id.bubbleContainer)
        val tvSender: TextView = v.findViewById(R.id.tvSender)
        val layoutQuote: LinearLayout = v.findViewById(R.id.layoutQuote)
        val tvQuoteName: TextView = v.findViewById(R.id.tvQuoteName)
        val tvQuoteText: TextView = v.findViewById(R.id.tvQuoteText)
        val tvSticker: TextView = v.findViewById(R.id.tvSticker)
        val tvText: TextView = v.findViewById(R.id.tvText)
        val ivPhoto: ImageView = v.findViewById(R.id.ivPhoto)
        val tvVideoBadge: TextView = v.findViewById(R.id.tvVideoBadge)
        val tvFileBadge: TextView = v.findViewById(R.id.tvFileBadge)
        val tvTime: TextView = v.findViewById(R.id.tvTime)
        val tvReactions: TextView = v.findViewById(R.id.tvReactions)
        val ivAvatar: ImageView = v.findViewById(R.id.ivAvatar)
    }

    class SystemVH(v: View) : RecyclerView.ViewHolder(v) {
        val tvSystem: TextView = v.findViewById(R.id.tvSystem)
    }
}
