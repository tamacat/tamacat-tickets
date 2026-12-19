# 段階的な実装計画（tamacat-tickets）

全機能を一度に実装せず、**日常業務で使う主要機能から**段階的に実装する。
各フェーズの終わりに「Redmine 7.0.3 と同じ DB で相互に読み書きできる」ことを正解比較テストで確認してから次へ進む。

- ステータス: P0 完了（2026-11-28：T-001〜T-011 ✅）。P1 完了（2026-11-28：T-101〜T-113 ✅）。P2 完了（2026-12-08：T-201〜T-211 ✅）。P3 完了（2026-12-10：T-301〜T-309 ✅）
- 設計: [DESIGN.md](DESIGN.md)、互換仕様: [COMPATIBILITY.md](COMPATIBILITY.md)、未決事項: [ISSUES.md](ISSUES.md)

---

## 全体像

| フェーズ | テーマ | 利用者から見た到達点 |
|---|---|---|
| **P0** | 基盤 | 起動して Redmine の DB に接続し、ログインできる |
| **P1** | 閲覧と基本のチケット操作（MVP） | プロジェクト・チケットを見て、作成・更新・注記・添付ができる |
| **P2** | チーム利用に必要な機能 | Wiki・作業時間・バージョン・保存済みクエリ・一括操作で日常業務が回る |
| **P3** | 管理と通知 | 管理画面と通知メールがそろい、Redmine を止めて置き換えられる |
| **P4** | 連携・拡張 | REST API、S3、LDAP、パスキーなどで既存ツールと連携できる |
| P5 以降 | その他 | ニュース・フォーラム・文書・ガント・カレンダー・インポートなど要望順 |

**P1 が終わった時点で「Redmine と共存させて、主要操作は tamacat-tickets で行う」運用を試せる**ようにする。P3 の完了で Redmine を停止できる状態を目標にする。

---

## P0：基盤

| # | タスク | 流用元 / 備考 |
|---|---|---|
| T-001 ✅ | Maven マルチモジュール、CI（GitHub Actions）、SBOM | tamacat-monitor の pom.xml・workflow |
| T-002 ✅ | `tamacat-tickets-dao`（tamacat-monitor-dao をコピーし、H2 方言を追加） | コネクションプール、トランザクション |
| T-003 ✅ | 設定（環境変数 > ファイル、`*_FILE`）、tamacat-logging | tamacat-monitor-core `config` |
| T-004 ✅ | DB 初期化：Redmine 7.0.3 互換 DDL（MySQL / H2）+ `schema_migrations` + 初期データ（英語 / 日本語）の投入コマンド | `docs/reference` の DDL を元に |
| T-005 ✅ | スキーマ検査（`schema_migrations` の比較、参照専用モード） | DESIGN.md 4.2 |
| T-006 ✅ | `ttkt_*` 拡張テーブルの簡易マイグレーション | tamacat-monitor `store/migration` |
| T-007 ✅ | `RubyYaml`（Redmine の YAML サブセットの読み書き） | COMPATIBILITY.md 4 |
| T-008 ✅ | Web 基盤：Filter（セキュリティヘッダ、CSRF、i18n、認証）、JSON API の土台、JSP シェル、UI の雛形（当時は Cloudscape。2026-12-19 に Svelte へ移行） | tamacat-monitor-admin / -ui |
| T-009 ✅ | 認証：Redmine 方式のパスワード、ログイン・ログアウト、`must_change_passwd`、ロックアウト（拡張） | COMPATIBILITY.md 5.1 |
| T-010 ✅ | コンテナ：Dockerfile、compose（アプリ + MySQL + 検証用 Redmine 7.0.3） | tamacat-monitor `docker/` |
| T-011 ✅ | 正解比較テストの基盤（compat-test）：podman の Redmine 7.0.3 に対する DB 差分比較 | tamacat-monitor `GoldenMaster` |

**完了条件**：H2 と MySQL（Redmine が作った DB）の両方で起動し、Redmine のユーザーでログインできる。Redmine 7.0.3 以外のスキーマでは参照専用になる。

