# OpenShiftBoard 同期設計（将来拡張）

このドキュメントは、OpenShiftBoard の MVP 後に追加するクラウド同期・バックアップ・複数端末対応の設計方針をまとめたものです。MVP ではネットワーク通信を行わず、Android は Room ローカル DB と CSV 入出力（SAF）、デスクトップ版はローカル JSON ファイルと CSV 入出力（ファイルダイアログ）だけで完結します。

## 1. 現状（MVP スコープ）

- データは端末内のローカルストレージ（Android: Room データベース `openshiftboard.db` / デスクトップ: `%APPDATA%\OpenShiftBoard\data.json`）にのみ保存する。
- 権限はインターネットアクセスを含まず、外部送信は一切行わない。
- バックアップ／移行は設定画面の CSV エクスポート・インポートで手動実施する。
- CSV 形式: `date,workplace,start,end,break_minutes,notes`（UTF-8、RFC 4180、エクスポートは BOM 付き CRLF）。
- 同期は未実装。この文書は将来の設計であり、現時点で同期機能は存在しない。

## 2. 設計原則

- ローカルファースト: オフラインでも全機能が動作し、同期は後から追いつく。
- ユーザー同意ベース: クラウド保存は明示的なオプトインとし、既定では無効にする。
- 暗号化: 同期ファイルは端末上で暗号化してから送信し、サーバーやクラウドには平文を置かない。
- 可搬性: 特定クラウドに依存せず、ファイル同期・WebDAV・自前 API を差し替え可能にする。
- 監査可能性: 削除は物理削除ではなくトゥームストーンとして記録し、複数端末に伝播させる。

## 3. データモデル拡張（スキーマ v2 案）

MVP のテーブルに同期用メタデータを追加する。

- `uuid`（TEXT, UNIQUE）: 端末をまたいで安定する ID。既存行は移行時に採番する。
- `updated_at`（INTEGER）: 更新時刻（エポックミリ秒、UTC）。
- `deleted_at`（INTEGER, NULL）: 論理削除の時刻。NULL なら有効。
- `device_id`（TEXT）: 最後に更新した端末 ID。
- `revision`（INTEGER）: 端末内の単調増加リビジョン（デバッグ・差分計算用）。

対象テーブル: `workplaces` / `shifts`。`shifts.workplace_id` は将来 `workplace_uuid` を参照する形に寄せ、CSV インポート時は職場名で解決した ID を UUID に変換する。

```text
sync_envelope (JSON, gzip, AES-GCM)
  version: 1
  deviceId: "android-<uuid>"
  exportedAt: 1767000000000
  sinceRevision: 42
  workplaces: [ { uuid, name, colorArgb, baseHourlyRate, nightPremiumPercent, transportAllowance, payPeriodCloseDay, updatedAt, deletedAt, deviceId, revision } ]
  shifts:     [ { uuid, workplaceUuid, dateEpochDay, startMinute, endMinute, breakMinutes, notes, updatedAt, deletedAt, deviceId, revision } ]
```

## 4. 同期トランスポート候補

### 案 A: ファイルベース同期（推奨・第 1 段階）

- ユーザーが選んだフォルダ（Google Drive / OneDrive / iCloud Drive / Syncthing 等）へ、暗号化済みスナップショット `openshiftboard-sync-v1.enc` を保存する。
- Android の Storage Access Framework（`ACTION_OPEN_DOCUMENT_TREE`）でフォルダを一度だけ選択し、永続 URI 権限を保持する。
- 同期実行は WorkManager の定期実行または手動ボタン。変更があれば「エクスポート→クラウド同期→再読込」の順で行う。
- 利点: サーバー不要、アカウント管理不要、オフラインでも動く。欠点: 同時編集のリアルタイム性はない。

### 案 B: WebDAV / 自前サーバー同期（第 2 段階）

- エンドポイント例: `GET /sync/snapshot`、`POST /sync/push`、`GET /sync/changes?since=<revision>`。
- 認証は OAuth 2.0 PKCE または API トークン。トークンは Android Keystore で保護したストレージに保存し、リポジトリやログへは絶対に出さない。
- ペイロードは案 A と同じ暗号化エンベロープを再利用する。

### 案 C: マネージドバックエンド（非目標）

- アカウント・課金・共有機能を伴う中央集権型バックエンドは MVP の対象外とし、必要になった場合も別プロジェクトとして扱う。

## 5. 同期アルゴリズム（第 1 段階）

1. ローカル DB の変更を検知し、`revision` を採番してアウトボックスに記録する。
2. 同期開始時、前回同期以降の変更（upsert とトゥームストーン）をエンベロープにまとめる。
3. リモートの最新スナップショットを取得・復号し、ローカルとマージする。
4. マージ結果をローカル DB に反映し、新しいスナップショットを書き戻す。
5. 通信失敗時は指数バックオフで再試行し、ユーザーには「未同期の変更があります」と表示する。

## 6. 競合解決

- レコード単位の Last-Write-Wins を基本とする。比較キーは `updated_at`、同時刻の場合は `device_id` の辞書順で決定する。
- 削除は `deleted_at` 付きトゥームストーンとして保持し、活着レコードより優先する（削除が勝つ）。
- 職場とシフトの参照整合性: 職場が論理削除された場合、紐づくシフトも同一トランザクションでトゥームストーン化する。
- 異なる職場に同名が存在し得るため、マージは名前ではなく `uuid` で行う。
- 自動マージで解決できない場合は、ローカルを正としてバックアップコピー（`conflict-<timestamp>`）を作成し、後からユーザーが選べるようにする。

## 7. セキュリティ・プライバシー

- 同期ファイルは AES-256-GCM で暗号化する。鍵導出はユーザーのパスフレーズから Argon2id または PBKDF2-HMAC-SHA256 で行い、ソルトと nonce はファイルヘッダーに保存する。
- パスフレーズ・トークン・暗号鍵はソースコード、CSV、仕様書、ログに書かない。端末内では Android Keystore 連携の暗号化ストレージに保存する。
- クラウドへの送信前に、送信先・保存形式・削除方法を設定画面で明示し、同意を得る。
- ログには氏名・職場名・シフト時刻などの個人情報を出力しない。

## 8. 移行計画

- M0（完了・本 MVP）: Room ローカル DB（Android）／JSON ローカル保存（デスクトップ）、CSV エクスポート／インポート、同期設計文書。
- M1: スキーマ v2 への Room マイグレーション（UUID・更新時刻・トゥームストーン追加）、暗号化 JSON スナップショットの書き出し／読み込み、CSV との相互変換テスト。
- M2: SAF フォルダ選択によるファイル同期、WorkManager による定期同期、設定画面の同期 UI、失敗時のリトライと状態表示。
- M3: WebDAV / 自前 API 対応、複数端末での競合テスト、差分同期の最適化。

## 9. テスト方針

- マージ関数を純 Kotlin として切り出し、LWW・トゥームストーン・同時更新・削除と編集の競合を単体テストで網羅する。
- 暗号化エンベロープのラウンドトリップ、改ざん検知、誤パスフレーズ拒否をテストする。
- Room マイグレーションテスト（`MigrationTestHelper`）で v1 → v2 のデータ保持を確認する。
- CSV インポートと同期スナップショットの双方から同じシフト集合が得られることを結合テストで確認する。

## 10. 非目標（現時点）

- リアルタイム共同編集、ユーザー間でのシフト共有、給与の自動計算確定、勤務先システムとの API 連携。
- クラウドベンダー固有の SDK 依存（ファイル同期で代替可能な範囲は SAF を優先する）。
