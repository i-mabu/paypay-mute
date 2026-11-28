package jp.mabu.paypaymute

/**
 * 消音対象アプリの定義。
 */
object MuteTarget {
    /** PayPay のパッケージ名 */
    const val PACKAGE = "jp.ne.paypay.android.app"
}

/**
 * 完全消音のための ADB コマンド集。
 *
 * PayPay は決済音を鳴らす直前に端末のメディア音量を引き上げる。PC から
 * 1 回だけ AppOps の `AUDIO_MEDIA_VOLUME` を `ignore` にしておくと、
 * PayPay による音量変更そのものを Android が無視するようになり、
 * アプリ側の自動消音と合わせて引き上げ自体が起きなくなる。
 */
object MuteCommands {
    /** PayPay の音量変更を無効化するコマンド */
    const val APPOPS_IGNORE =
        "adb shell appops set jp.ne.paypay.android.app AUDIO_MEDIA_VOLUME ignore"

    /** 無効化を元に戻すコマンド */
    const val APPOPS_ALLOW =
        "adb shell appops set jp.ne.paypay.android.app AUDIO_MEDIA_VOLUME allow"
}

/**
 * 消音の状態遷移だけを担う純粋ロジック。
 *
 * Android API には一切触れないため、JVM 上で単体テストできる。
 * 呼び出し側 (MuteService) は、前面アプリの変化と音量の観測値を渡し、
 * 返ってきた [Action] のとおりに AudioManager を操作する。
 *
 * 状態遷移の規則:
 * - 対象アプリが前面に来たら、その時点の音量を覚えて消音を開始する。
 * - 対象アプリが前面にいる間、音量が 0 以外へ動いたら 0 へ戻すよう指示する
 *   (対象アプリ自身が音量を引き上げるため、張り付きで戻し続ける必要がある)。
 * - 対象アプリが前面から去ったら、覚えた音量への復元を指示する。
 * - 監視の停止時、消音中なら復元を指示する。
 */
class MuteLogic(private val targetPackage: String) {

    /** 呼び出し側が実行すべき音量操作。 */
    sealed interface Action {
        /** 何もしない */
        data object None : Action

        /**
         * 消音を開始する。[savedVolume] は復元用に保持する音量。
         * この指示の後に音量を 0 にすること。
         */
        data class Mute(val savedVolume: Int) : Action

        /** すでに消音中。引き上げられた音量を 0 へ戻すこと。 */
        data object EnforceZero : Action

        /** [volume] へ戻すこと。 */
        data class Restore(val volume: Int) : Action
    }

    /** 復元用に覚えた音量。null の間は消音していない。 */
    private var savedVolume: Int? = null

    /** 最後に報告された前面パッケージ。 */
    private var foregroundPackage: String? = null

    /** 消音中かどうか。 */
    val isMuted: Boolean
        get() = savedVolume != null

    /** 対象アプリが前面にいるかどうか。 */
    val isTargetForeground: Boolean
        get() = foregroundPackage == targetPackage

    /**
     * 前面アプリが変わったときに呼ぶ。
     *
     * @param packageName 新しい前面パッケージ (不明な場合は null)
     * @param currentVolume その時点のメディア音量
     */
    fun onForegroundChanged(packageName: String?, currentVolume: Int): Action {
        foregroundPackage = packageName
        if (packageName == targetPackage) {
            val saved = savedVolume
            if (saved != null) {
                // 既に消音中に対象アプリの前面イベントが続いても二重に消音しない
                return Action.None
            }
            savedVolume = currentVolume
            return Action.Mute(currentVolume)
        }
        val saved = savedVolume ?: return Action.None
        savedVolume = null
        return Action.Restore(saved)
    }

    /**
     * 音量の観測値が変わったときに呼ぶ (消音中の張り付き用)。
     *
     * @param volume 観測したメディア音量
     */
    fun onVolumeObserved(volume: Int): Action =
        if (savedVolume != null && volume != 0) Action.EnforceZero else Action.None

    /**
     * 監視を止めるときに呼ぶ。消音中なら復元が必要になる。
     */
    fun onStop(): Action {
        val saved = savedVolume
        savedVolume = null
        foregroundPackage = null
        return if (saved != null) Action.Restore(saved) else Action.None
    }
}
