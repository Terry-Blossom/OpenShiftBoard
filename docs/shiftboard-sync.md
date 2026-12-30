# OpenShiftBoard 同期設計（将来拡張）

このドキュメントは、OpenShiftBoard の MVP 後に追加するクラウド同期・バックアップ・複数端末対応の設計方針をまとめたものです。MVP ではネットワーク通信を行わず、ローカルの JSON ファイルと CSV 入出力だけで完結します。

## 1. 現状（MVP スコープ）

- データはローカルストレージの `%APPDATA%\OpenShiftBoard\data.json`（環境変数 `OPENSHIFTBOARD_DATA_DIR` / `--data-dir` で変更可）にのみ保存する。
- 外部送信は一切行わない。MCP サーバーも stdio のみで通信し、ネットワークポートを開かない。
- バックアップ／移行は設定画面または MCP ツールの CSV エクスポート・インポートで手動実施する。
- CSV 形式: エクスポートは従来の 6 列 `date,workplace,start,end,break_minutes,notes`（UTF-8、RFC 4180、BOM 付き CRLF）。インポートはこれに加えて、シフトボード Morphe パッチが出力する 14 列シフト CSV と勤務先 CSV（`shiftboard_workplaces_*.csv`）をヘッダーから自動判別して受け付ける（詳細は「11. CSV インポート仕様」）。
- 同期は未実装。この文書は将来の設計であり、現時点で同期機能は存在しない。

## 2. 設計原則

- ローカルファースト: オフラインでも全機能が動作し、同期は後から追いつく。
- ユーザー同意ベース: クラウド保存は明示的なオプトインとし、既定では無効にする。
- 暗号化: 同期ファイルは端末上で暗号化してから送信し、サーバーやクラウドには平文を置かない。
- 可搬性: 特定クラウドに依存せず、ファイル同期・WebDAV・自前 API を差し替え可能にする。
- 監査可能性: 削除は物理削除ではなくトゥームストーンとして記録し、複数端末に伝播させる。

## 3. データモデル拡張（スキーマ v2 案）

MVP の JSON データに同期用メタデータを追加する。

- `uuid`（文字列）: 端末をまたいで安定する ID。既存行は移行時に採番する。
- `updatedAt`（数値）: 更新時刻（エポックミリ秒、UTC）。
- `deletedAt`（数値、null 可）: 論理削除の時刻。null なら有効。
- `deviceId`（文字列）: 最後に更新した端末 ID。
- `revision`（整数）: 端末内の単調増加リビジョン（デバッグ・差分計算用）。

対象コレクション: `workplaces` / `shifts`。`shifts.workplaceId` は将来 `workplaceUuid` を参照する形に寄せ、CSV インポート時は職場名で解決した ID を UUID に変換する。

```text
sync_envelope (JSON, gzip, AES-GCM)
  version: 1
  deviceId: "desktop-<uuid>"
  exportedAt: 1767000000000
  sinceRevision: 42
  workplaces: [ { uuid, name, colorArgb, baseHourlyRate, nightPremiumPercent, transportAllowance, payPeriodCloseDay, updatedAt, deletedAt, deviceId, revision } ]
  shifts:     [ { uuid, workplaceUuid, dateEpochDay, startMinute, endMinute, breakMinutes, notes, updatedAt, deletedAt, deviceId, revision } ]
```

## 4. 同期トランスポート候補

### 案 A: ファイルベース同期（推奨・第 1 段階）

- ユーザーが選んだフォルダ（Google Drive / OneDrive / iCloud Drive / Syncthing 等）へ、暗号化済みスナップショット `openshiftboard-sync-v1.enc` を保存する。
- デスクトップ版では設定画面のフォルダ選択ダイアログで同期フォルダを一度選択し、そのパスを設定に保存する。
- 同期実行は手動ボタン、またはアプリ起動時・変更後の遅延実行とする。変更があれば「エクスポート→同期フォルダへ書き込み→再読込」の順で行う。
- 利点: サーバー不要、アカウント管理不要、オフラインでも動く。欠点: 同時編集のリアルタイム性はない。

### 案 B: WebDAV / 自前サーバー同期（第 2 段階）

- エンドポイント例: `GET /sync/snapshot`、`POST /sync/push`、`GET /sync/changes?since=<revision>`。
- 認証は OAuth 2.0 PKCE または API トークン。トークンは OS の資格情報ストア（Windows Credential Manager 等）に保存し、リポジトリやログへは絶対に出さない。
- ペイロードは案 A と同じ暗号化エンベロープを再利用する。

