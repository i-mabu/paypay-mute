package jp.mabu.paypaymute

import android.app.AppOpsManager
import android.content.Context
import android.os.Build
import android.os.Process

/**
 * 監視サービスと設定画面の間で状態を受け渡すための保存領域。
 *
 * サービスはポーリングのたびに「最終ポーリング時刻・検出中の前面アプリ・
 * 消音中かどうか」を書き込み、設定画面はそれを読んで診断表示に使う。
 * アクセシビリティサービスも、検出した前面アプリをここへ書き込む。
 *
 * ファイル名とキーは旧バージョンと同一に保つこと。
 */
object StatusStore {
    private const val FILE_NAME = "status"
    private const val KEY_SERVICE_LAST_POLL = "service_last_poll"
    private const val KEY_SERVICE_FOREGROUND = "service_foreground"
    private const val KEY_SERVICE_MUTED = "service_muted"
    private const val KEY_ACC_PACKAGE = "acc_package"
    private const val KEY_ACC_TIME = "acc_time"

    private fun store(context: Context) =
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /** サービスのポーリング状態を書き込む。 */
    fun writeServiceState(
        context: Context,
        lastPoll: Long,
        foreground: String?,
        muted: Boolean,
    ) {
        store(context).edit()
            .putLong(KEY_SERVICE_LAST_POLL, lastPoll)
            .putString(KEY_SERVICE_FOREGROUND, foreground)
            .putBoolean(KEY_SERVICE_MUTED, muted)
            .apply()
    }

    /** サービスが最後にポーリングした時刻 (未起動なら 0)。 */
    fun serviceLastPoll(context: Context): Long =
        store(context).getLong(KEY_SERVICE_LAST_POLL, 0L)

    /** サービスが検出中の前面パッケージ (未検出なら null)。 */
    fun serviceForeground(context: Context): String? =
        store(context).getString(KEY_SERVICE_FOREGROUND, null)

    /** サービスが消音中かどうか。 */
    fun serviceMuted(context: Context): Boolean =
        store(context).getBoolean(KEY_SERVICE_MUTED, false)

    /** アクセシビリティが検出した前面アプリを、検出時刻とともに書き込む。 */
    fun writeAccessibilityForeground(context: Context, packageName: String) {
        store(context).edit()
            .putString(KEY_ACC_PACKAGE, packageName)
            .putLong(KEY_ACC_TIME, System.currentTimeMillis())
            .apply()
    }

    /**
     * アクセシビリティが最後に検出した前面アプリと検出時刻のペア。
     * 未検出なら null。
     */
    fun accessibilityForeground(context: Context): Pair<String, Long>? {
        val pkg = store(context).getString(KEY_ACC_PACKAGE, null) ?: return null
        return pkg to store(context).getLong(KEY_ACC_TIME, 0L)
    }
}

/**
 * 「使用状況へのアクセス」が許可されているかの判定。
 */
object UsageAccess {
    fun isGranted(context: Context): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName,
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    AppOpsManager.OPSTR_GET_USAGE_STATS,
                    Process.myUid(),
                    context.packageName,
                )
            }
        } catch (e: Exception) {
            AppOpsManager.MODE_IGNORED
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }
}
