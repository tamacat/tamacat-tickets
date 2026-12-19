# Redmine 7.0 データ互換仕様

Redmine 7.0.3 の検証環境（podman、MySQL 8.4）で 2026-11-27 に確認した、tamacat-tickets が守るべき保存形式をまとめる。
「確認済み」は検証環境の実データまたは計算で一致を確かめたもの、「要確認」は実装前に正解比較テストで確かめるもの。

- 検証環境の作り方とサンプルデータ: [reference/README.md](reference/README.md)
- テーブル定義（MySQL、`mysqldump --no-data`）: [reference/redmine-7.0.3-schema-mysql.sql](reference/redmine-7.0.3-schema-mysql.sql)
- `schema_migrations` 一覧（327 件）: [reference/redmine-7.0.3-schema_migrations.txt](reference/redmine-7.0.3-schema_migrations.txt)

---

## 1. 環境

| 項目 | 値 |
|---|---|
| Redmine | 7.0.3（公式イメージ `docker.io/library/redmine:7.0.3`、2026-11-24） |
| Rails / Ruby | Rails 8.1.4 / Ruby 4.0.10 |
| DB | MySQL 8.4、`utf8mb4` / `utf8mb4_0900_ai_ci`、InnoDB |
| テーブル数 | 60（`schema_migrations`、`ar_internal_metadata` を含む） |
| 外部キー | 4 つだけ（`oauth_access_grants` / `oauth_access_tokens` → `users`、`oauth_applications`）。ほかは参照整合性をアプリが守る |
| 最新マイグレーション | `20260520164915_add_private_by_default_to_trackers` |

### 1.1 Redmine 6.x → 7.0 で増えた主なもの（2024 年以降のマイグレーション）
| マイグレーション | 内容 | tamacat-tickets での扱い |
|---|---|---|
| `20240213101801_add_queries_description` | `queries.description` | Phase 1 で対応 |
| `20241007144951_change_text_formatting_from_markdown_to_common_mark` | `text_formatting` の `markdown` を `common_mark` に | `common_mark` を標準とする |
| `20241103150135_change_settings_value_limit` | `settings.value` の長さ | — |
| `20241213003659_add_unique_index_to_projects_identifier` | `projects.identifier` の一意索引 | 作成時の重複チェック |
| `20250423065135_create_reactions` | `reactions`（いいね） | T-501（チケットと注記） |
| `20250611092155_create_doorkeeper_tables` / `enable_pkce` | OAuth2 プロバイダ（`oauth_*`） | 対象外（触らない） |
| `20251007073256_create_webhooks` | `webhooks`、`projects_webhooks` | 対象外（触らない） |
| `20260319170822_add_index_to_users_login` | `users.login` の索引 | ログイン検索 |
| `20260520164915_add_private_by_default_to_trackers` | `trackers.private_by_default` | Phase 1 で対応（新規チケットの非公開の初期値） |

---

## 2. 全般

### 2.1 日時（確認済み）
- `created_on` などは **UTC** で保存される（コンテナの時刻と一致）。
- 列の型が混在する：`datetime`（21 列）、`datetime(6)`（12 列）、`timestamp`（15 列。`issues.created_on` / `updated_on`、`users`、`projects`、`attachments`、`tokens`、`settings` など）。
- `timestamp` は MySQL のセッションタイムゾーンで変換されるため、**JDBC のセッションタイムゾーンを UTC に固定する**。
- 日付（`date` 型：`start_date`、`due_date`、`spent_on`、`effective_date`）はタイムゾーンを持たない。

### 2.2 真偽値・空値
- 真偽は `tinyint(1)`（0 / 1）。
- 文字列の空は `''` と NULL が列ごとに使い分けられている（例：`users.language` は `''`、`issues.description` は NULL 可）。新規作成時は Redmine が入れる値に合わせる（要確認：主要テーブルの全列の既定値を正解比較で確認）。