---

## P1：閲覧と基本のチケット操作（MVP）

| # | タスク | 備考 |
|---|---|---|
| T-101 ✅ | 権限判定（ロール・メンバー・組み込みロール・モジュール・公開 / 非公開プロジェクト・`issues_visibility`・非公開チケット） | DESIGN.md 5.1、C-03 |
| T-102 ✅ | マスタの読み込み：トラッカー、ステータス、優先度、カテゴリ、バージョン、カスタムフィールド | 参照のみ |
| T-103 ✅ | プロジェクト一覧・概要（メンバー、トラッカー別件数、サブプロジェクト） | |
| T-104 ✅ | チケット一覧：既定クエリ + 主要フィルター（ステータス・トラッカー・担当者・優先度・バージョン・期日・件名）、並べ替え、ページ分割、サーバー側処理 | 保存済みクエリの**読み込み**も対応 |
| T-105 ✅ | チケット詳細：属性、カスタムフィールド、説明、履歴（ジャーナル）、子チケット、関連、ウォッチャー、添付 | |
| T-106 ✅ | チケット作成・編集：ワークフロー（遷移・項目権限）、トラッカーの有効項目、カスタムフィールド、ジャーナル生成、`lock_version`、親子（ネストセット）、親の再計算 | DESIGN.md 5.2、C-01 / C-05 / C-06 |
| T-107 ✅ | 注記（非公開注記を含む）、注記の編集 | |
| T-108 ✅ | 添付ファイル：アップロード（2 段階）・ダウンロード・削除、`AttachmentStorage` SPI と **local** 実装 | DESIGN.md 5.6 |
| T-109 ✅ | テキスト整形：CommonMark + サニタイズ + 基本の Redmine 記法（`#123`、`[[Wiki]]`、`attachment:`）、プレビュー。Textile はエスケープ表示 | C-07 |
| T-110 ✅ | ウォッチャー（追加・削除、作成者の自動ウォッチ）、関連（追加・削除） | |
| T-111 ✅ | マイアカウント（表示名・言語・タイムゾーン・パスワード変更・API キーの表示 / 再生成） | `user_preferences.others` を保持して書き戻す |
| T-112 ✅ | 2 段階認証（TOTP）の**検証**（Redmine で設定済みのユーザーがログインできる） | 設定画面は P3 |
| T-113 ✅ | 相互運用テスト：P1 の各操作で Redmine と DB 差分が一致、相互に表示できる | compat-test |

**完了条件**：Redmine と同じ DB を共有した状態で、チケットの作成・更新・注記・添付を tamacat-tickets で行い、Redmine の画面で同じ内容が見える（逆も同じ）。

**P1 で作らないもの**：Wiki の編集、作業時間、一括操作、クエリの保存、管理画面、メール通知（通知は Redmine 側に任せる）。

---

## P2：チーム利用に必要な機能

| # | タスク | 備考 |
|---|---|---|
| T-201 ✅ | Wiki：表示・編集・版の履歴・差分・名前変更（リダイレクト）・親ページ・添付・保護、`gzip` 版の読み書き | DESIGN.md 5.4 |
| T-202 ✅ | マクロ：`{{toc}}`、`{{child_pages}}`、`{{include}}`、`{{collapse}}`、`{{thumbnail}}` など主要なもの | |
| T-203 ✅ | 作業時間：記録・一覧・集計（レポート）、作業分類、`time_entries_visibility` | |
| T-204 ✅ | バージョン・ロードマップ（進捗、関連チケット）、カテゴリの管理 | プロジェクト設定はバージョン・カテゴリのタブのみ（残りは T-208） |
| T-205 ✅ | クエリ：保存・編集・公開範囲（`visibility`、`queries_roles`）、全フィルター演算子、グループ化、合計 | C-09。`any_searchable` は T-207、列の選択とカスタムフィールドでのグループ化は後で |
| T-206 ✅ | 一括操作（コンテキストメニュー：ステータス・担当者・バージョンの一括変更、一括削除） | チケットの削除の連鎖（C-06）。一括編集の画面とコピーは後で |
| T-207 ✅ | 活動（Activity）、検索（チケット・Wiki・注記） | DESIGN.md 5.14。検索は LIKE（全文索引は後で）。`any_searchable` フィルターも。ニュース・文書・フォーラムは P5 |
| T-208 ✅ | プロジェクト設定（メンバー、モジュール、トラッカー、カテゴリ、バージョン）、サブプロジェクトとメンバーの継承 | C-08、DESIGN.md 5.15。プロジェクトの作成・識別子の変更は T-302、作業分類・リポジトリ・フォーラムのタブは後で |
| T-209 ✅ | チケットのコピー・移動、`precedes` による日付の自動調整 | DESIGN.md 5.16。日付の自動調整は T-106 / T-110 で済み。一括コピーは後で |
| T-210 ✅ | CSV エクスポート（チケット・作業時間） | DESIGN.md 5.17。PDF と作業時間レポートの CSV は対象外 |
| T-211 ✅ | 画像のサムネイル、添付のインライン表示 | DESIGN.md 5.18。サムネイルは ImageIO（WebP・AVIF は元画像、PDF は対象外） |

