# OpenShiftBoard 同期設計（将来拡張）

このドキュメントは、OpenShiftBoard の MVP 後に追加するクラウド同期・バックアップ・複数端末対応の設計方針をまとめたものです。MVP ではネットワーク通信を行わず、ローカルの JSON ファイルと CSV 入出力だけで完結します。v0.2.1 でオプトインの Google カレンダー連携（予定の追加）を実装し、v0.2.3 で時刻変更の更新とシフト削除への追従、v0.2.4 でシフト保存後のデバウンス自動同期を追加しました。実装メモは「12. Google カレンダー連携（v0.2.4・オプトイン）」にあります。

## 1. 現状（MVP スコープ）

- データはローカルストレージの `%APPDATA%\OpenShiftBoard\data.json`（環境変数 `OPENSHIFTBOARD_DATA_DIR` / `--data-dir` で変更可）にのみ保存する。
- 既定では外部送信を行わない。MCP サーバーも stdio のみで通信し、ネットワークポートを開かない。Google カレンダー連携（v0.2.1 以降）は既定オフのオプトインで、有効にしたときだけ OAuth のループバック受信（`127.0.0.1` の一時ポート）と Google Calendar API への HTTPS 通信を行う（→ 12章）。
- バックアップ／移行は設定画面または MCP ツールの CSV エクスポート・インポートで手動実施する。
- CSV 形式: エクスポートは従来の 6 列 `date,workplace,start,end,break_minutes,notes`（UTF-8、RFC 4180、BOM 付き CRLF）。インポートはこれに加えて、シフトボード Morphe パッチが出力する 14 列シフト CSV と勤務先 CSV（`shiftboard_workplaces_*.csv`）をヘッダーから自動判別して受け付ける（詳細は「11. CSV インポート仕様」）。
- 複数端末・バックアップ向けのクラウド同期は未実装（2〜10章は将来の設計）。v0.2.4 までに実装済みのネットワーク機能は Google カレンダーへの予定の追加・更新・削除とシフト保存後の自動反映（オプトイン）のみ（→ 12章）。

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

## 12. Google カレンダー連携（v0.2.4・オプトイン）

OpenShiftBoard のシフトを Google カレンダーへ予定として追加・更新・削除する機能（A方式）と、シフト保存後に自動で反映するデバウンス同期（v0.2.4）の実装メモです。複数端末向けのクラウド同期（2〜10章）とは独立した機能です。

### 12.1 方針

- **オプトイン**: `enabled = false` が既定。無効のときは起動時・定期・手動・シフト保存後のいずれも外部 HTTP 通信を一切行わない（OAuth クライアントの取得すら行わず、スケジューラも開始しない）。
- **A方式（v0.2.3 で更新・削除対応）**: 既存予定との照合で追加（POST）・時刻更新（PATCH）・削除（DELETE）を行う。追加する予定と更新する予定には `extendedProperties.private.osb = "1"` を付け、終日予定・キャンセル済み予定・タイトル不一致の予定・他職場の予定・過去の予定には触れない。
- **依存最小化**: Google カレンダー SDK は追加しない。JDK 17 標準の `java.net.http.HttpClient`（HTTPS）、`com.sun.net.httpserver.HttpServer`（`127.0.0.1` ループバック）、`java.security.SecureRandom` / `MessageDigest`（PKCE）、既存の `kotlinx.serialization.json` のみで実装する。
- **秘密情報をリポジトリに置かない**: クライアント ID／シークレットは `calendar-sync.json`、トークンは `calendar-oauth-token.json` に保存する。どちらもデータディレクトリ（`data.json` と同じフォルダ）内で、リポジトリには含めない。
- スコープは最小権限の `https://www.googleapis.com/auth/calendar.events`。

### 12.2 モジュール構成