### 2.3 単一テーブル継承（`type` 列）
| テーブル | `type` の値 |
|---|---|
| `users` | `User`、`Group`、`GroupAnonymous`、`GroupNonMember`、`AnonymousUser` |
| `custom_fields` | `IssueCustomField`、`ProjectCustomField`、`UserCustomField`、`GroupCustomField`、`TimeEntryCustomField`、`VersionCustomField`、`DocumentCategoryCustomField`、`IssuePriorityCustomField`、`TimeEntryActivityCustomField`、`DocumentCustomField` |
| `enumerations` | `IssuePriority`、`TimeEntryActivity`、`DocumentCategory`（プロジェクト別の上書きは `project_id` と `parent_id`） |
| `queries` | `IssueQuery`、`ProjectQuery`、`TimeEntryQuery`、`UserQuery`、`ProjectAdminQuery` |
| `workflows` | `WorkflowTransition`、`WorkflowPermission` |
| `repositories` | `Repository::Git` など（対象外） |

### 2.4 ポリモーフィック関連
`*_type` に Ruby のクラス名を入れる：`journals.journalized_type = 'Issue'`、`attachments.container_type`（`Issue`、`WikiPage`、`Project`、`Version`、`Document`、`Message`、`News`、`Journal`）、`custom_values.customized_type`（`Issue`、`Project`、`Principal`、`TimeEntry`、`Version` ...）、`watchers.watchable_type`、`reactions.reactable_type`。

### 2.5 ユーザーの表示名（`user_format`、7.0.3 のソース `User::USER_FORMATS` で確認）

| 値 | 表示（名 太郎、姓 山田、ログイン taro） | 並び順 |
|---|---|---|
| `firstname_lastname`（既定） | 太郎 山田 | 名、姓、id |
| `firstname_lastinitial` | 太郎 山. | 名、姓、id |
| `firstinitial_lastname` | 太. 山田 | 名、姓、id |
| `firstname` | 太郎 | 名、id |
| `lastname_firstname` | 山田 太郎 | 姓、名、id |
| `lastnamefirstname` | 山田太郎 | 姓、名、id |
| `lastname_comma_firstname` | 山田, 太郎 | 姓、名、id |
| `lastname` | 山田 | 姓、id |
| `username` | taro | ログイン、id |

- 未知の値は既定の形式。グループと匿名ユーザーの名前は `lastname` にあり、形式によらない。
- チケット・作業時間の一覧の並び替えとグループ化は上の列の順（`User.fields_for_order_statement`）。ウォッチャー、プロジェクト設定のメンバーなどユーザーとグループの一覧は `type DESC`、上の列、`lastname`、id（`Principal.fields_for_order_statement`）。
- 選択肢（担当者、カテゴリの担当者、作業時間のユーザーなど）と概要のメンバーは、ユーザー、グループの順で、それぞれ表示名の順（`Principal#<=>`。英字の大文字と小文字だけを区別しない。`UserNames.byName`）。
- 名前が空で表示するものがないときはログインを表示する（tamacat-tickets 独自。Redmine は空のまま表示する）。
- 実装は `org.tamacat.tickets.user.UserNames` の 1 か所（画面、CSV、REST API、メール）。

---

## 3. 組み込みデータ（初期データ投入直後、確認済み）

`rake db:migrate`（マイグレーションが作るもの）と `rake redmine:load_default_data`（言語別）の後に DB にある行。英語と日本語の 2 つの新規 DB を作って比べたところ、**違いは表示名（28 個）だけ**で、ID・権限・ワークフロー・YAML は同じだった（2026-11-27）。tamacat-tickets はこの 185 行を同梱して投入する（`tamacat-tickets-core` の `db/redmine/7.0.3/default-data.sql`、ROADMAP T-004）。

