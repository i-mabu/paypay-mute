package jp.mabu.paypaymute

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * 前面アプリの検出を補助するアクセシビリティサービス (任意設定)。
 *
 * ウィンドウの切り替わりイベントだけを見て、前面のパッケージ名を
 * [StatusStore] に記録する。画面の内容は読み取らない
 * (アクセシビリティ設定で canRetrieveWindowContent=false を宣言している)。
 * 使用状況イベントより速く確実に切り替わりを拾えるため、検出が不安定な
 * 端末向けの追加検出として用意している。
 */
class PayPayAccessibilityService : AccessibilityService() {

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        StatusStore.writeAccessibilityForeground(this, pkg)
    }

    override fun onInterrupt() {
        // 中断時に行う処理はない
    }
}