| ファイル | 役割 |
| --- | --- |
| `shared/.../domain/CalendarSyncPlanner.kt` | 予定下書き生成・対応付け・同期計画（純 Kotlin、テスト容易）。`CalendarEventDraft` / `ExistingCalendarEvent` / `CalendarEventUpdate` / `CalendarSyncPlan`、OSB 管理印 `OSB_MARKER_KEY = "osb"` / `OSB_MARKER_VALUE = "1"` |
| `desktop/.../calendar/CalendarSyncModels.kt` | `CalendarSyncSettings` / `OAuthTokens` / `CalendarSyncResult` / `CalendarSyncState` / `CalendarSyncStatus` |
| `desktop/.../calendar/CalendarSyncStore.kt` | `calendar-sync.json`・`calendar-oauth-token.json` のアトミック読み書き、`client_secret_*.json` パーサー |
| `desktop/.../calendar/GoogleOAuthClient.kt` | PKCE 生成、認証 URL 構築、`LoopbackReceiver`（`127.0.0.1:0`・`/callback`・180 秒タイムアウト）、認可コード交換・リフレッシュ、HTTP 抽象化 `OAuthHttpTransport` |
| `desktop/.../calendar/GoogleCalendarApiClient.kt` | `CalendarApiClient` インターフェースと `HttpGoogleCalendarApiClient`（`GET /calendars/{id}/events` のページネーション、`POST` 追加、`PATCH` 時刻更新、`DELETE` 削除） |
| `desktop/.../calendar/CalendarSyncService.kt` | `Mutex` 排他、無効時の通信ゼロ、トークン更新、差分適用、結果永続化、`StateFlow` 更新、自動反映スケジューラ、シフト保存後のデバウンス自動同期（`scheduleSyncAfterChange`）、`OAuthTokenProvider` |
| `desktop/.../data/DesktopRepository.kt` | `syncFromDisk()`（別プロセスが書き込んだ `data.json` との差分があるときだけ再パースして `data` を更新。ファイル欠落・破損時はメモリを維持）、ローカル変更フック `onLocalChange`（`commit` 後に通知、`syncFromDisk` では通知しない） |
| `desktop/.../ui/SettingsScreen.kt` | 「Google カレンダー連携」セクション（状態・クライアント設定・連携／解除・今すぐ反映・自動反映） |
| `desktop/.../ui/DesktopApp.kt` | `CalendarSyncService` の生成とライフサイクル（起動時／定期スケジューラ、`repository.onLocalChange` で保存後の自動同期を予約、`onDispose` でフック解除と `stop()`） |
| `desktop/.../ui/FileDialogs.kt` | `client_secret_*.json` 選択ダイアログ |
| `desktop/.../BuildInfo.kt` / `desktop/build.gradle.kts` | バージョン `0.2.4` |

`ShiftLike` に `id`（既定 0）と `notes`（既定 `""`）の既定実装を追加した。既存の `ShiftRecord` はそのまま実装し、給与計算などには影響しない。

### 12.3 同期フロー（`CalendarSyncService.syncNow`）