| 項目 | 内容 |
|---|---|
| `users` id=1 | `admin`（"Redmine" "Admin"、パスワード `admin`、`must_change_passwd = 1`、`mail_notification = all`）。マイグレーションが作る |
| `email_addresses` | admin の `admin@dummy.invalid`（`is_default = 1`、`notify = 1`） |
| `users` id=2〜4 | `GroupAnonymous`（lastname "Anonymous users"）、`GroupNonMember`（"Non member users"）、`AnonymousUser`（"Anonymous"、status=0） |
| `roles` id=1 / 2 | 組み込みロール `Non member`（builtin=1）、`Anonymous`（builtin=2）。`position = 0`。名前は英語のまま。マイグレーションが作る |
| `roles` id=3〜5 | 管理者・開発者・報告者（`load_default_data` の言語で名前が変わる） |
| `trackers` | 3（バグ・機能・サポート） |
| `issue_statuses` | 6 |
| `workflows` | 144 行（トラッカー × ロール × 遷移） |
| `enumerations` | 優先度 5（`position_name`：lowest / default / high3 / high2 / highest、既定は「通常」）、文書カテゴリ 2、作業分類 2 |
| `queries` | 既定の公開クエリ 7 件（`user_id = 0`、`visibility = 2`）。日本語でも id=6 は "My bookmarks" のまま |
| `settings` | 5 行。マイグレーションが入れる `default_notification_option = only_assigned`、`text_formatting = common_mark`、`wiki_tablesort_enabled = 0`、`default_issue_start_date_to_creation_date = 0`（`updated_on` は NULL）と、`load_default_data` が入れる `default_projects_tracker_ids`（YAML） |
| `ar_internal_metadata` | `environment = production` の 1 行 |

組み込みユーザー・ロールは ID ではなく `type` / `builtin` で探す。

- **注意（Rails 8.1）**：`db/schema.rb` があると、空の DB への `rake db:migrate` はマイグレーションを実行せずにスキーマを読み込むため、admin・組み込みロール・設定の行が作られない（`schema_migrations` は 327 件そろうが、`ar_internal_metadata` に `schema_sha1` が増える）。公式イメージは初回起動後に `schema.rb` を残すので、正解データを作るときは `schema.rb` を退避する（[reference/README.md](reference/README.md)）。

---

## 4. シリアライズされた列（YAML、確認済み）

Ruby の Psych が出力する形。Java 側の `RubyYaml` はこれと**同じ文字列を出力**する（T-007 で実装。Psych との比較方法は DESIGN.md 4.3）。

確認済みの細かい規則（Psych 5.3 / libyaml 0.2.5）：
- `nil` は値なし（`key:`、`-`、文書全体なら `---`）。空文字は `''`。
- 数字・`true`・`yes`・`null`・日付などに見える文字列は `'1'` のように単一引用符。記号で始まる文字列（`=`、`*`、`:a`、`-`）と `y` / `n` は二重引用符。
- 改行を含む文字列は `|-`（末尾の改行が 1 つなら `|`、2 つ以上なら `|+`）。ただし改行の前後に空白があるものは二重引用符。
- 80 桁を超えた最初の空白で折り返す（続きは 2 字下げ）。日本語のように空白がない文字列は折り返さない。
- TAB、U+0085、U+FEFF、U+FFFF を超える文字（絵文字）は二重引用符の中でエスケープされる。U+2028 / U+2029 は改行として扱われる。
- キーは 128 バイト以下で改行を含まなければ `key: value`、そうでなければ `? key` / `: value`。

### 4.1 `roles.permissions`：シンボルの配列
```yaml
---
- :view_issues
- :add_issues
- :add_issue_notes
```
Redmine の読み込みは「`:` に続く識別子を全部拾う」緩い方式（`str.scan(/:([a-z0-9_]+)/)`）。

### 4.2 `roles.settings`：文字列キーのハッシュ
```yaml
---
permissions_all_trackers:
  view_issues: '0'
permissions_tracker_ids:
  view_issues:
  - '1'
```

### 4.3 `queries`
```yaml
# filters：キーは文字列、内側のキーはシンボル
---
status_id:
  :operator: o
  :values:
  - ''
assigned_to_id:
  :operator: "="
  :values:
  - me
# column_names：シンボルの配列
---
- :tracker
- :status
- :subject
# sort_criteria：[列, 方向] の配列
---
- - id
  - desc
# options（TimeEntryQuery の例）
---
:totalable_names:
- :hours
```
- `"="` は引用される（Psych は `=` 単独を引用する）。`o`、`me` は引用されない。`''` は空文字。
- `visibility`：0 = 自分だけ、1 = 指定ロール（`queries_roles`）、2 = 公開。`user_id = 0` は組み込み。

