package lesser.evil

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build.VERSION
import android.os.SystemClock
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.core.app.NotificationCompat

/**
 * Wakes the app for the next thing a profile's time needs: its end, a warning before it, the
 * start of a schedule window, a daily limit running out or a new day. There is only ever one
 * alarm, for the soonest of them; [ProfileManager.refresh] works out the rest when it fires.
 */
object ProfileAlarms {
    private const val ACTION = "lesser.evil.action.PROFILE_ALARM"

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0,
        Intent(context, ProfileReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** Sets the alarm [delay] milliseconds from now, or cancels it when there is nothing to wait for */
    fun set(context: Context, delay: Long?) {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val intent = pending(context)
        if (delay == null) {
            manager.cancel(intent)
            return
        }
        // Time since boot, so no change of the clock brings the alarm forward or puts it off
        val at = SystemClock.elapsedRealtime() + delay.coerceAtLeast(1_000L)
        val exact = VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()
        try {
            if (exact && VERSION.SDK_INT >= 23) {
                manager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent)
            } else if (exact) {
                manager.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent)
            } else if (VERSION.SDK_INT >= 23) {
                manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent)
            } else {
                manager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent)
            }
        } catch (e: SecurityException) {
            e.printStackTrace()
            manager.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, intent)
        }
    }
}

/**
 * Brings the profiles up to date whenever something time-related happens: the alarm, a boot, an
 * update of the app, or the clock or time zone changing.
 */
class ProfileReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        ProfileManager.refresh(context)
    }
}

object ProfileNotifications {
    private const val ONGOING_ID = 100
    private const val WARNING_ID = 101
    const val EXTRA_SHOW_STATUS = "lesser.evil.extra.PROFILE_STATUS"

    private fun manager(context: Context) =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** Opens the app on the active profile, where time is added or the profile ended */
    @OptIn(ExperimentalMaterial3Api::class)
    private fun openStatus(context: Context, request: Int): PendingIntent = PendingIntent.getActivity(
        context, request,
        Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_SHOW_STATUS, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** Shows which profile is active and how long it has left, or removes the notice when none is */
    fun update(context: Context, profile: Profile?, active: ActiveProfile?) {
        if (profile == null || active == null) {
            manager(context).cancel(ONGOING_ID)
            manager(context).cancel(WARNING_ID)
            return
        }
        val left = active.deadline?.remaining(context)
        val builder = NotificationCompat.Builder(context, MyNotificationChannel.Profile.id)
            .setSmallIcon(R.drawable.person_fill0)
            .setContentTitle(context.getString(R.string.profile_active_title, profile.name))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openStatus(context, 0))
        if (left != null && left > 0) {
            builder.setContentText(context.getString(
                if (active.endAction == EndAction.LockScreen) R.string.profile_ends_and_locks
                else R.string.profile_ends_and_lifts
            ))
            // A countdown the system keeps running, so the notice needs no updates to stay right
            if (VERSION.SDK_INT >= 24) {
                builder.setWhen(System.currentTimeMillis() + left)
                    .setShowWhen(true)
                    .setUsesChronometer(true)
                    .setChronometerCountDown(true)
            }
            builder.addAction(0, context.getString(R.string.add_time), openStatus(context, 1))
        } else {
            builder.setContentText(context.getString(R.string.profile_no_time_limit))
        }
        manager(context).notify(ONGOING_ID, builder.build())
    }

    fun warn(context: Context, name: String, minutes: Int, action: EndAction) {
        val text = context.resources.getQuantityString(
            if (action == EndAction.LockScreen) R.plurals.profile_warning_lock
            else R.plurals.profile_warning_lift,
            minutes, minutes
        )
        val notification = NotificationCompat.Builder(context, MyNotificationChannel.ProfileWarning.id)
            .setSmallIcon(R.drawable.schedule_fill0)
            .setContentTitle(name)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openStatus(context, 2))
            .build()
        manager(context).notify(WARNING_ID, notification)
    }
}