**完了条件**：小規模チームが Redmine の画面を開かずに日常業務（チケット・Wiki・工数）を回せる。

---

## P3：管理と通知（Redmine の置き換え）

| # | タスク | 備考 |
|---|---|---|
| T-301 ✅ | 管理画面：ユーザー・グループ・ロールと権限・トラッカー・ステータス・ワークフロー・カスタムフィールド・選択肢の値・設定 | ワークフロー編集は表形式。DESIGN.md 5.19。LDAP・プラグイン・Webhook の管理は対象外 |
| T-302 ✅ | プロジェクトの作成・アーカイブ・閉鎖・削除（削除はバックグラウンドで連鎖削除） | DESIGN.md 5.20。管理画面の「プロジェクト」も追加 |
| T-303 ✅ | 通知メール（チケット作成・更新、Wiki、宛先決定規則、`no_self_notified`）、SMTP 設定、送信キュー | C-10、ISSUES.md Q-06、DESIGN.md 5.21。ニュース・文書・フォーラムの通知とセキュリティ通知は後で |
| T-304 ✅ | パスワード再設定（`recovery`）、自己登録（`register`）、アカウント有効化 | DESIGN.md 5.22。LDAP のその場登録と「アカウント情報を送る」は後で |
| T-305 ✅ | 2 段階認証の設定・解除・バックアップコード、`twofa_required` | DESIGN.md 5.23。設定変更の管理者向けセキュリティ通知も |
| T-306 ✅ | Textile の HTML 変換（自前のサブセット） | C-11。Redmine 同梱の RedCloth3 を移植、DESIGN.md 5.5 |
| T-307 ✅ | 監査ログ（拡張）、管理者向けの状態画面（スキーマ検査、ストレージ、メールキュー） | DESIGN.md 5.24。`ttkt_audit_log`（V003） |
| T-308 ✅ | 運用ドキュメント：Redmine からの切り替え手順と、Redmine への戻し手順 | [OPERATIONS.md](OPERATIONS.md) |
| T-309 ✅ | 脆弱性診断・負荷試験 | [SECURITY.md](SECURITY.md)・[LOADTEST.md](LOADTEST.md)（tamacat-monitor と同じ方法。Redmine 7.0.3 と比較） |

**完了条件**：Redmine を停止しても運用でき、いつでも Redmine 7.0.3 に戻せる。

---

## P4：連携・拡張

