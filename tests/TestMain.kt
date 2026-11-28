import jp.mabu.paypaymute.MuteCommands
import jp.mabu.paypaymute.MuteLogic
import jp.mabu.paypaymute.MuteTarget

/**
 * MuteLogic の JVM 単体テスト。
 *
 * 対象は Android API に触れない純粋ロジック (消音の状態遷移) と、
 * 対象パッケージ・ADB コマンドの定数のみ。実機が要る検出や音量操作は
 * ここでは扱わない。
 */
private var total = 0
private var failures = 0

private fun expect(name: String, actual: Any?, expected: Any?) {
    total++
    if (actual == expected) {
        println("  ok: $name")
    } else {
        failures++
        println("  NG: $name (expected=$expected, actual=$actual)")
    }
}

private const val TARGET = "jp.ne.paypay.android.app"
private const val OTHER = "com.example.other"
private const val ANOTHER = "com.example.another"

fun main() {
    println("== 定数 ==")
    expect("対象パッケージ", MuteTarget.PACKAGE, TARGET)
    expect(
        "無効化コマンド",
        MuteCommands.APPOPS_IGNORE,
        "adb shell appops set jp.ne.paypay.android.app AUDIO_MEDIA_VOLUME ignore",
    )
    expect(
        "復元コマンド",
        MuteCommands.APPOPS_ALLOW,
        "adb shell appops set jp.ne.paypay.android.app AUDIO_MEDIA_VOLUME allow",
    )

    println("== 基本の消音と復元 ==")
    run {
        val logic = MuteLogic(TARGET)
        expect("初期状態は消音していない", logic.isMuted, false)
        expect("初期状態は対象が前面でない", logic.isTargetForeground, false)
        expect("対象が前面に来たら消音", logic.onForegroundChanged(TARGET, 7), MuteLogic.Action.Mute(7))
        expect("消音中になる", logic.isMuted, true)
        expect("対象が前面になる", logic.isTargetForeground, true)
        expect("対象のままの前面イベントは無視", logic.onForegroundChanged(TARGET, 0), MuteLogic.Action.None)
        expect("引き上げられたら 0 へ戻す", logic.onVolumeObserved(5), MuteLogic.Action.EnforceZero)
        expect("連続の引き上げも戻す", logic.onVolumeObserved(3), MuteLogic.Action.EnforceZero)
        expect("0 のままなら何もしない", logic.onVolumeObserved(0), MuteLogic.Action.None)
        expect("対象を離れたら覚えた音量へ復元", logic.onForegroundChanged(OTHER, 0), MuteLogic.Action.Restore(7))
        expect("復元後は消音中でない", logic.isMuted, false)
        expect("復元後は対象が前面でない", logic.isTargetForeground, false)
    }

    println("== 対象外のアプリでは何もしない ==")
    run {
        val logic = MuteLogic(TARGET)
        expect("対象外の前面化は無視", logic.onForegroundChanged(OTHER, 9), MuteLogic.Action.None)
        expect("対象外同士の切り替わりも無視", logic.onForegroundChanged(ANOTHER, 9), MuteLogic.Action.None)
        expect("消音していなければ音量に触れない", logic.onVolumeObserved(9), MuteLogic.Action.None)
        expect("何も起きていない停止では復元なし", logic.onStop(), MuteLogic.Action.None)
    }

    println("== 前面イベントより前の音量観測 ==")
    run {
        val logic = MuteLogic(TARGET)
        expect("前面不明のままの音量観測は無視", logic.onVolumeObserved(8), MuteLogic.Action.None)
        expect("前面不明 (null) は対象外として無視", logic.onForegroundChanged(null, 8), MuteLogic.Action.None)
    }

    println("== 元々音量が 0 の端末 ==")
    run {
        val logic = MuteLogic(TARGET)
        expect("音量 0 でも消音を開始する", logic.onForegroundChanged(TARGET, 0), MuteLogic.Action.Mute(0))
        expect("復元先も 0", logic.onForegroundChanged(OTHER, 0), MuteLogic.Action.Restore(0))
    }

    println("== 最大音量からの消音 ==")
    run {
        val logic = MuteLogic(TARGET)
        expect("最大音量を覚える", logic.onForegroundChanged(TARGET, 15), MuteLogic.Action.Mute(15))
        expect("最大音量へ復元する", logic.onForegroundChanged(OTHER, 0), MuteLogic.Action.Restore(15))
    }

    println("== 消音中の停止 ==")
    run {
        val logic = MuteLogic(TARGET)
        logic.onForegroundChanged(TARGET, 4)
        expect("停止時に復元する", logic.onStop(), MuteLogic.Action.Restore(4))
        expect("停止後は消音中でない", logic.isMuted, false)
        expect("停止後は対象が前面でない", logic.isTargetForeground, false)
        expect("停止後に再び開いたら改めて消音", logic.onForegroundChanged(TARGET, 2), MuteLogic.Action.Mute(2))
    }

    println("== 前面が不明になった場合 ==")
    run {
        val logic = MuteLogic(TARGET)
        logic.onForegroundChanged(TARGET, 6)
        expect("消音中に前面不明になったら復元", logic.onForegroundChanged(null, 0), MuteLogic.Action.Restore(6))
    }

    println("== 復元後の再入 ==")
    run {
        val logic = MuteLogic(TARGET)
        logic.onForegroundChanged(TARGET, 7)
        logic.onForegroundChanged(OTHER, 0)
        expect("再入時はその時点の音量で消音", logic.onForegroundChanged(TARGET, 3), MuteLogic.Action.Mute(3))
        expect("復元は新しい保存値で行う", logic.onForegroundChanged(OTHER, 0), MuteLogic.Action.Restore(3))
    }

    println("== 別の対象パッケージで使う場合 ==")
    run {
        val logic = MuteLogic(OTHER)
        expect("自対象でなければ消音しない", logic.onForegroundChanged(TARGET, 5), MuteLogic.Action.None)
        expect("自対象で消音する", logic.onForegroundChanged(OTHER, 5), MuteLogic.Action.Mute(5))
    }

    if (failures > 0) {
        println("FAILED: $failures / $total 件")
        kotlin.system.exitProcess(1)
    }
    println("All $total tests passed")
}