### 4.4 `settings.value`
- シリアライズ対象の設定だけ YAML（例：`default_projects_tracker_ids` → `---\n- '1'\n- '2'\n- '3'\n`）。それ以外はただの文字列（`common_mark`、`0` / `1`）。
- どの設定がシリアライズ対象かは Redmine の `config/settings.yml` の `serialized: true` に従う（tamacat-tickets 側で一覧を持つ。要確認：全設定の一覧を抽出して表にする）。

### 4.5 `user_preferences.others`：シンボルキーのハッシュ
```yaml
---
:no_self_notified: '1'
:auto_watch_on:
- issue_created
- issue_contributed_to
:my_page_layout:
  left:
  - issuesassignedtome
  right:
  - issuesreportedbyme
:my_page_settings: {}
:recently_used_project_ids: '1'
:comments_sorting: desc
```
- 空のハッシュは `{}`。tamacat-tickets が知らないキーは**保持したまま**書き戻す。

### 4.6 `custom_fields.possible_values`
```yaml
---
- A社
- B社
```
日本語はそのまま（エスケープしない）。`format_store` はハッシュ（`!ruby/hash:ActiveSupport::HashWithIndifferentAccess` のタグが付くことがある。要確認）。

### 4.7 `imports.settings`：文字列キーのハッシュ（T-502、確認済み）
```yaml
---
separator: ","
newline: "\r\n"
wrapper: "\""
encoding: UTF-8
date_format: "%Y/%m/%d"
notifications: '0'
mapping:
  project_id: '1'
  subject: '0'
  tracker: value:1
callbacks: {}
```
- `mapping` の値は文字列（列の番号、固定のトラッカーは `value:{id}`。作業時間（`TimeEntryImport`）は `activity`・`user` が `value:{id}` になりうる）。`callbacks` は後ろの行を待つ親・関連（使い終わると `{}`）。tamacat-tickets は `ttkt_digest`（ファイルの SHA-256）を足す。`imports.filename` は 32 桁の 16 進数で、Redmine は `tmp/imports` のファイル名にも使う（tamacat-tickets はファイルを作らない）。

---

## 5. 認証・トークン

### 5.1 パスワード（確認済み）
```
hashed_password = SHA1_hex( salt + SHA1_hex(password) )
salt            = 16 バイトの乱数の 16 進（32 文字）
```
- `taro` / `Password123!` で計算値と DB の値の一致を確認。
- 変更時に `passwd_changed_on` を更新（秒単位）。`must_change_passwd` が 1 なら次回ログインで変更を求める。
- `auth_source_id` があるユーザーは LDAP で認証（T-404、DESIGN.md 5.7）。
- サインイン（`User.try_to_login!`、確認済み）：ログイン ID は前後の空白を除く。空のログイン ID・パスワードは失敗。完全一致を先に、なければ大文字小文字を無視して探す。パスワードを照合してから状態を見る（パスワードが正しいときだけ「未有効化」「ロック中」と伝える）。成功時に `last_login_on` を更新（未設定か 1 分より古いときだけ、`updated_on` は変えない）。
- パスワード変更（`MyController#password`、確認済み）：現在のパスワードが正しいこと、新旧が違うこと、確認との一致、`password_min_length`（既定 8）、`password_required_char_classes`（uppercase / lowercase / digits / special_chars）、ログイン ID・姓・名・メールアドレスと同じでないこと（大文字小文字を無視）。保存で `salt` / `hashed_password` / `passwd_changed_on`（秒）/ `must_change_passwd = 0` / `updated_on` を更新し、`tokens` の `recovery` / `autologin` / `session` を削除する（Redmine 側のセッションも切れる。`api` / `feeds` は残る）。`password_max_age`（日、既定 0）を超えたパスワードも変更を求める。
- 相互運用（2026-11-28、MySQL 8.4）：Redmine で設定したパスワードで tamacat-tickets にサインインでき、tamacat-tickets で変更したパスワードは Redmine の `User.try_to_login` で通り、古いパスワードは通らない。

