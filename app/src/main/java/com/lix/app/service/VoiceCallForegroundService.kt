package com.lix.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.lix.app.LixApplication
import com.lix.app.MainActivity
import com.lix.app.domain.port.CallServicePort

/**
 * Microphone foreground service keeping full-duplex voice calls alive when the screen locks.
 */
class VoiceCallForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_END_CALL -> {
                (application as? LixApplication)?.container?.sessionController?.endSession()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            else -> {
                val languageLabel = intent?.getStringExtra(EXTRA_LANGUAGE_LABEL) ?: "Voice"
                ensureNotificationChannel()
                val notification = buildNotification(languageLabel)
                try {
                    val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    } else {
                        0
                    }
                    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType)
                } catch (e: Exception) {
                    Log.w(TAG, "Unable to promote call service to foreground: ${e.message}")
                    stopSelf()
                }
                return START_STICKY
            }
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Active voice call",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps your live Lix language session active while the screen is off."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(languageLabel: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val endCallIntent = Intent(this, VoiceCallForegroundService::class.java).apply {
            action = ACTION_END_CALL
        }
        val endPending = PendingIntent.getService(
            this,
            1,
            endCallIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Lix - $languageLabel session active")
            .setContentText("Microphone streaming live. Tap to return.")
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "End call", endPending)
            .build()
    }

    companion object {
        private const val TAG = "VoiceCallService"
        private const val CHANNEL_ID = "lix_active_call"
        private const val NOTIFICATION_ID = 4101
        private const val ACTION_START = "com.lix.app.action.START_CALL"
        private const val ACTION_STOP = "com.lix.app.action.STOP_CALL"
        private const val ACTION_END_CALL = "com.lix.app.action.END_CALL"
        private const val EXTRA_LANGUAGE_LABEL = "language_label"

        fun createPort(context: Context): CallServicePort = object : CallServicePort {
            private val appContext = context.applicationContext

            override fun start(languageLabel: String) {
                val intent = Intent(appContext, VoiceCallForegroundService::class.java).apply {
                    action = ACTION_START
                    putExtra(EXTRA_LANGUAGE_LABEL, languageLabel)
                }
                try {
                    ContextCompat.startForegroundService(appContext, intent)
                } catch (e: Exception) {
                    Log.w(TAG, "startForegroundService failed: ${e.message}")
                }
            }

            override fun stop() {
                val intent = Intent(appContext, VoiceCallForegroundService::class.java).apply {
                    action = ACTION_STOP
                }
                try {
                    appContext.startService(intent)
                } catch (_: Exception) {
                    // Service may already be stopped when app is backgrounded.
                    appContext.stopService(Intent(appContext, VoiceCallForegroundService::class.java))
                }
            }
        }
    }
}
