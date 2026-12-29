# OpenShiftBoard

シフトボード系アプリの操作性・機能感を踏襲した、オープンソース（MIT License）のシフト管理アプリです。オフライン完結で、シフト管理・職場管理・給与概算・CSV 入出力を備えています。

- **Android 版**: Jetpack Compose + Room のモバイルアプリ
- **デスクトップ版（Windows / macOS / Linux）**: Compose Multiplatform Desktop の PC アプリ

給与計算・時刻計算・CSV コーデック・データモデルは Kotlin/JVM の共通モジュール `:shared` に集約し、Android 版とデスクトップ版の双方から再利用しています。

> このリポジトリは MVP（v0.1.0）です。クラウド同期は未実装で、将来設計を [docs/shiftboard-sync.md](docs/shiftboard-sync.md) にまとめています。

## 主な機能

- **月間カレンダー**: 月移動・「今月」ボタン、日〜土の月間グリッド、職場カラー付きのシフトバッジ、今日のハイライト、月間合計（実働時間・概算）。
- **シフト CRUD**: 日付タップで追加／編集（同日に複数ある場合は選択ダイアログ）。職場・日付・開始／終了時刻（翌日跨ぎ対応）・休憩・メモを入力。保存前に実働時間と概算をリアルタイム表示。削除は確認ダイアログ付き。
- **職場管理**: 職場名、カラーパレット、時給（円/時）、深夜割増率（%）、交通費（円/シフト）、給与締め日（1〜31日／末日）。職場削除時は関連シフトも削除（確認あり）。
- **給与・統計**: 月別・職場別フィルタで、合計実働時間、深夜時間、基本給、深夜割増、交通費、概算合計、勤務日数、シフト件数、職場別内訳を表示。
- **CSV エクスポート／インポート**: Android は SAF、デスクトップはファイルダイアログで任意の場所へ保存・読み込み。未登録の職場は自動作成し、不正行は行番号付きでスキップ報告。
- **ローカル保存**: Android は Room DB、デスクトップは JSON ファイル（`%APPDATA%\OpenShiftBoard\data.json`）。デスクトップ版は変更のたびに一時ファイル経由でアトミックに書き出します。
- **設定画面**: 職場管理への導線、CSV 操作、同期設計ドキュメントのアプリ内ビューア、アプリ情報。

## 画面（デスクトップ版）

![デスクトップ版カレンダー画面](docs/desktop-calendar.png)

左のナビゲーションレールで「カレンダー / 給与 / 職場 / 設定」を切り替えます。

| 画面 | 内容 |
| --- | --- |
| カレンダー | 月間グリッド・シフトバッジ・月間サマリ・シフト追加／編集ダイアログ |
| 給与 | 月別概算合計・内訳・職場別内訳・職場フィルタ |
| 職場 | 職場一覧・追加／編集／削除 |
| 設定 | CSV エクスポート／インポート、データ保存先、同期設計、アプリ情報 |

## 給与計算ルール（概算）

- 実働分 = シフト時間 − 休憩分（休憩は実働 > 0 となるようバリデーション）
- 深夜帯 = 22:00〜翌 05:00
- 深夜分 = min(深夜帯との重複分, 実働分)。休憩はまず非深夜側から差し引く扱い。
- 基本給 = round(実働時間(h) × 時給)（1 円未満四捨五入）
- 深夜割増 = round(深夜時間(h) × 時給 × 深夜割増率(%) ÷ 100)
- 交通費 = 1 シフトごとに加算
- 概算合計 = 基本給 + 深夜割増 + 交通費
- 給与画面は暦月（1日〜月末）で集計。締め日は職場情報として保存・表示します。

実際の支給額は勤務先の規定により異なります。本アプリの数値は概算です。

## CSV 仕様

ヘッダー:

```csv
date,workplace,start,end,break_minutes,notes
```

例:

```csv
2026-12-29,カフェ,09:00,17:00,60,通常シフト
2026-12-29,カフェ,22:00,05:00,0,夜勤
```

- `date`: `yyyy-MM-dd`
- `workplace`: 職場名（大文字小文字を区別せず既存職場と照合。未登録なら既定値で自動作成）
- `start` / `end`: `HH:mm`（`end < start` は翌日跨ぎ。`end == start` は不正）
- `break_minutes`: 0 以上の整数（シフト時間より短いこと）
- `notes`: 自由記述。カンマ・引用符・改行は RFC 4180 に従ってクォートされます
- エクスポートは UTF-8（BOM 付き）・CRLF。インポートは BOM 有無・CRLF/LF・ヘッダー有無に対応
- 不正行はスキップし、行番号付きのエラーを結果ダイアログに表示します

CSV 仕様は Android 版・デスクトップ版で共通です（`:shared` の `ShiftCsv`）。

## 技術スタック

