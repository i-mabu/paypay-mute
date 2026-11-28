# PayPay消音 — 設計メモ（再実装）

この文書は、旧実装（v1.0.2）の全作り直しにあたってのパリティ対応表と
判断記録です。バージョンは 1.0.0 に振り直しました（versionCode も 1。
艦隊の作り直し標準に合わせたもので、aegis-android 等と同じ扱い）。

## パリティ対応表

旧実装の全ファイル（Kotlin 7 本、リソース、マニフェスト、テスト、
ビルドスクリプト）を棚卸しし、以下を再現した。

| 領域 | 内容 | 再現 |
|---|---|---|
| パッケージ / アプリ名 | `jp.mabu.paypaymute` / PayPay消音 | ✅ 同一 |
| 消音ロジック | `MuteLogic` の状態遷移（Mute / EnforceZero / Restore / None）、保存音量の扱い、二重消音の防止 | ✅ 同一（`MuteLogic.kt`） |
| 対象定義 | `MuteTarget.PACKAGE` = `jp.ne.paypay.android.app`、ADB コマンド 2 本（`MuteCommands`） | ✅ 同一 |
| 前面検出 | 3 方式の優先順: アクセシビリティ（3 秒以内に新鮮なもの）→ 使用状況イベント（直近 20 秒を取り直し、最後の ACTIVITY_RESUMED）→ 使用統計（INTERVAL_DAILY・直近 15 分の最終使用時刻） | ✅ 同一 |
| ポーリング間隔 | 待機時 300ms / 消音中 50ms | ✅ 同一 |
| 復元の配慮 | 復元時に現在の音量が 0 のままのときだけ戻す（ユーザーが途中で変えた音量を上書きしない） | ✅ 同一 |
| サービス | フォアグラウンドサービス（API 34+ は specialUse 種別）、START_STICKY、停止時は設定も OFF、終了時に音量を復元して状態を初期化 | ✅ 同一 |
| 通知 | チャンネル `mute_service`（「自動消音の状態」、IMPORTANCE_LOW）、通知 ID 1、状態別文言 3 種、「停止」アクション | ✅ 同一（文言含む） |
| 起動時再開 | BootReceiver が BOOT_COMPLETED + 設定 ON でサービス開始 | ✅ 同一 |
| アクセシビリティ検出 | TYPE_WINDOW_STATE_CHANGED のみ、画面内容を読まない（canRetrieveWindowContent=false） | ✅ 同一 |
| 設定画面 | スイッチ、診断表示（1 秒更新、サービス無応答の閾値 3 秒）、許可・電池・アクセシビリティの状態と設定導線、PayPay の導入状態、AppOps 状態（`android:audio_media_volume`）、ADB コマンドのコピー、POST_NOTIFICATIONS の実行時許可（API 33+） | ✅ 同一（文言・レイアウト ID 含む） |
| 保存データ | `settings` ファイルの `enabled`、`status` ファイルの 5 キー（名前・型・既定値） | ✅ 同一（上書きインストールで引き継がれる） |
| 権限 | 8 件（PACKAGE_USAGE_STATS、FOREGROUND_SERVICE、FOREGROUND_SERVICE_SPECIAL_USE、POST_NOTIFICATIONS、RECEIVE_BOOT_COMPLETED、MODIFY_AUDIO_SETTINGS、REQUEST_IGNORE_BATTERY_OPTIMIZATIONS、GET_APP_OPS_STATS） | ✅ 同一（badging で照合済み） |
| パッケージ可視性 | `<queries>` で PayPay を宣言 | ✅ 同一（xmltree で照合済み） |
| コンポーネント | MainActivity（ランチャー）、MuteService、PayPayAccessibilityService、BootReceiver、exported の別 | ✅ 同一 |
| テーマ / アイコン | Theme.Material.Light.NoActionBar、アダプティブアイコン（背景 #CC0033 + スピーカーとバツの前景）、通知アイコン | ✅ 同一 |
| SDK | minSdk 26 / targetSdk 34 / compileSdk 34 | ✅ 同一 |
| ビルド | Gradle を使わないオフライン・パイプライン（aapt2 → kotlinc → javac → D8（単体 R8 8.7.18）→ zipalign → apksigner）、build.sh / build.bat / build-apk.sh、リリース署名は RELEASE_* 環境変数のみ | ✅ 同一方式で新規作成 |

## 判断記録

### バージョンのリセット（1.0.2 → 1.0.0、versionCode 3 → 1）

- 艦隊の作り直し標準に合わせ、版番号を振り直した。パッケージ名と
  保存データの形式は変えていないため、設定はそのまま引き継がれる。
- ただし Android の仕様上、versionCode が下がる APK は上書き
  インストールできない。旧 v1.0.2 を入れた端末へ本作を入れる場合は、
  先に旧版をアンインストールするか、配布時に versionCode の扱いを
  決める必要がある（既知事項として記録する）。

### デバッグ鍵（debug.keystore）の引き継ぎ

- リポジトリ直下の debug.keystore は旧リポジトリからバイナリ資産として
  そのまま引き継いだ。デバッグ署名の証明書（SHA-256:
  f6959fc590ed1fe2820826079917f4ca01cbef69d1bbdaac4bd4933872c58d2b）が
  旧版と一致することを確認済みで、デバッグ版同士の上書き確認が
  従来どおり行える。リリース鍵は従来どおり環境変数でのみ渡す。

### テストの拡充

- 旧テスト（MuteLogic の 17 チェック）を全て含めたうえで、定数
  （対象パッケージ、ADB コマンド）、`isTargetForeground` の遷移、
  連続の引き上げ、停止後の再消音、別の対象パッケージでの利用などを
  追加し、34 チェックにした。実行方法は旧来どおり
  `tests/run-tests.sh`（kotlinc + JVM、Android SDK 不要）。

### コード構成

- 旧実装と同じファイル分割（MuteLogic / Prefs / StatusStore /
  MuteService / PayPayAccessibilityService / BootReceiver / MainActivity）
  を踏襲した。この規模では分割を変える利益がなく、対応関係が明確な
  ほうがパリティを保ちやすいため。内部の実装は全て新規に執筆した。

## 検証範囲と既知事項

- JVM 単体テスト 34 件が全て通ることを確認済み。
- この VM で `./build.sh`（デバッグ署名）まで実施し、APK が組み立つ
  ことを確認した。`aapt2 dump badging` で package
  `jp.mabu.paypaymute` / versionCode 1 / versionName 1.0.0 /
  minSdk 26 / targetSdk 34 を、xmltree で `<queries>` と全コンポーネントを、
  旧版 APK と並べて照合した（権限 8 件も一致）。
- **実機での動作確認は未実施**（この環境には実機がない）。前面検出の
  実挙動、消音・復元の聞こえ方、通知表示、電池最適化の影響などは
  実機で確認すること。署名付きリリースビルドは利用者側で行う。
- build.bat は Windows 実機での実行確認をしていない（スクリプトの
  構成は旧版の実績ある流れに沿って新規作成した）。