| # | タスク | 備考 |
|---|---|---|
| T-401 | Redmine 互換 REST API（JSON）：issues、projects、users/current、time_entries、wiki、uploads、attachments、マスタ類、memberships、versions | DESIGN.md 5.9、C-12。✅（2026-12-10） |
| T-402 ✅ | S3 互換ストレージ（`tamacat-tickets-storage-s3`、SigV4 自前。MinIO のイメージが取得できないため RustFS・VersityGW・SeaweedFS で検証）、local ⇔ S3 の移行ツール `S3Copy` | DESIGN.md 5.6、OPERATIONS.md 7 |
| T-403 ✅ | パスキー（パスキーだけのサインイン、2 段階目、個人設定での管理、管理者による削除） | tamacat-monitor `security.webauthn` を流用。DESIGN.md 5.7 |
| T-404 ✅ | LDAP 認証（`auth_sources`、JNDI）：サインイン、その場登録（作れないときは登録画面）、管理画面（一覧・作成・編集・削除・接続テスト）、ユーザーの認証方式、候補の検索 | DESIGN.md 5.7。OpenLDAP と Redmine 7.0.3 で確認 |
| T-405 ⏭ | Atom フィード（`feeds` トークン） | 見送り（2026-12-11）。URL のトークンだけで読める入口を増やさないため。必要なら Redmine を使う |
| T-406 ⏭ | PostgreSQL 対応（方言・正解比較） | 見送り（2026-12-11）。要望があれば再開 |
| T-407 ✅ | ステートレスなセッション（署名付きトークン、JWT HS256）：スティッキーセッションなしの負荷分散、再起動してもサインインが続く。tamacat-monitor T-108 と同じ方式 | DESIGN.md 5.7、OPERATIONS.md 8 |
| T-408 ✅ | ロードバランサーの後ろでの接続元（`TTKT_SECURITY_TRUSTED_PROXIES`、CIDR 可、tamacat-httpd の `RewriteXFFHeaderFilter`）。tamacat-monitor T-109 と同じ | OPERATIONS.md 8、SECURITY.md |

---

## P5：要望のあった機能

| # | タスク | 備考 |
|---|---|---|
| T-501 ✅ | リアクション：チケットと注記（Redmine 7.0.3 の `reactions`、設定 `reactions_enabled`）。押す・取り消す・押した人の一覧（`users_visibility` に従う） | 対象は Issue・Journal（ニュース・フォーラムは未実装のため対象外） |
| T-502 ✅ | チケットのインポート（CSV）：アップロード → 設定（区切り文字・囲み文字・文字コード・日付の形式）→ 列の対応付け → 実行と結果。権限 `import_issues`。Redmine の `imports`・`import_items` を使う | ファイルはサーバーに置かず、ブラウザーが手順ごとに送る（5 MiB まで、10 秒ずつ実行） |
| T-503 ✅ | 作業時間のインポート（CSV）。権限 `import_time_entries` | T-502 の仕組みを使う（共通部分は `ImportSupport`） |
| T-504 ✅ | ユーザーのインポート（CSV、管理者） | T-502 の仕組みを使う。アカウント情報のメールは送らない（パスワードが平文で残るため） |

## P6：Redmine の残りの機能（要望順）

Redmine 7.0.3 の既存のテーブルとプロジェクトのモジュール（`enabled_modules`）・権限をそのまま使う。各タスクで、活動・検索・通知メール・REST API（Redmine にあるもの）も合わせて対応する（P2 の活動・検索で後回しにしたもの）。

