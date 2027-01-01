package com.jiodialer.app.calling

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Person
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
    private var silencedCallId: String? = null
    private var volumeKeys: MediaSession? = null
    private var wifiBinding: ConnectivityManager.NetworkCallback? = null
    private var boundWifi: Network? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var connectedAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        keepOnWifi()
        CallCenter.init(application)
        createChannels()
        foreground(CallCenter.callManager.activeCall.value)

        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "jiodialer:wifi").apply { acquire() }
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jiodialer:sip").apply { acquire() }

        if (boundWifi != null) CallCenter.registerSaved()
        silence = {
            silencedCallId = CallCenter.callManager.activeCall.value?.id
            stopRinging()
        }

        scope.launch {
            CallCenter.callManager.activeCall
                .distinctUntilChangedBy { call ->
                    call?.let { listOf(it.id, it.isRinging, it.isConnected, it.isOnHold) }
                }
                .collect { call ->
                    IncomingConnectionService.sync(this@CallService, call)
                    foreground(call)
                    if (call?.isRinging == true && call.id != silencedCallId) {
                        startRinging()
                    } else {
                        stopRinging()
                    }
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            null -> if (boundWifi != null) CallCenter.registerSaved()
            ACTION_DECLINE -> CallCenter.callManager.declineIncoming()
            ACTION_HANG_UP -> {
                val calls = CallCenter.callManager
                if (calls.activeCall.value?.isRinging == false) calls.endCall()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        silence = null
        IncomingConnectionService.sync(this, null)
        val connectivity = getSystemService(ConnectivityManager::class.java)
        wifiBinding?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        if (boundWifi != null && connectivity.boundNetworkForProcess == boundWifi) {
            runCatching { connectivity.bindProcessToNetwork(null) }
        }
        boundWifi = null
        stopRinging()
        scope.cancel()
        runCatching { wifiLock?.release() }
        runCatching { wakeLock?.release() }
        super.onDestroy()
    }

    /** The router's Wi-Fi may look weaker than mobile data to Android, so use Wi-Fi explicitly. */
    private fun keepOnWifi() {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        fun bindWifi(network: Network) {
            if (network != boundWifi && runCatching { connectivity.bindProcessToNetwork(network) }.getOrDefault(false)) {
                boundWifi = network
            }
        }
        fun selectWifi() {
            fun isWifi(network: Network): Boolean = connectivity.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true

            val activeWifi = connectivity.activeNetwork?.takeIf(::isWifi)
            @Suppress("DEPRECATION")
            val availableWifi = activeWifi ?: connectivity.allNetworks.firstOrNull(::isWifi)
            availableWifi?.let(::bindWifi)
        }

        // Process binding only affects sockets created after the bind. Do this
        // before Linphone starts, even if Android selected mobile data as default.
        selectWifi()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (boundWifi == null) {
                    bindWifi(network)
                    if (boundWifi == network) {
                        CallCenter.sipEngine.onWifiRouteChanged(true)
                        CallCenter.registerSaved()
                    }
                }
            }

            override fun onLost(network: Network) {
                if (network != boundWifi) return
                boundWifi = null
                runCatching { connectivity.bindProcessToNetwork(null) }
                selectWifi()
                CallCenter.sipEngine.onWifiRouteChanged(boundWifi != null)
                if (boundWifi != null) CallCenter.registerSaved()
            }
        }
        runCatching {
            connectivity.registerNetworkCallback(request, callback, Handler(Looper.getMainLooper()))
            wifiBinding = callback
        }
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
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ONGOING, "Ongoing call", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { setSound(null, null) }
        )
    }

    private fun foreground(call: ActiveCallState?) {
        val notification = build(call)
        // Separate IDs make Android treat an incoming or ongoing call as new
        val id = when {
            call == null -> ID
            call.isRinging -> INCOMING_ID
            else -> ONGOING_ID
        }
        val oldIds = listOf(ID, INCOMING_ID, ONGOING_ID) - id
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(id, notification)
            oldIds.forEach { manager.cancel(it) }
            return
        }
        val phoneType = ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
        var type = phoneType
        if (Build.VERSION.SDK_INT >= 30 && call != null && !call.isRinging) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        // Android refuses the microphone type in some background states
        runCatching { startForeground(id, notification, type) }
            .onFailure { runCatching { startForeground(id, notification, phoneType) } }
        oldIds.forEach { manager.cancel(it) }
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
        val ongoing = call != null && !ringing
        val channel = when {
            ringing -> CHANNEL_INCOMING
            ongoing -> CHANNEL_ONGOING
            else -> CHANNEL_STATUS
        }
        if (call?.isConnected != true) connectedAt = 0L
        else if (connectedAt == 0L) connectedAt = System.currentTimeMillis()
        val builder = Notification.Builder(this, channel)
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
            if (Build.VERSION.SDK_INT >= 31) {
                // Android's call layout: green Answer and red Decline buttons
                val caller = Person.Builder().setName(call?.name ?: "Unknown").setImportant(true).build()
                builder.setStyle(
                    Notification.CallStyle.forIncomingCall(caller, decline, activity(1, ACTION_ANSWER))
                )
            } else {
                builder.addAction(Notification.Action.Builder(null, "Answer", activity(1, ACTION_ANSWER)).build())
                    .addAction(Notification.Action.Builder(null, "Decline", decline).build())
            }
        } else if (ongoing) {
            // Call style shows the running-call timer in the status bar; tapping it opens the app
            val hangUp = PendingIntent.getService(
                this, 4, Intent(this, CallService::class.java).setAction(ACTION_HANG_UP), flags
            )
            builder.setCategory(Notification.CATEGORY_CALL)
            if (connectedAt != 0L) {
                builder.setWhen(connectedAt).setShowWhen(true).setUsesChronometer(true)
            }
            if (Build.VERSION.SDK_INT >= 31) {
                val caller = Person.Builder().setName(call?.name ?: "Unknown").setImportant(true).build()
                builder.setStyle(Notification.CallStyle.forOngoingCall(caller, hangUp))
                builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            } else {
                builder.addAction(Notification.Action.Builder(null, "Hang up", hangUp).build())
            }
        }
        return builder.build()
    }

    private fun startRinging() {
        val audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (audio.ringerMode == AudioManager.RINGER_MODE_SILENT) return
        if (audio.ringerMode == AudioManager.RINGER_MODE_NORMAL) {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ringtone = RingtoneManager.getRingtone(this, uri)?.apply {
                audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .build()
                if (Build.VERSION.SDK_INT >= 28) isLooping = true
                play()
            }
        }
        listenForVolumeKeys()
        @Suppress("DEPRECATION")
        (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator)
            .vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 800), 0))
    }

    /** While ringing, lets a volume button silence the call even from another app. */
    private fun listenForVolumeKeys() {
        volumeKeys = MediaSession(this, "jiodialer:ring").apply {
            setPlaybackState(
                PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING, 0, 1f).build()
            )
            setPlaybackToRemote(object : VolumeProvider(VolumeProvider.VOLUME_CONTROL_RELATIVE, 100, 50) {
                override fun onAdjustVolume(direction: Int) {
                    if (direction != 0) silence?.invoke()
                }

                override fun onSetVolumeTo(volume: Int) {
                    silence?.invoke()
                }
            })
            isActive = true
        }
    }

    private fun stopRinging() {
        volumeKeys?.release()
        volumeKeys = null
        ringtone?.stop()
        ringtone = null
        @Suppress("DEPRECATION")
        (getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).cancel()
    }

    companion object {
        const val ACTION_ANSWER = "com.jiodialer.app.ANSWER"
        private const val ACTION_DECLINE = "com.jiodialer.app.DECLINE"
        private const val ACTION_HANG_UP = "com.jiodialer.app.HANG_UP"
        private const val CHANNEL_STATUS = "status"
        private const val CHANNEL_INCOMING = "incoming"
        private const val CHANNEL_ONGOING = "ongoing"
        private const val ONGOING_ID = 4
        private const val ID = 1
        private const val INCOMING_ID = 2

        /** Stops the ringing without rejecting the call. Set while the service runs. */
        var silence: (() -> Unit)? = null

        /** A notification that shares the last call's report, for finding faults. */
        fun showReport(context: Context, report: String) {
            val send = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, report)
            val tap = PendingIntent.getActivity(
                context, 3,
                Intent.createChooser(send, "Share call report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = Notification.Builder(context, CHANNEL_STATUS)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Last call report")
                .setContentText("Tap to share it")
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build()
            context.getSystemService(NotificationManager::class.java).notify(3, notification)
        }

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, CallService::class.java)) }
        }
    }
}
