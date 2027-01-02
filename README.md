# OpenShiftBoard

シフトボード系アプリの操作性・機能感を踏襲した、オープンソース（MIT License）のデスクトップ向けシフト管理アプリです。オフラインで完結し、シフト管理・職場管理・給与概算・CSV 入出力を備えています。v0.2.1 でオプトインの Google カレンダー連携（予定の追加）を追加し、v0.2.3 で時刻変更の更新とシフト削除への追従、v0.2.4 でシフト保存後の自動反映（デバウンス同期）に対応しました。

- **デスクトップ版（Windows / macOS / Linux）**: Compose Multiplatform Desktop の PC アプリ
- **MCP サーバー（stdio）**: `OpenShiftBoard.exe --mcp` で起動し、AI クライアントから職場・シフト・給与・CSV を操作

給与計算・時刻計算・CSV コーデック・データモデルは Kotlin/JVM 共通モジュール `:shared` に集約しています。

> 現在のバージョンは v0.2.4 です。Google カレンダーへの予定の追加・更新・削除とシフト保存後の自動反映（オプトイン・既定オフ）を実装済みで、複数端末向けのクラウド同期は未実装です。将来設計と連携の実装メモを [docs/shiftboard-sync.md](docs/shiftboard-sync.md) にまとめています。

## 主な機能