- Kotlin 2.0.21 / AGP 8.7.2 / Gradle 8.12 / JDK 17
- **Android**: Jetpack Compose（BOM 2024.12.01）+ Material 3 + Navigation Compose / Room 2.6.1 + KSP / compileSdk・targetSdk 35、minSdk 26
- **Desktop**: Compose Multiplatform Desktop 1.7.3（Material 3・Material Icons Extended）/ kotlinx.serialization JSON 1.7.3 / kotlinx.coroutines-swing 1.9.0
- **Shared**: Kotlin/JVM ライブラリ（`:shared`）— `SalaryCalculator`・`ShiftTime`・`ShiftCsv`・`Palette`・共通モデル・フォーマッタ
- テスト: JUnit 4、デスクトップ UI テストは Compose UI Test（`runDesktopComposeUiTest`）

## ディレクトリ構成

```text
shared/src/main/kotlin/com/terryblossom/openshiftboard/
  model/     ShiftLike・WorkplaceLike インターフェース、ShiftRecord・WorkplaceRecord
  domain/    給与計算（SalaryCalculator）・時刻計算（ShiftTime）
  data/      CSV コーデック（ShiftCsv）・カラーパレット・ImportResult
  ui/        表示フォーマッタ（Formatters）
shared/src/test/kotlin/...   共通ロジックの単体テスト

app/src/main/java/com/terryblossom/openshiftboard/
  MainActivity.kt / ShiftBoardApp.kt
  data/      Room エンティティ・DAO・DB・リポジトリ
  ui/        カレンダー・シフト編集・職場管理・給与・設定・同期設計・テーマ・共通部品

desktop/src/main/kotlin/com/terryblossom/openshiftboard/desktop/
  Main.kt    Compose Desktop エントリポイント
  data/      JSON ローカル保存リポジトリ（DesktopRepository）・保存先解決
  ui/        カレンダー・シフト編集・職場管理・給与・設定・同期設計・テーマ・共通部品
desktop/src/test/kotlin/...  リポジトリテスト・Compose UI テスト

docs/shiftboard-sync.md      将来の同期設計（Android・デスクトップ共通の同期方針）
```

## ビルドとテスト

前提:

- JDK 17（デスクトップの `createDistributable` は `jpackage` を使うため JDK 17 を推奨）
- Android SDK Platform 35（Android 版をビルドする場合）
- `ANDROID_HOME` / `ANDROID_SDK_ROOT` を設定するか、`local.properties` に `sdk.dir` を記載（`local.properties` は Git 管理外）

```bash
# 共通ロジックの単体テスト
./gradlew :shared:test

# デスクトップ版のリポジトリテスト + Compose UI テスト
./gradlew :desktop:test

# Android 版の単体テスト（現状は共通モジュール側に移設済みのため NO-SOURCE）
./gradlew :app:testDebugUnitTest

# Android デバッグ APK ビルド
./gradlew :app:assembleDebug

# デスクトップ版を開発実行
./gradlew :desktop:run

# Windows 向け配布用アプリイメージ（jpackage、exe 同梱）
./gradlew :desktop:createDistributable
# → desktop/build/compose/binaries/main/app/OpenShiftBoard/OpenShiftBoard.exe

# Windows インストーラ（MSI。WiX Toolset を自動取得）
./gradlew :desktop:packageMsi
```

Windows では `gradlew.bat` を使用してください。

### デスクトップ版のデータ保存先

- 既定: `%APPDATA%\OpenShiftBoard\data.json`（Windows）、それ以外は `~/.openshiftboard/data.json`
- 環境変数 `OPENSHIFTBOARD_DATA_DIR`、または JVM プロパティ `-Dopenshiftboard.dataDir=...` で保存ディレクトリを変更できます。
- 保存ファイルが壊れている場合は `.corrupt-<timestamp>.bak` に退避してから空のデータで起動し、設定画面に警告を表示します。

### テスト対象

- `shared`: `SalaryCalculatorTest`（13件）— 通常・深夜・翌日跨ぎ・休憩・端数丸め・交通費・月次集計・職場別内訳
- `shared`: `ShiftTimeTest`（4件）— 時刻計算・表示フォーマット・パース
- `shared`: `ShiftCsvTest`（11件）— エンコード／デコード、クォート・カンマ・改行・BOM・CRLF、ヘッダー有無、不正行の行番号報告、ラウンドトリップ
- `desktop`: `DesktopRepositoryTest`（6件）— JSON 永続化・再読込・更新／削除・職場削除のカスケード・CSV インポート（職場自動作成・大文字小文字照合）／エクスポートのラウンドトリップ・破損ファイルの退避
- `desktop`: `DesktopAppUiTest`（3件）— 職場登録→シフト登録→カレンダー集計→給与・職場・設定画面の表示、シフト編集・削除・職場削除、不正入力時のバリデーション

## セキュリティ・プライバシー

- Android 版はインターネット権限を要求せず、データは端末内の Room DB にのみ保存します。
- デスクトップ版もネットワーク通信を行わず、データはローカルの JSON ファイルにのみ保存します。
- 認証情報・API キー・実データはリポジトリに含めません。
- `local.properties` や署名ファイル等は `.gitignore` で除外しています。

## 同期設計

クラウド同期・バックアップの将来設計は [docs/shiftboard-sync.md](docs/shiftboard-sync.md) を参照してください。Android 版・デスクトップ版の設定画面「同期設計」からもアプリ内で閲覧できます。

## ライセンス

[MIT License](LICENSE)