1. `Mutex.withLock` で同期を排他する（スケジューラと手動実行が重なっても二重登録しない）。
2. `enabled == false` なら通信ゼロで「無効」エラーを返す。クライアント ID／シークレット未入力・トークン未保存もそれぞれ日本語エラーを返し、ネットワークには出ない。
3. `repository.syncFromDisk()` で `data.json` の最新内容を取り込み、最新の職場・シフトを取得する。GUI 起動後に別プロセス（MCP サーバー）が追加・変更したシフトもここで反映される。`syncFromDisk()` は、ファイルが無ければメモリ上のデータを維持し、最後に読み書きした内容とバイト列が同じなら再パースしない。壊れた JSON はファイルを退避・変更せず、例外も投げずにメモリ上の既存データを維持する。
4. 対象期間 `fromDate` を決める（`includePastShifts == false` なら今日（Asia/Tokyo）、`true` なら `null`）。`CalendarSyncPlanner.plan(shifts, workplaces, emptyList(), fromDate)` で取得期間 `timeMin` / `timeMax` を得る。有効・設定済み・認証済みなら対象シフト 0 件でも必ず一覧を取得して残存予定を削除できるよう、`fromDate != null` のときは `fromDate - 1 日 00:00` 〜 `max(fromDate + 400 日, 最終シフト日 + 2 日) 00:00`（Asia/Tokyo）を返す。`fromDate == null` で対象 0 件なら `null` / `null`。
5. `OAuthTokenProvider.validAccessToken` でアクセストークンを取得する。有効期限の 60 秒前から `refresh_token` で更新し、更新結果を保存する（応答に `refresh_token` が無ければ既存値を維持）。`invalid_grant` のときだけトークンを破棄して再認証を促す日本語エラーを記録する。それ以外の更新エラー（一時的な通信障害・HTTP 5xx など）ではトークンを保持したままエラーを返し、次回の同期で再試行できる。
6. `listEvents` で対象期間の既存予定を取得する（`singleEvents=true&maxResults=2500&timeMin=...&timeMax=...`、`nextPageToken` で全ページ、`extendedProperties.private` も読み取る）。
7. `CalendarSyncPlanner.plan(shifts, workplaces, existing, fromDate)` で `toUpdate`（時刻更新）・`toDeleteIds`（削除）・`toCreate`（追加）と `skippedCount` を算出し、`toUpdate` を `updateEvent`（PATCH）→ `toDeleteIds` を `deleteEvent`（DELETE）→ `toCreate` を `createEvent`（POST）の順に適用する。
8. 成功時は `lastSyncedAtEpochMs`・`lastSyncSummary`（`追加 N 件 / 更新 U 件 / 削除 D 件 / スキップ M 件`）・`lastError = null` を `calendar-sync.json` に保存し、`StateFlow` を更新する。失敗時は `lastError` を保存する。途中失敗しても次回は一致分をスキップし、残りの更新・削除・追加だけを行う（冪等）。
9. HTTP 401 は `CalendarApiAuthException` として検出し、トークンを破棄して再認証を促す。

#### 12.3.1 シフト保存後のデバウンス自動同期（v0.2.4）

- `DesktopRepository.commit(newData)` は保存と `_data.value` 反映の直後に `runCatching { onLocalChange?.invoke() }` を呼ぶ。`addShift` / `updateShift`（メモ変更含む）/ `deleteShift` / `updateWorkplace` / `deleteWorkplace` / CSV インポートなど、すべてのローカル変更が対象。`syncFromDisk()` は `commit` を通らないため通知しない（同期中のループや不要な再同期は起きない）。通知側の例外は `runCatching` で握りつぶし、シフト保存自体を失敗させない。
- `DesktopApp` は `DisposableEffect(repository, service)` で `repository.onLocalChange = { service.scheduleSyncAfterChange() }` を登録し、`onDispose` で `repository.onLocalChange = null` と `service.stop()` を行う。
- `CalendarSyncService.scheduleSyncAfterChange()` は `enabled == false`・認証情報未設定・トークン未保存のときは何もしない（通信ゼロ・ジョブ起動なし）。
- 有効ならサービス専用スコープの単一ワーカー（`debouncedSyncJob`）を起動し、最後の変更から `changeDebounceMs`（既定 `DEFAULT_CHANGE_SYNC_DEBOUNCE_MS = 1500L`、テストで短縮可能）静かになるまで待って `syncNow()` を 1 回だけ実行する。連続変更は待ち時間の計り直しで 1 回にまとめる。
- ワーカーは `Mutex` を取ってから、その時点の要求版数を「反映済み」として確定し、最新データで差分同期する。同期中に届いた変更は版数が残るので、完了後にもう一度だけデバウンス待ち→追従同期を行う（多重実行なし・変更の取りこぼしなし・追従は 1 回にまとまる）。
- 同期の失敗は `syncNowLocked()` が `lastError` / `state` に記録し、保存側へは例外を伝播させない（`CancellationException` のみ再スロー）。
- `updateSettings` で `enabled == false` になったとき、`disconnectGoogle()`、`stop()` では `debouncedSyncJob` をキャンセルし、未処理の要求を捨てる。`startScheduler()` の再呼び出しではデバウンス自動同期を止めない（編集直後の予約を消さないため）。