### 案 C: マネージドバックエンド（非目標）

- アカウント・課金・共有機能を伴う中央集権型バックエンドは MVP の対象外とし、必要になった場合も別プロジェクトとして扱う。

## 5. 同期アルゴリズム（第 1 段階）

1. ローカルデータの変更を検知し、`revision` を採番してアウトボックスに記録する。
2. 同期開始時、前回同期以降の変更（upsert とトゥームストーン）をエンベロープにまとめる。
3. リモートの最新スナップショットを取得・復号し、ローカルとマージする。
4. マージ結果をローカルデータに反映し、新しいスナップショットを書き戻す。
5. 通信失敗時は指数バックオフで再試行し、ユーザーには「未同期の変更があります」と表示する。

## 6. 競合解決

- レコード単位の Last-Write-Wins を基本とする。比較キーは `updatedAt`、同時刻の場合は `deviceId` の辞書順で決定する。
- 削除は `deletedAt` 付きトゥームストーンとして保持し、活着レコードより優先する（削除が勝つ）。
- 職場とシフトの参照整合性: 職場が論理削除された場合、紐づくシフトも同一トランザクションでトゥームストーン化する。
- 異なる職場に同名が存在し得るため、マージは名前ではなく `uuid` で行う。
- 自動マージで解決できない場合は、ローカルを正としてバックアップコピー（`conflict-<timestamp>`）を作成し、後からユーザーが選べるようにする。

## 7. セキュリティ・プライバシー

- 同期ファイルは AES-256-GCM で暗号化する。鍵導出はユーザーのパスフレーズから Argon2id または PBKDF2-HMAC-SHA256 で行い、ソルトと nonce はファイルヘッダーに保存する。
- パスフレーズ・トークン・暗号鍵はソースコード、CSV、MCP のログ、仕様書に書かない。端末内では OS の資格情報ストア、またはユーザー入力のパスフレーズから導出した鍵のみをメモリ上に保持する。
- クラウドへの送信前に、送信先・保存形式・削除方法を設定画面で明示し、同意を得る。
- ログには氏名・職場名・シフト時刻などの個人情報を出力しない。

## 8. 移行計画

- M0（完了・本 MVP）: デスクトップアプリ（ローカル JSON 保存、CSV エクスポート／インポート、MCP サーバー）、同期設計文書。
- M1: スキーマ v2 へのマイグレーション（UUID・更新時刻・トゥームストーン追加）、暗号化 JSON スナップショットの書き出し／読み込み、CSV との相互変換テスト。
- M2: 同期フォルダ選択によるファイル同期、設定画面の同期 UI、失敗時のリトライと状態表示。
- M3: WebDAV / 自前 API 対応、複数端末での競合テスト、差分同期の最適化。

## 9. テスト方針

- マージ関数を純 Kotlin として切り出し、LWW・トゥームストーン・同時更新・削除と編集の競合を単体テストで網羅する。
- 暗号化エンベロープのラウンドトリップ、改ざん検知、誤パスフレーズ拒否をテストする。
- スキーマ v1 → v2 のマイグレーションテストでデータ保持を確認する。
- CSV インポートと同期スナップショットの双方から同じシフト集合が得られることを結合テストで確認する。

## 10. 非目標（現時点）

- リアルタイム共同編集、ユーザー間でのシフト共有、給与の自動計算確定、勤務先システムとの API 連携。
- クラウドベンダー固有の SDK 依存（ファイル同期で代替可能な範囲を優先する）。

## 11. CSV インポート仕様（シフトボードパッチ連携）

シフトボード Morphe パッチ（`shiftboard-morphe-patches` の `ShiftboardCsvExportPatch.java`）は、設定画面から次の 2 種類の CSV を `Downloads/ShiftBoard/` に書き出す。OpenShiftBoard は GUI の「設定 → CSVインポート」、MCP の `import_csv`、`DesktopRepository.importCsv` のすべてで同じ自動判別パーサー（`:shared` の `CsvImport`）を使う。

### 11.1 形式の自動判別

