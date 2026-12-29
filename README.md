# OpenShiftBoard

シフトボード系アプリの操作性・機能感を踏襲した、オープンソース（MIT License）の Android シフト管理アプリです。オフライン完結で、シフト管理・職場管理・給与概算・CSV 入出力を備えています。

> このリポジトリは MVP（v0.1.0）です。クラウド同期は未実装で、将来設計を [docs/shiftboard-sync.md](docs/shiftboard-sync.md) にまとめています。

## 主な機能

- **月間カレンダー**: 月移動・「今月」ボタン、日〜土の月間グリッド、職場カラー付きのシフトバッジ、今日のハイライト、月間合計（実働時間・概算）。
- **シフト CRUD**: 日付タップで追加／編集（同日に複数ある場合は選択ダイアログ）。職場・日付・開始／終了時刻（翌日跨ぎ対応）・休憩・メモを入力。保存前に実働時間と概算をリアルタイム表示。削除は確認ダイアログ付き。
- **職場管理**: 職場名、カラーパレット、時給（円/時）、深夜割増率（%）、交通費（円/シフト）、給与締め日（1〜31日／末日）。職場削除時は関連シフトも削除（確認あり）。
- **給与・統計**: 月別・職場別フィルタで、合計実働時間、深夜時間、基本給、深夜割増、交通費、概算合計、勤務日数、シフト件数、職場別内訳を表示。
- **CSV エクスポート／インポート**: Android SAF で任意の場所へ保存・読み込み。未登録の職場は自動作成し、不正行は行番号付きでスキップ報告。
- **設定画面**: 職場管理への導線、CSV 操作、同期設計ドキュメントのアプリ内ビューア、アプリ情報。

## 画面

| 画面 | 内容 |
| --- | --- |
| カレンダー | 月間グリッド・シフトバッジ・月間サマリ・追加 FAB |
| 給与 | 月別概算合計・内訳・職場別内訳 |
| 設定 | 職場管理・CSV・同期設計・アプリ情報 |
| 職場管理 | 職場一覧・追加／編集／削除 |
| 同期設計 | `docs/shiftboard-sync.md` の表示 |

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

## 技術スタック

- Kotlin 2.0.21 / AGP 8.7.2 / Gradle 8.12
- Jetpack Compose（BOM 2024.12.01）+ Material 3 + Navigation Compose
- Room 2.6.1 + KSP
- compileSdk / targetSdk 35、minSdk 26（`java.time` をネイティブ利用）
- 単体テスト: JUnit 4

## ビルドとテスト

前提: JDK 17 以上（Android Studio 同梱の JBR 21 を推奨）、Android SDK Platform 35。

```bash
# 単体テスト
./gradlew testDebugUnitTest

# デバッグ APK ビルド
./gradlew assembleDebug
```

Windows では `gradlew.bat` を使用してください。`ANDROID_HOME`（または `ANDROID_SDK_ROOT`）を Android SDK に設定するか、`local.properties` に `sdk.dir` を記載します（`local.properties` は Git 管理外です）。

テスト対象:

- `SalaryCalculatorTest`: 通常シフト、深夜シフト、翌日跨ぎ、休憩の扱い、端数丸め、交通費、月次集計、職場別内訳
- `ShiftTimeTest`: 時刻計算・表示フォーマット・パース
- `ShiftCsvTest`: エンコード／デコード、クォート・カンマ・改行・BOM・CRLF、ヘッダー有無、不正行の行番号報告、ラウンドトリップ

## ディレクトリ構成

```text
app/src/main/java/com/terryblossom/openshiftboard/
  MainActivity.kt / ShiftBoardApp.kt
  data/     Room エンティティ・DAO・DB・リポジトリ・CSV コーデック
  domain/   給与計算（SalaryCalculator）・時刻計算（ShiftTime）
  ui/       カレンダー・シフト編集・職場管理・給与・設定・同期設計・テーマ・共通部品
app/src/test/java/...   単体テスト
docs/shiftboard-sync.md 将来の同期設計
```

## セキュリティ・プライバシー

- インターネット権限を要求せず、データは端末内の Room DB にのみ保存します。
- 認証情報・API キー・実データはリポジトリに含めません。
- `local.properties` や署名ファイル等は `.gitignore` で除外しています。

## 同期設計

クラウド同期・バックアップの将来設計は [docs/shiftboard-sync.md](docs/shiftboard-sync.md) を参照してください。設定画面の「同期設計」からもアプリ内で閲覧できます。

## ライセンス

[MIT License](LICENSE)