### 5.2 トークン（`tokens`、確認済み）
| action | 個数上限 | 有効期限 | 用途 |
|---|---|---|---|
| `api` | 1 | なし | API キー（40 桁の 16 進） |
| `feeds` | 1 | なし | Atom の `key` |
| `autologin` | 10 | `Setting.autologin` 日 | 自動ログイン |
| `session` | 10 | なし | Redmine のセッション検証（Redmine 専用。触らない） |
| `recovery` | 1 | 1 日 | パスワード再設定 |
| `register` | 1 | 1 日 | アカウント有効化 |
| `twofa_backup_code` | 10 | なし | 2 段階認証のバックアップコード |

- `value` は平文で保存され、`action` と `value` で検索する（比較は定数時間）。生成は 20 バイト乱数の 16 進（40 文字）。
- バックアップコードは空白を除いて小文字にしてから照合し、使ったら行を消す。

### 5.3 2 段階認証（TOTP）
- `users.twofa_scheme = 'totp'`、`twofa_totp_key` は Base32 の秘密鍵を**暗号化**した値、`twofa_totp_last_used_at` は最後に受け付けたコードの時刻。
- 暗号化（`Redmine::Ciphering`）：
  ```
  key = SHA256_hex(database_cipher_key)[0..31]   ※16 進文字列の先頭 32 文字をそのまま 32 バイトの鍵にする
  value = "aes-256-cbc:" + Base64(ciphertext) + "--" + Base64(iv)     ※PKCS#7 パディング
  ```
  `database_cipher_key` が未設定なら平文のまま保存される。tamacat-tickets には Redmine の `configuration.yml` と同じ `database_cipher_key` を設定する。
- TOTP は ROTP 既定（SHA-1、6 桁、30 秒）、許容する遅れは `allowed_drift`（要確認）。発行者名は `Setting.host_name`。

### 5.4 メールアドレス
`email_addresses`（`is_default` が主アドレス、`notify`）。`users` にメール列は無い。

---

## 6. チケット

### 6.1 ネストセット（確認済み）
親 1（id=1）、子 1（id=2）の場合：

| id | parent_id | root_id | lft | rgt |
|---|---|---|---|---|
| 1 | NULL | 1 | 1 | 4 |
| 2 | 1 | 1 | 2 | 3 |

- ツリーごとに `root_id` = 最上位の ID、`lft` / `rgt` は 1 から振り直す（ツリー単位の番号。プロジェクトのネストセットは全体で 1 本）。
- 子の追加・移動・削除で同じツリーの `lft` / `rgt` を更新する。ツリー間の移動は両方のツリーを更新する。

### 6.2 ジャーナル（確認済み）
子チケットの作成と、親チケットの「ステータス変更 + カスタムフィールド変更 + 注記」：

journals
| id | journalized_id | journalized_type | user_id | notes | private_notes |
|---|---|---|---|---|---|
| 1 | 1 | Issue | 1 | `''` | 0 |
| 2 | 1 | Issue | 1 | 注記です | 0 |

journal_details
| journal_id | property | prop_key | old_value | value |
|---|---|---|---|---|
| 1 | attr | child_id | NULL | 2 |
| 2 | attr | status_id | 1 | 2 |
| 2 | cf | 1 | A社 | B社 |

- 子を作ると**親に** `child_id` のジャーナルができる（注記は空文字）。
- `property`：`attr`（標準項目。`prop_key` は列名）、`cf`（`prop_key` はカスタムフィールド ID）、`attachment`（`prop_key` は添付 ID、`value` はファイル名）、`relation`（`prop_key` は関連の種類、`value` は相手のチケット ID）。
- 更新のたびに `issues.lock_version` が +1（親は子の作成などで 3 になった）。

### 6.3 カスタム値（確認済み）
- `custom_values` は値が無くても行がある（子チケットは `value = NULL` の行）。
- 値は常に文字列（数値・日付も文字列。日付は `YYYY-MM-DD`、真偽は `0` / `1`）。

