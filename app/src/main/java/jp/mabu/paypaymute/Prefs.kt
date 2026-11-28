package jp.mabu.paypaymute

import android.content.Context

/**
 * アプリ設定の保存。保存するのは自動消音の ON/OFF のみ。
 *
 * ファイル名とキーは旧バージョンと同一に保つこと。上書きインストールで
 * 設定が引き継がれなくなるため、変更してはならない。
 */
object Prefs {
    private const val FILE_NAME = "settings"
    private const val KEY_ENABLED = "enabled"

    private fun store(context: Context) =
        context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /** 自動消音が有効かどうか (既定は無効)。 */
    fun isEnabled(context: Context): Boolean =
        store(context).getBoolean(KEY_ENABLED, false)

    /** 自動消音の ON/OFF を保存する。 */
    fun setEnabled(context: Context, enabled: Boolean) {
        store(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }
}