- 先頭の非空レコードをヘッダーとみなし、セルを NFKC 正規化・前後空白除去・小文字化・空白の `_` 置換したうえで照合する（大文字小文字、全角半角、前後空白の揺れを吸収）。
- 1. 従来の 6 列シフト CSV（`date,workplace,start,end,break_minutes,notes`。ヘッダー省略可）→ 従来どおり `ShiftCsv` でパース。エンコード／デコード仕様は変更しない。
- 2. 14 列シフト CSV（下記 11.2 のヘッダー。列順の入れ替え・余剰列・英語別名も可）→ シフトとして取り込み。
- 3. 勤務先 CSV（下記 11.3 のヘッダー。`shop_name` または `workplace` / `name` 系の列を含む）→ 職場として取り込み。
- どれにも一致しない場合は従来の 6 列シフト CSV として扱い、行ごとに列数・値のエラーを返す。

### 11.2 シフトボード 14 列シフト CSV

パッチが出力するヘッダー:

```csv
日付,開始,終了,休憩(分),深夜休憩(分),職場,グループ,シフト名,ステータス,日給,深夜手当,交通費,手当,メモ
```

- `日付`: `yyyy-MM-dd`（必須）
- `開始` / `終了`: `HH:mm`（必須。`終了 < 開始` は翌日跨ぎ、同一時刻は不正）
- `休憩(分)`: 0 以上の整数（空欄は 0 分）。シフト時間以上は不正。`深夜休憩(分)` は取り込まない
- `職場`: 職場名（必須）。大文字小文字を区別せず既存職場と照合し、未登録なら既定値（時給 0 円、深夜割増 25%、交通費 0 円、締め日 31 日、カラーはパレット順）で自動作成
- `シフト名` / `ステータス` / `メモ`: 空でない値を ` / ` で連結してシフトのメモ（`notes`）に格納する（例: `早番 / 確定 / 通常シフト`）
- `グループ` / `日給` / `深夜手当` / `交通費` / `手当` およびその他の余剰列は取り込まない（給与は職場設定から再計算）
- ヘッダーの英語別名: `date` / `start` / `end` / `break_minutes` / `workplace` / `shift_name` / `status` / `notes`
- 取り込みは 1 行につき 1 シフトの追記（並べ替えや重複排除は行わない）
- 不正行はスキップし、行番号（ヘッダーを 1 行目とする）と理由を errors に返す

### 11.3 シフトボード勤務先 CSV（`shiftboard_workplaces_*.csv`）

パッチが出力するヘッダー:

```csv
shop_id,shop_name,base_hourly_rate,night_premium_percent,transport_allowance,pay_period_close_day,color_argb,group_name
```

| 項目 | 標準列 | 別名（大文字小文字無視） | 内容 |
| --- | --- | --- | --- |
| 職場名（必須） | `shop_name` | `workplace`, `name` | 空欄の行はエラー。既存同名（大文字小文字無視）は更新、未登録は作成 |
| 基本時給 | `base_hourly_rate` | `hourly_rate` | 0 以上の整数 |
| 深夜割増率（%） | `night_premium_percent` | `night_rate_percent` | 0〜100 の整数 |
| 交通費 | `transport_allowance` | — | 0 以上の整数 |
| 締め日 | `pay_period_close_day` | `close_day` | 整数。1〜31 の範囲にクランプ（0 以下は 1、32 以上は 31） |
| カラー | `color_argb` | `color` | ARGB 整数（負数・符号なし 32bit 可）、`#RRGGBB`、`#AARRGGBB`、英字を含む 6/8 桁 16 進、`0x` 接頭辞付き 16 進 |

- `shop_id`, `group_name` などの余剰列はエラーにせず無視する
- 数値列・カラー列が空欄の場合は、更新時は既存値を維持し、新規作成時は既定値（基本時給 0 円、深夜割増 25%、交通費 0 円、締め日 31 日、カラーはパレット順）を使う
- 数値として読めない値・範囲外の値（締め日のクランプを除く）・不正なカラーはその行をスキップし、行番号付きで errors に返す
- 既存職場と同名の行は、値が同じ場合も「更新した職場数」に含める
- 勤務先 CSV の取り込みは職場の作成・更新のみで、シフトには触れない

### 11.4 結果の返却・表示

- `ImportResult`: `importedCount`（取り込んだシフト数）、`createdWorkplaces`（作成した職場数）、`updatedWorkplaces`（更新した職場数）、`errors`（行番号と理由）、`format`（自動判別された形式）
- MCP `import_csv` の応答: `importType`（`shifts` / `workplaces`）、`format`（`shift_legacy_6col` / `shiftboard_shifts_14col` / `shiftboard_workplaces`）、`importedCount`、`createdWorkplaces`、`updatedWorkplaces`、`errors`
- GUI の結果ダイアログ: 取り込み形式、シフト数または作成／更新した職場数、スキップした行と理由を表示する