### 6.4 ウォッチャー（確認済み）
作成者は自動でウォッチャーになる（`user_preferences.others` の `auto_watch_on: issue_created`）。

### 6.5 相互運用（確認済み、2026-11-28）
同じ DB を Redmine 7.0.3 と共有して、tamacat-tickets で作成・更新・注記（非公開・編集）・添付・子チケット・関連・ウォッチャーを行ったチケットは Redmine の REST API・チケット画面・ダウンロードで同じ内容に見え、Redmine がそのまま更新を続けられる（逆も同じ）。ネストセットは Redmine が作り直した値と一致し、古い `lock_version` の更新はどちらでも拒否される（`InteropCompatTest`）。

### 6.6 要確認
- `closed_on` の設定と再オープン時の扱い。
- 親チケットの再計算（日付・優先度・進捗率・予定工数）の各設定での値。
- チケットのコピー（`copied_to` 関連、添付・子チケットのコピー）。
- 削除時の連鎖（子チケット、ジャーナル、カスタム値、ウォッチャー、関連、作業時間の付け替え）。

---

## 7. 添付ファイル（確認済み）

`テスト.txt`（12 バイト、2026-11-27 13:49:53 UTC）を添付した結果：

| 列 | 値 |
|---|---|
| filename | テスト.txt |
| disk_directory | `2026/11` |
| disk_filename | `261127134953_cda6df5222fc7a0041d97df0dc757ada.txt` |
| filesize | 12 |
| content_type | text/plain |
| digest | SHA-256（64 桁の 16 進） |
| downloads | 0 |

- `disk_filename` = `yyMMddHHmmss` + `_` + 名前の部分。ファイル名が `[A-Za-z0-9_.-]` だけで 50 文字以内ならそのまま、そうでなければ **MD5**（`ActiveSupport::Digest.hexdigest` = 16 進 32 文字）+ 拡張子（`.[A-Za-z0-9]+` で合計 50 文字以内のとき）。MD5 と一致することを計算で確認した。
- 同名のファイルがあるとタイムスタンプを 1 進めて再試行する。
- 保存先は `attachments_storage_path`（既定 `/usr/src/redmine/files`）+ `disk_directory`。
- ファイル名の無効な文字（`/?%*:|"'<>` と改行・NUL）は `_` に置き換え。
- 派生ファイル：サムネイル（`tmp/thumbnails`）、Markdown プレビュー（`files/derived_cache/markdownized_previews`）は Redmine 専用。tamacat-tickets は独自の作業ディレクトリを使う。

---

## 8. Wiki（確認済み）

- `wiki_contents` は最新版、`wiki_content_versions` は全版（版 1、2 …）を持つ。
- `compression` は `''`（非圧縮）または `gzip`（`Setting.wiki_compression`、zlib deflate・最大圧縮。名前に反して gzip ヘッダではない）。既定は非圧縮。
- `data` は本文（バイナリ列）。
- 比較で確認したこと（`WikiCompatTest`、2026-11-28）：新規作成・版の追加・古い版からの保存（衝突）・本文が同じ保存・不正な入力・循環する親・メインページ・権限・保護・`gzip` の版（`data` がバイト単位で一致）・添付の追加と削除・名前の変更（リダイレクトの作成・付け替え・作らない場合）・別プロジェクトへの移動・版の削除（途中・最新・唯一）・ページの削除（子ページの 3 通り）で、DB の変更が Redmine と同じ。読み出し（リダイレクト経由の表示、版、履歴、差分の HTML、ページ一覧、ページ本文の整形）も同じ。
- 新規ページの内容が不正なとき、Redmine はページの行を挿入してからロールバックするため、`wiki_pages` の AUTO_INCREMENT が 1 つ進む。

---

## 9. REST API（確認済みの例）