- **月間カレンダー**: 月移動・「今月」ボタン、日〜土の月間グリッド、職場カラー付きのシフトバッジ、今日のハイライト、月間合計（実働時間・概算）。
- **シフト CRUD**: 日付クリックで追加／編集（同日に複数ある場合は選択ダイアログ）。職場・日付・開始／終了時刻（翌日跨ぎ対応）・休憩・メモを入力。保存前に実働時間と概算をリアルタイム表示。削除は確認ダイアログ付き。
- **職場管理**: 職場名、カラーパレット、時給（円/時）、深夜割増率（%）、交通費（円/シフト）、給与締め日（1〜31日／末日）。職場削除時は関連シフトも削除（確認あり）。
- **給与・統計**: 月別・職場別フィルタで、合計実働時間、深夜時間、基本給、深夜割増、交通費、概算合計、勤務日数、シフト件数、職場別内訳を表示。
- **CSV エクスポート／インポート**: ファイルダイアログで任意の場所へ保存・読み込み。シフトボード Morphe パッチが出力する 14 列シフト CSV と勤務先 CSV（`shiftboard_workplaces_*.csv`）をヘッダーから自動判別して取り込める。シフトは未登録の職場を自動作成、勤務先は同名の既存職場を更新し、不正行は行番号付きでスキップ報告。
- **Google カレンダー連携（v0.2.4・オプトイン）**: 設定画面から有効にしたときだけ、全職場のシフトを時刻付き予定（`Asia/Tokyo`）として Google カレンダーへ追加・更新・削除します。既定は無効で、無効のあいだは外部 HTTP 通信を一切行いません。同じシフトは重複登録せず（冪等）、時刻変更は既存予定を更新し、削除したシフトは予定も削除します。v0.2.4 からは、アプリ内でシフトを追加・変更・削除して保存すると、1.5 秒のデバウンス後に自動で差分を反映します。終日予定・タイトルが職場名と一致しない予定・他の職場の予定・過去の予定には触れません。詳細は [Google カレンダー連携](#google-カレンダー連携v024) を参照してください。
- **ローカル保存**: JSON ファイル（`%APPDATA%\OpenShiftBoard\data.json`）。変更のたびに一時ファイル経由でアトミックに書き出します。
- **設定画面**: 職場管理への導線、CSV 操作、Google カレンダー連携（有効/無効・連携状態・OAuth クライアント設定・連携/解除・今すぐ反映・自動反映）、データ保存先、MCP 接続情報、同期設計ドキュメントのビューア、アプリ情報。
- **MCP サーバー**: stdio の JSON-RPC 2.0 で AI クライアントに 11 個のツール（職場・シフト・給与・CSV）を提供。

## 画面（デスクトップ版）

![デスクトップ版カレンダー画面](docs/desktop-calendar.png)

左のナビゲーションレールで「カレンダー / 給与 / 職場 / 設定」を切り替えます。

| 画面 | 内容 |
| --- | --- |
| カレンダー | 月間グリッド・シフトバッジ・月間サマリ・シフト追加／編集ダイアログ |
| 給与 | 月別概算合計・内訳・職場別内訳・職場フィルタ |
| 職場 | 職場一覧・追加／編集／削除 |
| 設定 | CSV エクスポート／インポート、Google カレンダー連携、データ保存先、MCP 接続情報、同期設計、アプリ情報 |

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

## カレンダー反映（A方式：追加・更新・削除）

シフトボード本体（Morphe パッチ）のカレンダー自動連携をオフにしたうえで、OpenShiftBoard のシフトを Google カレンダーへ反映します。本体の自動連携と併用すると同じシフトが二重に登録されるため、本体側はオフにしておきます。

v0.2.1 からは **アプリ本体の「Google カレンダー連携」**（オプトイン・設定画面から手動または自動反映）を使えます。従来どおり秘書ボットが MCP ツール `list_shifts` で取得して反映する運用も利用できます（本節の後半）。

### Google カレンダー連携（v0.2.4）

#### 概要

- 設定画面の「Google カレンダー連携」で **連携を有効** にしたときだけ動作します。**既定はオフ**で、オフのあいだは起動時・定期・手動・シフト保存後のいずれも外部 HTTP 通信を一切行いません。
- **シフト保存後に自動反映（v0.2.4）**: アプリ内でシフトを追加・変更・削除（メモ変更を含む）したり、職場を変更・削除したり、CSV を取り込んだりすると、最後の変更から 1.5 秒（デバウンス）後に自動で一覧を取得して差分同期します。連携が無効・設定未完了・未認証のときは何もしません。連続操作は 1 回の同期にまとめ、同期中にさらに変更があれば完了後に 1 回だけ追従します。
- 対象は全職場のシフトです。対象カレンダーは既定で `primary`（連携した Google アカウントのメインカレンダー）。`otetcham@gmail.com` など任意のカレンダー ID を指定できます（共有カレンダーはその ID を入力）。
- 1 シフト = 1 予定として **追加（POST）・時刻更新（PATCH）・削除（DELETE）** を行います。追加する予定と更新する予定には管理印として `extendedProperties.private.osb = "1"` を付けます。
- 更新は既存予定の開始・終了時刻と管理印だけを送り、タイトル・場所・説明は変更しません（壊しません）。
- Google カレンダー SDK は追加せず、JDK 17 標準の `java.net.http.HttpClient`・`com.sun.net.httpserver.HttpServer`・`MessageDigest`/`SecureRandom` と既存の `kotlinx.serialization.json` だけで実装しています。

#### 追加・更新する予定の内容

| 項目 | 内容 |
| --- | --- |
| タイトル（`summary`） | 職場名（前後の空白を除去） |
| 場所（`location`） | 職場名（前後の空白を除去） |
| 説明（`description`） | シフトのメモ（空なら設定しない） |
| 開始・終了（`start.dateTime` / `end.dateTime`） | RFC 3339（`+09:00`）の日時。`timeZone` は `Asia/Tokyo`。時刻付きの予定（終日ではない） |
| 翌日跨ぎ | 終了時刻が開始時刻より前なら翌日終了（例: 22:00〜05:00 → 翌日 05:00） |
| 管理印（`extendedProperties.private`） | `osb = "1"`（新規追加時と時刻更新時に付与） |

#### 対応付けと冪等性（追加・更新・削除）

- 既存予定と **「正規化したタイトル（NFKC + 前後空白除去）」「開始 Instant（epochSecond）」「終了 Instant（epochSecond）」** がすべて一致するシフトは何もしません（スキップ）。
- 対象シフトと管理対象の既存予定を「日付（`Asia/Tokyo`）＋正規化タイトル」のグループに分け、グループ内で次の順に対応付けます。
  1. 開始・終了が両方一致 → スキップ
  2. 開始が一致 → 終了時刻の変更として更新（PATCH）
  3. 残りを開始時刻順に 1 対 1 対応付け → 更新（PATCH）
  4. 余ったシフト → 追加（POST）
  5. 余った既存予定 → 削除（DELETE）
- 更新（PATCH）が送るのは `start`・`end`・`extendedProperties.private` だけで、`summary`・`location`・`description` は送りません。
- 削除（DELETE）で HTTP 404 / 410 が返った場合は既に削除済みとして成功扱いにします。
- **管理対象は「時刻付き・未キャンセル・タイトルが登録済み職場名と一致」の予定だけ**です。終日予定・`status == "cancelled"` の予定・タイトルが職場名と一致しない予定・他職場の予定には触れません。
- 既定（過去のシフトも反映しない）では、今日以降（`Asia/Tokyo`）のシフトと、今日以降に始まる既存予定だけを対象にします。過去の予定は更新・削除しません。
- 対象期間は、既定では `今日 − 1日 00:00` 〜 `max(今日 + 400日, 最終シフト日 + 2日) 00:00`（`Asia/Tokyo`）。対象シフトが 0 件（最後のシフトを削除した場合など）でも既存予定を取得して削除できます。過去のシフトも反映する設定では、シフトがある場合は最小日 −1日 〜 最大日 +2日、0 件なら期間指定なしです。
- 既存予定は `nextPageToken` でページネーションしながら `singleEvents=true`・`maxResults=2500` で取得し、`extendedProperties.private` も読み取ります。
- 同じバッチ内の完全重複シフト（タイトル＋開始＋終了が同じ）もスキップします。同じ日に同じ職場の予定が複数ある場合は、開始時刻が一致する予定を優先し、同条件では `osb` 管理印付き・ID 昇順の予定を優先します。余った既存予定は削除します。
- 何度実行しても同じ予定を二重登録しません。途中で失敗しても、次回の実行は一致分をスキップして残りだけ更新・削除・追加します。
- 「今すぐ反映」の結果は `追加 N 件 / 更新 U 件 / 削除 D 件 / スキップ M 件` で表示・記録します。

#### 制限事項

- 更新するのは予定の開始・終了時刻（と管理印）だけです。シフトのメモ変更は既存予定の説明に反映されません。
- 職場名を変更した場合、旧職場名の予定はタイトルが登録済み職場名と一致しなくなるため残ります（新しい職場名で追加されます）。旧予定は Google カレンダー側で手動で削除してください。
- 終日予定・キャンセル済み予定・タイトルが一致しない予定は管理対象外なので、OpenShiftBoard からは更新・削除しません。

#### Google Cloud Console での OAuth クライアント作成手順（初回のみ）

1. [Google Cloud Console](https://console.cloud.google.com/) にログインし、プロジェクトを作成（または既存のプロジェクトを選択）します。
2. **APIs & Services → Library** で **Google Calendar API** を検索して有効にします。
3. **APIs & Services → OAuth consent screen** を設定します。
   - User Type は **External**（テスト中は Publishing status が **Testing**）。
   - アプリ名（例: `OpenShiftBoard`）、ユーザーサポートメール、デベロッパー連絡先を入力します。
   - Scopes に `https://www.googleapis.com/auth/calendar.events` を追加します（予定の作成・閲覧・更新・削除に必要な最小権限）。
   - **Test users** に実際に連携する Google アカウント（例: `otetcham@gmail.com`）を追加します。Testing のあいだはテストユーザーだけが認可できます。
4. **APIs & Services → Credentials → Create credentials → OAuth client ID** を選択し、Application type は **Desktop app**、名前は任意（例: `OpenShiftBoard desktop`）で作成します。
5. 作成したクライアントの JSON をダウンロードします（`client_secret_*.json`）。**このファイルとクライアント ID／シークレットはリポジトリに含めず、コミットしないでください。**
6. アプリの **設定 → Google カレンダー連携** を開きます。
7. 「Google カレンダーへのシフト反映」スイッチを **有効** にします。
8. **client_secret.json を読み込む** ボタンからダウンロードした JSON を選ぶと、クライアント ID とクライアント シークレットの欄に自動入力されます（手入力も可。シークレットはマスク表示されます）。
9. カレンダー ID を確認します（既定は `primary`。特定のカレンダーへ入れたい場合は `otetcham@gmail.com` など、そのカレンダー ID を入力）。
10. **保存** を押します。値はデータフォルダ（`data.json` と同じフォルダ）の `calendar-sync.json` にのみ保存されます。
11. **Google アカウントで連携** を押すと、既定のブラウザーで Google の認可画面が開きます。アカウントを選んで権限を許可すると、`127.0.0.1` の一時ポートに戻り、日本語の完了ページが表示されます（180 秒でタイムアウト）。認可後、アプリの状態が **連携済み** になります。
12. **今すぐ反映** を押すと同期が始まり、状態・最終同期日時・結果（追加件数 / 更新件数 / 削除件数 / スキップ件数）・エラーが表示されます。

#### 認証・保存・プライバシー

- 認証は Google Calendar API の OAuth 2.0（デスクトップアプリ向け、**PKCE S256** + `127.0.0.1` のエフェメラルポートによるループバックリダイレクト）です。スコープは `https://www.googleapis.com/auth/calendar.events` のみ。認可 URL には `access_type=offline`・`prompt=consent` を付けてリフレッシュトークンを取得し、アクセストークンの有効期限 60 秒前にリフレッシュします。
- `state` パラメータを照合し、不一致のコールバックは拒否します。ループバックサーバーは成功・失敗・タイムアウトのいずれでも必ず停止します。
- クライアント設定は `<データフォルダ>\calendar-sync.json`、トークンは `<データフォルダ>\calendar-oauth-token.json` に保存します。POSIX 環境ではトークンの権限を所有者のみ（`rw-------`）にするよう best-effort で設定します。Windows ではユーザープロファイル配下のデータフォルダに保存されます。
- トークンが無効・期限切れ・`invalid_grant`・HTTP 401 のときは保存済みトークンを削除し、再認証を促す日本語のエラーを表示します。
- **連携を解除** は保存済みトークンだけを削除します（設定・シフト・カレンダー上の予定は消しません）。
- 有効にした場合のみ、シフトの内容（職場名・時刻・メモ）が Google カレンダーへ送信されます。無効のあいだは Google を含むいかなる外部サーバーとも通信しません。

#### 連携状態と自動反映

- 設定画面には、連携の有効/無効スイッチ、状態（**無効 / 未設定 / 未認証 / 連携済み / 同期中 / エラー**、認証処理中は **認証中**）、最終同期日時、前回の結果（追加/更新/削除/スキップ件数）、エラー、クライアント設定、**Google アカウントで連携 / 連携を解除 / 今すぐ反映** ボタン、**起動時に自動反映** スイッチ（既定オフ）、**定期自動反映** 間隔（オフ / 15分 / 30分 / 60分 / 6時間、既定オフ）を表示します。
- 自動反映（起動時 1 回・定期ループ）は連携が有効なときだけ動きます。無効にするとスケジューラも停止し、通信しません。同期の同時実行は排他制御され、アプリ終了時にスケジューラを停止します。
- 同期を実行するたびに `<データフォルダ>\data.json` の最新内容を読み直すため、GUI の起動後に MCP サーバー（別プロセス）が追加したシフトもそのまま反映されます。`data.json` が壊れている場合は書き換えず、アプリが保持しているデータで続行します。
- ステータスの目安: 無効 → 有効だが ID/シークレット未入力で **未設定** → トークン未保存で **未認証** → トークンありで **連携済み** → 失敗を記録すると **エラー**。無効・未設定・未認証のときの「今すぐ反映」は通信せずに理由を表示します。

### 秘書ボット経由のカレンダー反映（従来方式）

切り替え日以降は、シフトボード本体（Morphe パッチ）のカレンダー自動連携をオフにし、OpenShiftBoard のシフトを秘書ボット経由でカレンダーへ反映することもできます。本体の自動連携と併用すると同じシフトが二重に登録されるため、本体側をオフにしておきます。

1. 秘書ボットが OpenShiftBoard の MCP ツール `list_shifts` で対象月のシフトを取得する（例: `yearMonth` に `2027-01` を指定。返る各シフトに `date` / `start` / `end` / `workplaceName` が含まれる）。
2. カレンダーの既存予定と照合する。
3. **同じ日・同じ時間帯・同じ職場名**の予定が既にあれば **スキップ**する。
4. なければカレンダーに予定を追加する。

- 一致判定は「日付（`date`）・時間帯（`start`〜`end`）・職場名（`workplaceName`）」の 3 点で行います。
- 何度実行しても、既存の予定と一致するシフトは追加されません。
- 登録済みの予定に対するシフトの変更・削除は自動では追従しません（必要に応じて手動で直します）。
- アプリ本体の連携と秘書ボット経由を同時に使うと、同じシフトが二重に登録される可能性があります。どちらか一方にしてください。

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
- Google カレンダー連携（v0.2.4）: 外部 SDK なし。JDK 17 標準の `java.net.http.HttpClient`（HTTPS）・`com.sun.net.httpserver.HttpServer`（`127.0.0.1` ループバック）・`MessageDigest` / `SecureRandom`（PKCE）と `kotlinx.serialization.json`、OAuth 2.0（PKCE S256 + ループバックリダイレクト）
- 共通モジュール `:shared`: Kotlin/JVM ライブラリ（`SalaryCalculator`・`ShiftTime`・`CalendarSyncPlanner`・`ShiftCsv`・`Palette`・共通モデル・フォーマッタ）
- テスト: JUnit 4、デスクトップ UI テストは Compose UI Test（`runDesktopComposeUiTest`）、カレンダー API／OAuth はモック HTTP とローカル HTTP サーバーで検証

## ディレクトリ構成

```text
shared/src/main/kotlin/com/terryblossom/openshiftboard/
  model/     ShiftLike・WorkplaceLike インターフェース、ShiftRecord・WorkplaceRecord
  domain/    給与計算（SalaryCalculator）・時刻計算（ShiftTime）・Google カレンダー同期計画（CalendarSyncPlanner）
  data/      CSV コーデック（ShiftCsv / CsvImport）・カラーパレット・ImportResult
  ui/        表示フォーマッタ（Formatters）
shared/src/test/kotlin/...   共通ロジックの単体テスト

desktop/src/main/kotlin/com/terryblossom/openshiftboard/desktop/
  Main.kt   エントリポイント（GUI / --mcp で分岐）
  BuildInfo.kt
  data/      JSON ローカル保存リポジトリ（DesktopRepository）・保存先解決
  calendar/  Google カレンダー連携（CalendarSyncModels・CalendarSyncStore・GoogleOAuthClient・GoogleCalendarApiClient・CalendarSyncService）
  mcp/       MCP サーバー（McpServer・McpToolSchemas・McpToolHandler・McpCli）
  ui/        カレンダー・シフト編集・職場管理・給与・設定（Google カレンダー連携を含む）・同期設計・テーマ・共通部品
desktop/src/test/kotlin/...  リポジトリテスト・MCP テスト・カレンダー同期／OAuth／API テスト・Compose UI テスト

docs/shiftboard-sync.md      将来の同期設計＋Google カレンダー連携の実装メモ（12章）
docs/desktop-calendar.png    カレンダー画面のスクリーンショット
```

## Windows 配布版の入手と起動（GitHub Release）

1. [Releases（v0.2.4）](https://github.com/Terry-Blossom/OpenShiftBoard/releases/tag/v0.2.4) から `OpenShiftBoard-0.2.4-windows-x64.zip` をダウンロードします（v0.2.4 の Release 公開前は、リポジトリの `./gradlew :desktop:createDistributable` で生成した `desktop/build/compose/binaries/main/app/OpenShiftBoard` を zip に固めて利用できます）。
2. 任意のフォルダ（例: `C:\Users\<user>\Apps\`）に展開すると `OpenShiftBoard\OpenShiftBoard.exe` ができます。
3. `OpenShiftBoard.exe` をダブルクリックすると GUI が起動します。MCP クライアントからは `OpenShiftBoard.exe --mcp` として起動します（登録方法は下記「MCP サーバー（AI 連携）」を参照）。

- zip には exe と同梱ランタイムが入っており、単体で動作します（JDK のインストールは不要）。
- Windows インストーラー版として `OpenShiftBoard-0.2.4.msi` も同じ Release に添付しています（v0.2.4 の Release 公開前は、リポジトリの `./gradlew :desktop:packageMsi` で生成した `desktop/build/compose/binaries/main/msi/OpenShiftBoard-0.2.4.msi` を利用できます）。
- データは既定で `%APPDATA%\OpenShiftBoard\data.json` に保存されます。Google カレンダー連携の設定（`calendar-sync.json`）とトークン（`calendar-oauth-token.json`）も同じフォルダに保存されます。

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
- `shared`: `CsvImportTest`（18件）— 6列シフト CSV の維持、シフトボード14列シフト CSV、勤務先 CSV、ヘッダー揺れ・別名・余剰列・空欄、カラー変換、不正行の行番号報告
- `shared`: `CalendarSyncPlannerTest`（33件）— 通常・翌日跨ぎ、メモあり／なし、職場削除済みの除外、NFKC・trim の正規化一致、オフセット違い（`Z` vs `+09:00`）の同一時刻、終日・キャンセル予定の無視、同バッチ内重複、冪等性、対象期間の範囲、0 件時の null、時刻変更（開始のみ・終了のみ・両方・翌日跨ぎ）→更新、シフト削除→削除（過去予定・同日の別職場は触らない）、完全一致スキップ、終日・タイトル不一致・他職場・キャンセル済みは触らない、同日複数予定の開始時刻一致優先・OSB 管理印優先・重複時の余剰削除、ドラフトと更新の `osb=1`、対象シフト 0 件＋`fromDate` の範囲返却と未来予定削除、`fromDate=null` の過去予定削除
- `desktop`: `DesktopRepositoryTest`（12件）— JSON 永続化・再読込・更新／削除・職場削除のカスケード・CSV インポート／エクスポート・勤務先 CSV の作成／更新・破損ファイルの退避・`syncFromDisk()`（別インスタンスが書いた `data.json` の取り込み、ファイル欠落時のメモリ維持、破損ファイルを変更しないこと）
- `desktop`: `McpServerTest`（10件）— `initialize` のプロトコル交渉、通知・エラー応答、`tools/list` の11ツール定義、職場 CRUD、シフト CRUD・フィルタ・検証、職場削除カスケード、給与集計、CSV 入出力（勤務先 CSV を含む）、stdio の改行区切り処理
- `desktop`: `McpCliTest`（2件）— `--mcp` / `--data-dir` 引数解析、`--data-dir` 指定時の MCP 実行と永続化
- `desktop`: `CalendarSyncStoreTest`（9件）— 既定オフ、設定・トークンの保存／再読込／削除、破損ファイルのフォールバック、アトミック上書き、`client_secret_*.json` の解析（`installed` / `web` / 不正 JSON / 欠落）
- `desktop`: `CalendarSyncServiceTest`（28件）— 無効時の通信ゼロ（手動・スケジューラ）、初回全件 POST、2 回目全件スキップ、新規シフトの差分追加、別インスタンス（MCP 相当）が同じ `data.json` に追加したシフトの取り込み（初回・同期後の追加）、API エラーの記録と回復、途中失敗後の冪等回復、期限切れトークンのリフレッシュ、`invalid_grant` での無効化と再認証メッセージ、`invalid_grant` 以外の更新エラーでのトークン保持と再試行、HTTP 401 での無効化、トークン／認証情報の欠落、0 件でも一覧取得して変更なし、状態遷移と連携解除、設定の正規化、自動反映スケジューラの起動時 1 回実行と停止、設定変更後の再スケジュールで起動時同期を繰り返さないこと、時刻変更の PATCH、シフト削除の DELETE、最後の 1 件削除（対象シフト 0 件）と二重削除しないこと、1 回の同期での追加／更新／削除／スキップ件数（`CalendarSyncResult`・`lastSyncSummary`）
- `desktop`: `GoogleOAuthClientTest`（11件）— PKCE 生成と S256 チャレンジ、認証 URL のパラメータ、認可コード交換・リフレッシュ、`invalid_grant` エラー、ループバック受信（成功・state 不一致拒否・access_denied・タイムアウト）、ループバック経由の認可フロー
- `desktop`: `GoogleCalendarApiClientTest`（14件）— ページネーションと予定解析、`extendedProperties.private` の読み取り、カレンダー ID の URL エンコード、POST 本文と `extendedProperties.private.osb="1"`（カスタム値も）、空説明の省略、PATCH が `start` / `end` / `extendedProperties.private` のみを送り `summary` / `location` / `description` を送らないこと、DELETE と 204／404／410 の扱い、401／403／500 の例外
- `desktop`: `DesktopAppUiTest`（6件）— 職場登録→シフト登録→カレンダー集計→給与・職場・設定画面（MCP 表示を含む）、シフト編集・削除・職場削除、CSV インポート結果ダイアログ（シフト／勤務先）、不正入力時のバリデーション、Google カレンダー連携セクションの表示・既定オフ・トグル／設定保存の永続化

## セキュリティ・プライバシー

- デスクトップ版は既定でネットワーク通信を行わず、データはローカルの JSON ファイルにのみ保存します。**Google カレンダー連携を有効にしたときだけ**、Google Calendar API への HTTPS 通信と、OAuth 認証時の `127.0.0.1` の一時ポート（ループバック）を使用します。
- Google カレンダー連携のスコープは `https://www.googleapis.com/auth/calendar.events`（予定の作成・閲覧・更新・削除に必要な最小権限）のみです。認証は PKCE S256 + ループバックリダイレクトで、`state` 不一致のコールバックは拒否します。
- クライアント ID／シークレットは `<データフォルダ>\calendar-sync.json`、トークンは `<データフォルダ>\calendar-oauth-token.json` に保存されます（POSIX ではトークンを `rw-------` に best-effort 設定）。**`client_secret_*.json` や認証情報・API キー・実データはリポジトリに含めず、コミットしないでください。**
- トークンが無効・失効した場合（`invalid_grant` / HTTP 401）は保存済みトークンを削除して再認証を促します。「連携を解除」で保存済みトークンを削除できます。
- MCP サーバーは標準入出力（stdio）のみで通信し、ポートを開きません。起動した AI クライアントはローカルデータの読み書きができるため、信頼できるクライアントのみ接続してください。

## 同期設計

クラウド同期・バックアップの将来設計と、v0.2.4 の Google カレンダー連携の実装メモ（OAuth・保存形式・対応付け・更新／削除・テスト）は [docs/shiftboard-sync.md](docs/shiftboard-sync.md) を参照してください。設定画面の「同期設計」からもアプリ内で閲覧できます。

## ライセンス

[MIT License](LICENSE)
