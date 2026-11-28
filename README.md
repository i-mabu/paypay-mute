# PayPay消音

| 項目 | 内容 |
|---|---|
| バージョン | v1.0.0 |
| 状態 | 作り直し版（旧 v1.0.2 の再実装）。実機確認は未実施 |
| 稼働先 | Android 8.0 (API 26) 以上の端末 |
| 実装 | Kotlin（依存ライブラリなし、kotlin-stdlib のみ） |
| パッケージ | jp.mabu.paypaymute |
| 通信 | なし（完全オフライン動作） |
| 変更履歴 | [CHANGELOG.md](CHANGELOG.md) / 設計判断は [DESIGN.md](DESIGN.md) |

## 概要

PayPay を表示している間だけ、端末のメディア音量を自動で 0 にする Android アプリ。
PayPay の決済音はメディア音量で鳴るため、これで決済時の「ペイペイ♪」が消える。
PayPay を離れると、元のメディア音量に自動で戻る。

PayPay 公式には決済音を完全に消す設定が無い（アプリ内の音量設定は最小にしても
小さく鳴る）ため、端末側で音量を制御する方式を採っている。

## 仕組み

2 段構えで消音する。

1. **自動消音（アプリ本体）**
   - 前面アプリを監視し、PayPay（`jp.ne.paypay.android.app`）が前面の間だけ
     メディア音量を 0 に保つ。検出は 3 方式の併用: アクセシビリティ
     （有効な場合）、使用状況イベント（直近 20 秒を取り直す）、使用統計の
     最終使用時刻（予備）。
   - PayPay は決済音の直前に端末のメディア音量を引き上げる仕様があるため、
     消音中は 50ms 間隔で音量を監視し、引き上げられたら即座に 0 へ戻す。
   - PayPay が前面でなくなったら、消音前に覚えた音量へ復元する
     （途中でユーザーが変えた音量は上書きしない）。
2. **音量変更の無効化（任意・PC から 1 回だけ）**
   - ADB で PayPay の AppOps `AUDIO_MEDIA_VOLUME` を `ignore` にすると、
     PayPay によるメディア音量の変更を Android が無視するようになる。
   - これにより引き上げ自体が起きなくなり、自動消音と合わせて完全な消音になる。
   - コマンドはアプリの設定画面からコピーできる。元に戻すコマンドも用意している。

## セットアップ

1. APK をインストールする。
2. アプリを開き、「使用状況へのアクセス設定を開く」から PayPay消音 を許可する。
3. 「自動消音」を ON にする（常駐通知が出て監視が始まる）。
4. （任意）完全消音にする場合は、PC から次のコマンドを 1 回実行する。

```
adb shell appops set jp.ne.paypay.android.app AUDIO_MEDIA_VOLUME ignore
```

元に戻す場合:

```
adb shell appops set jp.ne.paypay.android.app AUDIO_MEDIA_VOLUME allow
```

## 使い方

- 普段は ON のままにしておくだけでよい。PayPay を開くと自動で消音され、
  閉じると元の音量に戻る。端末を再起動しても自動で監視を再開する。
- 一時的に止めたいときは、アプリのスイッチか常駐通知の「停止」から止められる。
- 動作テストは、PayPay の「アカウント → 音量設定」画面で行える
  （音量を変更すると確認音が鳴る。消音が効いていれば聞こえない）。

## 設定と保存データ

| 保存先 | キー | 内容 | 既定値 |
|---|---|---|---|
| SharedPreferences `settings` | `enabled` | 自動消音の ON/OFF | false |
| SharedPreferences `status` | `service_last_poll` | サービスの最終ポーリング時刻（診断表示用） | 0 |
| SharedPreferences `status` | `service_foreground` | サービスが検出中の前面パッケージ | なし |
| SharedPreferences `status` | `service_muted` | サービスが消音中かどうか | false |
| SharedPreferences `status` | `acc_package` / `acc_time` | アクセシビリティが検出した前面アプリと時刻 | なし |

## 権限

| 権限 | 用途 |
|---|---|
| 使用状況へのアクセス（PACKAGE_USAGE_STATS） | 前面アプリの判定 |
| FOREGROUND_SERVICE / FOREGROUND_SERVICE_SPECIAL_USE | 監視サービスの常駐（specialUse） |
| POST_NOTIFICATIONS | 常駐通知の表示（Android 13 以降は実行時許可） |
| RECEIVE_BOOT_COMPLETED | 端末起動時の監視再開 |
| MODIFY_AUDIO_SETTINGS | メディア音量の変更 |
| REQUEST_IGNORE_BATTERY_OPTIMIZATIONS | 電池の最適化の対象外を依頼 |
| GET_APP_OPS_STATS | PayPay 側の AppOps 状態確認（通常は付与されず、ADB の pm grant でのみ有効） |

## トラブルシューティング

PayPay を検出しない場合は、設定画面の「検出の状態」を見る。

- 「現在の前面アプリ」が PayPay に切り替わらない: 使用状況へのアクセスが
  許可されているか確認する。それでも切り替わらない場合は「検出方法の追加」
  からアクセシビリティ検出を有効にする。
- 「サービスが応答していません」: 電池の最適化で監視が止められている。
  設定画面のボタンから電池の最適化の対象外にする。

## 制限と注意

- 対象は Android のみ（iOS には同等の仕組みが無い）。
- PayPay が前面の間は、PayPay 以外のメディア音（動画・音楽など）も 0 になる。
- メーカー独自の音量制御がある端末（Samsung / Xiaomi / OPPO など）では
  動作が異なる場合がある。
- 音を消すと支払い完了を店員が音で確認できない。支払い完了画面と
  取引履歴を必ず確認すること。
- PayPay のアンインストールや Android の大型アップデートで AppOps の
  設定が戻る場合がある。その場合はコマンドを再実行する。

## ビルド

Gradle を使わず、aapt2 + kotlinc + D8 でオフラインにビルドする。

```
./build.sh           # テスト → ビルド → デバッグ署名 → dist/paypay-mute.apk
./build.sh release   # リリース署名（RELEASE_KEYSTORE 等の環境変数が必要）
```

Windows では `build.bat` / `build.bat release`。
前提: JDK 17+ / Kotlin 2.0.21 / Android SDK（platform 34、build-tools 34.0.0）。

単体テストだけを実行する場合:

```
./tests/run-tests.sh
```

## 変更履歴

[CHANGELOG.md](CHANGELOG.md) を参照。
