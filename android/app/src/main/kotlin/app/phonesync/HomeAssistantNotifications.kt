package app.phonesync

import android.app.Notification
import android.app.Person
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification
import org.json.JSONObject

class RepeatFilter(private val windowMs: Long = 10_000, private val capacity: Int = 256) {
    private val recent = LinkedHashMap<String, Long>()
    private val sent = LinkedHashSet<String>()

    @Synchronized
    fun posted(key: String, signature: String, now: Long): Boolean {
        recent.values.removeAll { now - it > windowMs }
        if (signature in recent) return false
        recent[signature] = now
        sent.remove(key)
        sent.add(key)
        while (recent.size > capacity) recent.remove(recent.keys.first())
        while (sent.size > capacity) sent.remove(sent.first())
        return true
    }

    @Synchronized
    fun removed(key: String): Boolean = sent.remove(key)
}

object HomeNotifications {
    private val repeats = RepeatFilter()

    fun posted(context: Context, sbn: StatusBarNotification) {
        if (!wanted(context, sbn)) return
        val notification = sbn.notification
        val extras = notification.extras
        val title = firstText(extras.getCharSequence(Notification.EXTRA_TITLE), extras.getCharSequence(Notification.EXTRA_TITLE_BIG)).take(256)
        val text = firstText(
            extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
            extras.getCharSequence(Notification.EXTRA_TEXT),
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n"),
        ).take(2048)
        if (title.isEmpty() && text.isEmpty()) return
        val now = System.currentTimeMillis()
        if (!repeats.posted(sbn.key, "${sbn.packageName}\u0000$title\u0000$text", now)) return
        val json = event(context, sbn, "posted", now).put("title", title).put("text", text)
        addMessage(json, notification, title)
        HomeAssistant.notify(context, json.toString())
    }

    fun removed(context: Context, sbn: StatusBarNotification) {
        if (!wanted(context, sbn) || !repeats.removed(sbn.key)) return
        HomeAssistant.notify(context, event(context, sbn, "removed", System.currentTimeMillis()).toString())
    }

    private fun wanted(context: Context, sbn: StatusBarNotification): Boolean {
        val skipped = Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE
        return HomeAssistant.enabled(context) && HomeAssistant.forwards(context) && !Share.paused(context) &&
            sbn.packageName != context.packageName && sbn.packageName in HomeAssistant.apps(context) &&
            sbn.notification.flags and skipped == 0
    }

    private fun event(context: Context, sbn: StatusBarNotification, type: String, now: Long): JSONObject {
        val label = runCatching {
            val packages = context.packageManager
            packages.getApplicationLabel(packages.getApplicationInfo(sbn.packageName, 0)).toString()
        }.getOrDefault(sbn.packageName)
        return JSONObject()
            .put("event_type", type)
            .put("package", sbn.packageName)
            .put("app", label)
            .put("key", sbn.key)
            .put("posted_at", sbn.postTime)
            .put("timestamp", if (type == "posted") sbn.postTime else now)
    }

    private fun addMessage(json: JSONObject, notification: Notification, title: String) {
        val extras = notification.extras
        @Suppress("DEPRECATION")
        val messages = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (messages == null && notification.category != Notification.CATEGORY_MESSAGE) return
        val last = messages?.lastOrNull() as? Bundle
        val author = firstText(person(last, "sender_person"), last?.getCharSequence("sender"))
        val user = if (Build.VERSION.SDK_INT >= 28) person(extras, Notification.EXTRA_MESSAGING_PERSON) else null
        val own = firstText(user, extras.getCharSequence(Notification.EXTRA_SELF_DISPLAY_NAME))
        val sender = author.takeUnless { it == own || it.isEmpty() } ?: title
        val group = Build.VERSION.SDK_INT >= 28 && extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)
        json.put("sender", sender.take(256))
            .put("conversation", firstText(extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE), sender).take(256))
            .put("group", group)
            .put("can_reply", replyTarget(notification) != null)
    }

    private fun person(bundle: Bundle?, key: String): CharSequence? {
        if (Build.VERSION.SDK_INT < 28) return null
        @Suppress("DEPRECATION")
        return bundle?.getParcelable<Person>(key)?.name
    }

    private fun firstText(vararg candidates: CharSequence?): String =
        candidates.firstOrNull { !it.isNullOrBlank() }?.toString()?.trim().orEmpty()
}
