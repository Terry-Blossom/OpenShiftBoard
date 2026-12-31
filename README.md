# OpenShiftBoard

シフトボード系アプリの操作性・機能感を踏襲した、オープンソース（MIT License）のデスクトップ向けシフト管理アプリです。オフライン完結で、シフト管理・職場管理・給与概算・CSV 入出力を備えています。

- **デスクトップ版（Windows / macOS / Linux）**: Compose Multiplatform Desktop の PC アプリ
- **MCP サーバー（stdio）**: `OpenShiftBoard.exe --mcp` で起動し、AI クライアントから職場・シフト・給与・CSV を操作

給与計算・時刻計算・CSV コーデック・データモデルは Kotlin/JVM 共通モジュール `:shared` に集約しています。

> このリポジトリは MVP（v0.2.0）です。クラウド同期は未実装で、将来設計を [docs/shiftboard-sync.md](docs/shiftboard-sync.md) にまとめています。

## 主な機能

- **月間カレンダー**: 月移動・「今月」ボタン、日〜土の月間グリッド、職場カラー付きのシフトバッジ、今日のハイライト、月間合計（実働時間・概算）。
- **シフト CRUD**: 日付クリックで追加／編集（同日に複数ある場合は選択ダイアログ）。職場・日付・開始／終了時刻（翌日跨ぎ対応）・休憩・メモを入力。保存前に実働時間と概算をリアルタイム表示。削除は確認ダイアログ付き。
- **職場管理**: 職場名、カラーパレット、時給（円/時）、深夜割増率（%）、交通費（円/シフト）、給与締め日（1〜31日／末日）。職場削除時は関連シフトも削除（確認あり）。
- **給与・統計**: 月別・職場別フィルタで、合計実働時間、深夜時間、基本給、深夜割増、交通費、概算合計、勤務日数、シフト件数、職場別内訳を表示。
- **CSV エクスポート／インポート**: ファイルダイアログで任意の場所へ保存・読み込み。シフトボード Morphe パッチが出力する 14 列シフト CSV と勤務先 CSV（`shiftboard_workplaces_*.csv`）をヘッダーから自動判別して取り込める。シフトは未登録の職場を自動作成、勤務先は同名の既存職場を更新し、不正行は行番号付きでスキップ報告。
- **ローカル保存**: JSON ファイル（`%APPDATA%\OpenShiftBoard\data.json`）。変更のたびに一時ファイル経由でアトミックに書き出します。
- **設定画面**: 職場管理への導線、CSV 操作、データ保存先、MCP 接続情報、同期設計ドキュメントのビューア、アプリ情報。
- **MCP サーバー**: stdio の JSON-RPC 2.0 で AI クライアントに 11 個のツール（職場・シフト・給与・CSV）を提供。

## 画面（デスクトップ版）

![デスクトップ版カレンダー画面](docs/desktop-calendar.png)

左のナビゲーションレールで「カレンダー / 給与 / 職場 / 設定」を切り替えます。

| 画面 | 内容 |
| --- | --- |
| カレンダー | 月間グリッド・シフトバッジ・月間サマリ・シフト追加／編集ダイアログ |
| 給与 | 月別概算合計・内訳・職場別内訳・職場フィルタ |
| 職場 | 職場一覧・追加／編集／削除 |
| 設定 | CSV エクスポート／インポート、データ保存先、MCP 接続情報、同期設計、アプリ情報 |

## MCP サーバー（AI 連携）

デスクトップ版には、AI クライアント（MCP 対応のチャット・エージェント等）から OpenShiftBoard のデータを操作するための **stdio MCP サーバー** が組み込まれています。GUI を起動せずに `--mcp` オプションで起動し、GUI と同じ `data.json` を読み書きします。

```text
OpenShiftBoard.exe --mcp
```

- 通信: stdio（1 行 1 メッセージの JSON-RPC 2.0）。MCP プロトコル `2024-11-05` / `2025-03-26` / `2025-06-18` に対応（`initialize` / `notifications/initialized` / `ping` / `tools/list` / `tools/call`）。
- stdout は JSON-RPC の応答専用です。警告などのログは stderr に出力します。
- 保存先は GUI と同じです。`--data-dir <dir>`、環境変数 `OPENSHIFTBOARD_DATA_DIR`、JVM プロパティ `-Dopenshiftboard.dataDir=<dir>` で変更できます。
- 変更は既存の `DesktopRepository` を通じて即時・アトミックに `data.json` へ書き込まれ、GUI と同じ入力検証（日付・時刻・休憩・職場の必須／範囲チェック）を行います。

