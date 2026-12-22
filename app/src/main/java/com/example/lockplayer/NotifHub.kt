package com.example.lockplayer

import android.app.PendingIntent

/**
 * Notifications from the apps the user picked, kept in memory only while they are active,
 * so Style 3 can show them. Never written to disk, logged or sent anywhere.
 * Hiding one in the player only hides it here; the system notification is left untouched.
 * All access happens on the main thread.
 */
object NotifHub {
    class Item(
        val key: String,
        val pkg: String,
        val app: String,
        val title: String,
        val text: String,
        val postTime: Long,
        val count: Int,
        val groupKey: String?,
        val isSummary: Boolean,
        val intent: PendingIntent?,
    )

    private val items = LinkedHashMap<String, Item>()
    private val hidden = HashSet<String>()
    private val listeners = LinkedHashSet<() -> Unit>()

    /** Set by the connected listener service: re-reads active notifications (after a settings change). */
    var reload: (() -> Unit)? = null

    fun put(item: Item) {
        val old = items[item.key]
        // A real update (new message) brings a hidden one back.
        if (old != null && item.postTime > old.postTime) hidden.remove(item.key)
        items[item.key] = item
        notifyChanged()
    }

    fun remove(key: String) {
        items.remove(key)
        hidden.remove(key)
        notifyChanged()
    }

    fun clear() {
        items.clear()
        hidden.clear()
        notifyChanged()
    }

    /** Hides it from the player only. */
    fun hide(key: String) {
        hidden.add(key)
        notifyChanged()
    }

    fun hideAll() {
        hidden.addAll(items.keys)
        notifyChanged()
    }

    /** Newest first; a group's summary is skipped when its own messages are present. */
    fun visible(): List<Item> {
        val shown = items.values.filter { it.key !in hidden }
        val childGroups = shown.filter { !it.isSummary }.mapNotNull { it.groupKey }.toSet()
        return shown
            .filter { !(it.isSummary && it.groupKey != null && it.groupKey in childGroups) }
            .sortedByDescending { it.postTime }
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun notifyChanged() { listeners.toList().forEach { it() } }
}
