package jp.mabu.paypaymute

import android.Manifest
import android.app.Activity
import android.app.AppOpsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.CompoundButton
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * 設定と状態表示の画面。
 *
 * - 自動消音の ON/OFF スイッチ
 * - 検出の状態 (サービスの応答と、検出中の前面アプリ) の診断表示
 * - 使用状況へのアクセス / 電池の最適化 / アクセシビリティ検出の状態と設定導線
 * - PayPay のインストール状態と、AppOps (音量変更の無効化) の設定状態
 * - 完全消音のための ADB コマンドのコピー
 */
class MainActivity : Activity() {

    private lateinit var switchEnabled: Switch
    private lateinit var textServiceStatus: TextView
    private lateinit var textForegroundStatus: TextView
    private lateinit var textUsageStatus: TextView
    private lateinit var textBatteryStatus: TextView
    private lateinit var textAccessibilityStatus: TextView
    private lateinit var textPayPayStatus: TextView
    private lateinit var textAppOpsStatus: TextView

    private val liveHandler = Handler(Looper.getMainLooper())
    private val liveTick = object : Runnable {
        override fun run() {
            refreshLiveStatus()
            liveHandler.postDelayed(this, LIVE_INTERVAL_MS)
        }
    }

    private val switchListener = CompoundButton.OnCheckedChangeListener { _, checked ->
        Prefs.setEnabled(this, checked)
        if (checked) {
            if (!UsageAccess.isGranted(this)) {
                showToast("先に「使用状況へのアクセス」を許可してください")
            }
            MuteService.start(this)
        } else {
            MuteService.stop(this)
        }
        refreshStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        switchEnabled = findViewById(R.id.switchEnabled)
        textServiceStatus = findViewById(R.id.textServiceStatus)
        textForegroundStatus = findViewById(R.id.textForegroundStatus)
        textUsageStatus = findViewById(R.id.textUsageStatus)
        textBatteryStatus = findViewById(R.id.textBatteryStatus)
        textAccessibilityStatus = findViewById(R.id.textAccessibilityStatus)
        textPayPayStatus = findViewById(R.id.textPayPayStatus)
        textAppOpsStatus = findViewById(R.id.textAppOpsStatus)

        findViewById<Button>(R.id.buttonUsageSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        findViewById<Button>(R.id.buttonBatterySettings).setOnClickListener {
            openBatteryOptimizationSettings()
        }
        findViewById<Button>(R.id.buttonAccessibilitySettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button>(R.id.buttonCopyMuteCommand).setOnClickListener {
            copyText("PayPay消音 ADBコマンド", MuteCommands.APPOPS_IGNORE)
            showToast("ADBコマンドをコピーしました")
        }
        findViewById<Button>(R.id.buttonCopyRestoreCommand).setOnClickListener {
            copyText("PayPay消音 復元ADBコマンド", MuteCommands.APPOPS_ALLOW)
            showToast("復元コマンドをコピーしました")
        }

        requestNotificationPermissionIfNeeded()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        liveHandler.post(liveTick)
    }

    override fun onPause() {
        liveHandler.removeCallbacks(liveTick)
        super.onPause()
    }

    /** Android 13 以降は通知の表示に実行時許可が要るため、未許可なら求める。 */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    /** 画面全体の状態表示を更新する。 */
    private fun refreshStatus() {
        // プログラム側の切り替えでリスナーが再入しないよう、一度外してから戻す
        switchEnabled.setOnCheckedChangeListener(null)
        switchEnabled.isChecked = Prefs.isEnabled(this)
        switchEnabled.setOnCheckedChangeListener(switchListener)

        textServiceStatus.text = if (Prefs.isEnabled(this)) {
            "監視の状態：有効（PayPayを開くと自動で消音します）"
        } else {
            "監視の状態：無効"
        }
        textUsageStatus.text = if (UsageAccess.isGranted(this)) {
            "使用状況へのアクセス：許可済み"
        } else {
            "使用状況へのアクセス：未許可（自動消音にはこの許可が必要です）"
        }
        textPayPayStatus.text = payPayInstallStatusText()
        textAppOpsStatus.text = appOpsStatusText()
        refreshLiveStatus()
    }

    /** 1 秒ごとに更新する診断表示 (前面アプリ・電池・アクセシビリティ)。 */
    private fun refreshLiveStatus() {
        textForegroundStatus.text = foregroundStatusText()
        textBatteryStatus.text = if (isBatteryOptimizationIgnored()) {
            "電池の最適化：対象外（監視が止められません）"
        } else {
            "電池の最適化：対象（端末によっては監視が止められる場合があります）"
        }
        textAccessibilityStatus.text = if (isAccessibilityDetectionEnabled()) {
            "アクセシビリティ検出：有効（前面検出が速く確実になります）"
        } else {
            "アクセシビリティ検出：無効（任意。検出が不安定な場合に有効化してください）"
        }
    }

    private fun foregroundStatusText(): String {
        if (!Prefs.isEnabled(this)) return "検出の状態：監視が無効です"
        val lastPoll = StatusStore.serviceLastPoll(this)
        if (lastPoll == 0L) return "検出の状態：サービスの起動待ちです"
        val now = System.currentTimeMillis()
        if (now - lastPoll >= SERVICE_STALE_MS) {
            return "検出の状態：サービスが応答していません" +
                "（電池の最適化で止められている可能性があります。下の電池設定を確認してください）"
        }
        val displayName = when (val fg = StatusStore.serviceForeground(this)) {
            null -> "不明"
            MuteTarget.PACKAGE -> "PayPay"
            else -> fg
        }
        val mutedSuffix = if (StatusStore.serviceMuted(this)) "・消音中" else ""
        return "検出の状態：監視中。現在の前面アプリ：$displayName$mutedSuffix"
    }

    private fun isBatteryOptimizationIgnored(): Boolean {
        val powerManager = getSystemService(PowerManager::class.java) ?: return false
        return powerManager.isIgnoringBatteryOptimizations(packageName)
    }

    private fun openBatteryOptimizationSettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName"),
                ),
            )
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun isAccessibilityDetectionEnabled(): Boolean {
        val manager = getSystemService(AccessibilityManager::class.java) ?: return false
        val enabled = manager.getEnabledAccessibilityServiceList(
            android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK,
        )
        return enabled.any { info ->
            val serviceInfo = info.resolveInfo.serviceInfo
            serviceInfo.packageName == packageName &&
                serviceInfo.name == PayPayAccessibilityService::class.java.name
        }
    }