### 接続設定例（MCP クライアントの `mcpServers` 設定）

配布版の `OpenShiftBoard.exe` の絶対パスを指定します。

```json
{
  "mcpServers": {
    "openshiftboard": {
      "command": "C:\\path\\to\\OpenShiftBoard\\OpenShiftBoard.exe",
      "args": ["--mcp"]
    }
  }
}
```

データフォルダを明示する場合:

```json
{
  "mcpServers": {
    "openshiftboard": {
      "command": "C:\\path\\to\\OpenShiftBoard\\OpenShiftBoard.exe",
      "args": ["--mcp", "--data-dir", "C:\\Users\\<user>\\AppData\\Roaming\\OpenShiftBoard"]
    }
  }
}
```

環境変数 `OPENSHIFTBOARD_DATA_DIR` で指定しても同じです。開発時は `./gradlew :desktop:run --args="--mcp"` でも起動できます（実運用の MCP クライアントからは Gradle ではなく exe を直接起動してください。Gradle のログが stdout を汚すためです）。

### OpenMausBot での登録例

OpenMausBot の場合は **Plugins → MCP servers → Add server** に次の `mcpServers` JSON を貼り付けて追加します（`command` は実際の `OpenShiftBoard.exe` の絶対パスに置き換えてください）。

```json
{
  "mcpServers": {
    "openshiftboard": {
      "command": "C:\\Users\\<user>\\Apps\\OpenShiftBoard\\OpenShiftBoard.exe",
      "args": ["--mcp"]
    }
  }
}
```

接続テストで 11 ツールが認識されれば成功です。`list_shifts` などを使わせたいボット（例: 秘書）にアクセスを許可すると、次のタスクから利用できます。

### ツール一覧

| ツール | 説明 | 主な引数 |
| --- | --- | --- |
| `list_workplaces` | 職場一覧を取得 | なし |
| `create_workplace` | 職場を作成 | `name`（必須）, `color`（`#RRGGBB` / `#AARRGGBB`）, `baseHourlyRate`, `nightPremiumPercent`, `transportAllowance`, `payPeriodCloseDay` |
| `update_workplace` | 職場を部分更新 | `id`（必須）＋更新する項目 |
| `delete_workplace` | 職場と関連シフトを削除 | `id`（必須） |
| `list_shifts` | シフト一覧を取得（実働・深夜・概算付き） | `yearMonth`（`yyyy-MM`）, `workplaceId` |
| `create_shift` | シフトを作成 | `workplaceId`, `date`（`yyyy-MM-dd`）, `start` / `end`（`HH:mm`）, `breakMinutes`, `notes` |
| `update_shift` | シフトを部分更新 | `id`（必須）＋更新する項目 |
| `delete_shift` | シフトを削除 | `id`（必須） |
| `get_salary_summary` | 給与を概算集計（職場別内訳含む） | `yearMonth`, `workplaceId` |
| `export_csv` | 全シフトを CSV 出力（任意でファイル保存） | `path`（省略時は CSV 文字列を返す） |
| `import_csv` | CSV を取り込み（6列／シフトボード14列シフト・勤務先CSVを自動判別） | `csv` または `path`（どちらか一方） |

- 既定値: 職場の `baseHourlyRate` は 1200、`nightPremiumPercent` は 25、`transportAllowance` は 0、`payPeriodCloseDay` は 31、`color` はパレットから自動選択。シフトの `breakMinutes` は 0、`notes` は空文字。
- `list_shifts` / `get_salary_summary` のフィルタ（`yearMonth`, `workplaceId`）を省略すると「絞り込まない」意味です。両方省略すると全期間・全職場を対象にします。
- ツールの実行時エラー（入力検証・対象不在など）は MCP の `isError: true` と日本語メッセージで返します。未知のツール名や不正な JSON-RPC は JSON-RPC エラー（`-32602` など）で返します。

## カレンダー反映（A方式：重複スキップ）

切り替え日以降は、シフトボード本体（Morphe パッチ）のカレンダー自動連携をオフにし、OpenShiftBoard のシフトを秘書ボット経由でカレンダーへ反映します。本体の自動連携と併用すると同じシフトが二重に登録されるため、切り替え日以降は本体側をオフにしておきます。

1. 秘書ボットが OpenShiftBoard の MCP ツール `list_shifts` で対象月のシフトを取得する（例: `yearMonth` に `2027-01` を指定。返る各シフトに `date` / `start` / `end` / `workplaceName` が含まれる）。
2. カレンダーの既存予定と照合する。
3. **同じ日・同じ時間帯・同じ職場名**の予定が既にあれば **スキップ**する。
4. なければカレンダーに予定を追加する。

