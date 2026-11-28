package jp.mabu.paypaymute

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 端末の起動完了を受けて、自動消音が有効な場合に監視サービスを再開する。
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (Prefs.isEnabled(context)) {
            MuteService.start(context)
        }
    }
}
