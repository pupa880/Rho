package app.rho.platform

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.rho.MainActivity
import app.rho.R
import app.rho.core.model.Conversation
import app.rho.core.model.MessageRole
import app.rho.core.model.StreamFinishReason
import java.util.concurrent.atomic.AtomicBoolean

internal data class ReplyNotificationContent(
    val title: String,
    val body: String,
    val isError: Boolean,
)

internal fun buildReplyNotificationContent(
    conversation: Conversation?,
    reason: StreamFinishReason,
): ReplyNotificationContent {
    val convTitle = conversation?.title?.trim().orEmpty()
    val lastAssistant = conversation?.activeMessages()?.lastOrNull { it.role == MessageRole.ASSISTANT }
        ?: conversation?.nodes?.values
            ?.filter { it.role == MessageRole.ASSISTANT }
            ?.maxByOrNull { it.createdAt }
    return when (reason) {
        StreamFinishReason.COMPLETED -> {
            val preview = lastAssistant?.finalReplyText.orEmpty()
                .replace(WHITESPACE_REGEX, " ")
                .trim()
                .let { text ->
                    if (text.length > MAX_PREVIEW_CHARS) {
                        text.take(MAX_PREVIEW_CHARS - 1).trimEnd() + "…"
                    } else {
                        text
                    }
                }
            ReplyNotificationContent(
                title = convTitle.ifEmpty { "回复已完成" },
                body = preview.ifEmpty { "回复已完成，点击返回查看" },
                isError = false,
            )
        }
        StreamFinishReason.ERROR -> {
            val errorPreview = lastAssistant?.errorMessage.orEmpty()
                .replace(WHITESPACE_REGEX, " ")
                .trim()
                .let { text ->
                    if (text.length > MAX_PREVIEW_CHARS) {
                        text.take(MAX_PREVIEW_CHARS - 1).trimEnd() + "…"
                    } else {
                        text
                    }
                }
            ReplyNotificationContent(
                title = if (convTitle.isNotEmpty()) "$convTitle · 生成失败" else "回复生成失败",
                body = errorPreview.ifEmpty { "回复生成出错，点击返回查看详情" },
                isError = true,
            )
        }
    }
}

private val WHITESPACE_REGEX = Regex("\\s+")
private const val MAX_PREVIEW_CHARS = 160

/**
 * Posts high-priority local notifications when an LLM stream finishes while the app is not in
 * the foreground, letting the user jump straight back to the finished conversation.
 */
object ReplyNotificationHelper {
    const val CHANNEL_ID = "rho_reply_complete"
    const val PROACTIVE_CHANNEL_ID = "rho_agent_proactive"
    const val ACTION_OPEN_CONVERSATION = "app.rho.action.OPEN_CONVERSATION"
    const val EXTRA_CONVERSATION_ID = "conversation_id"

    private const val NOTIFICATION_ID_BASE = 30_000
    private const val PROACTIVE_NOTIFICATION_ID_BASE = 40_000
    private const val REQUEST_CODE_BASE = 30_000
    private const val PROACTIVE_REQUEST_CODE_BASE = 40_000
    private const val PROACTIVE_NOTIFICATION_TAG = "rho_agent_proactive"

    private val appInForeground = AtomicBoolean(false)
    private val postedProactiveIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()

    /** Optional UI hook registered by MainActivity to request POST_NOTIFICATIONS when sending. */
    var onRequestNotificationPermission: (() -> Unit)? = null

    fun setAppInForeground(inForeground: Boolean) {
        appInForeground.set(inForeground)
    }

    fun isAppInForeground(): Boolean = appInForeground.get()

    internal fun notifyIfBackground(
        context: Context,
        conversationId: String,
        conversation: Conversation?,
        reason: StreamFinishReason,
    ) {
        if (appInForeground.get()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(nm)

        val content = buildReplyNotificationContent(conversation, reason)
        val openIntent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_OPEN_CONVERSATION
            putExtra(EXTRA_CONVERSATION_ID, conversationId)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val offset = conversationId.hashCode() and 0x7FFF
        val pendingIntent = PendingIntent.getActivity(
            context,
            REQUEST_CODE_BASE + offset,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_rho_logo)
            .setContentTitle(content.title)
            .setContentText(content.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (content.isError) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        nm.notify(NOTIFICATION_ID_BASE + offset, notification)
    }

    fun notifyProactiveAgent(
        context: Context,
        title: String,
        body: String,
        taskId: String? = null,
        isError: Boolean = false,
        skipIfRhoAgentVisible: Boolean = false,
    ) {
        if (skipIfRhoAgentVisible) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        ensureProactiveChannel(nm)

        val openIntent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_OPEN_CONVERSATION
            putExtra(EXTRA_CONVERSATION_ID, Conversation.RHO_AGENT_ID)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val key = taskId ?: Conversation.RHO_AGENT_ID
        val offset = key.hashCode() and 0x7FFF
        val pendingIntent = PendingIntent.getActivity(
            context,
            PROACTIVE_REQUEST_CODE_BASE + offset,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, PROACTIVE_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_rho_logo)
            .setContentTitle(title.ifBlank { Conversation.RHO_AGENT_TITLE })
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(if (isError) NotificationCompat.CATEGORY_ERROR else NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        val notifId = PROACTIVE_NOTIFICATION_ID_BASE + offset
        postedProactiveIds.add(notifId)
        nm.notify(PROACTIVE_NOTIFICATION_TAG, notifId, notification)
    }

    fun cancelForConversation(context: Context, conversationId: String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val offset = conversationId.hashCode() and 0x7FFF
        nm.cancel(NOTIFICATION_ID_BASE + offset)
        if (conversationId == Conversation.RHO_AGENT_ID) {
            nm.cancel(PROACTIVE_NOTIFICATION_ID_BASE + offset)
            nm.cancel(PROACTIVE_NOTIFICATION_TAG, PROACTIVE_NOTIFICATION_ID_BASE + offset)
            val idsToClear = postedProactiveIds.toList()
            postedProactiveIds.clear()
            for (id in idsToClear) {
                nm.cancel(PROACTIVE_NOTIFICATION_TAG, id)
                nm.cancel(id)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    nm.activeNotifications
                        .filter { it.tag == PROACTIVE_NOTIFICATION_TAG }
                        .forEach { nm.cancel(it.tag, it.id) }
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun ensureProactiveChannel(nm: NotificationManager) {
        if (nm.getNotificationChannel(PROACTIVE_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            PROACTIVE_CHANNEL_ID,
            "rho agent 主动提醒",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "rho agent 定时任务、更新监控与主动跟进消息提醒"
        }
        nm.createNotificationChannel(channel)
    }

    private fun ensureChannel(nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "回复完成通知",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "应用切到后台时，模型回复生成完成或出错后发出提醒"
        }
        nm.createNotificationChannel(channel)
    }
}
