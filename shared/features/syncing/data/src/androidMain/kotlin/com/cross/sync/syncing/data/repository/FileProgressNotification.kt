package com.cross.sync.syncing.data.repository

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle

class FileProgressNotification(context: Context, private val receiving: Boolean) {
    private val context = context.applicationContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val notificationId = if (receiving) 8157 else 8158
    private var lastProgress = -1
    private var lastName: String? = null

    fun update(name: String, progress: Float) {
        val percent = (progress.coerceIn(0f, 1f) * 100).toInt()
        if (percent == lastProgress && name == lastName) return
        runCatching {
            val channel = "file-transfers"
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(NotificationChannel(channel, "File transfers", NotificationManager.IMPORTANCE_LOW))
            }
            val intent = Intent().setClassName(context, "com.cross.sync.AppActivity")
                .setAction(if (receiving) AndroidIncomingFiles.ACTION_OPEN_RECEIVED else "com.cross.sync.OPEN_SEND_FILES")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val action = PendingIntent.getActivity(
                context, notificationId, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, channel)
                else @Suppress("DEPRECATION") Notification.Builder(context)
            builder
                .setSmallIcon(if (receiving) android.R.drawable.stat_sys_download else android.R.drawable.stat_sys_upload)
                .setContentTitle(if (receiving) "Receiving file" else "Sending file")
                .setContentText(name)
                .setProgress(100, percent, false)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setContentIntent(action)
            if (Build.VERSION.SDK_INT >= 36) {
                builder.setStyle(Notification.ProgressStyle().setProgress(percent))
                builder.setShortCriticalText("$percent%")
                builder.addExtras(Bundle().apply {
                    putBoolean(Notification.EXTRA_REQUEST_PROMOTED_ONGOING, true)
                })
            }
            manager.notify(notificationId, builder.build())
            lastProgress = percent
            lastName = name
        }
    }

    fun clear() {
        lastProgress = -1
        lastName = null
        manager.cancel(notificationId)
    }
}
