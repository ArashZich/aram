package ir.arashzich.aram

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import java.time.LocalTime

/**
 * Missed-notification reminders for dear people: if a dear notification stays unread, Aram posts a reminder
 * with sound up to [Store.dearRepeat] times, waiting out quiet hours if needed.
 */
object Dear {
    const val ACTION = "ir.arashzich.aram.DEAR"
    const val BASE = 2000
    private const val CHANNEL = "dear"
    private const val TAG = "AramDear"

    fun arm(c: Context, id: Long) {
        val store = Store(c)
        val min = store.dearRemindMin
        if (min <= 0) {
            store.setDearDue(id, null)
            return
        }
        val at = Rules.dearDue(System.currentTimeMillis(), min)
        store.setDearDue(id, at, store.dearRepeat)
        Log.i(TAG, "arm $id in $min min")
        schedule(c, id, at)
    }

    fun rearmAll(c: Context) {
        Store(c).dearDue.forEach { (id, pair) -> schedule(c, id, pair.first) }
    }

    private fun schedule(c: Context, id: Long, at: Long) {
        val pi = PendingIntent.getBroadcast(
            c, id.toInt(),
            Intent(c, Reminder::class.java).setAction(ACTION).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val am = c.getSystemService(AlarmManager::class.java)
        // Exact, so the reminder comes at the set minute; without the permission Android may hold it ~4 minutes.
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    fun fire(c: Context, id: Long) {
        val store = Store(c)
        val (_, left) = store.dearDue[id] ?: return Unit.also { Log.i(TAG, "fire $id: not due") }
        val e = Db.get(c).get(id)
        Log.i(TAG, "fire $id: left=$left read=${e?.read} cleared=${e?.cleared}")
        if (e == null || e.read || e.cleared) {
            store.setDearDue(id, null)
            c.getSystemService(NotificationManager::class.java).cancel(BASE + id.toInt())
            return
        }
        val now = System.currentTimeMillis()
        if (store.quietOn) {
            val t = LocalTime.now()
            val quietLeft = Rules.quietLeft(t.hour * 60 + t.minute, store.quietFrom, store.quietTo)
            if (quietLeft > 0) {
                val at = Rules.dearDue(now, quietLeft)
                store.setDearDue(id, at, left)
                schedule(c, id, at)
                return
            }
        }
        post(c, e)
        if (left > 1 && store.dearRemindMin > 0) {
            val at = Rules.dearDue(now, store.dearRemindMin)
            store.setDearDue(id, at, left - 1)
            schedule(c, id, at)
        } else {
            store.setDearDue(id, null)
        }
    }

    /**
     * The reminder looks like the first time: Aram's colored card (when the screen is on). A notification is posted
     * only for its sound and leaves the shade once the sound has played; the item waits unread in the inbox.
     */
    private fun post(c: Context, e: Entry) {
        val store = Store(c)
        val color = Rules.dearColor(Incoming(e.pkg, e.title, e.body), store.words)
        if (c.getSystemService(PowerManager::class.java).isInteractive) {
            val app = c.applicationContext
            Popup.show(app, "dear:${e.id}", Inbox.label(c, e.pkg), e.title, e.body, Inbox.icon(c, e.pkg),
                store.dearShowSeconds, color) {
                Db.get(app).get(e.id)?.let { Inbox.open(app, it) }
            }
        }
        if (!Inbox.canPost(c)) return
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, c.getString(R.string.channel_dear), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val label = Inbox.label(c, e.pkg)
        nm.notify(
            BASE + e.id.toInt(),
            Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_tile)
                .setColor(color ?: c.getColor(R.color.accent))
                .setColorized(false)
                .setSubText(label)
                .setContentTitle(c.getString(R.string.dear_title, e.title.ifBlank { label }))
                .setContentText(e.body)
                .setStyle(Notification.BigTextStyle().bigText(e.body))
                .setContentIntent(Reminder.openIntent(c, e.id))
                .setAutoCancel(true)
                .build(),
        )
        val id = BASE + e.id.toInt()
        Handler(Looper.getMainLooper()).postDelayed({ nm.cancel(id) }, SOUND_MS)
    }

    private const val SOUND_MS = 5_000L
}