    private fun payPayInstallStatusText(): String {
        return try {
            val info = packageManager.getPackageInfo(MuteTarget.PACKAGE, 0)
            "PayPay：インストール済み（バージョン ${info.versionName}）"
        } catch (e: PackageManager.NameNotFoundException) {
            "PayPay：未インストール"
        }
    }

    /**
     * PayPay 側の AUDIO_MEDIA_VOLUME AppOps の状態表示。
     *
     * 他アプリの AppOps 参照には GET_APP_OPS_STATS (ADB で付与できる
     * 開発者向け許可) が必要なため、読めない場合はその旨を表示する。
     */
    private fun appOpsStatusText(): String {
        val mode = payPayVolumeOpMode()
            ?: return "音量変更の無効化：確認できません（未設定でも自動消音は動作します。" +
                "状態確認には ADB での許可付与が必要です）"
        return when (mode) {
            AppOpsManager.MODE_IGNORED ->
                "音量変更の無効化：設定済み（PayPayは音量を変更できません）"
            AppOpsManager.MODE_ALLOWED ->
                "音量変更の無効化：未設定（PayPayが音量を引き上げる可能性があります）"
            else ->
                "音量変更の無効化：状態コード $mode"
        }
    }

    private fun payPayVolumeOpMode(): Int? {
        return try {
            val appOps = getSystemService(AppOpsManager::class.java) ?: return null
            val uid = packageManager.getPackageUid(MuteTarget.PACKAGE, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(OPSTR_AUDIO_MEDIA_VOLUME, uid, MuteTarget.PACKAGE)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(OPSTR_AUDIO_MEDIA_VOLUME, uid, MuteTarget.PACKAGE)
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun copyText(label: String, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun showToast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private companion object {
        /** AppOpsManager に公開定数が無いため、操作名を直接指定する */
        const val OPSTR_AUDIO_MEDIA_VOLUME = "android:audio_media_volume"

        /** 診断表示の更新間隔 */
        const val LIVE_INTERVAL_MS = 1_000L

        /** サービスの最終ポーリングからこの時間を超えたら無応答とみなす */
        const val SERVICE_STALE_MS = 3_000L
    }
}
