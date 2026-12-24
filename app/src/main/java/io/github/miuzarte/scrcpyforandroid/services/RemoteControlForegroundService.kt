package io.github.miuzarte.scrcpyforandroid.services

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import io.github.miuzarte.scrcpyforandroid.MainActivity
import io.github.miuzarte.scrcpyforandroid.R

class RemoteControlForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            LocalRemoteControlManager.stopBuiltinOnly(applicationContext)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        runCatching {
            val channelId = ensureChannel()
            val openIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pi = PendingIntent.getActivity(
                this,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val notif = NotificationCompat.Builder(this, channelId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("ClawKit 远控中转已启用")
                .setContentText("免配对自动在线 · 支持云端命令与远程安装")
                .setOngoing(true)
                .setSilent(true)
                .setContentIntent(pi)
                .build()
            val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            } else {
                0
            }
            ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
        }

        LocalRemoteControlManager.startBuiltinInService(applicationContext)
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
    }

    private fun ensureChannel(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "ClawKit 远控中转服务",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    setShowBadge(false)
                },
            )
        }
        return CHANNEL_ID
    }

    companion object {
        private const val CHANNEL_ID = "clawkit_remote_control_relay"
        private const val NOTIF_ID = 49101
        private const val ACTION_START = "io.github.hangvlog.scrcpyforandroid.RC_START"
        private const val ACTION_STOP = "io.github.hangvlog.scrcpyforandroid.RC_STOP"

        fun requestStart(context: Context) {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, RemoteControlForegroundService::class.java).setAction(ACTION_START)
            runCatching {
                ContextCompat.startForegroundService(appCtx, intent)
            }.onFailure {
                // Fall back to direct in-process host if Android restricts background FGS start.
                LocalRemoteControlManager.startBuiltinInService(appCtx)
            }
        }

        fun requestStop(context: Context) {
            val appCtx = context.applicationContext
            runCatching {
                appCtx.stopService(Intent(appCtx, RemoteControlForegroundService::class.java))
            }
        }
    }
}

class RemoteControlBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            val appCtx = context.applicationContext
            runCatching { AppRuntime.init(appCtx) }
            LocalRemoteControlManager.ensureAutoStarted(appCtx)
        }
    }
}