### 12.4 OAuth 2.0（デスクトップアプリ・PKCE + ループバック）

- 認可エンドポイント: `https://accounts.google.com/o/oauth2/v2/auth`、トークンエンドポイント: `https://oauth2.googleapis.com/token`。
- PKCE: `SecureRandom` 64 バイトを URL-safe Base64（パディングなし、86 文字）にした `code_verifier` と、その SHA-256 を URL-safe Base64 にした `code_challenge`（`code_challenge_method=S256`）。
- 認証 URL のパラメータ: `client_id` / `redirect_uri=http://127.0.0.1:<ephemeral>/callback` / `response_type=code` / `scope=…/auth/calendar.events` / `code_challenge` / `code_challenge_method=S256` / `state` / `access_type=offline` / `prompt=consent`。`code_verifier` は URL に載せない。
- `LoopbackReceiver`: `HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)` でエフェメラルポートを開き、`/callback` で受け取る。タイムアウトは 180 秒。完了・失敗・タイムアウトのページは日本語 HTML。`authorize()` の `finally` で必ず `close()`（`server.stop(0)`）する。
  - `state` が一致しないコールバックは HTTP 400 と `OAuthStateException` で拒否する。
  - `error=access_denied` などは `OAuthCallbackException` にして「キャンセルされました」等の日本語メッセージを返す。
  - 応答を送り終えてから待機中のスレッドを起こす（直後のサーバー停止で応答が途切れないように）。
- `OAuthHttpTransport` を差し替え可能にしてあり、単体テストは実 HTTPS なしでフォーム送信内容とエラー処理を検証する。
- `OAuthException` は `errorCode`（`invalid_grant` など）を保持し、`isInvalidGrant` で再認証フローに分岐する。

### 12.5 保存形式と権限

- `calendar-sync.json`（`CalendarSyncSettings`）: `enabled`（既定 `false`）、`autoSyncOnStartup`（既定 `false`）、`autoSyncIntervalMinutes`（既定 `0`、許可値 0 / 15 / 30 / 60 / 360）、`calendarId`（既定 `primary`）、`clientId`、`clientSecret`、`lastSyncedAtEpochMs`、`lastSyncSummary`、`lastError`。空の `calendarId` は `primary` に、許可外の間隔は `0` に正規化する。ID／シークレット／カレンダー ID の変更時は過去の `lastError` を消す。
- `calendar-oauth-token.json`（`OAuthTokens`）: `accessToken`、`refreshToken`、`expiresAtEpochSecond`、`scope`。
- 書き込みは同じフォルダの一時ファイル → `ATOMIC_MOVE`（不可なら `REPLACE_EXISTING`）。トークン（と設定）は POSIX で `rw-------` を best-effort で設定する（`PosixFileAttributeView` が無い Windows ではスキップ）。
- 壊れた設定ファイルは既定値（無効）にフォールバックし、壊れたトークンファイルは未認証として扱う。
- `client_secret_*.json` は `installed` または `web` オブジェクトの `client_id` / `client_secret` を読む。不正 JSON・欠落は `ClientSecretParseException`（日本語）。

### 12.6 予定マッピングと重複判定（`CalendarSyncPlanner`）