- 一致判定は「日付（`date`）・時間帯（`start`〜`end`）・職場名（`workplaceName`）」の 3 点で行います。
- 何度実行しても、既存の予定と一致するシフトは追加されません。
- 登録済みの予定に対するシフトの変更・削除は自動では追従しません（必要に応じて手動で直します）。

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

CSV 仕様は GUI・MCP ツール（`export_csv` / `import_csv`）で共通です（`:shared` の `ShiftCsv` / `CsvImport`）。エクスポートは従来の 6 列のみ、インポートは次の 3 形式をヘッダーから自動判別します。詳細な仕様は [docs/shiftboard-sync.md](docs/shiftboard-sync.md) の「11. CSV インポート仕様」を参照してください。

### シフトボード 14 列シフト CSV（インポート）

```csv
日付,開始,終了,休憩(分),深夜休憩(分),職場,グループ,シフト名,ステータス,日給,深夜手当,交通費,手当,メモ
```

- `シフト名` / `ステータス` / `メモ` は ` / ` で連結して notes に格納
- 休憩の空欄は 0 分。職場が未登録なら既定値で自動作成
- `グループ`・`深夜休憩(分)`・給与系の列は取り込まない

### シフトボード勤務先 CSV（インポート）

```csv
shop_id,shop_name,base_hourly_rate,night_premium_percent,transport_allowance,pay_period_close_day,color_argb,group_name
```

- `shop_name`（別名 `workplace`, `name`）、`base_hourly_rate`（別名 `hourly_rate`）、`night_premium_percent`（別名 `night_rate_percent`）、`transport_allowance`、`pay_period_close_day`（別名 `close_day`、1〜31 にクランプ）、`color_argb`（別名 `color`、ARGB 整数または `#RRGGBB` / `#AARRGGBB`）
- 大文字小文字無視・余剰列は無視。同名の既存職場は更新、未登録は作成
- 空欄の列は更新時は既存値、新規作成時は既定値（時給 0 円・深夜割増 25%・交通費 0 円・締め日 31 日・パレット色）を維持

## 技術スタック

- Kotlin 2.0.21 / Gradle 8.12 / JDK 17
- Compose Multiplatform Desktop 1.7.3（Material 3・Material Icons Extended）
- kotlinx.serialization JSON 1.7.3 / kotlinx.coroutines-swing 1.9.0
- MCP サーバー: 外部ライブラリなしの自前実装（stdio・JSON-RPC 2.0、`kotlinx.serialization.json` で処理）
- 共通モジュール `:shared`: Kotlin/JVM ライブラリ（`SalaryCalculator`・`ShiftTime`・`ShiftCsv`・`Palette`・共通モデル・フォーマッタ）
- テスト: JUnit 4、デスクトップ UI テストは Compose UI Test（`runDesktopComposeUiTest`）

## ディレクトリ構成

```text
shared/src/main/kotlin/com/terryblossom/openshiftboard/
  model/     ShiftLike・WorkplaceLike インターフェース、ShiftRecord・WorkplaceRecord
  domain/    給与計算（SalaryCalculator）・時刻計算（ShiftTime）
  data/      CSV コーデック（ShiftCsv / CsvImport）・カラーパレット・ImportResult
  ui/        表示フォーマッタ（Formatters）
shared/src/test/kotlin/...   共通ロジックの単体テスト

desktop/src/main/kotlin/com/terryblossom/openshiftboard/desktop/
  Main.kt   エントリポイント（GUI / --mcp で分岐）
  BuildInfo.kt
  data/      JSON ローカル保存リポジトリ（DesktopRepository）・保存先解決
  mcp/       MCP サーバー（McpServer・McpToolSchemas・McpToolHandler・McpCli）
  ui/        カレンダー・シフト編集・職場管理・給与・設定・同期設計・テーマ・共通部品
desktop/src/test/kotlin/...  リポジトリテスト・MCP テスト・Compose UI テスト

docs/shiftboard-sync.md      将来の同期設計
docs/desktop-calendar.png    カレンダー画面のスクリーンショット
```

## Windows 配布版の入手と起動（GitHub Release）

