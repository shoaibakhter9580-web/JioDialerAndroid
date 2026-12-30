package com.jiodialer.app.calling

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.content.ContextCompat
import com.jiodialer.app.MainActivity
import com.jiodialer.app.R
import com.jiodialer.app.model.ActiveCallState
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch

/** Keeps SIP registered in the background and rings for incoming calls. */
class CallService : Service() {
    private val scope = MainScope()
    private var ringtone: Ringtone? = null
    private var oldRingVolume: Int? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        CallCenter.init(application)
        createChannels()
        foreground(CallCenter.callManager.activeCall.value)

        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "jiodialer:wifi").apply { acquire() }
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jiodialer:sip").apply { acquire() }

        CallCenter.registerSaved()

        scope.launch {
            CallCenter.callManager.activeCall
                .distinctUntilChangedBy { Triple(it?.phone, it?.isRinging, it?.isConnected) }
                .collect { call ->
                    foreground(call)
                    if (call?.isRinging == true) startRinging() else stopRinging()
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DECLINE) CallCenter.callManager.endCall()
        return START_STICKY
    }

    override fun onDestroy() {
        stopRinging()
        scope.cancel()
        runCatching { wifiLock?.release() }
        runCatching { wakeLock?.release() }
        super.onDestroy()
    }

    private fun createChannels() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_STATUS, "Calling service", NotificationManager.IMPORTANCE_LOW)
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_INCOMING, "Incoming calls", NotificationManager.IMPORTANCE_HIGH)
                .apply { setSound(null, null) }
        )
    }

    private fun foreground(call: ActiveCallState?) {
        val notification = build(call)
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(ID, notification)
            return
        }
        val phoneType = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
        var type = phoneType
        if (Build.VERSION.SDK_INT >= 30 && call != null && !call.isRinging) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        // Android refuses the microphone type in some background states
        runCatching { startForeground(ID, notification, type) }
            .onFailure { runCatching { startForeground(ID, notification, phoneType) } }
    }

    private fun build(call: ActiveCallState?): Notification {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        fun activity(code: Int, action: String?) = PendingIntent.getActivity(
            this, code,
            Intent(this, MainActivity::class.java).setAction(action)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            flags
        )
        val ringing = call?.isRinging == true
        val builder = Notification.Builder(this, if (ringing) CHANNEL_INCOMING else CHANNEL_STATUS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(call?.name ?: "Ready for calls")
            .setContentText(
                when {
                    ringing -> "Incoming call"
                    call != null -> "Call in progress"
                    else -> "JioFiber calling is running"
                }
            )
            .setContentIntent(activity(0, null))
            .setOngoing(true)
        if (ringing) {
            val decline = PendingIntent.getService(
                this, 2, Intent(this, CallService::class.java).setAction(ACTION_DECLINE), flags
            )
            builder.setCategory(Notification.CATEGORY_CALL)
                .setFullScreenIntent(activity(0, null), true)
                .addAction(Notification.Action.Builder(null, "Answer", activity(1, ACTION_ANSWER)).build())
                .addAction(Notification.Action.Builder(null, "Decline", decline).build())
        }
        return builder.build()
    }

    private fun startRinging() {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (audio.ringerMode == AudioManager.RINGER_MODE_SILENT) return
        if (audio.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
            // Ring at full volume, then put the person's setting back
            runCatching {
                if (oldRingVolume == null) oldRingVolume = audio.getStreamVolume(AudioManager.STREAM_RING)
                audio.setStreamVolume(AudioManager.STREAM_RING, audio.getStreamMaxVolume(AudioManager.STREAM_RING), 0)
            }
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(this, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .build()
                if (Build.VERSION.SDK_INT >= 28) isLooping = true
                play()
            }
        }
        @Suppress("DEPRECATION")
        (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
            .vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 800), 0))
    }

    private fun stopRinging() {
        ringtone?.stop()
        ringtone = null
        oldRingVolume?.let { volume ->
            val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            runCatching { audio.setStreamVolume(AudioManager.STREAM_RING, volume, 0) }
        }
        oldRingVolume = null
        @Suppress("DEPRECATION")
        (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).cancel()
    }

    companion object {
        const val ACTION_ANSWER = "com.jiodialer.app.ANSWER"
        const val ACTION_DECLINE = "com.jiodialer.app.DECLINE"
        private const val CHANNEL_STATUS = "status"
        private const val CHANNEL_INCOMING = "incoming"
        private const val ID = 1

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, CallService::class.java)) }
        }
    }
}