- `summary` / `location`: 職場名の `trim()`。`description`: シフトのメモ（`trim()`、空なら API 本文に `description` を含めない）。
- `start.dateTime` / `end.dateTime`: `Asia/Tokyo` の RFC 3339（`2027-01-10T09:00:00+09:00` 形式）。`timeZone = "Asia/Tokyo"`。終日予定にはしない。
- 翌日跨ぎは `ShiftTime.endAbsoluteMinute(start, end)` に従い、`end < start` なら翌日終了（例: 22:00〜05:00 → 翌日 05:00）。
- 職場が削除済みのシフトは対象外。並び順は日付・開始分・シフト ID で安定化する。
- 追加する下書き（`CalendarEventDraft`）には `privateProperties = OSB_PRIVATE_PROPERTIES`（`{"osb":"1"}`）を付け、API では `extendedProperties.private` として送る。`ExistingCalendarEvent.privateProperties` は `extendedProperties.private` を読み、`isOsbManaged` は `private["osb"] == "1"`。
- `timeMin` / `timeMax`: `fromDate != null` のとき `timeMin = fromDate − 1 日 00:00`、`timeMax = max(fromDate + 400 日, 最終シフト日 + 2 日) 00:00`（Asia/Tokyo の Instant。対象シフト 0 件でも返す）。`fromDate == null` のとき対象シフトがあれば最小日 −1 日 〜 最大日 +2 日、0 件なら `null` / `null`。
- 正規化タイトル: `normalizeSummary` は NFKC + `trim()`（全角／半角・前後空白の揺れを吸収）。オフセットが違うだけの同一時刻（`Z` と `+09:00`）は epochSecond で一致する。
- 誤操作防止:
  - `isAllDay` または `isCancelled`（Google の `status == "cancelled"`）は追加・更新・削除すべての照合対象外。終日は `start.date` / `end.date`、または `dateTime` 欠落から判定する。
  - 既存予定の管理対象は「時刻付き・未キャンセル・タイトル（NFKC + trim）が登録済み職場名と一致・`fromDate == null` または `startInstant` の Asia/Tokyo 日付が `fromDate` 以降」のみ。タイトル不一致・他職場・過去の予定には触らない。
- 対応付けアルゴリズム:
  1. 同じバッチ内の完全重複シフト（正規化タイトル＋開始 epochSecond＋終了 epochSecond）は、先頭（日付・開始分・ID 順）を残して残りを `skippedCount++`。
  2. 対象シフトと管理対象既存予定を `(date: LocalDate, normalizedSummary)` でグループ化する。シフトの `date` はシフト日、既存予定は `startInstant` を Asia/Tokyo にした日付。
  3. 各グループ内で次の順に消費する: (a) 開始・終了 epochSecond が両方一致 → 何もせずスキップ（`skippedCount++`）、(b) 残りのうち開始 epochSecond が一致（同値なら `isOsbManaged` 優先・ID 昇順）→ 終了時刻変更として `toUpdate`、(c) 残りのシフトと既存予定を開始昇順（同値なら `isOsbManaged` 優先、さらに ID 昇順）に 1 対 1 対応付け → `toUpdate`、(d) 余ったシフト → `toCreate`、(e) 余った既存予定 → `toDeleteIds`。
  - `CalendarEventUpdate` は `eventId`・`startDateTime`・`endDateTime`・`timeZone`・`privateProperties`（既定 `{"osb":"1"}`）を持ち、PATCH では `start` / `end` / `extendedProperties.private` だけを送る（`summary` / `location` / `description` は送らず既存値を壊さない）。

### 12.7 API クライアント（`HttpGoogleCalendarApiClient`）