1. [Releases（v0.2.0）](https://github.com/Terry-Blossom/OpenShiftBoard/releases/tag/v0.2.0) から `OpenShiftBoard-0.2.0-windows-x64.zip` をダウンロードします。
2. 任意のフォルダ（例: `C:\Users\<user>\Apps\`）に展開すると `OpenShiftBoard\OpenShiftBoard.exe` ができます。
3. `OpenShiftBoard.exe` をダブルクリックすると GUI が起動します。MCP クライアントからは `OpenShiftBoard.exe --mcp` として起動します（登録方法は下記「MCP サーバー（AI 連携）」を参照）。

- zip には exe と同梱ランタイムが入っており、単体で動作します（JDK のインストールは不要）。
- Windows インストーラー版として `OpenShiftBoard-0.2.0.msi` も同じ Release に添付しています。
- データは既定で `%APPDATA%\OpenShiftBoard\data.json` に保存されます。

## ビルドとテスト

前提: JDK 17（デスクトップの `createDistributable` / `packageMsi` は `jpackage` を使うため）。

```bash
# 共通ロジックの単体テスト
./gradlew :shared:test

# デスクトップ版のテスト（リポジトリ・MCP・Compose UI）
./gradlew :desktop:test

# すべてのテスト
./gradlew :shared:test :desktop:test

# デスクトップ版を開発実行（GUI）
./gradlew :desktop:run

# MCP サーバーとして開発実行
./gradlew :desktop:run --args="--mcp"

# Windows 向け配布用アプリイメージ（jpackage、exe 同梱）
./gradlew :desktop:createDistributable
# → desktop/build/compose/binaries/main/app/OpenShiftBoard/OpenShiftBoard.exe

# Windows インストーラ（MSI。WiX Toolset を自動取得）
./gradlew :desktop:packageMsi
```

Windows では `gradlew.bat` を使用してください。

### デスクトップ版のデータ保存先

- 既定: `%APPDATA%\OpenShiftBoard\data.json`（Windows）、それ以外は `~/.openshiftboard/data.json`
- 環境変数 `OPENSHIFTBOARD_DATA_DIR`、`--data-dir <dir>`、または JVM プロパティ `-Dopenshiftboard.dataDir=...` で保存ディレクトリを変更できます。
- 保存ファイルが壊れている場合は `.corrupt-<timestamp>.bak` に退避してから空のデータで起動し、設定画面（MCP では stderr）に警告を表示します。

### テスト対象

- `shared`: `SalaryCalculatorTest`（13件）— 通常・深夜・翌日跨ぎ・休憩・端数丸め・交通費・月次集計・職場別内訳
- `shared`: `ShiftTimeTest`（4件）— 時刻計算・表示フォーマット・パース
- `shared`: `ShiftCsvTest`（11件）— エンコード／デコード、クォート・カンマ・改行・BOM・CRLF、ヘッダー有無、不正行の行番号報告、ラウンドトリップ
- `shared`: `CsvImportTest`（15件）— 6列シフト CSV の維持、シフトボード14列シフト CSV、勤務先 CSV、ヘッダー揺れ・別名・余剰列・空欄、カラー変換、不正行の行番号報告
- `desktop`: `DesktopRepositoryTest`（9件）— JSON 永続化・再読込・更新／削除・職場削除のカスケード・CSV インポート／エクスポート・勤務先 CSV の作成／更新・破損ファイルの退避
- `desktop`: `McpServerTest`（10件）— `initialize` のプロトコル交渉、通知・エラー応答、`tools/list` の11ツール定義、職場 CRUD、シフト CRUD・フィルタ・検証、職場削除カスケード、給与集計、CSV 入出力（勤務先 CSV を含む）、stdio の改行区切り処理
- `desktop`: `McpCliTest`（2件）— `--mcp` / `--data-dir` 引数解析、`--data-dir` 指定時の MCP 実行と永続化
- `desktop`: `DesktopAppUiTest`（5件）— 職場登録→シフト登録→カレンダー集計→給与・職場・設定画面（MCP 表示を含む）、シフト編集・削除・職場削除、CSV インポート結果ダイアログ（シフト／勤務先）、不正入力時のバリデーション

## セキュリティ・プライバシー

- デスクトップ版はネットワーク通信を行わず、データはローカルの JSON ファイルにのみ保存します。
- MCP サーバーは標準入出力（stdio）のみで通信し、ポートを開きません。起動した AI クライアントはローカルデータの読み書きができるため、信頼できるクライアントのみ接続してください。
- 認証情報・API キー・実データはリポジトリに含めません。

## 同期設計

クラウド同期・バックアップの将来設計は [docs/shiftboard-sync.md](docs/shiftboard-sync.md) を参照してください。設定画面の「同期設計」からもアプリ内で閲覧できます。

## ライセンス

[MIT License](LICENSE)
