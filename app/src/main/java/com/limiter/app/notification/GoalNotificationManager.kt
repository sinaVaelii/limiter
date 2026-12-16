package com.limiter.app.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.limiter.app.MainActivity

/**
 * Manages the ongoing, non-dismissible notification displaying the user's daily focus goal.
 */
object GoalNotificationManager {
    const val CHANNEL_ID = "limiter_daily_goal"
    const val NOTIFICATION_ID = 2001

    fun updateGoalNotification(context: Context, goal: String) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "Daily Goal Focus",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent reminder of your daily focus goal"
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)

        if (goal.isBlank()) {
            nm.cancel(NOTIFICATION_ID)
            return
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle("🎯 هدف امروز (Daily Focus)")
            .setContentText(goal)
            .setStyle(Notification.BigTextStyle().bigText(goal))
            .setContentIntent(pendingIntent)
            .setOngoing(true) // Non-dismissible by user
            .setAutoCancel(false)
            .build()

        nm.notify(NOTIFICATION_ID, notification)
    }
}