- `GET {base}/calendars/{calendarId}/events?singleEvents=true&maxResults=2500&timeMin=...&timeMax=...&pageToken=...`。`calendarId` は URL エンコード（例: `otetcham@gmail.com` → `otetcham%40gmail.com`）。`timeMin` / `timeMax` は `DateTimeFormatter.ISO_INSTANT`（UTC の `Z`）。最大 100 ページで打ち切る。
- `POST {base}/calendars/{calendarId}/events`。本文は `summary`・（空でない場合のみ）`location` / `description`・`start {dateTime, timeZone}`・`end {dateTime, timeZone}`・`extendedProperties { private: draft.privateProperties }`。
- `PATCH {base}/calendars/{calendarId}/events/{eventId}`。本文は `start {dateTime, timeZone}`・`end {dateTime, timeZone}`・`extendedProperties { private }` のみで、`summary` / `location` / `description` は含めない（既存のタイトル・場所・説明を壊さない）。
- `DELETE {base}/calendars/{calendarId}/events/{eventId}`。HTTP 404 / 410 は既に削除済みとして安全に無視し、成功として戻る。
- `GET` の `parseExistingEvent` は `extendedProperties.private` を Map として読み取り、`ExistingCalendarEvent.privateProperties` に格納する。
- エラーは日本語の `CalendarApiException`（HTTP 401 は `CalendarApiAuthException`）。403 は Calendar API 有効化・同意画面のテストユーザーを確認するヒント、404 はカレンダーが見つからない旨、429 は利用上限を案内する。
- インターフェースは `listEvents`・`createEvent`・`updateEvent`・`deleteEvent` の 4 操作。

### 12.8 UI とライフサイクル

- 「設定」画面の「Google カレンダー連携」セクションに、有効／無効スイッチ（既定オフ）、状態チップ（無効／未設定／未認証／連携済み／同期中／エラー、認証中は「認証中」）、最終同期日時、前回の結果、エラー、クライアント ID・シークレット（マスク表示）・カレンダー ID、`client_secret_*.json` 読み込み、保存、Google アカウントで連携／連携を解除、今すぐ反映、起動時に自動反映スイッチ、定期自動反映の間隔（オフ／15分／30分／60分／6時間）を備える。
- 連携が無効のあいだは接続・同期・自動反映の操作を無効化し、外部通信を行わない。
- `DesktopApp` は `remember` で `CalendarSyncService` を生成（テスト用に差し替え可能）し、`LaunchedEffect`（`enabled` / `autoSyncOnStartup` / `autoSyncIntervalMinutes` をキー）で `startScheduler()` を再設定する。`DisposableEffect` の `onDispose` で `stop()` を呼び、スケジューラのジョブを確実にキャンセルする。スケジューラは画面のコンポジションスコープではなくサービス専用の `CoroutineScope`（`SupervisorJob() + Dispatchers.Default`）で動くため、画面を離れても止まらず、UI テストの仮想時計にも左右されない。
- スケジューラ: 有効かつ「起動時に自動反映」がオンなら起動直後に 1 回同期。定期間隔が 1 以上なら `delay(interval * 60_000)` ごとに同期を繰り返す。無効・両方オフなら何も起動しない（通信ゼロ）。「起動時に自動反映」はアプリの起動 1 回につき 1 回だけで、設定変更で `startScheduler` が呼び直されても繰り返さない。
- 既存の「インターネットには送信しません」「データはこのPC内にのみ保存されます」という文言は、オプトイン時のみ Google カレンダー API と通信する旨に更新した。

### 12.9 テスト

