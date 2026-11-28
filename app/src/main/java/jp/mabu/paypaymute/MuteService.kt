package jp.mabu.paypaymute

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * PayPay が前面に表示されている間だけ、メディア音量を 0 に保つ常駐サービス。
 *
 * 前面判定は 3 方式の併用 (アクセシビリティ → 使用状況イベント → 使用統計)。
 * ポーリング間隔は待機時 300ms、消音中は 50ms。消音中に短くするのは、
 * PayPay 自身が決済音の直前に行う音量の引き上げへ即座に反応するため。
 * 状態遷移そのものは [MuteLogic] に委ね、このクラスは Android API との
 * 橋渡し (検出・音量操作・通知) だけを行う。
 */
class MuteService : Service() {

    private val logic = MuteLogic(MuteTarget.PACKAGE)
    private lateinit var audioManager: AudioManager
    private lateinit var usageStatsManager: UsageStatsManager
    private val handler = Handler(Looper.getMainLooper())

    /** 直近に判定した前面パッケージ。変化したときだけ MuteLogic へ渡す。 */
    private var foregroundPackage: String? = null
    private var running = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            poll()
            val interval = if (logic.isMuted) POLL_MUTED_MS else POLL_IDLE_MS
            handler.postDelayed(this, interval)
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
        usageStatsManager = getSystemService(UsageStatsManager::class.java)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // 通知の「停止」から来た場合: 設定も OFF にして終わる
            Prefs.setEnabled(this, false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, buildNotification(), foregroundServiceType())
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
        if (!running) {
            running = true
            handler.post(tick)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(tick)
        // 消音したまま終わらないよう、覚えた音量へ戻してから終了する
        apply(logic.onStop())
        StatusStore.writeServiceState(this, 0L, null, false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** 1 回分の監視処理。前面の変化と音量の張り付きを行う。 */
    private fun poll() {
        val now = System.currentTimeMillis()
        val detected = detectForegroundPackage(now)
        if (detected != null && detected != foregroundPackage) {
            foregroundPackage = detected
            apply(logic.onForegroundChanged(detected, currentMediaVolume()))
        }
        // 消音中の張り付き: 音量が動いていたら 0 へ戻す
        apply(logic.onVolumeObserved(currentMediaVolume()))
        StatusStore.writeServiceState(this, now, foregroundPackage, logic.isMuted)
    }

    /**
     * 前面アプリの検出。3 方式を優先順に試し、最初に取れたものを採用する。
     */
    private fun detectForegroundPackage(now: Long): String? {
        // 方式1: アクセシビリティ (有効な場合のみ届く。最も速く確実)
        val acc = StatusStore.accessibilityForeground(this)
        if (acc != null && now - acc.second < ACCESSIBILITY_FRESH_MS) {
            return acc.first
        }
        // 方式2: 使用状況イベント
        foregroundFromEvents(now - EVENT_WINDOW_MS, now)?.let { return it }
        // 方式3: 使用統計の最終使用時刻 (イベントが取れない端末向けの予備)
        return foregroundFromStats(now)
    }

    /**
     * 使用状況イベントから、範囲内で最後に前面へ来たアプリを返す。
     *
     * 前回チェック時刻からの差分だけを見ると、端末側のイベント記録が
     * 遅れた場合にそのイベントを永久に取りこぼすため、直近の範囲を
     * 毎回取り直す。
     */
    private fun foregroundFromEvents(since: Long, until: Long): String? {
        return try {
            val events = usageStatsManager.queryEvents(since, until) ?: return null
            val event = UsageEvents.Event()
            var latestPackage: String? = null
            var latestTime = Long.MIN_VALUE
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED &&
                    event.timeStamp >= latestTime
                ) {
                    latestPackage = event.packageName
                    latestTime = event.timeStamp
                }
            }
            latestPackage
        } catch (e: SecurityException) {
            null
        }
    }

    /** 使用統計から、最終使用時刻が最も新しいアプリを前面とみなす。 */
    private fun foregroundFromStats(now: Long): String? {
        return try {
            val stats = usageStatsManager.queryUsageStats(
                UsageStatsManager.INTERVAL_DAILY,
                now - STATS_WINDOW_MS,
                now,
            )
            stats.maxByOrNull { it.lastTimeUsed }?.packageName
        } catch (e: SecurityException) {
            null
        }
    }

    private fun currentMediaVolume(): Int =
        audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

    /** [MuteLogic] の指示を実際の音量操作に変換する。 */
    private fun apply(action: MuteLogic.Action) {
        when (action) {
            is MuteLogic.Action.Mute -> {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                refreshNotification()
            }
            is MuteLogic.Action.EnforceZero -> {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            }
            is MuteLogic.Action.Restore -> {
                // 音量が自分で 0 にしたままのときだけ戻す。途中でユーザーが
                // 変えた音量を上書きしないための配慮。
                if (currentMediaVolume() == 0) {
                    audioManager.setStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        action.volume,
                        0,
                    )
                }
                refreshNotification()
            }
            MuteLogic.Action.None -> Unit
        }
    }

    private fun foregroundServiceType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MuteService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val message = when {
            !UsageAccess.isGranted(this) ->
                "使用状況へのアクセスが必要です（アプリを開いて許可してください）"
            logic.isMuted ->
                "PayPay表示中：メディア音量を0にしています"
            else ->
                "監視中：PayPayを開くと自動で消音します"
        }
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_stat_mute),
            "停止",
            stopIntent,
        ).build()
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_mute)
            .setContentTitle("PayPay消音")
            .setContentText(message)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .addAction(stopAction)
            .build()
    }

    private fun refreshNotification() {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification())
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "自動消音の状態",
            NotificationManager.IMPORTANCE_LOW,
        )
        channel.description = "PayPay表示中の自動消音の状態を表示します"
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "mute_service"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "jp.mabu.paypaymute.action.STOP"

        /** 待機時のポーリング間隔 */
        private const val POLL_IDLE_MS = 300L

        /** 消音中のポーリング間隔 (引き上げへの反応を速くするため短い) */
        private const val POLL_MUTED_MS = 50L

        /** 使用状況イベントを取り直す範囲 */
        private const val EVENT_WINDOW_MS = 20_000L

        /** 使用統計で最終使用時刻を見る範囲 */
        private const val STATS_WINDOW_MS = 15 * 60_000L

        /** アクセシビリティ検出を新鮮とみなす期間 */
        private const val ACCESSIBILITY_FRESH_MS = 3_000L

        /** 監視を開始する。 */
        fun start(context: Context) {
            context.startForegroundService(Intent(context, MuteService::class.java))
        }

        /** 監視を止める。 */
        fun stop(context: Context) {
            context.stopService(Intent(context, MuteService::class.java))
        }
    }
}