| # | タスク | 備考 |
|---|---|---|
| T-601 ✅ | ニュース（`news`・`comments`、モジュール `news`）：一覧（全体・プロジェクト）・表示・作成・編集・削除・コメント・添付・ウォッチ。活動・検索・通知メール（`news_added`・`news_comment_added`）・REST（`/news.json`）。プロジェクトの概要に最新のニュース | 権限 `view_news`・`manage_news`・`comment_news` |
| T-602 ✅ | フォーラム（`boards`・`messages`、モジュール `boards`）：フォーラムの管理（プロジェクトの設定、並べ替え、親子）・スレッド一覧・表示・投稿・返信・引用・編集・削除・固定・ロック・ウォッチ・添付。活動・検索・通知メール（`message_posted`） | 権限 `view_messages`〜`manage_boards`（9 つ）。カウンター列（`topics_count` など）を Redmine と同じに保つ |
| T-603 ✅ | 文書（`documents`、モジュール `documents`、列挙 `DocumentCategory`）：一覧（カテゴリ・日付・題名・作成者でのまとめ）・表示・作成・編集・削除・添付。活動・検索・通知メール（`document_added`・`attachments_added`）。管理画面の列挙に文書のカテゴリ | 権限 `view_documents`・`add_documents`・`edit_documents`・`delete_documents` |
| T-604 ✅ | ファイル（モジュール `files`。プロジェクトかバージョンに付いた添付）：一覧（バージョンごと、ダウンロード数・ダイジェスト）・アップロード。活動・通知メール（`file_added`）・REST（`/projects/{id}/files.json`） | 権限 `view_files`・`manage_files`。保存先は T-402 の仕組み（local / S3） |
| T-605 ✅ | カレンダー（モジュール `calendar`）：月ごとのチケットの開始日・期日とバージョンの期日。チケット一覧と同じ絞り込み（保存したクエリも） | 読むだけ。権限 `view_calendar` |
| T-606 ✅ | ガントチャート（モジュール `gantt`）：チケットとバージョンの期間・進捗・関連（先行・後続）、チケット一覧と同じ絞り込み、月数・開始月の指定 | 読むだけ（Redmine と同じく画面からの日付の変更はしない）。PDF・PNG の書き出しはしない。権限 `view_gantt` |
| T-607 ✅ | リポジトリ（閲覧のみ、モジュール `repository`）：DB にある `changesets`・`changes` の一覧と表示、チケットに関係するリビジョン、活動・検索 | ファイルの閲覧・差分・取り込み（`fetch_changesets`）は SCM のコマンドが要るため Redmine に残す。リポジトリの設定も Redmine で行う。権限 `view_changesets` |
| T-608 ⏸ | Webhook（Redmine 7.0 の `webhooks`・`projects_webhooks`、権限 `use_webhooks`）：個人設定での登録（URL・イベント・プロジェクト・秘密鍵）、チケット・ニュース・作業時間・バージョンのイベントで JSON を POST（`X-Redmine-Signature-256`）。送信はメールと同じくキューで非同期 | 保留（2026-12-18）。要望があれば再開。**SSRF 対策**が要（Redmine と同じく接続先の IP を検査し、内部のアドレスを既定で拒否する）。ペイロードは Redmine と比較する |
| T-609 ⏸ | メールの受信（`MailHandler`）：返信の注記の追加とチケットの作成。IMAP / POP3 の取り込み（定期実行）か、受け取ったメールを渡すエンドポイント（`mail_handler`、API キー） | 保留（2026-12-18）。要望があれば再開。実装するかを着手前に決める（攻撃面が増える。Redmine の rake タスクで代わりになる。OPERATIONS.md 2） |
| T-610 ⏸ | OAuth2（Redmine 6 以降の Doorkeeper、`oauth_applications`・`oauth_access_grants`・`oauth_access_tokens`）：管理画面でのアプリケーションの登録、認可コード（Redmine と同じくこのフローだけ。PKCE も受ける）、トークンでの REST API の利用、利用者による許可の取り消し | 保留（2026-12-18）。要望があれば再開（候補はトークンの確認だけ：Redmine が発行したトークンを REST API で受け付け、アプリの登録と許可は Redmine に残す）。実装するかを着手前に決める。Redmine のトークンと互換（秘密鍵は BCrypt でハッシュ）。スコープは Redmine の権限 |

**完了条件**：上のモジュールを有効にしたプロジェクトを、Redmine に戻らずに使える（T-607 は決めた範囲で。T-608〜T-610 は保留）。OPERATIONS.md の「なし」の表から該当の行が消える。

## P7 以降
未定（要望があれば追加）。

---

## フェーズ共通の進め方
1. 実装前に、そのフェーズの「要確認」項目（COMPATIBILITY.md 10）を検証環境で確かめ、COMPATIBILITY.md に追記する。
2. 実装と単体テスト（H2）。
3. 正解比較テスト（Redmine 7.0.3 + MySQL）で DB 差分が一致することを確認する。
4. 相互運用テスト（tamacat-tickets で作ったデータを Redmine で開く、逆も）。
5. ISSUES.md のタスクを完了にし、決定事項を記録する。