- `shared`: `CalendarSyncPlannerTest` — 通常・翌日跨ぎ・メモ有無・職場削除済み除外・NFKC/trim 正規化一致・オフセット違い同一時刻・終日/キャンセル無視・バッチ内重複・冪等性・期間範囲・0 件時 null に加え、v0.2.3 の時刻変更（開始のみ・終了のみ・両方・翌日跨ぎ）、シフト削除（過去予定は触らない・同日の別職場は触らない）、完全一致スキップ、終日／タイトル不一致／他職場／キャンセル済みは触らない、同日複数予定の開始一致優先・OSB 印優先・重複時の余剰削除、ドラフトと更新の `osb=1`、対象シフト 0 件＋`fromDate` での範囲返却と未来予定削除、`fromDate=null` での過去予定削除。
- `desktop`: `CalendarSyncStoreTest` — 既定オフ、設定／トークンの保存・再読込・削除、破損時フォールバック、アトミック上書き、`client_secret_*.json`（installed / web / 不正 JSON / 欠落）。
- `desktop`: `DesktopRepositoryTest` のうち `syncFromDisk` 関連 — 別インスタンス（MCP 相当）が書いた `data.json` の取り込み、ファイル欠落時にメモリ維持、破損ファイルを退避・変更せずメモリ維持。v0.2.4 の `onLocalChange` — シフト追加・更新（メモ変更含む）・削除、職場更新・削除、CSV インポートで通知、変更のない取り込みと `syncFromDisk` では通知しない、リスナーが例外を投げても保存とメモリ反映は成功する。
- `desktop`: `CalendarSyncServiceTest` — 無効時通信ゼロ（手動・スケジューラ）、初回全件 POST、2 回目全件スキップ、新規シフトの差分追加、別インスタンス（MCP 相当）が同じ `data.json` に追加したシフトを `syncNow()` が POST すること（初回・同期後の追加）、API エラー記録と回復、途中失敗後の冪等回復、期限切れリフレッシュ、有効トークン非更新、`invalid_grant` でトークン破棄と再認証メッセージ、`invalid_grant` 以外の更新エラーではトークン保持、トークン欠落、認証情報欠落、HTTP 401 で無効化、0 件でも一覧取得して変更なし、職場削除済み除外、状態遷移と連携解除、設定正規化、起動時スケジューラの 1 回実行と停止、設定変更後の再スケジュールで起動時同期を繰り返さないこと、v0.2.3 の時刻変更 PATCH・シフト削除 DELETE・最後の 1 件削除（対象シフト 0 件）・再実行の冪等性、`CalendarSyncResult` と `lastSyncSummary` の追加／更新／削除／スキップ件数、v0.2.4 の保存後デバウンス自動同期（予約 1 回で追加・更新・削除が 1 回反映、連続予約の 1 回化、無効・未設定・未認証で通信ゼロ、失敗の記録と次回変更での回復、同期中の追従 1 回化、無効化・停止でのキャンセル、`startScheduler` 再呼び出しで予約を消さないこと）。
- `desktop`: `GoogleOAuthClientTest` — PKCE 生成・S256、認証 URL パラメータ、コード交換・リフレッシュ、`invalid_grant`、ループバック受信（成功・state 不一致拒否・access_denied・タイムアウト）、ループバック経由の authorize 一連の流れ。
- `desktop`: `GoogleCalendarApiClientTest` — ページネーションと予定解析、カレンダー ID エンコード、POST 本文と `extendedProperties.private.osb="1"`、空説明の省略、`extendedProperties.private` の読み取り、PATCH が `start` / `end` / `extendedProperties.private` のみを送ること、DELETE と 204／404／410 の扱い・500 の例外、401/403/500 の例外。
- `desktop`: `DesktopAppUiTest` — 「Google カレンダー連携」セクションの表示、既定オフ、有効化・クライアント設定保存・未認証エラー表示・起動時自動反映・定期間隔選択・無効化の永続化。

### 12.10 未実装・残課題

- 参加者・リマインダー・通知の指定、複数カレンダーへの振り分け、予定のタイトル・場所・説明の変更追従（v0.2.3 の PATCH は開始・終了時刻のみ）。
- トークンの OS 資格情報ストア（Windows Credential Manager 等）保存。現状はユーザープロファイル配下のファイル保存（POSIX は owner-only）。
- リフレッシュトークンの失効・同意画面の本番公開（Google の審査）は運用側で対応する。
- GUI からの実 OAuth／実カレンダーでの結合確認は手動テスト（Google アカウントの認可が必要）。自動テストはモック／ローカル HTTP サーバーで検証している。