`GET /issues/1.json?include=journals,attachments,children,relations,watchers`（抜粋）：
```json
{"issue":{"id":1,"project":{"id":1,"name":"Demo"},"tracker":{"id":1,"name":"バグ"},
 "status":{"id":2,"name":"進行中","is_closed":false},"priority":{"id":1,"name":"低め"},
 "author":{"id":1,"name":"Redmine Admin"},"subject":"最初のチケット","description":"**太字** テスト",
 "start_date":null,"due_date":null,"done_ratio":0,"is_private":false,"estimated_hours":null,
 "total_estimated_hours":0.0,"spent_hours":1.5,"total_spent_hours":1.5,
 "custom_fields":[{"id":1,"name":"顧客","value":"B社"}],
 "created_on":"2026-11-27T13:49:53Z","updated_on":"2026-11-27T13:49:53Z","closed_on":null,
 "children":[{"id":2,"tracker":{"id":1,"name":"バグ"},"subject":"子チケット"}],
 "attachments":[{"id":1,"filename":"テスト.txt","filesize":12,"content_type":"text/plain","description":null,
   "content_url":"http://127.0.0.1:13000/attachments/download/1/%E3%83%86%E3%82%B9%E3%83%88.txt", ...}],
 "journals":[{"id":2,"user":{"id":1,"name":"Redmine Admin"},"notes":"注記です", ...,
   "details":[{"property":"attr","name":"status_id","old_value":"1","new_value":"2"}, ...]}],
 "watchers":[{"id":1,"name":"Redmine Admin"},{"id":5,"name":"太郎 山田"}]}}
```
- 日時は UTC の ISO 8601（`Z`、秒まで）。`name` はユーザーの表示形式設定（`user_format`）による。
- 互換実装では、検証環境の応答を正解ファイルとして保存し、キーの順序まで比較する。

---

## 10. 追加で確認すること（実装前）

| # | 内容 | フェーズ |
|---|---|---|
| C-01 | 主要テーブル（issues、projects、users、journals、attachments、time_entries、versions、members）の新規作成時の全列の値 | P1 |
| C-02 | `settings.yml` のシリアライズ対象と既定値の一覧 | P1 |
| C-03 | 権限の一覧（モジュール、公開権限、`require`） | P1 ✅（T-101。`redmine-7.0.3-permissions.txt`、DESIGN.md 5.1） |
| C-04 | `user_format` ごとの表示名、`users_visibility` | `user_format` は P1 ✅（2.5。`UserNames`、UserNamesTest、UserFormatTest、UserFormatCompatTest）、`users_visibility` は一部のみ（活動、本文中のユーザーへのリンク、リアクション、メンションの通知、REST のユーザーなど。ほかの一覧・選択肢は未対応） |
| C-05 | ワークフローの author / assignee 遷移、複数ロール時の項目権限 | P1 ✅（T-106。IssueEditCompatTest、DESIGN.md 5.2） |
| C-06 | 親チケットの再計算、`closed_on`、削除の連鎖 | 再計算・`closed_on` は P1 ✅（T-106）、削除の連鎖は P2 ✅（T-206。BulkCompatTest） |
| C-07 | CommonMark の HTML 出力（Redmine のサニタイズ後）と Redmine 記法・マクロ | P1 ✅（T-109。マクロ・構文ハイライトは P2、TextFormatCompatTest） |
| C-08 | プロジェクトのネストセットと継承メンバー（`inherit_members`） | P2 ✅（T-208。ProjectSettingsCompatTest、DESIGN.md 5.15） |
| C-09 | クエリのフィルター演算子の SQL（日付演算子、カスタムフィールド、関連） | P2 ✅（T-205。QueryCompatTest、DESIGN.md 5.12。`any_searchable` は T-207 ✅、ActivitySearchCompatTest） |
| C-10 | 通知メールの宛先決定規則（`mail_notification`、ウォッチャー、`no_self_notified`） | P3 |
| C-11 | Textile の HTML 出力 | P3 ✅（T-306。RedCloth3 の移植、TextileCompatTest、DESIGN.md 5.5） |
| C-12 | REST API の主要エンドポイントの応答 | P4 ✅（T-401。読み取り `docker/restcompat/compare.py`、書き込み `compare_writes.py`、DESIGN.md 5.9） |
