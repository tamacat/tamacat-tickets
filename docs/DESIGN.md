# tamacat-tickets 設計書

Redmine 7.0 とデータ互換のある課題管理 Web アプリケーションを、Spring を使わない低依存の Java で実装する。

- 製品名・リポジトリ: `tamacat-tickets`（名称と商標の方針は 1.5）
- ベースパッケージ: `org.tamacat.tickets`
- ステータス: 設計（v0.0 / 2026-11-27）
- 互換対象: **Redmine 7.0.3**（2026-11-24 公開、Rails 8.1.4 / Ruby 4.0.10）。検証環境で確認した内容は [COMPATIBILITY.md](COMPATIBILITY.md)
- 段階的な実装計画: [ROADMAP.md](ROADMAP.md)

---

## 1. 目的とスコープ

### 1.1 目的
- Ruby / Rails の脆弱性対応やバージョンアップ時の依存関係の解消に追われないよう、**Redmine と同じ DB をそのまま読み書きできる** Java 製の Web アプリを用意する。
- 依存 OSS を最小にし、JDK と Jakarta 標準 API を中心に長期保守できる構成にする。
- 既存の Redmine から**データ移行なしで切り替えられ、いつでも Redmine に戻せる**ことを互換性の基準にする。

### 1.2 互換性の基準
| 区分 | 基準 |
|---|---|
| DB スキーマ | Redmine 7.0.3 のテーブル定義をそのまま使う。**Redmine のテーブルに DDL を実行しない**（列・索引・テーブルを追加しない） |
| データ | tamacat-tickets が書いた行を Redmine 7.0.3 が正しく読める。逆も同じ（シリアライズ形式、ネストセット、ジャーナル、日時の扱いまで合わせる） |
| 添付ファイル | Redmine の `files/YYYY/MM/<timestamp>_<name>` の配置と `digest`（SHA-256）を守る。S3 互換ストレージは拡張（Redmine からは読めない。2.4） |
| 認証情報 | Redmine のパスワードハッシュ、API キー、2 段階認証（TOTP 鍵の暗号化、バックアップコード）をそのまま使える |
| 同時運用 | 同じ DB に Redmine と tamacat-tickets を同時につないでも壊れないこと（共存モード）を目標にする |
| URL | 主要画面の URL は Redmine と同じ形にする（`/projects/:identifier/issues`、`/issues/:id` など）。ブックマークや本文中のリンクを生かすため |
| REST API | Redmine REST API（JSON）の主要部分を後半のフェーズで互換実装する |

### 1.3 対象外（当面）
- Redmine のプラグイン（Ruby）の実行。プラグインが作ったテーブルは触らない。
- リポジトリ（SCM）連携、メール受信（MailHandler）、LDAP 認証、OAuth2 プロバイダ（Doorkeeper）、Webhook、リアクション、インポート、ガントチャート。段階的に検討する（[ROADMAP.md](ROADMAP.md)）。
- Redmine のテーマ・画面の再現。UI は Svelte（tamacat-svelte-ui）で作り直す。

### 1.4 ライセンス上の注意
Redmine は GPL-2.0。tamacat-tickets は Apache-2.0（予定）とし、**Redmine のソースコード・ビュー・CSS・翻訳ファイル（`config/locales/*.yml`）を複製しない**。互換性はスキーマ・保存形式・外部仕様（REST API、URL）の観察に基づいて自前で実装する（ISSUES.md Q-02）。

### 1.5 名称と商標
tamacat-monitor が「Zabbix」を製品名に含めないのと同じ方針で、**「Redmine」を製品名・識別子・ロゴ・ドメインに使わない**。

| 項目 | 決定 |
|---|---|
| 製品名 | **tamacat-tickets** |
| リポジトリ / フォルダ | `tamacat-tickets` |
| モジュール | `tamacat-tickets-*`（dao / core / format / storage / storage-s3 / ui / web / compat-test） |
| パッケージ | `org.tamacat.tickets` |
| 識別子の接頭辞 | 環境変数 `TTKT_`、設定キー・`localStorage`・リクエスト属性 `ttkt.`、Cookie `TTKTSESSION` / `TTKTFLOW`、拡張テーブル `ttkt_*` |
| 配備 | `tickets.war`（URL は `/tickets/`）。Redmine と同じ URL（`/issues/123` など）を生かす場合はルート（`ROOT.war`）に配備する |
| Maven groupId | `org.tamacat.tickets` |

Redmine の名前は、**互換対象を説明する場合にだけ**使う。
- 使ってよい：「Redmine 7.0 のデータベースと互換」「Redmine 互換 REST API」のような説明文、ドキュメントの互換仕様、検証環境のコンテナ名（本物の Redmine を動かすもの）。
- 使わない：製品名、画面のタイトル・ロゴ・ファビコン、パッケージ名・クラス名の接頭辞、環境変数・テーブル・Cookie の名前、ドメイン。Redmine のロゴや配色・画面デザインも使わない。
- ソースコード中で互換対象を指す記述的な名前（`RedmineSchemaVersion`、`RedmineYaml` など）は、接続先を示す用途として許容する（tamacat-monitor の `ZabbixQueryService` と同じ扱い）。
- README・ドキュメントに非公式であることを書く（画面には Redmine の名前を出さないので、画面には書かない）：「tamacat-tickets は Redmine プロジェクトとは関係のない非公式のソフトウェアです。」（英語：「tamacat-tickets is an independent project and is not affiliated with or endorsed by the Redmine project.」）

---

## 2. 技術スタック

tamacat-monitor の構成を踏襲する。

| 層 | 採用 | 備考 |
|---|---|---|
| 言語 | Java 25 | 仮想スレッド、record、sealed |
| Web/AP | tamacat-httpd 1.7 + Tomcat Embedded 11（tamacat-secure-embed） | Jakarta Servlet 6.1 / JSP 4.0。WAR を `webapps/` に配置 |
| View | JSP + JSTL | 画面シェル、認証状態、CSRF、i18n 初期化 |
| UI | Svelte 5 + tamacat-svelte-ui（共通部品。GitHub Release の tgz） | 画面ごとのアイランドを JSP に埋め込む（npm / esbuild はビルド時のみ） |
| JSON | Jakarta JSON-P（Eclipse Parsson） | |
| DB アクセス | tamacat-dao 2.0 改良版（tamacat-monitor-dao を流用） | bind 専用 SQL、方言、トランザクション、独自コネクションプール |
| DB | MySQL 8.4 互換（本番）、H2 2.x MySQL モード（ローカル開発・テスト） | |
| ロギング | tamacat-logging 1.0 | 標準出力、text / ECS JSON |
| 暗号・ハッシュ | JDK 標準 | SHA-1/SHA-256、AES-CBC/GCM、HMAC、PBKDF2 |
| Markdown | commonmark-java（候補、ISSUES.md Q-04） | 依存なしの小さなライブラリ。出力は自前の許可リストでサニタイズ |
| S3 互換ストレージ | `HttpURLConnection` + 自前の SigV4 署名 | AWS SDK は使わない（依存が大きい）。tamacat-httpd 1.7 の実行イメージ（jlink）に `java.net.http` がないため JDK の `HttpClient` も使わない |
| メール送信 | Jakarta Mail（Angus Mail）を検討（Phase 3） | ISSUES.md Q-06 |

**使わないもの**: Spring、ORM（JPA / Hibernate）、Flyway / Liquibase、Logback / Log4j、AWS SDK、YAML ライブラリ（必要な形式だけ自前実装。2.3）。

依存を 1 つ加えるときは、この表に理由を書く（tamacat-monitor と同じ運用）。

---

## 3. 全体アーキテクチャ

```
[Browser]  Svelte (islands) + JSP
    │ HTTPS
[tamacat-httpd 1.7 + Tomcat 11 Embed (secure-embed)]   ※同一プロセス
    └ tickets.war
        ├ web       : Servlet / JSP / Filter（認証, CSRF, i18n, セキュリティヘッダ）, 画面 JSON API, Redmine 互換 REST API
        ├ service   : ユースケース（チケット更新 + ジャーナル生成 + ネストセット + 親の再計算 ...）
        ├ security  : 権限判定（Redmine のロール / 権限モデル）, パスワード, TOTP, パスキー
        ├ format    : テキスト整形（CommonMark / Textile）, Redmine 記法（#123, [[Wiki]], {{macro}}）, サニタイズ
        ├ store     : Redmine テーブルのリポジトリ, 拡張テーブル（ttkt_*）, YAML サブセット
        ├ storage   : AttachmentStorage SPI（local / s3）
        └ dao       : tamacat-dao 改良版 + コネクションプール
    │                                   │
[Redmine 7.0.3 DB: MySQL / H2]     [添付: ローカル FS or S3 互換]
    ▲
    └（共存モード）Redmine 7.0.3 本体も同じ DB・同じ files/ を使える
```

### 3.1 Maven モジュール構成
| モジュール | 役割 | 流用元 |
|---|---|---|
| `tamacat-tickets-dao` | bind 専用 SQL、方言（MySQL / H2）、トランザクション、コネクションプール | `tamacat-monitor-dao` をほぼそのまま |
| `tamacat-tickets-core` | 設定、ドメインモデル（record）、リポジトリ、YAML サブセット、権限判定、ワークフロー、サービス、拡張テーブルの移行 | `tamacat-monitor-core`（config / security / webauthn / migration / audit） |
| `tamacat-tickets-format` | CommonMark / Textile の HTML 変換、Redmine 記法、サニタイズ | 新規 |
| `tamacat-tickets-storage` | `AttachmentStorage` SPI と `local` 実装 | 新規 |
| `tamacat-tickets-storage-s3` | S3 互換実装（SigV4 自前） | 新規。別 JAR で、使わない環境には入れない |
| `tamacat-tickets-ui` | Svelte の画面バンドル（`src/pages` の `*.ts` が画面ごとの入口、`src/app` が画面間の共通部品、`src/lib` が API と定義） | `tamacat-monitor-ui`（画面の枠、パンくず、i18n） |
| `tamacat-tickets-web` | Servlet / JSP / Filter / JSON API / REST API。WAR を生成 | `tamacat-monitor-admin`（Filter 群、ApiServlet 基盤、ログイン・MFA・パスキー API） |
| `tamacat-tickets-httpd` | tamacat-httpd の `TomcatHandler` の拡張（クエリのエンコード）。`/app/conf` に置き、WAR には入れない | 新規 |
| `tamacat-tickets-compat-test` | Redmine 7.0.3 コンテナとの正解比較テスト（4 章） | tamacat-monitor の `GoldenMaster` の考え方 |
| `docker/` | アプリのイメージ、MySQL、検証用 Redmine 7.0.3 の compose | `tamacat-monitor/docker` |

- core / format / storage は Servlet API にも Tomcat にも依存しない。web も Jakarta 標準 API（`provided`）だけを使う。
- tamacat-secure-embed の Tomcat はコンテナ管理セキュリティが無いため、`<security-constraint>` は書かず、認証・認可は Filter で行う（tamacat-monitor と同じ）。
- tamacat-httpd の `TomcatHandler` は既定で GET / HEAD / POST / OPTIONS だけを通す。REST API の PUT / DELETE のため `allowMethods` を広げる。
- エンコードしていない `[ ]` や `|` を含むクエリ（`?f[]=status_id`、`?tracker_id=1|2`）は、tamacat-httpd 1.7 が 404（`java.net.URI` の解析）、`[ ]` は Tomcat が 400 で拒否し、`components.xml` では変えられない。`tamacat-tickets-httpd` の `QueryEncodingTomcatHandler` が、クエリの `` " < > [ \ ] ^ ` { | } ``（Tomcat の `relaxedQueryChars` で許せる文字と同じ）だけを `%xx` にしてから渡す。パスと不正な `%` は変えず、従来どおり拒否する。
- 公開ポートと待ち受けポートをそろえる（tamacat-httpd 1.7 の Host ヘッダ書き換えの制約。tamacat-monitor ISSUES Q-07）。
- Web 基盤（T-008）の Filter の順序：セキュリティヘッダ → CSRF → 参照専用（状態を変える要求を 503 `error.readOnly`。サインイン・サインアウト・言語の変更はセッションしか変えないので通す）→ 認証（`users` を要求ごとに読み直す。Redmine でロックされたユーザーはすぐにサインアウト。`must_change_passwd` ならパスワード変更画面だけ）→ 言語（セッションで選んだ言語 → `users.language` → Accept-Language → 英語）。
- 画面はページごとの Svelte のバンドルを JSP のシェル（`page.jsp`）が読み込む。データは JSON API から取り、シェルは起動用 JSON（ユーザー、CSRF トークン、言語、参照専用か、メッセージ）だけを `<script type="application/json">` で渡す（インラインスクリプトなし、CSP `script-src 'self'`）。画面の文言は自前で書き、Redmine の翻訳ファイルは使わない（1.4）。

### 3.2 パッケージ構成（core）
```
org.tamacat.tickets
  ├ config        設定（環境変数 > 設定ファイル）、Redmine の configuration.yml 相当の値
  ├ model         record: Project, Issue, Journal, JournalDetail, User, Group, Member, Role, Tracker, IssueStatus,
  │               Enumeration, Version, IssueCategory, CustomField, CustomValue, Attachment, WikiPage, ...
  ├ store         *Repository（Redmine テーブル）、ext（ttkt_* テーブル）、migration（ttkt_* のみ）
  ├ yaml          Redmine が使う YAML の読み書き（2.3）
  ├ setting       settings テーブル + 既定値（Redmine の settings.yml 相当を自前で定義）
  ├ permission    Permission 定義、AccessControl、ProjectScope（可視性 SQL の生成）
  ├ workflow      WorkflowTransition / WorkflowPermission の評価
  ├ issue         IssueService（作成・更新・削除・コピー・親子・関連・ウォッチ）、NestedSet、IssueQuery
  ├ journal       JournalBuilder（変更前後の差分 → journals / journal_details）
  ├ wiki          WikiService（版管理、gzip、リダイレクト）
  ├ attachment    AttachmentService（storage SPI 呼び出し、digest、サムネイル）
  ├ security      PasswordService（Redmine 方式）, Ciphering（aes-256-cbc 互換）, Totp, webauthn, Token
  ├ mail          通知メール（Phase 3）
  └ audit         監査ログ（ttkt_audit_log）
```

---

## 4. 互換性を保つための設計

詳細な仕様（列の意味、保存形式、確認結果）は [COMPATIBILITY.md](COMPATIBILITY.md)。ここでは方針だけを書く。

### 4.1 スキーマの所有権
| 対象 | 所有 | 扱い |
|---|---|---|
| Redmine の 60 テーブル | Redmine | **DDL を実行しない**。起動時に `schema_migrations` を検査する（4.2） |
| `ttkt_*` テーブル | tamacat-tickets | 自前の簡易マイグレーション（tamacat-monitor の `db/migration/V*.sql` 方式）。バージョンは `ttkt_schema_version` |
| Redmine プラグインのテーブル | 各プラグイン | 読まない・書かない |

- 新規構築時：MySQL では、同梱の Redmine 7.0.3 互換 DDL（`docs/reference/redmine-7.0.3-schema-mysql.sql` を元にしたもの）と `schema_migrations`（327 行）、初期データを投入するコマンドを用意する。Redmine の `rake db:migrate` で作った DB もそのまま使える。
- H2：同じ DDL を MySQL モード（`MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=...`）で流す。照合順序（MySQL の `utf8mb4_0900_ai_ci` は大文字小文字・アクセントを区別しない）の差は、比較を `LOWER()` で明示することで吸収する。
- `ttkt_*` を作らずに使う「純互換モード」（パスキー・監査ログなどが使えない）も設定で選べるようにする（ISSUES.md D-07）。
- 実装（T-006）：`Migrator`（`org.tamacat.tickets.store.migration`）。スクリプトは `db/ttkt/V<番号>__<説明>.sql`、順番は `db/ttkt/migrations.list`。適用済みの版は `ttkt_schema_version`（SHA-256 のチェックサム付き。適用後にスクリプトを変えると起動しない）。MySQL では `GET_LOCK` で同時実行を防ぐ。
  - 各文は実行前に検査し、`ttkt_*` 以外のテーブルを変える文（`alter table users ...` など）、Redmine のテーブルへの外部キー、許可していない種類の文（`rename`、`truncate` など）があれば、1 文も実行せずに止める。Redmine は外部キーを知らずに行を消すため、外部キーは `ttkt_*` 同士だけにする。
  - `RedmineDatabase.open` が、スキーマ検査が `NORMAL` で `extensions.enabled`（既定 true）のときだけ実行する。`false` なら純互換モード（`ttkt_*` を作らない）。参照専用モードでは実行しない。
  - Redmine 7.0.3 は `ttkt_*` があっても未実行のマイグレーションなしと判断し、通常どおり動くことを確認した（2026-11-28）。

### 4.2 スキーマバージョンの検査
- 起動時に `schema_migrations` を読み、Redmine 7.0.3 の 327 件（`docs/reference/redmine-7.0.3-schema_migrations.txt`）と比べる。
  - 一致：通常動作。
  - 不足（古い Redmine）：起動しない（「Redmine 7.0.3 に移行してから使う」）。
  - 余分（新しい Redmine やプラグインのマイグレーション）：**参照専用モード**で起動し、管理画面に差分を表示する。プラグインのマイグレーション（`<version>-<plugin>` 形式）は、設定で許可したものだけ無視できる。
- tamacat-monitor が「対応表にない `dbversion` は参照専用」にしているのと同じ考え方。
- 実装（T-005）：`SchemaCheck` が判定し、`RedmineDatabase.open` が起動時に使う。不足があれば余分があっても起動しない（不足を優先）。Redmine のテーブルがなければ起動せず、`InitDatabaseCommand` での作成を案内する。
  - 無視するプラグインは `schema.ignored-plugins`（`TTKT_SCHEMA_IGNORED_PLUGINS`、カンマ区切り、大文字小文字を区別しない）。`<番号>-<プラグイン名>` の形のものだけが対象で、本体のマイグレーションは無視できない。
  - 参照専用モードでは、書き込む処理は `requireWritable()` で止める。加えて接続プールを読み取り専用の接続（`ReadOnlyConnectionFactory`）で開き直す。MySQL では Connector/J とサーバーのセッション（`transaction_read_only = 1`）の両方が書き込みを拒否する。H2 は `setReadOnly` を強制しないので、アプリ側の判定だけになる。
  - 切り替え前の確認用に `SchemaCheckCommand`（読み取りのみ。終了コード 0 = 通常、3 = 参照専用、1 = 使えない）。

### 4.3 シリアライズ形式（YAML サブセット）
Redmine はいくつかの列を Ruby の YAML（Psych）で保存している（`roles.permissions`、`settings.value`、`queries.filters` / `column_names` / `sort_criteria` / `options`、`custom_fields.possible_values` / `format_store`、`user_preferences.others`、`roles.settings`、`webhooks.events` など）。

- 汎用の YAML ライブラリは使わず、**Redmine が実際に出力する形だけ**を読み書きする `RubyYaml` を自前で持つ。
  - 対応する値：文字列（引用符あり / なし）、整数、真偽、null、配列、ハッシュ、**Ruby シンボル**（`:view_issues`、キーの `:operator`）、`!ruby/hash:ActiveSupport::HashWithIndifferentAccess` などのタグ（読み飛ばして通常のハッシュとして扱う）。
  - 出力は Psych と**同じ文字列**にする（引用の規則、`---` ヘッダ、インデント）。Redmine 側が読めるだけでなく、正解比較テストで差分が出ないようにするため。
- 読めない形式の値に出会ったら、その行を更新しない（元の文字列を保持して上書きしない）。
- 実装（T-007）：`org.tamacat.tickets.yaml.RubyYaml`（`load` / `dump`）。値は `String`、`Long`、`Boolean`、`null`、`RubySymbol`、`List`、`Map`（順序を保持）、`RubyHash`（タグ付きの Hash のサブクラス）。
  - 出力は Psych 5.3（Ruby 4.0、libyaml 0.2.5）の規則を移植した：Psych が求める形式（`YAMLTree#visit_String`、`ScalarScanner#tokenize` を Ruby の正規表現の意味のまま）と、libyaml の判定・書き出し（スカラーの分析、80 桁での折り返し、`|-` などのヒント、単純キー / `? ` キー、`! ''` のタグ）。
  - 正解は Psych 自身が作る：`docs/reference/yaml-golden.rb`（検証環境で実行）が、Redmine が保存した値・選んだ値・乱数の文字列と構造について `Psych.dump` の結果を出力し、`PsychGoldenTest` が読み書きの両方で一致を確かめる（同梱 5,554 件。別の乱数 25,554 件でも全件一致、2026-11-28）。
  - 読み込みは Syck 時代の形（`--- ` の後ろの空白、`!map:`、`HashWithIndifferentAccess`）も読む。アンカー・エイリアス、浮動小数点、日時・日付、`!binary`、その他の Ruby オブジェクト、複数文書は `UnsupportedYamlException`（その行は更新しない）。

### 4.4 日時
- Redmine（ActiveRecord）は日時を **UTC** で保存する。列は `datetime` / `datetime(6)` / `timestamp` が混在する。
- JDBC 接続のセッションタイムゾーンを常に UTC にする（MySQL Connector/J は `connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true`）。`timestamp` 列がセッションのタイムゾーンで変換されるため、これを怠ると時刻がずれる。
- 書き込む値は列の精度に合わせて丸める（`datetime` は秒、`datetime(6)` はマイクロ秒）。
- 画面表示はユーザー設定（`user_preferences.time_zone`）→ 既定のタイムゾーンで変換する。
- `date` 列は **タイムゾーンなし**で扱う（`LocalDate` を `setObject(..., Types.DATE)` / `getObject(..., LocalDate.class)`）。`java.sql.Date` は JVM のタイムゾーンで変換されるため、セッションが UTC で JVM が JST だと 1 日ずれる。
- 日付フィルター（作成日・更新日など日時列）は、ユーザーのタイムゾーン（Rails のゾーン名を IANA 名に置き換えたもの、未設定なら既定）で日の終わり（23:59:59.999999）を求めて UTC に直して比べる。週の始まりは設定 `start_of_week`、未設定なら日曜。

### 4.5 ID と同時更新
- ID は各テーブルの AUTO_INCREMENT に任せる（Redmine と同じ）。
- チケットは `issues.lock_version` で楽観ロックする（Redmine と同じ。更新時に `lock_version = ?` を条件にして +1）。
- ネストセット（`issues.root_id / lft / rgt`、`projects.lft / rgt`）の更新は、Redmine と同じくツリー単位で行ロックを取り（`SELECT ... FOR UPDATE`）、1 トランザクションで行う。ロックの順序を固定してデッドロックを避ける。

### 4.6 共存モードでの注意
同じ DB を Redmine と同時に使う場合：
- **設定キャッシュ**：Redmine は `settings` をプロセス内にキャッシュし、`settings.updated_on` の最大値で古さを判定する。tamacat-tickets が設定を変えるときは `updated_on` を必ず更新する。tamacat-tickets 側のキャッシュも同じ方法で無効化する。
- **セッション**：Redmine のセッション（Rails の Cookie セッション）は共有しない。ログインは各アプリで別。自動ログイン（`tokens.action = 'autologin'`）や `session` トークンは、それぞれのアプリの Cookie 名で扱い、他方のトークンを消さない。
- **添付ファイル**：ローカルストレージ使用時は同じディレクトリをマウントする（Redmine の `attachments_storage_path`）。S3 を使う場合は Redmine から添付が見えなくなるため共存できない（2.4、ISSUES.md Q-05）。
- **バックグラウンド処理**：Redmine 7.0 は ActiveJob（既定 async）でメール送信などを行う。tamacat-tickets はメール送信を自前で行い、二重送信しないよう、共存時はどちらか一方だけが通知を送る設定にする。
- **Redmine の機能で tamacat-tickets に無いもの**（リポジトリ連携、Webhook など）は Redmine 側で動き続ける。tamacat-tickets はそれらのテーブルを読み取り専用で扱うか、触らない。

---

## 5. 主要機能の設計

### 5.1 権限モデル（Redmine 互換）
Redmine の権限判定を、Redmine のコードを参照せず挙動の観察に基づいて実装する。

- **権限の定義**：`PermissionRegistry` に権限名（`view_issues`、`add_issues`、`edit_issues`、`add_issue_notes`、`manage_members` など）、所属モジュール（`issue_tracking`、`wiki` ...）、公開権限（`public`）、ログイン必須、`require: member` を定義する。名前は `roles.permissions` に保存される識別子と同じにする。
- **判定** `allowedTo(user, permission, project)`：
  1. プロジェクトがアーカイブ / 削除予定なら不可。読み取り専用（閉鎖）プロジェクトでは書き込み系の権限は不可。
  2. 権限のモジュールがプロジェクトで有効（`enabled_modules`）でなければ不可。
  3. 管理者（`users.admin`）は可。
  4. メンバーならそのロール（`member_roles`。グループ経由は `inherited_from`）のいずれかが権限を持てば可。
  5. 非メンバーは、公開プロジェクトなら組み込みロール「Non member」（builtin=1）、未ログインは「Anonymous」（builtin=2）の権限で判定。グループ `GroupNonMember` / `GroupAnonymous` がメンバー登録されていればそのロールを使う。
  6. トラッカー別の権限（`roles.settings` の `permissions_all_trackers` / `permissions_tracker_ids`）を、チケット系の権限で考慮する。
- **可視性 SQL**：チケット一覧などは `ProjectScope` が「ユーザーが権限を持つプロジェクト」を SQL 条件に変換する。チケットはさらにロールの `issues_visibility`（`all` / `default`（非公開チケットを除く）/ `own`（作成者・担当者のみ））、`is_private` を適用する。作業時間は `time_entries_visibility`、ユーザー一覧は `users_visibility`。
- **ログイン必須設定**（`Setting.login_required`）、**自己登録**（`self_registration`）の設定を尊重する。
- 実装（T-101、`org.tamacat.tickets.permission`）：権限の一覧は Redmine 7.0.3 から取り出したデータ（`redmine-7.0.3-permissions.txt`：81 権限、モジュール・公開・読み取り・require）。`AccessControl` が 1 リクエスト 1 ユーザーで、`allowedTo`（Redmine の `allowed_to?`）、`allowedToGlobally`、`projectCondition`（`Project.allowed_to_condition` 相当の SQL）、`issueVisibleCondition`（`Issue.visible_condition` 相当の SQL）を返す。SQL はすべて bind。
  - 観察で確かめた細部：グループ経由・継承のメンバーは Redmine が利用者自身の `members` 行として保存している（読むのは `members.user_id` だけでよい）。アーカイブされたプロジェクトのメンバーは数えない。メンバー行があればロールが空でも組み込みロールは使わない。組み込みロールは公開プロジェクトでだけ効き、「Non member users」/「Anonymous users」グループにロールがあればそれに置き換わる。全体での判定（`global: true`）では、メンバーのロールが 1 つもない利用者は組み込みグループのロール（公開・非アーカイブのプロジェクト）を持つものとして扱う。閉鎖プロジェクトでは読み取り権限だけ、管理者でもアーカイブと無効なモジュールは不可。
  - 正解比較（`PermissionCompatTest`）：Redmine のモデルで作った場面（公開・非公開・閉鎖・アーカイブ・モジュール無効・継承サブプロジェクト・グループ・all / default / own・トラッカー限定・空のロール・組み込みグループの置き換え・非公開チケットの担当がグループ）で、7 人（管理者・匿名を含む）× 全プロジェクト × 81 権限の `allowed_to?`、権限ごとの `Project.allowed_to`、`Issue.visible`、全体での判定がすべて Redmine と一致（2026-11-28）。

- マスタ（T-102、`org.tamacat.tickets.master`）：`MasterRepository` がトラッカー（`fields_bits` による標準項目の無効化）、ステータス、優先度（有効なもの・既定）、カテゴリ、バージョン（プロジェクトの木に沿った共有：none / descendants / hierarchy / tree / system、アーカイブを除く）、カスタムフィールド（全プロジェクト用・プロジェクト別・トラッカー別、`possible_values` / `format_store` の YAML、非表示のものはロールで見える）を Redmine と同じ並び順で読む。名前の並びは `lower()` で比べる（MySQL の照合順序と H2 の差を吸収）。`MasterCompatTest` で Redmine の答えとすべて一致（2026-11-28）。

- プロジェクト一覧・概要（T-103）：`/projects`（見えるプロジェクトを木の順で。既定は有効なものだけ、終了も表示可）と `/projects/{識別子}`（概要：メンバー（ロール別）、見えるサブプロジェクト、トラッカー別の未完了・完了・合計（`display_subprojects_issues`、見えるチケットとトラッカーだけ））。存在しなければ 404、見えなければ 403。`ProjectCompatTest` で Redmine と一致。作業時間の合計（T-203）・ニュース（P5）・説明の整形（T-109）は後で。

### 5.2 チケット
- 作成・更新・削除・コピー・一括更新（Phase 2）・親子・関連・ウォッチ・非公開注記。
- **ワークフロー**：`workflows` の `WorkflowTransition`（トラッカー × ロール × 旧ステータス → 新ステータス、`author` / `assignee` フラグ）で遷移できるステータスを求める。`WorkflowPermission`（`field_name` に属性名またはカスタムフィールド ID、`rule` = `readonly` / `required`）で項目の読み取り専用・必須を決める。複数ロールのときは「どれか 1 つのロールで書ける項目は書ける」「すべてのロールで必須なら必須」。
- **トラッカーの有効項目**：`trackers.fields_bits`（無効にした標準項目のビット）と `core_fields`。
- **ジャーナル**：更新ごとに `journals` 1 行と、変わった項目ごとに `journal_details`（`property` = `attr` / `cf` / `attachment` / `relation`、`prop_key`、`old_value`、`value`）を作る。値は Redmine と同じ文字列表現（ID は数値の文字列、日付は `YYYY-MM-DD`、真偽は `0` / `1`、空は NULL）。
- **親チケットの再計算**：子の変更時に、設定（`parent_issue_dates`、`parent_issue_priority`、`parent_issue_done_ratio`：`derived` / `independent`）に従って親の開始日・期日・優先度・進捗率・予定工数の合計を更新する。親の更新でもジャーナルを作る（`child_id` の追加・削除もジャーナルに記録される。COMPATIBILITY.md 6.2）。
- **関連**：`issue_relations`（`relates` / `duplicates` / `blocks` / `precedes` / `copied_to` と逆方向）。`precedes` の遅延日数による日付の自動調整は Phase 2。
- **closed_on**：終了ステータスに変わった時刻を入れ、再オープンで残す（Redmine と同じ規則は COMPATIBILITY.md で確認する）。
- **一覧（クエリ）**：`queries` の保存済みクエリ（filters / columns / sort / group_by / totals）を読み、SQL に変換する。演算子（`=`、`!`、`o`、`c`、`*`、`!*`、`>=`、`<=`、`><`、`~`、`!~`、`^`、`$`、`t`、`ld`、`w`、`m` などの日付演算子）、特殊値（`me`、`mine`、`bookmarks`）。Phase 1 は主要フィルターに絞る（ROADMAP.md）。
  - **T-104 で実装した範囲**：フィルター（ステータス、トラッカー、優先度、作成者、担当者、対象バージョン、カテゴリ、非公開、プロジェクト、プロジェクトのステータス、ウォッチャー、更新者、件名、開始日・期日・作成日・更新日・終了日、進捗率、予定工数）と各型の演算子。件名の `~` は語に分け（引用符の句はそのまま、2 文字以上・漢字は 1 文字以上、最大 5 語）、`lower() LIKE ... ESCAPE '!'` で比べる。並べ替えは最大 3 列＋`issues.id DESC`。対象外（カスタムフィールド、関連、件名の `=` / `!` など）は 400 `error.query.unsupported`。
  - 表示範囲は Redmine の `Issue.visible` と `project_statement`（`display_subprojects_issues`、`subproject_id` フィルター）。保存済みクエリの可視性は `IssueQuery.visible.global_or_on_project`、既定クエリはユーザー設定 → プロジェクト既定（公開のみ）→ 設定 `default_issue_query`（公開のみ）。いずれも Redmine 7.0.3 と突き合わせ済み（IssueQueryCompatTest、SavedQueryCompatTest）。
  - URL は Redmine と同じパラメーター（`set_filter`、`f[]`、`op[...]`、`v[...][]`、`sort=priority:desc,id`、`page`、`per_page`、`query_id`、短縮形 `tracker_id=1|2`）。画面 `/issues`、`/projects/{identifier}/issues`、API `GET /api/issues?project=...`、`GET /api/issues/options`。
- **詳細（T-105）**：Redmine の `issues/show` と同じ範囲を出す。存在しないチケットは 404、見えないチケット（アーカイブされたプロジェクトを含む）は 403。
  - 履歴は `visible_journals_with_index`：作成日時・ID 順に番号を振ってから、`view_private_notes` がなければ他人の非公開注記を除き、注記も見える変更もない履歴を除く（番号は詰めない）。ユーザー設定 `comments_sorting: desc` で逆順。
  - 変更（`journal_details`）は `visible_details` と `show_detail` に従う：見えないカスタムフィールド・見えないチケットとの関連は出さない。値は名前に解決し（プロジェクトは見えるときだけ。解決できなければ元の値）、日付・真偽・工数は画面の言語で書く。工数は設定 `timespan_format`（既定 `minutes` は「2:30」、`decimal` は「2.50」）。長文のカスタムフィールドと説明は「更新」、ファイル形式は「更新」だけ。
  - カスタムフィールドは `visible_custom_field_values`（プロジェクトで有効・トラッカーにある・`visible_by?`）。値は形式ごとに変換し（整数・小数 `%.2f`・日付・真偽・リスト・ユーザー・バージョン・キー/値リスト）、複数値は Ruby の `sort` と同じ順。
  - 子チケットは見える子孫を `lft` 順に並べて深さを付ける（`issue_list`）。関連は種類の順（関連・重複・ブロック・先行・コピー）→ ID 順で、相手が見えるものだけ。ウォッチャーは `view_issue_watchers` か `add_issue_watchers` があるときだけ（ユーザー → グループ、名前順）。予定工数の合計は見える子孫を含めた合計。
  - 説明と注記は T-109 までは整形せずに表示する。いずれも Redmine 7.0.3 と突き合わせ済み（IssueDetailCompatTest：5 ユーザー × 全チケット）。

- **作成・編集（T-106）**：Redmine の `IssuesController#create / #update` と `Issue` モデルの順序どおりに処理する（`IssueEditService`）。
  - 受け付ける項目は `safe_attribute_names`（ロールの権限・トラッカーの無効項目・ワークフローの読み取り専用・親で導出される日付 / 優先度 / 進捗率を除く）。ステータスは `new_statuses_allowed_to`（作成者 / 担当者の遷移、子が未完了・ブロック中なら完了不可、親が完了なら再オープン不可）。必須はワークフローの `required`（複数ロールで規則が異なれば必須）。
  - 保存の順序と副作用：`set_parent_id` → 重複チケットのクローズ（`close_duplicate_issues`）→ `updated_on` / `closed_on` → ネストセット（`add_to_nested_set` / 親の変更）→ 行の INSERT / UPDATE（`lock_version` で楽観ロック、ルートの作成は `update_all` で 1 になる）→ カスタム値（値のない項目の行を先に作り、複数値は値ごとの行を残す / 足す / 消す）→ 後続チケットの日程変更（`precedes`、稼働日）→ 親の再計算（優先度・日付・進捗率、さらにその親）→ ジャーナル（非公開注記と変更は 2 つに分ける、投稿者・担当者の自動ウォッチ）→ コミット後に親へ「子チケット」の履歴と、作成時の自動ウォッチ。
  - 同じ秒の中で親が二度保存されるとき、Rails は `updated_on` が変わらないため 2 度目を書かない。tamacat-tickets は 1 回の操作で 1 つの時刻を使うので、常にこの形になる（Redmine は秒をまたぐと `lock_version` が 1 多くなる）。
  - 既存チケットの別プロジェクトへの移動は未対応（`error.issue.move`）。
  - API：`POST /api/issues`、`PUT /api/issues/{id}`（409 は競合）、`POST /api/issues/form`（Redmine の `update_form`：トラッカー・ステータスを変えるたびに項目と選択肢を取り直す）。画面は `/projects/{identifier}/issues/new` と詳細画面の「編集」。値は変えた項目だけを送る。
  - Redmine 7.0.3 と DB 差分で突き合わせ済み（IssueEditCompatTest：作成・更新・検証エラー・子チケット・非公開注記・トラッカー変更・ワークフロー・重複のクローズ・日程変更・競合・権限の 21 操作）。

- **注記と注記の編集（T-107）**：注記の追加は更新（T-106）の `notes` / `private_notes`。非公開にできるのは `set_notes_private` があるときだけで、注記と変更が同時なら Redmine と同じく 2 つの履歴に分ける。注記の編集は `JournalsController#update` に従う（`JournalService`）：`Journal.visible`（チケットが見えて、非公開注記は自分のものか `view_private_notes`）でなければ 404、`edit_issue_notes`（自分の注記なら `edit_own_issue_notes`）がなければ 403。`notes` / `private_notes` と `updated_by_id` / `updated_on` を書き換え、何も変わらなければ書かない。空にした注記も行は残る（Redmine 7 は消さず、履歴に出さないだけ）。API は `PUT /api/journals/{id}`。Redmine 7.0.3 と DB 差分で突き合わせ済み（JournalEditCompatTest：5 ユーザー × 8 件 + 非公開の切り替えなど）。

- **ウォッチャーと関連（T-110）**：Redmine の `WatchersController` / `IssueRelationsController` と `IssueRelation` に従う。
  - ウォッチ：自分のウォッチ・解除はサインインしてチケットが見えればよい。他人の追加は `add_issue_watchers`（有効で見えるユーザー・グループのうち、ユーザーはそのチケットが見える人だけ。既にいる人は飛ばす）、削除は `delete_issue_watchers`。
  - 関連の追加は `manage_issue_relations`。番号はカンマ区切り・`#` 付きでよく、1 件ずつ検証する（相手が見えない、同じ組、自分自身、別プロジェクト（`cross_project_issue_relations`）、循環（ブロック・先行の連鎖、子と親の先行）、親子間）。保存は Redmine と同じ向き（`blocked` → `blocks` に反転、`relates` は番号の小さい方から）。`precedes` は遅延の既定 0 で後続の日程を動かし、その変更と関連は相手の同じ履歴に入る。両方のチケットに「… を追加」の履歴が付き、1 回の要求の中では元のチケットの履歴は 1 つにまとまる。削除は両方が見えていずれかのプロジェクトで `manage_issue_relations` があるとき、両方に「… を削除」。
  - API：`POST/DELETE /api/issues/{id}/watch`、`POST /api/issues/{id}/watchers`、`DELETE /api/issues/{id}/watchers/{userId}`、`POST /api/issues/{id}/relations`、`DELETE /api/issues/{id}/relations/{relationId}`。Redmine 7.0.3 と DB 差分で突き合わせ済み（RelationWatcherCompatTest：ウォッチ 9 操作・関連 14 操作）。

### 5.3 カスタムフィールド
- 形式（`field_format`）：`string`、`text`、`int`、`float`、`date`、`bool`、`list`、`enumeration`、`user`、`version`、`link`、`attachment`。複数値（`multiple`）は `custom_values` を複数行。
- 対象：`IssueCustomField`、`ProjectCustomField`、`UserCustomField`、`TimeEntryCustomField`、`VersionCustomField`、`GroupCustomField`、各 Enumeration 用。
- 表示条件：`is_for_all` / `custom_fields_projects`、`custom_fields_trackers`、`visible` / `custom_fields_roles`。

### 5.4 Wiki
- `wikis` / `wiki_pages`（親子、保護）/ `wiki_contents`（最新）/ `wiki_content_versions`（全版。`compression` が `gzip` なら zlib deflate）/ `wiki_redirects`（名前変更）。
- 版の比較（差分）と注釈（annotate）は Phase 2。
- **T-201 で実装した範囲**（`wiki` パッケージ、`WikiService` / `WikiEditService` / `WikiDiff`、`/api/wiki/{project}/...`、画面 `/projects/{id}/wiki[/{title}[/edit|history|diff|rename]]`・`/wiki/index`・`/wiki/date_index`）：
  - 表示：題名は `Wiki.titleize`（空白を `_`、`,./?;|:` を除く、先頭を大文字）で大文字小文字を区別せずに探し、なければ `wiki_redirects` をたどる（画面の URL は新しい題名に置き換える）。版の指定は `view_wiki_edits`。ないページは編集できる利用者には新規作成の画面になり、本文の初期値は `# 題名`（Textile なら `h1. 題名`）。本文の整形は T-109 の整形器で、ページの添付を `attachment:` に使い、自分の見出しへの `[[自分#見出し]]` はアンカー、最新版から存在しないページへのリンクには `?parent=自分` を付ける（Redmine の `parse_wiki_links`）。
  - 保存（`WikiController#update`）：新しいページは `wiki_pages`・`wiki_contents`（版 1）・`wiki_content_versions` を作る。既存のページは `wiki_contents.version` を楽観ロックに使い（古い版からの保存は 409）、本文が変わったときだけ新しい版を作る（本文が同じなら親ページなどページ自身の変更だけ）。`Setting.wiki_compression = gzip` なら版の本文を zlib の最大圧縮で保存する（Redmine と同じバイト列になる）。`Sidebar` は新規作成時に保護される。内容が不正な新規ページは、Redmine と同じくページの行を挿入してからロールバックする（ID が 1 つ進む）。添付は保存後に付ける。
  - 名前の変更（`rename`）：古い題名から新しい題名へのリダイレクトを作り（「古い名前からのリンクを転送する」を外すと作らない）、古い題名を指していたリダイレクトも付け替える。メインページなら `wikis.start_page` も変える。別プロジェクトの Wiki への移動（移動先で `rename_wiki_pages`）では子ページも移り、移動先にない親は外れる。
  - 保護（`protect_wiki_pages`）、ページの削除（子ページは最上位へ移す・一緒に削除・別のページの子にする、から選ぶ。版・添付・ウォッチャー・自分へのリダイレクトも消す）、版の削除（最新版を消すと 1 つ前の版がページの内容になり、最後の版を消すとページが消える）、添付の追加と削除（`delete_wiki_pages_attachments`）。
  - 差分：`Redmine::Helpers::Diff` の単語単位の差分（LCS の移植。Redmine 側の実装の癖も含めて同じ HTML を出す）。
  - 対象外（後のタスク）：マクロ（T-202）、見出し単位の編集、注釈（annotate）、Wiki ページのウォッチ、エクスポート（PDF / HTML / テキスト）、サイドバー（`Sidebar` ページ）の表示、通知・メンション・Webhook（Redmine 側）。

### 5.5 テキスト整形
- `Setting.text_formatting`：Redmine 7.0 の既定は `common_mark`（`markdown` は 2024-10 のマイグレーションで `common_mark` に置き換え済み）。古い DB には `textile` の本文が多い。
- CommonMark：commonmark-java（GFM のテーブル・取り消し線・自動リンク・タスクリスト拡張）で HTML にし、**許可リスト方式のサニタイザ**（jsoup の木に Redmine と同じ規則を適用）で無害化する。Redmine の CommonMark 実装（commonmarker + 独自サニタイズ）との出力差は正解比較テストで管理する。
- Redmine 記法：`#123`（チケット）、`r123`、`[[Wiki]]` / `[[project:Wiki|表示名]]`、`version#3`、`attachment:file.png`、`@user`、`{{toc}}` / `{{child_pages}}` / `{{include}}` / `{{collapse}}` などのマクロは、構文木の後処理として実装する（コード部分には適用しない）。
- Textile：Phase 1 は「整形しない（エスケープして改行だけ反映）」表示とし、Phase 3 で自前の Textile サブセット変換を実装する（ISSUES.md Q-04）。→ T-306 で実装（下の「T-306 で実装した範囲」）。
- 変換結果は本文のハッシュをキーにメモリキャッシュする（Redmine の `cache_formatted_text` 相当）。
- **T-109 で実装した範囲**（`org.tamacat.tickets.format`）：commonmark-java 0.33（表・取り消し線・自動リンク・脚注・タスクリスト・アラート）で HTML にし（生 HTML は残し、GFM のタグフィルターで `script` などを無効化。改行は Redmine の既定 `common_mark_enable_hardbreaks: true` と同じく `<br>`）、jsoup の木に対して Redmine の `SanitizationFilter` と同じ許可リスト・変換（コードの `language-*`、アラート、タスクリスト、脚注の id、`a href` の危険なスキーム、`style` の許可プロパティ）を適用する。続いて Redmine のスクラバー（外部リンクの `external` / `email`、自動リンクの補正、アラートの見出し、添付の画像 `![](pic.png)` の URL）、Redmine 記法のリンク（`pre` / `code` / `a` の外のテキストだけ。チケット `#12` / `##12` / `#12#note-3` / `#note-3`、`!` による無効化、`attachment:`、`user:` / `user#` / `@login`、`project:` / `project#`、`version:` / `version#`、`[[Wiki]]`）、見出しのアンカー（`<a name>` と「¶」）。
- Redmine 7.0.3 の `textilizable` と出力を正規化して突き合わせ済み（TextFormatCompatTest：33 の文 × 3 ユーザー。比較から外すのは、コードブロックのコピーボタン・アイコン・構文ハイライトの `span`・`title`・意味のない CSS クラス）。
- まだ：構文ハイライト（`language-x` のまま）、文書・フォーラム・ニュース・メッセージ・リポジトリへのリンク（P2 以降。テキストのまま）、変換結果のキャッシュ。
- **T-306 で実装した範囲**（Textile、C-11）：`text_formatting = "textile"` の本文（と添付の `.textile` のプレビュー）は `format.Textile` で HTML にする。Redmine 7.0.3 同梱の RedCloth3（`lib/redmine/wiki_formatting/textile/redcloth3.rb`）を Redmine の `Textile::Filter` の設定（`hard_breaks`、`no_span_caps`、`style` は許可プロパティだけ残す）と規則の順（表 → リスト → `h1.` / `p.` / `bq.` / `fn1.` → 画像 → `@code@` → 強調類 → `"リンク":URL` → 記号（略語 `ABC(…)`・脚注参照）→ `---` の罫線 → 自動リンク・メールリンク → Redmine 記法の復元）のまま移植した。文字列と正規表現で処理し、属性とコードは RedCloth と同じく退避用の印に置き換えるので、癖も含めて同じ出力になる。本文の HTML は `pre` / `code` / `kbd` / `notextile` 以外エスケープ。クラス・id には `wiki-class-` / `wiki-id-` を付け、リンク・画像の危険なスキーム（`javascript:` など）は変換しない。続いて Redmine のスクラバー：`<pre><code class="x">` の言語（`data-language`。画面のハイライト用に `language-x`）、添付の画像、高解像度画像。その後は CommonMark と同じく Redmine 記法のリンク・マクロ・見出しのアンカー・`{{toc}}`。
- Redmine 7.0.3 の `textilizable`（`Setting.text_formatting = "textile"`）と突き合わせ済み（TextileCompatTest：46 の文 × 3 ユーザー。TextFormatCompatTest と同じ正規化）。
- 画面：チケットの説明・注記はサーバーで変換した HTML を表示する。入力欄には「プレビュー」タブ（`POST /api/preview`）。
- **T-202 マクロ**（`Macros`）：Redmine と同じく、整形の前にマクロを `{{macro(n)}}` に置き換えて取り出し、リンクの処理のあとで `pre` / `code` の外に出力を戻す（中では元の文字列に戻す。`!{{x}}` は `{{x}}` と表示）。見出しのアンカーと `{{toc}}` は、マクロの出力を含む HTML の文字列全体に対して Redmine の `parse_headings` / `replace_toc` と同じ正規表現で処理する（取り込んだページの見出しも目次に入る）。
  - `{{toc}}` / `{{>toc}}` / `{{<toc}}`（見出し 1〜4、右・左寄せ）、`{{child_pages}}`（引数なしは Wiki ページから。`Foo`、`project:Foo`、`parent=1`、`depth=n`）、`{{include(Foo)}}`（見出しのアンカーなしで整形、循環の検出、閲覧権限）、`{{collapse(表示, 隠す)
本文
}}`、`{{thumbnail(file.png, size=300, title=...)}}`、`{{issue(123, project=true, subject=false, tracker=false)}}`、`{{recent_pages(days=, limit=, time=, project=, include_subprojects=)}}`。引数の分割（`split_macro_args`）・`key=value` の取り出し・エラー表示（`flash error`、利用者の言語）も Redmine のまま。
  - `collapse` は CSP がインラインの `onclick` を禁じるため、`onclick` を付けず `hidden` 属性を加え、画面側（`WikiText`）が `a.collapsible` のクリックで開閉する。`thumbnail` の画像は `/attachments/thumbnail/{id}/{size}`（縮小は T-211 まで行わず画像そのものを返す）。
  - 比較（MacroCompatTest）：38 の文を Wiki ページとチケットの文脈で、3 ユーザー・英語と日本語で `textilizable` と突き合わせて一致（`collapse` の乱数の id と Redmine の `onclick` だけ除外）。
  - 対象外：`hello_world`（見本）、`macro_list`、プラグインのマクロ。Textile の本文のマクロは CommonMark と同じ扱い。

### 5.6 添付ファイルとストレージプラグイン
```java
public interface AttachmentStorage {
    String id();                                           // "local", "s3"
    StoredFile store(String filename, LocalDateTime createdOn, InputStream in);  // disk_directory, disk_filename, size, sha256
    InputStream open(String diskDirectory, String diskFilename) throws IOException;
    void delete(String diskDirectory, String diskFilename) throws IOException;
    boolean exists(String diskDirectory, String diskFilename);
    default Optional<URI> presignedDownload(String diskDirectory, String diskFilename, String contentType, String contentDisposition) { return Optional.empty(); }
}
```
- 実装は `java.util.ServiceLoader` で読み込み、設定 `TTKT_ATTACHMENT_STORAGE=local|s3` で選ぶ。新しいストレージは JAR を追加するだけで増やせる。
- **local**：Redmine と同じ配置。`disk_directory` = 作成日時の `YYYY/MM`、`disk_filename` = `yyMMddHHmmss_` + 名前（`[A-Za-z0-9_.-]` だけで 50 文字以内なら元の名前、そうでなければ名前の MD5 16 進 + 拡張子）。同名があれば時刻を進めて再試行（`O_EXCL` 相当の `CREATE_NEW`）。`digest` は SHA-256。同じ `disk_filename` を参照する別の行が残っていれば実体を消さない。
- **s3**：オブジェクトキーは `<prefix>/<disk_directory>/<disk_filename>`。キーの組み立てを local と同じにしておくことで、ローカル → S3 の移行（ファイルのコピーだけ）と S3 → ローカルへの戻しができる。エンドポイント・リージョン・パス形式（MinIO 等）・バケット・認証情報（環境変数またはファイル。IAM ロール・インスタンスプロファイルには対応しない）を設定する。ダウンロードはアプリ経由のストリーミングを既定とし、署名付き URL へのリダイレクトは設定で選べる（権限確認は必ずアプリで行う）。
- **T-402 で実装した範囲（s3）**：別モジュール `tamacat-tickets-storage-s3`（新しい実行時依存なし。WAR に同梱し、`TTKT_ATTACHMENT_STORAGE=s3` のときだけ使う）。
  - 設定：`TTKT_ATTACHMENT_S3_BUCKET`（必須）、`_PREFIX`（既定なし）、`_REGION`（`us-east-1`）、`_ENDPOINT`（`https://s3.<region>.amazonaws.com`）、`_PATH_STYLE`（false。MinIO などは true）、`_ACCESS_KEY_ID`、`_SECRET_ACCESS_KEY`（`_FILE` 可）、`_SESSION_TOKEN`（`_FILE` 可）。認証情報がなければ `AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY` / `AWS_SESSION_TOKEN`。`_TIMEOUT`（60 秒）。
  - 保存：一時ファイルに書きながら SHA-256 とサイズを求め、名前は local と同じ規則。HEAD で空きを確かめ、`If-None-Match: *` 付きの PUT（412 / 409 は使用中）。使用中なら時刻を進めて再試行する。本文の SHA-256 を `x-amz-content-sha256` に入れて署名するので、転送中の破損はサーバーが拒む。
  - 書き込みの確認（管理画面の情報）は小さなオブジェクト `<prefix>/.ttkt-probe/…` の PUT と DELETE。
  - ダウンロード：既定はアプリ経由のストリーミング。`_PRESIGNED_DOWNLOAD=true` で、権限と存在を確かめた後に署名付き URL（`_PRESIGNED_TTL` 秒、既定 300。`_PRESIGNED_ENDPOINT` でブラウザーから届くアドレスに変えられる）へ 302 で送る（`Cache-Control: no-store`）。`response-content-type` / `response-content-disposition` を署名に含めるので、型（PDF は常に `application/pdf`、T-309）と名前はアプリで送る場合と同じ。サムネイルは常にアプリから送る。
  - 移行ツール `S3Copy`：`to-s3 <files>`（ローカル → S3）、`to-local <files>`（S3 → ローカル）、`create-bucket`、`--dry-run`。同じ名前で同じサイズのものは飛ばすので何度でも流せる（OPERATIONS.md 7）。
  - 検証：MinIO のイメージは取得できなくなっていたため（docker.io / quay.io とも拒否）、RustFS・VersityGW・SeaweedFS の 3 つで `S3ServerTest`（`TTKT_TEST_S3_ENDPOINT` を設定したときだけ動く）を通した。誤った秘密鍵はどれも `SignatureDoesNotMatch` で拒まれる。署名は AWS の文書の例（GET / PUT / 一覧 / 署名付き URL）と一致する（`SigV4Test`）。
- アップロード：Redmine と同じく「先にアップロードしてトークンを受け取り、チケット保存時に関連付ける」2 段階（`attachments.container_id` が NULL の仮登録）。期限切れの仮登録は定期的に消す。
- 上限：`Setting.attachment_max_size`（KB）、`attachment_extensions_allowed` / `denied`。
- サムネイル（画像）：JDK の `ImageIO` で生成し、ローカルの作業ディレクトリにキャッシュ（Phase 2）。
- **T-108 で実装した範囲**：SPI（`AttachmentStorage` / `AttachmentStorageProvider`、`META-INF/services`）と local（`TTKT_ATTACHMENT_LOCAL_PATH`、既定 `files`）。アップロードは `POST /api/uploads?filename=&content_type=`（本文は `application/octet-stream`、Redmine と同じく他の型は 406）で、容器のない行とトークン `id.digest` を返す。チケットの作成・更新の `uploads`（`[{token, filename, description, content_type}]`）で添付し、更新では履歴の先頭に「ファイル … を追加」が入る。説明は `strip` され、渡さなければ空文字になる（Redmine と同じ）。見つからないトークンは保存失敗、拡張子などで不正なファイルは添付せずに保存する。同じ内容（SHA-256 とサイズ）の古いファイルがあれば、その実体を使い新しいファイルを消す（`reuse_existing_file_if_possible`）。
- ダウンロードは Redmine と同じ URL（`/attachments/download/{id}/{filename}`、`/attachments/{id}` もファイルを返す）。チケットが見えて `view_issues` があるとき（容器のないファイルは投稿者だけ）。PDF だけ `inline`、ETag は digest。削除は `DELETE /api/attachments/{id}`：チケットが見えて属性を編集できるときで、チケットの行は更新せずに履歴「ファイル … を削除」を作る。実体はほかの行が使っていなければ消す。
- 履歴を作るとき・作成後の自動ウォッチで Redmine はユーザーの `pref` を読み、行がなければ既定値（`default_users_*` とマイページの既定レイアウト）で `user_preferences` を作る。tamacat-tickets も同じ行を作る。
- Redmine 7.0.3 と DB 差分で突き合わせ済み（AttachmentCompatTest：アップロード・日本語名・拒否される拡張子・同じ内容・権限のない利用者・作成時と更新時の添付・不明なトークン・削除）。

### 5.7 認証
| 項目 | 方針 |
|---|---|
| パスワード | Redmine と同じ `SHA1(salt + SHA1(password))`（`users.salt` は 16 バイトの 16 進）で検証・保存する。互換のため強いハッシュに置き換えられない点は ISSUES.md Q-07 |
| ログイン ID | 大文字小文字を区別しない（Redmine 7.0 は `LOWER(login)` の索引を追加済み） |
| ロックアウト | Redmine には無い。アカウントごと（既定 5 回失敗で 15 分）と接続元ごと（15 分に 20 回）。`ttkt_login_failures` / `ttkt_login_attempts`（7 日保持）に記録し、拡張テーブルを使えないとき（純互換・参照専用）はメモリで数える。設定 `security.*`（T-009） |
| 2 段階認証（TOTP） | Redmine 互換：`users.twofa_scheme = 'totp'`、`twofa_totp_key` は `database_cipher_key` 由来の鍵で `aes-256-cbc:<base64>--<base64iv>` 形式に暗号化、`twofa_totp_last_used_at` より後のコードだけ受け付ける。バックアップコードは `tokens.action = 'twofa_backup_code'`（10 個）。`twofa_required`（ユーザー / グループ / 全体設定）を尊重する |
| パスキー | 拡張（`ttkt_passkey_users`・`ttkt_user_passkeys`、V005）。tamacat-monitor の `security.webauthn`（自前の CBOR / COSE 検証、ES256・EdDSA・RS256、attestation は `none`）を流用（T-403）。詳細は下記 |
| API キー | `tokens.action = 'api'`（40 桁の 16 進）。`X-Redmine-API-Key` ヘッダ、`key` パラメータ、Basic 認証（ユーザー名に API キー）を受け付ける |
| 自動ログイン | `tokens.action = 'autologin'`、有効日数は `Setting.autologin` |
| パスワード再設定 | `tokens.action = 'recovery'`（メール送信が必要なので Phase 3） |
| セッション | **サーバーに状態を持たない署名付きトークン**（T-407、tamacat-monitor と同じ方式）。どのノードでも同じトークンを検証できるので、ロードバランサーはスティッキーセッションなしの単純な振り分けでよい（全ノードで `TTKT_SESSION_SECRET` と DB を共有する）。Cookie は HttpOnly / Secure / SameSite=Lax（メール中のリンクから開けるよう Lax）。サインインのたびに新しいトークンと CSRF トークン（固定化対策）。トークンにはユーザー ID だけを持ち、リクエストごとに `users.status` を確認する。未サインインでページを開くと `back_url` 付きでサインイン画面へ（このアプリのパスだけ受け付ける）。詳細は下記 |
| 未対応の利用者 | TOTP 以外の 2 段階認証方式のユーザーは、パスワードが正しくてもサインインさせない（迂回しない） |
| LDAP | Redmine 互換（`auth_sources`、`AuthSourceLdap`）。JDK の JNDI で実装（T-404）。**既定で無効**（`TTKT_LDAP_ENABLED=true` で有効）。詳細は下記 |

- **パスキー（T-403）**：Redmine には無い機能。Redmine では同じユーザーがこれまでどおりパスワード（と Redmine の 2 段階認証）でサインインする。
  - 有効にする：`TTKT_WEBAUTHN_RP_ID`（tamacat-tickets の URL のホスト名。例 `tickets.example.com`）。受け付けるオリジンは `TTKT_WEBAUTHN_ORIGINS`（カンマ区切り、既定 `https://<RP ID>`）、認証器に出る名前は `TTKT_WEBAUTHN_RP_NAME`。RP ID がないか拡張テーブルがない（純互換モード・読み取り専用モード）ときは使えない。
  - **パスキーだけのサインイン**：ログイン ID なし（discoverable credential）、ユーザー検証（指紋・顔・PIN）必須なので、それだけで多要素。Redmine の 2 段階認証を設定したユーザーもコードは聞かない。失敗は接続元ごとの制限に数える（アカウントのロックには数えない。どのユーザーか分からないため）。アカウントの状態（未有効化・ロック）は署名を確かめた後でだけ伝える。`last_login_on` を更新する。
  - **2 段階目**：パスワードの後、Redmine の 2 段階認証（TOTP）があるかパスキーを持っていれば 2 段階目を求める。TOTP とパスキーのどちらでもよい（ユーザー検証は不要）。2 分・3 回は TOTP と共通。パスキーを登録すると、Redmine の 2 段階認証がなくてもパスワードだけではサインインできなくなる。REST API の Basic 認証は変わらない（2 段階目は画面のサインインだけ）。
  - 管理（個人設定）：一覧・追加（sudo モード）・名前の変更・削除（sudo モード）。1 人 20 個まで。チャレンジは `TTKTFLOW` に置き、使うと消す（5 分）。
  - 管理者：ユーザーの編集画面で「パスキーをすべて削除」（端末をなくしたとき。sudo モード）。ユーザーの削除でパスキーも消す（Redmine 側で消したユーザーのパスキーは残るが使えない）。
  - 監査ログ：`login`（`method: passkey`）、`login.twofa`（`method: passkey`）、`passkey.add` / `.rename` / `.delete` / `.reset`。
  - 確かめたこと：Python のソフトウェア認証器（ES256）で、登録・チャレンジの再利用の拒否・2 段階目・パスキーだけのサインイン・ユーザー検証なし／別オリジン／別ブラウザーでの再送の拒否・削除・管理者による削除（26 項目）。画面はサインインと個人設定の表示まで（実際の認証器は未確認）。

- **LDAP 認証（T-404）**：Redmine の `AuthSourceLdap` と同じ `auth_sources` の行を使う（Redmine と tamacat-tickets のどちらで作った行も両方で使える）。
  - **既定で無効**（攻撃面を増やさないため）。`TTKT_LDAP_ENABLED=true`（`ldap.enabled`）のときだけ有効。無効のときは：ディレクトリに一切接続しない（その場登録の問い合わせ・接続テスト・候補の検索をしない）、`/api/admin/auth_sources` と `/auth_sources` は 404、管理画面のメニューとユーザーの認証方式の選択を出さず、ユーザーの `auth_source_id` は API から変えられない（送っても無視）。`auth_source_id` のあるユーザーはどのパスワードでもサインインできず、応答は誤ったパスワードと同じ `error.login.invalid`（LDAP のユーザーかどうかを区別させない。失敗はロックアウトに数える）。署名付きの `TTKTFLOW` に登録の続きが残っていても使わない。
  - サインイン（`User.try_to_login!`）：`auth_source_id` のあるユーザーはディレクトリでパスワードを確かめ、`hashed_password` は使わない。知らないログイン ID は「あわせてユーザーを作成」（`onthefly_register`）の認証方式に順に問い合わせ、見つかれば名前・苗字・メールを属性から取って有効なユーザーを作り、サインインさせる（言語は `default_language`）。作れないとき（メールがない・使われている、必須のカスタムフィールド）は Redmine の `onthefly_creation_failed` と同じく登録画面へ：ログイン ID と認証方式を `TTKTFLOW` に署名付きで置き（30 分）、ログイン ID とパスワードのない登録画面で残りを入れると有効なユーザーとしてサインインする（自己登録が無効でも）。
  - 検索：`(&(objectClass=*)<フィルタ>(<ログイン名属性>=<ログイン ID>))`。ログイン ID は RFC 4515 のエスケープ（`*` や `)` で別の人に一致しない）。見つかった DN でバインドしてパスワードを確かめる（空のパスワードは匿名バインドになるので失敗にする）。アカウントに `$login` を含めるとユーザー自身として検索（DN 用にエスケープ）。
  - 接続：`ldap://`、`ldaps://`（証明書を検証する / しない）。タイムアウト（既定 20 秒）は接続と読み取りの両方。参照（referral）はたどらない。サーバーにつながらないときは失敗として記録し、利用者には「ログイン ID かパスワードが違う」と返す（Redmine と同じ）。失敗の回数はパスワードと同じくロックアウトに数える。
  - アカウントのパスワード（`account_password`）は Redmine と同じく `database_cipher_key`（`TTKT_DATABASE_CIPHER_KEY`）で暗号化して保存する。画面と API には返さない（変えるときだけ送る）。
  - 管理（`/auth_sources`）：一覧・作成・編集・削除（使っているユーザーがいれば不可）・接続テスト。検証は Redmine と同じ（名称は必須・60 文字・重複不可、ホストとポートとログイン名属性は必須、属性は 30 文字で前後の空白を除く、フィルタの構文）。編集と削除は sudo モード。ユーザーの編集画面で認証方式を選べ（LDAP のときはパスワードの欄を出さない）、新しいユーザーのログイン ID にディレクトリのユーザーを候補に出す（`autocomplete_for_new_user`）。
  - LDAP のユーザーはパスワードを変えられない（Redmine と同じ）。sudo モードの確認はディレクトリのパスワードで行う。REST API の Basic 認証も同じ。
  - 確かめたこと：OpenLDAP（osixia/openldap 1.5.0）で、その場登録・メールのないユーザーの登録画面・フィルタ・誤ったパスワード・`$login`・LDAPS（検証あり / なし）・接続テスト（バインドの失敗）・候補の検索・削除の拒否。tamacat-tickets で作った認証方式の行で Redmine 7.0.3 もサインインでき、Redmine がその場登録したユーザーの行と同じ形になること。

- **ステートレスなセッション（T-407）**：サーバーのメモリーにも DB にもセッションを持たない（コンテナの `HttpSession` は使わず、JSP も `session="false"`）。tamacat-monitor の T-108 と同じ方式。
  - `TTKTSESSION`：JWT（HS256 のみ。ヘッダーが固定値と一致しないトークンは拒否し、`alg: none` などを受け付けない）。中身はユーザー ID・サインイン時刻・発行時刻・期限・CSRF トークン・sudo モードの時刻・選んだ言語・サインイン時の 2 段階認証の方式・2 段階認証の設定が必要か。
  - 署名鍵は `HMAC-SHA256(TTKT_SESSION_SECRET から導出した鍵, ユーザー ID とユーザーごとのセッション鍵)`。セッション鍵は拡張テーブル `ttkt_session_keys`（V004）の 32 バイトの乱数で、初回サインインで作る。DB の内容だけではトークンを作れない。
  - **サインアウトでセッション鍵を作り直す**：そのユーザーの全セッション（全ブラウザー・全ノード）が即座に無効になる（Redmine のサインアウトはその端末だけ）。パスワード変更（どちらのアプリでも）と 2 段階認証の有効化は、これまでどおり `passwd_changed_on` とサインイン時の方式の比較でそれより前のセッションを終わらせる（T-309）。
  - 拡張テーブルがない（純互換モード・読み取り専用モード）ときは、セッション鍵を Redmine のパスワードのハッシュとソルトから導出する。パスワードの変更で全セッションが終わるが、サインアウトでほかの端末のセッションは終わらない。
  - 期限：無操作 `TTKT_SESSION_TIMEOUT_MINUTES`（既定 30 分）。操作中は 1 分に 1 回まで発行し直して延ばす。サインインからの上限は `TTKT_SESSION_ABSOLUTE_TIMEOUT_HOURS`（既定 12 時間）。ノード間の時計のずれは 60 秒まで。
  - サインイン前は CSRF トークンと言語だけの匿名トークン（`TTKT_SESSION_SECRET` から導出した別の鍵で署名）。
  - `TTKTFLOW`：要求の間の短い状態を入れる署名付きトークン。2 段階目の待ち（Redmine と同じく 2 分・3 回）、WebAuthn のチャレンジ（T-403）、次の画面のメッセージ（flash）は 5 分。パスワード再設定のトークン（AES-256-GCM で暗号化）と有効化メールの再送を頼めるユーザーは 30 分。並行する要求がセッションのトークンを発行し直しても消えないように分けている。サーバーに状態がないためチャレンジの使用済みは記録できず、期限内に Cookie と応答の組を盗まれると再送できる（TLS 前提）。
  - `TTKT_SESSION_SECRET`（または `_FILE`、32 文字以上）は全ノードで同じ値にする。設定がなければ起動時に乱数で作り（警告を記録）、再起動でサインインし直しになり、複数のノードでは使えない。
  - 通知メールの送信待ち（`ttkt_mail_queue`）は、取り出すときに `next_attempt_at` を 10 分先に進める条件付き更新で確保し、複数のノードが同じメールを送らないようにした。
  - 確かめたこと：同じ秘密鍵の 2 台に要求を交互に送り、サインイン・CSRF・言語・別ノードでの 2 段階認証・改ざん（ユーザー ID の書き換え）の拒否・サインアウトによる別ブラウザーの切断（18 項目）、2 台の再起動後もサインインが続くこと、画面でのサインインと別ノードでの表示。

- **マイアカウント（T-111）**：Redmine の `MyController#account` / `#show_api_key` / `#reset_api_key`（`AccountService`、画面 `/my/account`、API `/api/my/account`・`/api/my/api_key`）。名前（名は 30 文字まで）・メールアドレス（前後の空白を除きドメインは Punycode、形式・254 文字・重複（大文字小文字を区別しない）・許可 / 拒否ドメイン）・言語・メール通知、個人設定（`hide_mail`・`time_zone`・`comments_sorting`・`no_self_notified`・`auto_watch_on`）。`user_preferences.others` は読み込んで書き戻し、知らないキーは残す。保存時は Redmine の `clear_unused_block_settings` と同じくマイページの既定レイアウトを補う。メールアドレスを変えるとログイン用トークン（recovery・autologin・session）を消す。API キーは表示時になければ作り、リセットで作り直す（1 ユーザー 1 つ）。
  - Redmine の sudo モード：変更と API キーは、直近 15 分以内にパスワードを入力していること（サインインも含む）。切れていれば 403 `error.sudoRequired` を返し、画面はパスワードを聞いて同じ操作をやり直す。
  - Redmine 7.0.3 と DB 差分で突き合わせ済み（AccountCompatTest：`others` のバイト単位の一致を含む）。メールの誤りのキーは Redmine では `email_address.address`、API では `mail`。

- **2 段階認証の検証（T-112）**：Redmine で設定済みのユーザーのサインイン 2 段階目（`TwofaService`）。設定・解除・バックアップコードの再発行は 5.23（T-305）。
  - パスワードが正しければ（Redmine と同じくこの時点で `last_login_on` を更新）、セッションに 2 分間有効の「2 段階目待ち」を置き、`POST /api/login/twofa` {"code"} でコードを確かめてからサインインさせる。誤りは 3 回まで、超えたら最初から（Redmine の twofa セッションと同じ）。
  - TOTP：SHA-1・6 桁・30 秒（RFC 6238）、現在と 1 つ前の区間を受け付け（ROTP の `drift_behind: 30`）、`twofa_totp_last_used_at` 以前の区間は再利用として拒む。成功時は `twofa_totp_last_used_at` と `updated_on` を更新。空白は無視。
  - バックアップコード：`tokens`（`twofa_backup_code`、小文字・空白なし）。使ったら消す。ほかのユーザーのコードは受け付けない（Redmine と同じく、その有効ユーザーのトークンの `updated_on` は 1 分以上前なら更新される）。
  - Redmine が `database_cipher_key` で暗号化した鍵（`aes-256-cbc:data--iv`、鍵は SHA-256 の 16 進の先頭 32 文字）は、`TTKT_DATABASE_CIPHER_KEY`（または `_FILE`）に同じ値を設定すれば読める。設定がなければその利用者はサインインできない（エラーを記録）。
  - 設定 `twofa`（必須・管理者は必須・グループで必須）で 2 段階認証を求められているのに未設定のユーザーは、Redmine と同じくサインインさせて設定画面に進める（5.23）。
  - Redmine 7.0.3 と突き合わせ済み（TwofaCompatTest：コードの受理と再利用の拒否、バックアップコード、誤ったコード、パスワード段階、設定による要求、暗号化された鍵）。

### 5.8 画面（UI）
- tamacat-monitor と同じく **JSP がシェル、Svelte のアイランドが各画面**。データは画面用 JSON API（`/api/ui/...`）から取得する。
- 主要画面と URL（Redmine と同じ形）：

| 画面 | URL |
|---|---|
| ホーム / マイページ | `/`、`/my/page` |
| プロジェクト一覧・概要 | `/projects`、`/projects/:id` |
| チケット一覧・作成 | `/projects/:id/issues`、`/issues`、`/projects/:id/issues/new` |
| チケット詳細・編集 | `/issues/:id` |
| 作業時間 | `/projects/:id/time_entries`、`/time_entries` |
| Wiki | `/projects/:id/wiki`、`/projects/:id/wiki/:title`、`/history` |
| ロードマップ・バージョン | `/projects/:id/roadmap`、`/versions/:id` |
| 活動 | `/projects/:id/activity` |
| 添付 | `/attachments/:id`、`/attachments/download/:id/:filename` |
| 管理 | `/admin`、`/users`、`/groups`、`/roles`、`/trackers`、`/issue_statuses`、`/workflows`、`/custom_fields`、`/enumerations`、`/settings` |
| アカウント | `/login`、`/logout`、`/my/account`、`/my/twofa/...` |

- 一覧は tamacat-svelte-ui の表（行の絞り込み、列設定、ページ分割）を基本にしつつ、**チケット一覧は件数が多いのでサーバー側で絞り込み・並べ替え・ページ分割**する（Redmine のクエリと同じ条件を API に渡す）。
- テキスト入力は Markdown のプレビュー付きエディタ（サーバーで整形した HTML を表示）。
- i18n：英語・日本語。文言は `messages*.properties` に自前で用意する（Redmine の翻訳ファイルは複製しない）。ただし**ステータス名・トラッカー名などは DB の値をそのまま表示する**。
- 表示設定（利用者ごと、ブラウザーの localStorage）：配色（システム・ライト・ダーク）と密度は tamacat-svelte-ui の `data-theme` / `data-density`。テーマ（Tamacat・フォレスト・サンセット・スレート・標準）は tamacat-svelte-ui にないので、その CSS 変数を `src/app/themes.css` の `data-color` で上書きする。ほかにチケット一覧の行の色分け。左メニューは見出しのボタンで開閉し、広い画面での開閉もブラウザーに残す。

### 5.9 Redmine 互換 REST API（T-401）
`org.tamacat.tickets.web.rest`（`RestFilter`、`RestApi` のルート表、リソースごとのクラス）。Redmine と同じ URL に `.json` を付けた要求に答える。
- 受け付け：パスが API のリソース（`/issues.json`、`/projects/demo/issues.json` など）に一致するときだけ `RestFilter` が答え、ほかは画面と画面用 API に回す（`/attachments/download/1/x.json` はダウンロードのまま）。リソースにない HTTP メソッドは、Redmine と同じく認証の前に 404。XML（`.xml`）は対象外（要望があれば検討）。
- 認証（Redmine の `find_current_user` の API の場合）：Cookie セッションは使わない。API キー（`key` パラメーターか `X-Redmine-API-Key`。`tokens` の `api` で、有効な利用者だけ）、または HTTP Basic（ログインとパスワード、またはログインに API キー）。管理者は `X-Redmine-Switch-User` で別の利用者として操作できる（有効な利用者でなければ 412）。Basic のパスワードはサインインと同じ `LoginService` で確かめる（ロックアウトと `last_login_on` の更新を含む）。2 段階認証の利用者は 401、パスワードの変更が必要な利用者は 403。
- 応答：`rest_api_enabled` が無効なら 403。利用者が決まらなければ 401（キーを渡していないときは `WWW-Authenticate: Basic realm="Redmine API"`）。見つからない 404 と権限がない 403 は、Redmine の `head` と同じく本文なし。`Cache-Control: no-store`。JSONP は `jsonp_enabled` のときだけ。
- 匿名アクセス（`login_required` が無効なときの公開プロジェクト）は画面と同じく対象外で、資格情報のない要求は常に 401。
- JSON：Redmine のビュー（`*.api.rsb`）と同じキーと順序。日時は UTC の `xmlschema(0)`（`2026-11-27T13:49:53Z`）、時間は Ruby の Float の書き方（`1.5`、`2.0`）。FLOAT 列の合計は DB の値をそのまま使う（`sum(:hours)` と同じ丸め）。`offset` / `limit`（1〜100、既定 25）/ `page`、`total_count` / `offset` / `limit`（`nometa` か `X-Redmine-Nometa` で省く）、`include`。
- 読み取り（GET）のリソース：
  - チケット：一覧（`/issues.json`、`/projects/:id/issues.json`。画面と同じフィルター・`sort`・`query_id`）と詳細（`include`：children、attachments、relations、changesets、journals、watchers、allowed_statuses）。予定工数・作業時間の合計は Redmine と同じく見えるものだけを足す。
  - プロジェクト：一覧（既定は有効なもの、`status` で変更）と詳細（`include`：trackers、issue_categories、enabled_modules、time_entry_activities、issue_custom_fields）。
  - 利用者：`/users/current.json`、`/users/:id.json`（`Principal.visible`、`include`：memberships、groups）。`api_key` は本人と管理者にだけ返し、キーがなければ作る（Redmine の `User#api_key` と同じ）。
  - マスタ：`issue_statuses`、`trackers`、`enumerations/issue_priorities`・`time_entry_activities`・`document_categories`、`custom_fields`（管理者）、`roles`、`roles/:id`。
  - メンバー（`/projects/:id/memberships.json`、`/memberships/:id.json`）、バージョン（`/projects/:id/versions.json`、`/versions/:id.json`）、カテゴリ（`/projects/:id/issue_categories.json`、`/issue_categories/:id.json`）、作業時間（`/time_entries.json`、`/projects/:id/time_entries.json`、`/time_entries/:id.json`）、Wiki（`/projects/:id/wiki/index.json`、`/projects/:id/wiki/:title[/:version].json`）、添付ファイル（`/attachments/:id.json`）。
- Redmine が並べ替えず DB の実行計画で順が決まる一覧（利用者の memberships、ウォッチャー、共有バージョン）は、検証環境の Redmine と同じ順（プロジェクトの id、id の順）にしている。
- 作成・更新・削除：本文は JSON（`Content-Type: application/json`。不正な JSON は Rails と同じ 400 `{"status":400,"error":"Bad Request"}`）。画面と同じサービス（権限・検証・注記・通知）を通る。
  - チケット：`POST /issues.json`・`/projects/:id/issues.json`（201、`Location`、`show.api.rsb` の本文。`copy_from` も可）、`PUT /issues/:id.json`（204）、`DELETE /issues/:id.json`（204。`todo` がなければ作業時間も削除）。`custom_fields`（`[{"id", "value"}]`）、`uploads`、`watcher_user_ids`、`notes` / `private_notes`、`lock_version`（古ければ Redmine と同じくメッセージのない 422）。
  - ウォッチャー（`POST /issues/:id/watchers.json`、`DELETE /issues/:id/watchers/:user_id.json`）、関連（`GET` / `POST /issues/:id/relations.json`、`GET` / `DELETE /relations/:id.json`）。
  - アップロード（`POST /uploads.json?filename=`、本文は `application/octet-stream`、ほかの種類は 406。201 `{"upload": {"id", "token"}}`）と添付ファイルの削除（`DELETE /attachments/:id.json`）。
  - 作業時間：`POST /time_entries.json`・`/projects/:id/time_entries.json`・`/issues/:id/time_entries.json`（201）、`PUT` / `DELETE /time_entries/:id.json`（204）。
  - Wiki：`PUT /projects/:id/wiki/:title.json`（新しいページは 201 と `Location`、既存のページは 204、古い `version` は 409。`parent_title`、`uploads`）、`DELETE`（204。`todo` がなければ下のページは親なしになる）。
  - 検証エラーは 422 `{"errors": [...]}`。件数と順序（検証の順。T-503 で順序を保つよう直した）は Redmine と同じだが、文言は tamacat-tickets の言語ファイル（利用者の言語、英語か日本語）による（"Subject cannot be blank"、「題名 を入力してください」。日本語も Rails の既定どおり項目名の後に空白）。Redmine の訳文は持たない（1 章）。
- 対象外（Redmine と違う点）：
  - `PATCH`：Redmine の更新は `PUT` と `PATCH` のどちらでもよいが、tamacat-httpd 1.7 の HTTP 解析部が `PATCH` を知らず 501 を返す（tamacat-tickets には届かない）。`PUT` を使う。Tomcat に直接、または別のプロキシからなら `PATCH` も受け付ける。
  - フォーム形式（`application/x-www-form-urlencoded` の `issue[subject]=...`）の本文、XML。
  - `PUT /attachments/:id.json`（添付ファイルの名前・説明の変更）、チケットの更新と同時の作業時間（`time_entry`）、プロジェクト・メンバー・バージョン・カテゴリ・利用者・グループの作成・更新・削除（画面と画面用 API で行う）。これらの URL は 404。
  - 本文のない新しい Wiki ページ：Redmine 7.0.3 は内容のないページを作って 204 を返すが、tamacat-tickets は 422（Text cannot be blank）。
- 比較：同じ DB を使う Redmine 7.0.3 と応答を比べる（docker/README.md）。
  - 読み取り（`docker/restcompat/compare.py`）：約 90 の URL × 4 人（管理者と、権限の違うメンバー 3 人）と認証の 10 通りで、ステータスと JSON（キーの順序まで）が一致（371 / 371）。
  - 書き込み（`docker/restcompat/compare_writes.py`）：チケット・ウォッチャー・関連・アップロード・作業時間・Wiki の作成・更新・削除と、権限・検証・競合のエラーの 76 通りで、ステータスと応答、書き込んだ後の読み取りの結果が一致（76 / 76。422 は件数で比較）。

### 5.10 作業時間（T-203）
`org.tamacat.tickets.timelog`（`TimeEntryService` / `TimeReport`）、`/api/time_entries`、画面は Redmine と同じ URL（`/time_entries`、`/projects/{id}/time_entries[/new|/report]`、`/issues/{id}/time_entries/new`、`/time_entries/{id}/edit`）。
- 表示：`TimeEntry.visible_condition`（`view_time_entries` と、ロールの `time_entries_visibility`：`all` / `own`）。チケットは見えるときだけ結合する（`left_join_issue`）。
- 一覧（`TimeEntryQuery`）：フィルターは日付（`spent_on`、`from` / `to`）・プロジェクト・サブプロジェクト・チケット（`=` / `~` 子チケットを含む / `*` / `!*`）・チケットのトラッカー / ステータス / バージョン / カテゴリ / 件名・ユーザー・作成者・作業分類（プロジェクトの上書きを含む）・プロジェクトのステータス・コメント・時間。値のないフィルターは Redmine と同じく無視する。並べ替えは Redmine の各列の式（`author` は Redmine と同じく作業者の名前で並ぶ）に `time_entries.id ASC` を加える。時間の合計（小数 2 桁）。グループ化・保存クエリ・CSV は T-205 / T-210。
- 記録・編集・削除（`TimelogController`）：時間は `String#to_hours`（`1.5`、`1,5`、`1:30`、`1h30`、`90m` など）。既定の作業分類（`default_activity_id`：ロールの既定、プロジェクトの上書き、全体の既定）、プロジェクトの作業分類（無効にした上書きは除く）、チケットは見えて `log_time` のあるプロジェクトのもの（プロジェクト未指定ならチケットのプロジェクトにする）、他人の記録は `log_time_for_other_users` と記録できるメンバー、設定 `timelog_required_fields` / `timelog_accept_0_hours` / `timelog_max_hours_per_day` / `timelog_accept_future_dates` / `timelog_accept_closed_issues`、コメント 1024 文字。`tyear` / `tmonth` / `tweek`（ISO 週）を書く。編集・削除は `editable_by?`（自分の記録は `edit_own_time_entries`、他人のは `edit_time_entries`）。日付の既定は利用者のタイムゾーンの今日で、Redmine と同じくこのとき利用者の設定行がなければ作る。作業時間のカスタムフィールドは値の保存と必須・リストの検査まで（書式の細かい検査は後で）。
- レポート（`Redmine::Helpers::TimeReport`）：基準（プロジェクト・ステータス・バージョン・カテゴリ・ユーザー・トラッカー・作業分類・チケット、3 つまで）と期間（年・月・週・日）で合計する。カスタムフィールドの基準は後で。
- 比較（TimelogCompatTest）：記録・編集・削除の DB の変更と結果、一覧（13 のフィルター・並べ替え・表示範囲）、レポート（4 通り）が Redmine 7.0.3 と一致。

### 5.11 バージョン・ロードマップ・カテゴリ（T-204）
`org.tamacat.tickets.version`（`VersionService` / `VersionEditService` / `CategoryService`）、`/api/versions`、`/api/issue_categories`。画面は Redmine と同じ URL（`/projects/{id}/roadmap`（`/versions`）、`/versions/{id}[/edit]`、`/projects/{id}/versions/new`、`/projects/{id}/settings[/versions|/categories]`、`/projects/{id}/issue_categories/new`、`/issue_categories/{id}/edit`）。
- ロードマップ（`VersionsController#index`）：`shared_versions` と、サブプロジェクトを含めるとき（既定は `display_subprojects_issues`）はサブプロジェクトの見えるバージョン。`Version#<=>`（期日、なしは後ろ、名前は Ruby の文字列比較、id）で並べ、完了したもの（`completed?`：終了、または期日を過ぎて未完了のチケットがない）は「完了したバージョン」に分ける。関連するチケットは選んだトラッカー（既定は `is_in_roadmap`）・対象のプロジェクトの見えるものを、プロジェクトの木・トラッカー・id の順に出す。ほかのプロジェクトのバージョンで関連するチケットがないものは出さない。
- 進捗（`FixedIssuesExtension`、見えるチケットについて）：完了率は完了したチケットの割合、進捗率は予定工数で重み付けした進捗率（親チケットは見える子孫の予定工数の合計、予定工数がないものは平均で数える。Ruby の `Array#sum` と同じ補正付きの和）。
- バージョンの画面（`#show`）：予定工数・残工数（見えるチケット）、作業時間（`allowed_to_view_all_time_entries?` のとき、すべてのチケット）、「チケットの集計」（トラッカー・ステータス・優先度・作成者・担当者・カテゴリ。並びは Redmine の `<=>`、なしは最後）。
- 作成・更新・削除（`manage_versions`）：安全な属性、`allowed_sharings`（`system` は管理者、`hierarchy` / `tree` はルートのプロジェクトで `manage_versions`）、検証（名前の必須・プロジェクト内で一意（大文字小文字を区別）・60 文字、説明と Wiki ページ 255 文字、日付は `YYYY-MM-DD`、ステータス・共有の値）、デフォルトのバージョン、カスタムフィールドの値。共有を狭めたときは、共有されなくなったほかのプロジェクトのチケットから対象バージョンを外す（`Issue.update_versions`：注記なしの履歴を残して保存、検証に通らないチケットはそのまま）。削除はチケット・バージョン形式のカスタム値・添付から参照されていないときだけ。「完了したバージョンを終了にする」（`close_completed_versions`）。Redmine と同じく、利用者の「今日」を読むとき利用者の設定行がなければ作る。
- カテゴリ（`manage_categories`）：名前（必須・一意・60 文字）と担当者（`assignable_users`）。チケットのあるカテゴリの削除は、割り当てを外すか同じプロジェクトの別のカテゴリに移すかを選ぶ（`update_all` なので `lock_version` も増える）。
- プロジェクトの設定画面は T-204 ではバージョンとカテゴリのタブだけ（ほかのタブは T-208）。バージョンの添付ファイル（ファイル一覧）、テキスト出力、カスタムフィールドの細かい書式の検査は後で。
- 比較（VersionCompatTest）：ロードマップ（9 通り）、バージョンの画面（10 通り）、作成・更新・削除・終了（19 通り）、カテゴリ（10 通り）の結果と DB の変更が Redmine 7.0.3 と一致。

### 5.12 クエリの保存・全フィルター・グループ化・合計（T-205）
`org.tamacat.tickets.issue.query`（`IssueQueryService` / `IssueFilterSql` / `QueryEditService`）、`/api/issues`（`group_by`、`t[]`）、`/api/queries`。
- フィルター（`IssueQuery#sql_for_*_field`、`Query#sql_for_custom_field`）：T-104 の分に加えて、履歴の演算子（`ev` / `!ev` / `cf`：ステータス・トラッカー・優先度・担当者・対象バージョン・カテゴリ。見える注記の履歴の変更前の値）、作成者のグループ・ロール、担当者のグループ・ロール、対象バージョンの期日・ステータス（プロジェクトの共有バージョン、または見えるバージョン）、説明、注記（見える注記）、ファイル名・ファイルの説明、作業時間（チケットの作業時間の合計）、最終更新者、関連（9 種類、`=` / `!` / `=p` / `=!p` / `!p` / `*o` / `!o` / `*` / `!*`、`relates` は両方向）、親チケット・子チケット（`=` / `~` / `*` / `!*`）、チケット番号、更新日の `*` / `!*`（更新の有無）、予定工数の値は `to_hours`、カスタムフィールド（`is_filter` で見えるもの。値は `custom_values` の文字列で比べ、数値は `CAST(... AS decimal(30,3))`、日付は "yyyy-MM-dd HH:mm:ss" の文字列で比べる。項目の表示条件 `visibility_by_project_condition` を含む）。`any_searchable`（検索）は T-207 の検索と合わせて後で。
- 使えるフィルター（`available_filters`）だけを残す（プロジェクトの有無・権限・全トラッカーで無効な標準項目で変わる）。値の書式が不正なフィルター（`validate_query_filters`）があるクエリは、Redmine と同じくフィルターを 1 つも適用しない（画面の API は 400 `error.query.invalid`）。
- グループ化（`group_by`）：プロジェクト・トラッカー・ステータス・優先度・作成者・担当者・カテゴリ・対象バージョン・開始日・期日・進捗率・非公開・更新日・作成日・終了日。日時は日付にまとめる（利用者のタイムゾーンがあれば Redmine と同じく MySQL の `CONVERT_TZ`）。並びはグループの列（並べ替えにあればその向き、なければ列の既定の向き）を先にする。グループごとの件数と合計を返す。カスタムフィールドでのグループ化は後で。
- 合計（`totalable_names`）：予定工数・残工数・作業時間（`view_time_entries`、見える作業時間）・整数 / 小数のカスタムフィールド。小数は 2 桁に丸め、整数は切り捨て。既定は設定 `issue_list_default_totals`。
- 保存（`QueriesController`）：作成は `save_queries`、変更・削除は `editable_by?`（管理者、自分の非公開クエリ、プロジェクトの公開クエリは `manage_public_queries`）。表示（非公開・ロール・公開）とロールは `manage_public_queries` か管理者のときだけ（ほかは非公開）。全プロジェクト向け、名前（必須・255 文字）、説明、フィルター・列（既定の列と同じなら NULL）・並べ替え（`Redmine::SortCriteria`：重複と空を除いて 3 つまで）・グループ・合計を Redmine と同じ YAML で書く（`options` は `totalable_names`、`display_type`、`draw_*`）。公開でなくなったクエリはプロジェクトの既定のクエリから外し、ロール以外になればロールを消す。
- Redmine と同じく、チケットを一覧にするとき利用者の設定行がなければ作る（`User.current.time_zone`）。
- 列の選択（カスタムフィールドや作業時間などの列）は後で。

### 5.13 一括操作・チケットの削除（T-206）
`IssueEditService`（`contextMenu` / `bulkUpdate` / `destroy`）、`/api/issues/context_menu`、`/api/issues/bulk_update`、`/api/issues/destroy`、`/api/issues/watch`。
- コンテキストメニュー（`ContextMenus::IssuesController`）：選んだチケットに共通する選択肢（ステータスは `new_statuses_allowed_to` の共通部分、トラッカーはプロジェクトごとの `allowed_target_trackers`、対象バージョンは共有された未完了のもの、担当者は `assignable_users`、カテゴリは 1 プロジェクトのときだけ、進捗率は `issue_done_ratio_interval` ごと、カスタムフィールドは複数値でない一覧・真偽値・キー/値・ユーザー・バージョン）。項目は共通の `safe_attribute_names` にあるときだけ出し、編集できなければ無効にする。親チケットで導出される優先度・進捗率も無効。1 件のときは今の値に印を付ける。
- 一括更新（`bulk_update`）：`parse_params_for_bulk_update` と同じく空の値は捨て、`none` / `__none__` は空にする。チケットを `Issue#<=>`（ルート・lft）の順に 1 件ずつ、注記付きの履歴で保存する。検証で落ちたチケットはそのまま残し、保存できなかったチケットとして返す。
- 削除（`IssuesController#destroy` と `Issue#destroy`）：子孫から先に消し（`destroy_children`、ネストセットは最上位の削除でだけ詰める）、注記と変更明細・リアクション、作業時間とそのカスタム値、リビジョンとの関連、チケットの関連、添付ファイル（ディスクのファイルは他に使われていなければ消す）、カスタム値（添付ファイル形式の値の添付も）、ウォッチャー、リアクションを消す。消すたびに親の導出値を再計算し、最上位のチケットの親には「子チケットの削除」の履歴を付ける。
- 作業時間があるときは扱いを選ぶ：削除・プロジェクトに残す（`timelog_required_fields` にチケットがあれば不可）・同じプロジェクトの他のチケットへ付け替え。選ばないと 409 `error.issue.timeEntries`。
- 画面：一覧で複数選択し、「操作」ボタンか右クリックで Redmine と同じメニューを出す。チケットの画面に削除ボタン。一括編集の画面（`bulk_edit`）とコピーは後で（コピーは T-209）。
- Redmine と同じく、履歴にカスタムフィールドの変更がないときは、カスタム値の行を作ってもチケットの行（`updated_on`・`lock_version`）は変えない（`force_updated_on_change`）。

### 5.14 活動・検索（T-207）
`org.tamacat.tickets.activity.ActivityService`、`org.tamacat.tickets.search.SearchService`、`/api/activity`、`/api/search`、画面は `/activity`・`/search` と `/projects/{id}/activity`・`/projects/{id}/search`。
- 活動（`ActivitiesController#index`、`Redmine::Activity::Fetcher`）：扱う種類はチケット（新規チケットと、注記かステータス変更のある履歴）・ファイル（バージョンとプロジェクトの添付）・Wiki 編集・作業時間。ニュース・文書・フォーラム・リビジョンは P5。種類ごとの権限（`view_issues`、`view_files`、`view_wiki_edits`、`view_time_entries`）と可視性（チケットの `visible_condition`、非公開注記、`time_entries_visibility`）は Redmine と同じ。
- 期間は `from`（既定は今日）までの `activity_days_default` 日（既定 10）。Redmine と同じく、境界の日付は保存された UTC の日時と 0 時で比べ、表示は利用者のタイムゾーンの日ごとにまとめる。同じチケットの履歴・作業時間、同じ Wiki ページの版は、その日の最初の出来事の下にまとめる（`sort_activity_events`）。
- 表示する種類：`show_*` があればそれ、なければ利用者の設定 `activity_scope`（`submit` 付きで保存）、なければ既定（チケット・ファイル）。作成者で絞ったときはすべての種類。作成者は見えて有効な利用者だけ（`User.visible.active`、ほかは 404）。サブプロジェクトを含むかは `with_subprojects`、既定は `display_subprojects_issues`。Redmine と同じく、利用者の設定行がなければ作る（`User#pref`）。
- 検索（`SearchController#index`、`Redmine::Search::Fetcher`、`acts_as_searchable`）：対象はチケット・Wiki ページ・プロジェクト。語の分け方（空白区切り、"..." でまとめる、2 文字以上か漢字、最大 5 語）、すべての語 / いずれかの語、タイトルのみ、チケットの注記（非公開注記は `view_private_notes`）、検索対象のカスタムフィールド（`visibility_by_project_condition`）、添付ファイル（しない / する / 添付のみ）、未完了のチケットのみ、プロジェクトの範囲（すべて・マイプロジェクト・ブックマーク・サブプロジェクト・このプロジェクト）は Redmine と同じ。結果は日付（作成日時）と id の新しい順、`search_results_per_page` 件ずつ。"#123" か "123" で見えるチケットがあればそのチケットを開く。
- 照合は Redmine の MySQL と同じく `LIKE`（大文字小文字の区別は DB の照合順序に従う）。全文索引は後で。
- チケットの `any_searchable` フィルター（`sql_for_any_searchable_field`）：同じ検索でチケットの id を求める（クエリのプロジェクト、またはプロジェクトのフィルター、`view_issues` の範囲で。`~` はすべての語、`*~` はいずれかの語、`!~` は見つからないチケット）。プロジェクトのフィルターの `bookmarks` も Redmine と同じく扱う。検索画面の「チケットのフィルターを適用」はこのフィルターでチケット一覧を開く。
- 比較（ActivitySearchCompatTest）：活動（17 通り）、検索（25 通り）、`any_searchable`（8 通り）の結果と DB の変更（利用者の設定の作成・保存）が Redmine 7.0.3 と一致。

### 5.15 プロジェクト設定・サブプロジェクト・メンバーの継承（T-208）
`org.tamacat.tickets.project.ProjectSettingsService`、`/api/projects/{id}/settings`、`PUT /api/projects/{id}`、`POST /api/projects/{id}/memberships`、`/api/memberships/{id}`。
- タブ（`project_settings_tabs`）：プロジェクト（`edit_project`）・メンバー（`manage_members`）・チケットトラッキング（`edit_project` とチケットトラッキングのモジュール）・バージョン・カテゴリ。リポジトリ・フォーラム・作業分類のタブは後で。
- プロジェクトの更新（`ProjectsController#update`、`safe_attributes`）：名前・説明・ホームページ・カスタムフィールド・既定のバージョン / 担当者 / クエリ、公開（`select_project_publicity`）、モジュール（`select_project_modules`。Wiki のモジュールを有効にすると Wiki を作る）、メンバーの継承（`manage_members`）、親（`allowed_parents`：`add_subprojects` のあるプロジェクト、自分と子孫は除く）、トラッカーとチケットのカスタムフィールド。識別子は変えない（作成は T-302）。
- Redmine と同じく、モジュール・トラッカー・チケットのカスタムフィールドは、検証に通らなくても割り当てた時点で書く。カスタム値の行を作ったり変えたりしたときはプロジェクトの `updated_on` も変わる。
- ネストセット（`ProjectNestedSet#move_in_nested_set`）：親か名前が変わると、新しい親の下で名前の順の位置に移す。親が変わると、動いたプロジェクトのチケットで共有されなくなった対象バージョンを外す（`Issue.update_versions_from_hierarchy_change`、注記なしの履歴）。
- メンバー（`MembersController`、`Member` / `MemberRole` のコールバック）：付けられるロールは `managed_roles`（管理者はすべて、ほかは自分のメンバーのロールの `manage_members` と `all_roles_managed` / `roles_managed_roles`）、付けられないロールと継承したロールはそのまま（`set_editable_role_ids`）。グループのロールはその利用者に、プロジェクトのロールはメンバーを継承する子プロジェクトに、`inherited_from` 付きで再帰的に付く。ロールを外すと継承したロールも外れ、ロールのなくなったメンバーは消える（カテゴリと既定の担当者からも外れる）。継承したロールがあるメンバー、管理できないロールのメンバーは削除できない。
- メンバーの継承を切り替えたとき、親を変えたときは、親から継承したロールを外して付け直す（`remove_inherited_member_roles` / `add_inherited_member_roles`）。
- 比較（ProjectSettingsCompatTest）：プロジェクトの更新（16 通り）とメンバーの追加・変更・削除（16 通り）の結果と DB の変更が Redmine 7.0.3 と一致。

### 5.16 チケットのコピー・移動（T-209）
`IssueEditService`（`copy`、`update` / `bulkUpdate` のプロジェクト変更）、`POST /api/issues`（`copy_from`、`link_copy`、`copy_attachments`、`copy_subtasks`）、`POST /api/issues/form`（`copy_from`）。
- 移動（`Issue#project=` と `after_project_change`）：トラッカーが新しいプロジェクトになければ最初のもの、カテゴリは同じ名前のもの、対象バージョンは共有されていなければ外す、親チケットは `cross_project_subtasks` で無効なら外す。保存後、作業時間のプロジェクトを付け替え、`cross_project_issue_relations` が無効なら関連を消し、同じプロジェクトにいた子チケットも（トラッカーはそのままで、注記なしに）移す。移動先は `allowed_target_projects`（`add_issues` のあるプロジェクト）。
- コピー（`copy_from`、`after_create_from_copy`）：状態と作成・更新日時以外の属性、カスタム値（空の値は ""）、作成者は自分、`add_issue_watchers` があればウォッチャー、元の `lock_version`。添付ファイル（同じファイルを指す行）、元のチケットへの関連（"コピー先" / "コピー元"、両方に注記なしの履歴）、子チケット（見えるものだけ、元の親がコピーされたものだけ、対象バージョンは未完了のものだけ、担当者は有効な利用者だけ）。関連と添付をどうするかは `link_copied_issue` / `copy_attachments_on_issue_copy`（yes / no / ask）。子チケットのコピーで親に付く「子チケット」の履歴は、Redmine と同じく最後にまとめて付く。
- 画面：チケットの画面とコンテキストメニューに「コピー」（`copy_issues` と、チケットを追加できるプロジェクトがあるとき）。編集フォームとコピーのフォームでプロジェクトを選べる。一括コピー（`bulk_edit` の copy）は後で。
- 先行・後続（`precedes`）による日付の自動調整は T-106 / T-110 で実装済み（IssueEditCompatTest、RelationWatcherCompatTest）。
- 比較（CopyMoveCompatTest）：コピー（6 通り）と移動（4 通り）の結果と DB の変更が Redmine 7.0.3 と一致。

### 5.17 CSV エクスポート（T-210）
`org.tamacat.tickets.issue.query.CsvExport` / `CsvWriter` / `CsvLocale`、`GET /api/issues/csv`、`GET /api/time_entries/csv`（一覧と同じパラメータと `c[]`、`encoding`、`field_separator`）。
- Redmine の `query_to_csv` と同じ出力：列はクエリの列（`c[]`、`all_inline` ですべてのインライン列、説明・最新のコメントは指定したとき）、`#` は常に先頭。見出しと値は利用者の言語（en / ja）の Redmine の訳と書式（日付・時刻は設定 `date_format` / `time_format`、なければ言語の既定。時刻は利用者のタイムゾーン、時間は小数 2 桁、真偽は「はい / いいえ」、関連は「次のチケットに先行 (2日) #12」の形、ウォッチャーと添付は改行区切り）。見えないもの（ウォッチャー、親チケットの題名、関連の相手、作業時間、非公開の注記、カスタムフィールド）は出さない。
- エンコーディングは UTF-8（BOM 付き）か言語の既定（ja は CP932、en は ISO-8859-1。表せない文字は "?"）、区切りは "," か ";"。Ruby の CSV と同じく、区切り・引用符・改行を含む値と空文字を引用符で囲み、値がないときは空のまま。
- チケットは `issues_export_limit`（既定 500）件まで、作業時間はすべて。ファイル名は保存済みクエリの名前、なければ issues / timelog。
- 画面：チケット一覧と作業時間の一覧に「CSV」ボタンと Redmine と同じ出力設定のダイアログ。作業時間のレポートの CSV と PDF は対象外。
- 比較（CsvExportCompatTest）：チケット（既定・選択・すべての列、ja / en、UTF-8 / CP932 / ISO-8859-1、"," / ";"、日付と時刻の設定）と作業時間の 12 通りで、Redmine 7.0.3 の出力とバイト単位で一致。

### 5.18 サムネイルと添付のプレビュー（T-211）
`org.tamacat.tickets.attachment.Thumbnails` / `AttachmentKinds` / `AttachmentPreviewService`、`GET /attachments/thumbnail/{id}[/{size}]`、`GET /attachments/{id}[/{filename}]`（プレビュー画面）、`GET /api/attachments/{id}`。
- サムネイルは Redmine の `Attachment#thumbnail` と同じ規則：対象は画像のファイル名（avif / bmp / gif / jpg / jpe / jpeg / png / webp）、大きさは 50px 単位に切り上げて最大 800、指定がなければ設定 `thumbnails_size`（既定 100）。縮小だけで拡大はせず（`-thumbnail NxN>`）、JPEG は EXIF の向きに回し（`-auto-orient`）、形式は元のまま。内容が許可された画像でなければ 404。キャッシュは `{digest}_{filesize}_{size}.thumb`（置き場所は `TTKT_THUMBNAIL_PATH`、既定は一時ディレクトリの `ttkt-thumbnails`）で、ファイルを消すときに一緒に消す。型は添付の型（画像でなければ image/png）、`Content-Disposition: attachment`（Redmine と同じ）。
- 作るのは ImageMagick ではなく Java の ImageIO：PNG・JPEG・GIF（先頭のコマのみ）・BMP。ImageIO で読めない WebP と AVIF は元の画像をそのまま返し（ブラウザが縮める）、PDF のサムネイル（Redmine は Ghostscript があれば作る）は作らない。
- 一覧：チケットの添付・履歴で追加されたファイル（`Journal#attachments`）・Wiki の添付に、`thumbnails_enabled`（既定オン）のときサムネイル（2 倍の大きさで取得し `thumbnails_size` で表示）を出す。ファイル名はプレビュー画面へ、ダウンロードはアイコンから。
- プレビュー画面は `AttachmentsController#show` と同じ順で表示を選ぶ：差分（.patch / .diff。インラインと横並び、`?type=sbs`）→ 画像（SVG 含む）→ PDF（埋め込みと全画面リンク）→ テキスト（MIME の text/* か Rouge がファイル名で言語を判定できるもの。`file_max_size_displayed` KB まで。行番号付き、Markdown / Textile は書式を適用）→ 動画・音声 → 「プレビューできません」とダウンロード。テキストは `repositories_encodings` で UTF-8 に変換（`Redmine::CodesetUtil.to_utf8_by_setting`）。容器（チケット・Wiki ページ）へのリンクと、同じ容器の添付（作成日時・ID 順）の前後への移動を出す。MIME の表と Rouge のファイル名パターンは Redmine 7.0.3 から取り出したもの（`mime-types.txt` / `rouge-filenames.txt`）。
- 対象外：シンタックスハイライト（他の書式と同じく行わない）、差分表示の種類を個人設定に保存すること、Markdownizer（pandoc による他形式の変換。Redmine 側も pandoc がなければ使わない）。
- 比較（AttachmentPreviewCompatTest）：サムネイル 31 通り（大きさの指定 13 通り、縦長・横長・極端な比率・小さい画像、JPEG・GIF・BMP、EXIF の向き 1〜8、拡張子と内容の不一致、画像でない内容、設定 `thumbnails_size`）でファイル名・型・形式・幅と高さ・四隅の色が ImageMagick と一致。ファイル名 70 種の表示の種類とサムネイル対象、文字コードの変換 20 通り、プレビュー（表示・容器・添付の並び・作成者・本文、見えない・存在しない場合）が Redmine 7.0.3 と一致。

### 5.19 管理画面（T-301）
`org.tamacat.tickets.admin`（`IssueStatusAdmin` / `TrackerAdmin` / `RoleAdmin` / `WorkflowAdmin` / `EnumerationAdmin` / `CustomFieldAdmin` / `UserAdmin` / `GroupAdmin` / `SettingAdmin`）、`/api/admin/*`（`AdminApi`、システム管理者のみ）、画面は `admin` バンドル 1 つで Redmine と同じパス（`/admin`、`/users`、`/groups`、`/roles`、`/trackers`、`/issue_statuses`、`/workflows`、`/custom_fields`、`/enumerations`、`/settings`）。
- 保存は Redmine のコントローラとモデルと同じ：`safe_attributes=` と同じくパラメータの順に代入し、検証（必須・一意・長さ・形式・選択肢）の項目とメッセージキーを返す。`*_ids=`（ロールの管理対象、トラッカーのカスタムフィールドとプロジェクト、カスタムフィールドのロール・トラッカー・プロジェクト、ユーザーのグループ、グループのユーザー）は Rails と同じく検証の前に書き込む。並び順は `acts_as_positioned`（ステータス・トラッカー・ロールは組み込みの別、選択肢の値は種類・プロジェクト・親の別）。
- ステータス：使用中・トラッカーの既定は削除不可、「進捗率の更新」（`issue_done_ratio` がステータスのとき、チケットの `lock_version` も進める）。トラッカー：標準フィールドの無効化（`fields_bits`）、ワークフローのコピー、使用中は削除不可、「フィールドのサマリー」で全トラッカーを一括編集。ロール：権限（YAML のシンボル）、トラッカーごとの権限（`settings` の `permissions_all_trackers` / `permissions_tracker_ids`）、表示できるチケット・ユーザー・作業時間、管理できるロール、作業分類の既定。組み込みと使用中は削除不可。「権限レポート」で全ロールを一括編集。
- ワークフローは表で編集：遷移（常に・作成者・担当者の 3 表、新しいチケットの行を含む）とフィールドに対する権限（読み取り専用・必須）。複数のトラッカーとロールを選ぶと値の異なるマスは「変更なし」で、変えたマスだけを保存する（`replace_transitions` / `replace_permissions`）。コピーは `WorkflowRule.copy`（元のトラッカーかロールの片方は「指定なし」可、先は両方必須）。
- 選択肢の値：優先度・作業分類・文書カテゴリ。既定値は種類ごとに 1 つ、名前の変更はプロジェクトの上書き（子）にも反映、使用中の削除は別の値への付け替えが必要（優先度の付け替えはチケットの `lock_version` も進める）。
- カスタムフィールド：10 種類 × 13 形式。形式ごとの属性（長さ・正規表現・既定値・URL・書式・表示形式・複数選択・ユーザーのロール・バージョンのステータス・拡張子・進捗の間隔）、既定値の検証、ロール・トラッカー・プロジェクト、コピー、複数選択をやめたときの値の整理、キー・バリュー リストの値（追加・一括更新・付け替えて削除）。
- ユーザー：作成（設定の既定のメール通知・言語・個人設定、パスワードの自動生成、メールアドレスの行）、更新（パスワードは入力したときだけ、変更のある列だけ書く、メール変更でログイントークンを削除、通知するプロジェクト、グループ）、ロック・ロック解除（有効でなくなるとログイントークンを削除）、削除（`remove_references_before_destroy` と同じく作成者などを匿名ユーザーに付け替え、Webhook・OAuth・個人設定・メール・グループ所属を削除）。自分自身のロックと削除は画面と API で拒否する。グループ：名前（姓の列）、二要素認証の必須、ユーザーの追加・削除とメンバーの継承（`Memberships`）、組み込みグループは変更なし。
- 設定：Redmine の `available_settings`（7.0.3 から取り出した `redmine-7.0.3-settings.yml`）に従い `Setting.set_all_from_params` と同じく保存：受信メールの正規表現・送信元メールアドレス・期日のオフセットの検証、リストの空要素の除去、シリアライズ（YAML）、整数の設定、値が変わったときだけ行を追加・更新、二要素認証を無効にすると全員のペアリングを解除。画面は Redmine と同じタブ（全般・表示・認証・API・プロジェクト・ユーザー・チケット・時間管理・ファイル・メール通知・受信メール・リポジトリ）。プロジェクト一覧・作業時間一覧の既定の列と修正用キーワード（ハッシュ）は表示のみ。
- sudo モード：Redmine の `require_sudo_mode` と同じくロール・ユーザー・グループの作成・更新・削除、グループのユーザーの追加・削除、設定の保存はパスワードの再入力（15 分）が必要。無効なときは 403 `error.sudoRequired` を返し、画面はパスワードを求めて再送する。
- 対象外：セキュリティ通知のメール（T-303 でも対象外）、カスタムフィールドの選択肢の値の付け替え以外の値の編集、プラグイン・Webhook・アプリケーション（OAuth）の管理。正規表現は Ruby ではなく Java の `Pattern` で検査する（違いは `MULTILINE` を付けて `^` `$` を行単位にそろえる）。権限名・設定名の表示は独自の訳（Redmine の訳文は使わない）。
- 比較（AdminCompatTest / AdminCustomFieldCompatTest / AdminUserCompatTest / AdminSettingCompatTest）：同じパラメータを Redmine 7.0.3 のモデル（コントローラと同じ手順）と tamacat-tickets で実行し、結果（保存・エラーの項目・拒否）とデータベースの変化（時刻・パスワードのハッシュ・トークンを除く）が一致。

### 5.20 プロジェクトの作成・アーカイブ・閉鎖・削除（T-302）
`ProjectCreateService`（作成）・`ProjectLifecycleService`（アーカイブ・閉鎖・削除）、`/api/projects`（`ProjectsApi`）と `/api/admin/projects`、画面は `/projects/new`（`project-new` バンドル）、プロジェクトの概要の「操作」メニュー、管理画面の「プロジェクト」（`/admin/projects`）。
- 作成：`add_project`（サブプロジェクトは親の `add_subprojects`）。既定値は設定から（連番の識別子 `sequential_project_identifiers` は Ruby の `succ`、公開・モジュール・トラッカー）。システム管理者以外の公開・モジュール・継承の可否は新しいメンバーの既定ロール（`new_project_user_role_id`）の権限で決まり、作成者はそのロールでメンバーになる。検証は名前・識別子（必須・一意・100 文字・形式・予約語）・ホームページ・親・カスタムフィールド。入れ子集合への挿入、モジュール（Redmine の `enabled_module_names=` と同じ順、Wiki を有効にすると Wiki も作る）、トラッカー、カスタムフィールドの値、メンバーの継承（Redmine と同じく追加・削除・追加の順で ID を消費）。
- アーカイブ（システム管理者）：子から順に、プロジェクト外のチケットがサブツリーのバージョンを使っていると拒否（`error.project.cannotArchive`）。状態が変わるときだけ `updated_on` を更新し、足りないカスタムフィールドの値を作る（`save_custom_field_values`）。アーカイブ解除も同じ。閉鎖・再開は `close_project`。
- 削除：`delete_project`（システム管理者、またはサブプロジェクトのない自分の管理するプロジェクト）。sudo モードと識別子の入力（API キーでは不要）を確かめ、サブツリーを状態 10（削除予定）にしてからバックグラウンドのジョブ（`AppContext` の 1 スレッドの実行器）で Redmine の `before_destroy` の順に連鎖削除（チケット・作業時間・Wiki・ニュース・文書・フォーラム・バージョン・カテゴリ・メンバー・カスタムフィールドの値・添付ファイルなど、1 トランザクション）。親チケットの「子チケットの削除」の履歴はコミット後に書き、ファイルは最後に消す。ジョブは実行時に利用者とプロジェクトを確かめ直す。
- フロントのサーバーは DELETE の本文を渡さないため、本文のある DELETE は画面が `POST` と `X-HTTP-Method-Override: DELETE` で送り、`ApiServlet` が `doDelete` に回す。
- 比較（ProjectLifecycleCompatTest）：作成・アーカイブ・閉鎖・削除を Redmine 7.0.3 のモデルと tamacat-tickets で実行し、データベースの変化（時刻を除く）が一致。

### 5.21 通知メール・SMTP・送信キュー（T-303）
`org.tamacat.tickets.mail`（`Notifier`・`MailBody`・`MailQueue`・`MailSender`・`MailWorker`）。送信は Jakarta Mail（Angus Mail、ISSUES.md Q-06）。
- 発火：チケットの作成・更新（履歴）と Wiki の作成・更新の各サービスが `MailEvents` に出来事を積み、`ApiServlet` が応答の成功（400 未満）を確かめてからバックグラウンドで宛先と本文を作り、キューに入れる（Redmine の `after_commit` と `deliver_later` に相当）。対象は設定 `notified_events`（チケット：`issue_added` / `issue_updated` / `issue_note_added` / `issue_status_updated` / `issue_assigned_to_updated` / `issue_priority_updated` / `issue_fixed_version_updated` / `issue_attachment_added`、Wiki：`wiki_content_added` / `wiki_content_updated`）。Wiki の更新は本文が変わったときだけ。
- 宛先（C-10）：Redmine 7.0.3 の `Mailer` と同じ規則で 1 人に 1 通。チケットは作成者・担当者・前の担当者（グループは展開）のうち `mail_notification` が当てはまる人、プロジェクトの通知対象（メンバーの `mail_notification` または利用者の `all`）、優先度が既定より高いときの「優先度の高いチケットを通知」、ウォッチャー（グループは展開、`none` とアドレスのない人を除く）、本文・注記の新しいメンション（引用と `pre` を除く）。チケットを見られない人、非公開注記なら `view_private_notes` のない人、変更が見えない（注記もない）人は除く。送り先は既定のアドレスと `notify` のアドレス。`no_self_notified`（既定は設定 `default_users_no_self_notified`）なら操作した本人に送らない。
- メールの形：件名 `[プロジェクト - トラッカー #番号] (ステータス) 題名`（ステータスは `show_status_changes_in_mail_subject`、更新ではステータスが変わったときだけ）、Wiki は `[プロジェクト] …`。Message-ID・References は Redmine と同じ `redmine.<種類>-<id>.<日時>.<乱数>@<mail_from のホスト>` でスレッドがつながる。`X-Redmine-*`・`List-Id`・`Auto-Submitted`・`X-Auto-Response-Suppress` も同じ（利用者のメールの振り分けを保つ）。From の表示名は操作した人（`mail_from` に名前がなければ）。`X-Mailer` は `tamacat-tickets`。本文（テキストと HTML、`plain_text_mail` でテキストのみ）・文言・テストメールの件名は独自（en / ja）。
- キュー：`ttkt_mail_queue`（拡張テーブル、V002）。`MailWorker`（1 スレッド、`mail.queue.interval` 既定 15 秒）が 20 通ずつ送り、失敗は 1 分・5 分・30 分・2 時間後に再送し 5 回で `failed`。送信済みは 7 日、失敗は 30 日で消す。拡張テーブルが使えないときはメモリのキュー。
- 設定：`TTKT_MAIL_DELIVERY`（`smtp` / `log` / `none`。既定は `TTKT_MAIL_SMTP_HOST` があれば `smtp`、なければ `none` でキューにも入れない）、`TTKT_MAIL_SMTP_HOST` / `_PORT`（既定 25、`ssl` は 465）/ `_USERNAME` / `_PASSWORD`（`_FILE` 可）/ `_SECURITY`（`auto` / `starttls` / `ssl` / `none`）/ `_DOMAIN` / `_TIMEOUT`。`log` は送らずにログに書く（開発・検証用）。
- 画面：管理画面の設定「メール通知」に送信方法の注意（`none` / `log`）、キューの件数、テストメールの送信（`POST /api/admin/test_email`、自分のアドレスへキューを通さず送る）。
- 対象外（後で）：ニュース・文書・フォーラム・ファイルの追加の通知、パスワード変更以外のセキュリティ通知（パスワード再設定・登録・有効化のメールとパスワード変更の通知は 5.22）、受信メール、`emails_header` / `emails_footer` 以外のメールのテンプレート。
- 比較（MailCompatTest）：Redmine 7.0.3 の `ActionMailer` のテスト配信で捕まえたメールと `Notifier` の結果を、宛先・件名・From・Message-ID / References・ヘッダーで比較（チケットの作成・注記とステータス・グループへの担当替え・非公開注記・一部のロールだけが見えるカスタムフィールド・説明のメンション・優先度の高いチケット・関連・Wiki の作成と更新、すべての `mail_notification`、ロックされた利用者、通知用の追加アドレス）。

### 5.22 パスワード再設定・自己登録・アカウントの有効化（T-304）
`PasswordRecoveryService`・`RegistrationService`・`AccountTokens`（`org.tamacat.tickets.user`）、`/api/account/*`（`AccountApi`、サインインしていなくても使える）、画面は Redmine と同じパス（`/account/lost_password`・`/account/register`・`/account/activate`）の `lost-password` / `register` バンドル。サインイン画面に「パスワードを忘れた場合」「登録する」のリンク（設定 `lost_password` / `self_registration` に従う）。
- トークン：Redmine の `Token` と同じ（`recovery` / `register`、利用者と種類ごとに 1 つ、有効期限 1 日、16 進 40 文字、定数時間で比較）。メールのリンクも Redmine と同じ URL なので、共存中にどちらが送ったリンクでもどちらでも開ける。
- パスワード再設定（`lost_password`）：どのメールアドレスでも（大文字小文字を区別しない）利用者を探し、入力されたアドレスに送る。知らないアドレスでも同じ応答（アドレスの収集を防ぐ）。未有効化・ロック中・外部認証の利用者は断る。リンクのトークンはセッションに移して URL から消す（Redmine と同じ）。新しいパスワードは Redmine の検証に従い、変更を強制されている利用者は今と同じパスワードにできない。保存するとトークン・ログイン中のセッション・自動ログインのキーを消し、セキュリティ通知のメールを送る（自分でのパスワード変更 `/my/password` も同じ）。
- 自己登録（`register`）：`self_registration` が `1`（メールのリンクで有効化）・`2`（管理者が有効化、既定。有効な管理者全員にメール）・`3`（すぐ有効、サインイン）。利用者が設定できる項目は Redmine の `safe_attributes` と同じ（ログイン ID・氏名・メール・言語・通知・カスタムフィールド。管理者・状態は無視）。言語は指定がなければ空（管理者の作成は既定の言語）。パスワードは 2 つとも空なら設定しない。ユーザーのカスタムフィールドは既定値で値を作り、必須・選択肢を検証する（管理者の作成も同じに直した）。
- 有効化：メールのリンク（`/account/activate`）、未有効化の利用者がサインインに失敗したときの「有効化のメールをもう一度送る」（`activation_email`、セッションの利用者だけ）、管理者による有効化（状態を登録済みから有効にすると利用者にメール）。
- 画面の知らせ：Redmine の `flash` と同じく、次に表示する画面への一度きりのメッセージをセッションに置き、ブートストラップで渡す。
- LDAP のその場登録で作れなかったユーザーの登録画面は 5.7（T-404）。
- 対象外（後で）：管理者がユーザーを作るときの「アカウント情報を送る」、メールアドレスの追加・変更などのほかのセキュリティ通知。
- 比較（AccountRecoveryCompatTest）：Redmine 7.0.3 のコントローラと同じ手順のモデル操作と tamacat-tickets で、結果・データベースの変化（トークン値とパスワードのハッシュを除く）・メール（宛先・From・ヘッダー・リンク）が一致。

### 5.23 2 段階認証の設定・解除・バックアップコード（T-305）
`TwofaService`（`org.tamacat.tickets.user`）、API `/api/my/twofa`（`MyTwofaApi`）と `POST /api/admin/users/{id}/twofa/deactivate`、画面 `/my/twofa`（`twofa` バンドル）。個人設定に状態と画面へのリンク、管理画面のユーザー編集に状態と「無効にする」。方式は Redmine 7.0.3 と同じく認証アプリ（TOTP）だけ。
- 設定 `twofa` が 0（無効）なら、どの操作も 403（Redmine の `require_active_twofa`）。設定・解除・バックアップコードは sudo モードが必要（有効にする操作は鍵を作るとき）。
- 有効にする：`activate_init` と同じく、新しい鍵（20 バイトの乱数の Base32、32 文字）を `users.twofa_totp_key` に保存し（`TTKT_DATABASE_CIPHER_KEY` があれば Redmine と同じ形式で暗号化）、QR コード（`otpauth://totp/<host_name>:<login>?secret=…&issuer=<host_name>`、ROTP と同じ URI。画像はブラウザの `qrcode-generator` で作る）とキーを表示。アプリのコード（バックアップコードは不可）で `twofa_scheme = 'totp'` にし、ログイン用トークン（recovery・autologin・session）を消してセッションを作り直す。
- 無効にする：TOTP かバックアップコードで、鍵・最終使用・方式・バックアップコードを消す。管理者は他人の 2 段階認証をコードなしで無効にできる（自分のものは 403。Redmine の `admin_deactivate`）。設定 `twofa` を 0 にすると全員を無効にする（`unpair_all!`）。
- バックアップコード：TOTP かバックアップコードで、10 個（16 進 12 文字、`Redmine::Utils.random_hex(6)`）を作り直して一度だけ表示する。前のコードがあればその作成日時を知らせる。
- 求められている利用者：設定（必須・管理者は必須・グループで必須）で求められているのに未設定なら、サインイン後は `/my/twofa`（と API）しか使えない（Redmine の `check_twofa_activation`。画面は鍵を作った状態で始まる）。設定が終わるか求められなくなれば解除。パスワードの変更が必要な場合はそちらが先。
- セキュリティ通知のメール（Redmine の `deliver_security_notification`）：有効にした・無効にした・バックアップコードを作った・バックアップコードを使った（サインイン時の送信者は匿名ユーザー）。宛先は本人の既定と通知用のアドレス。Redmine と同じく、送るときに受信者の個人設定の行がなければ既定値で作る（パスワード変更の通知も同じ）。あわせて、セキュリティ通知の対象の設定（`twofa`・`login_required`・`rest_api_enabled` など）を変えたときの管理者へのメール（`deliver_settings_updated`）も送る。
- 比較（TwofaSetupCompatTest）：Redmine 7.0.3 の `Redmine::Twofa` の操作と tamacat-tickets で、結果・データベースの変化（鍵・コード・最終使用の区間を除く）・メール（宛先・送信者・リンク）が一致。プロビジョニング URI も一致。

### 5.24 監査ログと管理者向けの情報画面（T-307）
tamacat-tickets だけの機能（Redmine は監査ログを持たない）。`AuditLog` / `AuditEvents`（`org.tamacat.tickets.audit`）、API `GET /api/admin/audit`・`GET /api/admin/info`・`POST /api/admin/mail_queue/{id}/retry`・`DELETE /api/admin/mail_queue/{id}`、画面 `/admin/audit`・`/admin/info`（管理画面のメニューに「監査ログ」「情報」）。
- 保存先：`ttkt_audit_log`（拡張テーブル、V003。日時・ユーザー ID・ログイン ID・IP アドレス・種類・操作・対象・結果・詳細の JSON）。拡張テーブルに書けないとき（純互換モード・参照専用モード）は、起動後の最新 1000 件をメモリに持ち、画面に注意を出す。どちらの場合もログ（`Audit` ロガー）にも出す。保存期間は `audit.retention-days`（`TTKT_AUDIT_RETENTION_DAYS`、既定 365 日）で、記録のついでに 1 日 1 回古いものを消す。書き込みに失敗しても要求は失敗させない（ログに出す）。
- 記録の仕組み：要求ごとに `AuditEvents` に集め（`MailEvents` と同じ）、`ApiServlet` が要求の最後に結果を付けて記録する。結果は HTTP の状態で決める（400 未満は成功、401・403 は拒否、ほかは失敗）。イベントが自分の結果を持つ場合（サインインの失敗など）はそれを使う。sudo モードのパスワードを求めただけの応答（403 `error.sudoRequired`）は記録しない（パスワード付きでやり直したときに記録される）。
- 管理（`admin`）：`/api/admin/*` の変更（GET・HEAD 以外）はすべて、操作を「メソッド＋パス」（例：`DELETE admin/users/5`）、対象を最初のパス要素と数字の ID、詳細に状態コードとして記録する。本文は記録しない（パスワードなどを含むため）。プロジェクトのアーカイブ・アーカイブ解除・削除（`project.archive` / `project.unarchive` / `project.delete`、識別子付き）も記録する。
- 認証（`auth`）：サインイン（`login`。失敗は入力されたログイン ID と理由のメッセージキー、2 段階認証が必要な場合はその旨）、2 段階認証の 2 段目（`login.twofa`）、サインアウト（`logout`）、パスワードの変更（`password.change`）、パスワード再設定の申し込みと再設定（`password.lost` / `password.reset`。メールアドレスやトークンは記録しない）、自己登録（`account.register`）、2 段階認証の設定・解除・バックアップコード（`twofa.activate.init` / `twofa.activate` / `twofa.deactivate` / `twofa.backup_codes`）、API キーの表示と再生成（`api_key.show` / `api_key.reset`）、sudo モードのパスワード誤り（`sudo`）。
- 監査ログの画面：新しい順に 50 件ずつ。ログイン ID（前方一致）・操作（部分一致）・種類・結果・期間（ブラウザのタイムゾーンの日付）で絞り込む。
- 情報の画面（Redmine の `/admin/info` に相当し、項目を足したもの）：バージョン（tamacat-tickets・Redmine・Java・データベース）、起動日時、チェック（Redmine と同じ「デフォルトの管理者アカウントが変更済み」「添付ファイルのディレクトリに書き込み可能」、加えてスキーマが通常、拡張テーブルが利用可能、メール送信の設定済み）、スキーマ検査（モード、不足・余分・無視したマイグレーション、拡張テーブルの状態と適用済みの版）、添付ファイルの保存先（方式・場所・書き込みの可否と添付の件数・合計サイズ。ローカルでは一時ファイルを作って消して確かめる）、メールキュー（送信方法、件数、送信待ちと失敗の最新 20 通。失敗したメールは「再送信」で試行回数を 0 に戻して送信待ちにし、送信待ち・失敗のメールは削除できる）、監査ログの保存先と保存期間。データベースの URL・パスワード・鍵は出さない。

### 5.25 リアクション（T-501）
Redmine 7.0.3 の `reactions`（いいね、1 人 1 回）。`ReactionService`（`org.tamacat.tickets.reaction`）、API `POST /api/reactions`・`DELETE /api/reactions/{id}`、チケットの API の `reaction`（チケットと各注記）。
- 対象：チケット（`Issue`）と注記（`Journal`）。ニュース・フォーラム・ニュースのコメントは未実装のため対象外（ほかの種類は 404）。
- 表示：設定 `reactions_enabled`（既定で有効）のとき。数と名前は見る人が見られるユーザーだけ（`Principal.visible`：有効なユーザー。ロールの `users_visibility` が `all` でなければ自分と見えるプロジェクトのメンバーだけ。管理者は全員）。名前は新しい順に 10 人まで、残りは「他 N 人」。
- 押す・取り消す（`Redmine::Reaction.editable?`）：サインインしていて、対象が見えて、プロジェクトが有効（終了・アーカイブは不可）。2 回押しても 1 行（一意索引の競合も同じ扱い）。取り消せるのは自分のリアクションだけ。
- Redmine との違い：非公開の注記は、注記と同じ見え方（`view_private_notes` か書いた本人）でなければ押せない（Redmine はチケットが見えれば押せる）。
- 削除：チケット・注記・ユーザー・プロジェクトの削除で一緒に消す（既存の処理）。
- 確かめたこと：tamacat-tickets で押したリアクションを Redmine 7.0.3 が同じ数・名前・自分のリアクションとして読み、Redmine で作った行を tamacat-tickets が同じ順で表示すること（`created_at` は同じ UTC のマイクロ秒）。

### 5.26 チケットのインポート（T-502）
Redmine 7.0.3 の `IssueImport`・`ImportsController`。`IssueImportService`（`org.tamacat.tickets.imports`）、API `/api/imports`、画面 `/issues/imports/new`・`/projects/{id}/issues/imports/new`・`/imports/{id}`（Redmine と同じ URL）。チケット一覧の「インポート」から開く。
- **ファイルの置き場所**：サーバーに置かない。ブラウザーがファイルを持ち、手順（設定の推定・対応付け・実行）ごとに Base64 で送る（5 MiB まで）。複数台でも共有の保存先が要らない。DB には Redmine と同じ `imports`（設定・件数・終了）と `import_items`（行ごとのチケットかエラー）だけを書く。`imports.filename` は Redmine と同じ 32 桁の乱数（ファイルは作らない）。
- **実行**：`Import#run` と同じく 1 回のリクエストで 10 秒まで取り込み、ブラウザーが続きを頼む（`import_items` の最大の行から再開）。途中でページを閉じたインポートは、結果の画面で同じファイルを選ぶと続きを実行する。別のファイルは拒否する（設定に SHA-256 を `ttkt_digest` として持つ。Redmine は知らないキーを読み飛ばす）。
- **設定**：区切り文字（`,` `;`）・引用符（`"` `'`）・行区切り（自動か `\r\n`）・エンコーディング（`Setting::ENCODINGS`）・日付の形式（`Import::DATE_FORMATS`）・メール通知。推定は Redmine と同じ（先頭 4 KiB の数、`repositories_encodings` でエンコーディングを推定、なければ言語の CSV エンコーディング）。CSV の読み方は Ruby の CSV に合わせた（UTF-8 の BOM、空行は空の行、不正な引用は Ruby と同じ文言のエラー）。
- **対応付け**：プロジェクト（`import_issues` と `add_issues`）、トラッカー（固定か列）、ステータス・題名・説明・優先度・カテゴリ・担当者・対象バージョン・プライベート・開始日・期日・予定工数・進捗率・カスタムフィールド・親チケット・Unique ID・関連 9 種類。見出しの名前かラベルで自動の対応付け（`auto_map_fields`）。
- **行ごとの処理**（`build_object`）：名前は大文字小文字を区別せずに探す。担当者は `Principal.detect_by_keyword`（ログイン ID・メール・「名 姓」・表示名）。カテゴリ・バージョンは権限があり、指定されたときだけ作る。親チケットは `#番号`・行番号・Unique ID で、後ろの行を指すときはその行の後で付ける（コールバック。子には履歴を付けない）。関連（遅延は先行・後続だけ）も同じ。チケットは画面の新規作成と同じ処理（`safe_attributes`・検証・ワークフロー）で保存する。エラーは Rails の `full_messages` と同じ形で `import_items.message` に書く。
- **言語**：既定の日付形式・エンコーディング・プライベートの「はい」は利用者の言語（`lu(user)`）、自動の対応付け・真偽値の「はい／いいえ」・エラー文は画面の言語（`l()`）。Redmine と同じ使い分け。
- **メール通知**：オフ（既定）なら取り込みの間の通知を作らない。オンなら新規チケットの通知。
- Redmine との違い：関連の相手は見えるチケットに限る。トラッカーを固定しないときのカスタムフィールドの一覧は見えるものだけ。トラッカーが見つからない行のエラーは「トラッカー」「ステータス」（と題名）だけ。Redmine でコールバックの失敗が 500 になる場合も、その関連・親を付けずに続ける。
- 確かめたこと：同じ CSV（6 行：子が後ろの親を Unique ID で指す、後続と遅延、カスタムフィールド、カテゴリの作成、不正な日付、ないトラッカー、`#番号` の親）を Redmine 7.0.3 と tamacat-tickets で取り込み、チケットの全項目・親子と入れ子集合・関連・履歴・`import_items`・`imports.settings` の YAML が一致すること（違いは `ttkt_digest` だけ）。Redmine の結果画面で tamacat-tickets のインポートを、tamacat-tickets で Redmine のインポートを表示できること。

### 5.27 作業時間のインポート（T-503）
Redmine 7.0.3 の `TimeEntryImport`。T-502 と同じ仕組み（ファイルはブラウザーが持ち、手順ごとに送る。`imports`・`import_items` だけを書く。10 秒ずつ実行）で、共通部分は `ImportSupport`、作業時間は `TimeEntryImportService`。API は `/api/imports/time_entries/...`（`/api/imports/{id}` は種類を問わない）、画面は `/time_entries/imports/new`（プロジェクトからは `?project_id=識別子`。Redmine と同じ URL）。作業時間の一覧の「インポート」から開く。
- **権限**：`import_time_entries` と `log_time` がどこかのプロジェクトにあること（`TimeEntryImport.authorized?`）。対象のプロジェクトは `log_time` のあるもの（`import_time_entries` は問わない。Redmine と同じ）。一覧のボタンはプロジェクトの中ならそのプロジェクトの権限で出す。
- **対応付け**：プロジェクト、作業分類（固定か列。プロジェクトの作業分類から名前で探す）、ユーザー（`log_time_for_other_users` があるときだけ。固定（既定は自分）か列。プロジェクトの時間を記録できる有効なメンバーと自分から `detect_by_keyword`。権限がなければ列があっても自分）、チケット、日付、時間（`1:30`・`1h` なども可）、コメント、作業時間のカスタムフィールド（全部）。見出しの名前かラベルで自動の対応付け。
- **行ごとの処理**（`build_object`）：チケットがあればそのプロジェクト（時間を記録できるときだけ。できなければプロジェクトなし）、なければ対応付けのプロジェクト。`safe_attributes` と検証は画面の作業時間と同じ（`TimeEntryService.importEntry`。コントローラーの確認はしない）。
- **エラーの文**：Rails と同じ順（必須 → 必須の設定 → 時間の数値 → コメントの長さ → 日付 → `validate_time_entry`）で、同じ項目に 2 つ出る場合も同じ（プロジェクトなし：「Project cannot be blank」「Project is invalid」。日付でない値：Rails の日付の変換が nil になる値（日付がない年月日・数字のない文字）は「cannot be blank」と「is not a valid date」、ほかは後者だけ）。
- あわせて直したこと（T-502・REST API にも効く）：
  - 検証エラーの順序が保たれていなかった（`ValidationException` が `Map.copyOf` で並びを失っていた）。検証した順にした。
  - 日本語の完全なメッセージを項目名と文の間に空白を入れる形にした（Redmine の ja.yml に `errors.format` がなく、Rails の既定 `%{attribute} %{message}` になる。「ユーザー を入力してください」）。日付でない値の文を Redmine の訳（「は日付を入力してください」）にした。作業時間の項目名（日付・時間・作業分類・コメント・チケット）を言語ファイルに追加。
- Redmine との違い：複数の値を持つ作業時間のカスタムフィールドは最初の値だけを保存する（作業時間の画面と同じく複数の値に未対応）。Rails の日付の変換（`Date._parse`）は近似（上記）。
- 確かめたこと：同じ CSV（13 行：ほかの人の時間、別のプロジェクトのチケット、ないユーザー・作業分類・チケット、`#1`、時間 `1:30`・`1h`・`x`・`-1`・空、日付の空・`abc`・`2026/02/30`・`2026-02-30`・`2026-13-01`・`12-04-2026`）を Redmine 7.0.3 と tamacat-tickets で取り込み、保存した作業時間（プロジェクト・作成者・ユーザー・チケット・時間・作業分類・日付・年月週）と `import_items` の文（英語・日本語）と `imports.settings` が一致すること（違いは `ttkt_digest` だけ）。お互いのインポートの結果を表示できること。権限（なしで 403、`log_time` のないプロジェクトは選べない）。

---
### 5.28 ユーザーのインポート（T-504）
Redmine 7.0.3 の `UserImport`。T-502・T-503 と同じ仕組み（`ImportSupport`）で、ユーザーは `UserImportService`。API は `/api/imports/users/...`、画面は `/users/imports/new`（Redmine と同じ URL）。管理画面のユーザー一覧の「インポート」から開く。
- **権限**：システム管理者だけ（`UserImport.authorized?`）。ほかは API・画面とも 403。
- **対応付け**：ログイン ID・名・姓（必須）、メールアドレス、言語、システム管理者、認証方式、パスワード、次回ログイン時にパスワード変更を強制、ステータス、ユーザーのカスタムフィールド（全部）。見出しの名前かラベルで自動の対応付け。プロジェクトはない。
- **行ごとの処理**（`build_object`）：言語は Redmine の言語の一覧から大文字小文字を区別せずに探し、なければ `default_language`。システム管理者と変更の強制は、取り込む人の言語の「はい」（`general_text_yes`：en は `yes`、ja は `はい`）か `1` のとき。ステータスは `active`・`registered`・`locked`（`anon` は検証で不正）。認証方式は名前で探す（LDAP が有効なとき、T-404。無効なら対応付けにも出さない）。保存は管理画面の新規ユーザーと同じ（`UserAdmin.create`）。
- **メールを送らない**（Redmine との違い）：Redmine は「メール通知」がオンのとき、パスワードを平文で含むアカウント情報のメールを送る。tamacat-tickets の送信待ちテーブル（`ttkt_mail_queue`）は送信後も本文を残すため、パスワードが DB に平文で残る。そのため通知の選択肢を出さず、`notifications` は常に `0` で保存する。
- **エラーの文**：Redmine と同じ順（`Principal` の検証：メールアドレス、ステータス。その後に `User` の検証）。あわせて `UserAdmin` の検証の順をこの順に直した（管理画面・REST API にも効く）。パスワードの文（「パスワードが短すぎます。」など）は文として完結しているので項目名を付けない。項目名は管理画面の名前（「ログインID」など）を使う。
- Redmine との違い：上記のメール。Redmine のインポートは `user_preferences` を作らない（初めて読むときにその時の既定で作る）が、tamacat-tickets は管理画面と同じく作成時に既定の値で作る。文言は言語ファイルによる（「(minimum is 8 characters)」などの数は出さない。REST API の検証エラーと同じ）。
- 確かめたこと：同じ CSV（13 行：言語の大文字・不明な言語・`ja-JP`、`yes`・`no`・`1`・`はい`、ステータスの `locked`・`registered`・`Locked`・`anon`、パスワードなし・短い、使われているログイン ID（大文字小文字違い）とメールアドレス、ファイル内での重複、不正なログイン ID・メールアドレス、空の項目、長すぎる名）を Redmine 7.0.3 と tamacat-tickets で取り込み、保存したユーザー（名前・管理者・ステータス・言語・認証方式・通知・変更の強制・パスワードの有無・メールアドレス）と `import_items` の文の数と順（英語・日本語）が一致すること。管理者でなければ 403 になること。

### 5.29 ニュース（T-601）
Redmine 7.0.3 の `NewsController`・`CommentsController`・`News`・`Comment`。テーブル（`news`・`comments`・`watchers`・`attachments`・`reactions`）とプロジェクトのモジュール `news` をそのまま使う。サービスは `NewsService`、画面 API は `/api/news/...`（`NewsApi`）、画面は `/news`・`/news/{id}`・`/news/{id}/edit`・`/news/new`・`/projects/{id}/news`・`/projects/{id}/news/new`（Redmine と同じ URL、画面のまとまりは `news`）。
- **権限**：見る `view_news`（`News.visible`）、追加・編集・削除・添付の削除・コメントの削除 `manage_news`、コメント `comment_news`。閉じたプロジェクト・アーカイブは読み取りだけ。見えないニュースは 403、ないものは 404。
- **一覧**：作成日時の新しい順、画面は 10 件ずつ（Redmine と同じ）。全体の一覧はプロジェクト名を付ける。Redmine は作成日時だけで並べる（同じ秒のものは DB の返す順）が、tamacat-tickets は ID の降順を加えて順を決める。
- **作成・編集**：タイトル（必須、60 文字まで）・サマリー（255 文字まで）・説明（必須）、添付（アップロードのトークン）。検証の順は Redmine と同じ（タイトル、説明）。サマリーがなければ空文字で保存する。作成者はウォッチャーになる（`acts_as_watchable` の `add_author_as_watcher`）。
- **削除**：コメント・添付（ほかで使われないファイルも消す）・ウォッチャー・リアクションも消す。
- **コメント**：本文が空なら誤り。`comments_count` を数え直す。並びは個人設定の「コメントの表示順」に従う。
- **ウォッチ**：ニュース（`News`）と、プロジェクトのニュースのモジュール（`EnabledModule`、一覧の「ウォッチ」）。
- **リアクション**（T-501）：ニュースとコメント（`News`・`Comment`）。
- **通知メール**（5.21）：`news_added` は `News#notified_users`（プロジェクトのメンバーで、メール通知が空・`none` でなく `view_news` のある人）とモジュールのウォッチャー（非公開のプロジェクトではメンバーだけ）。`news_comment_added` は `notified_users` とニュースのウォッチャー（`view_news` のある人）。件名・Message-ID・References・本文（テキスト・HTML、添付の一覧）は Redmine と同じ形。
- **活動・検索**：活動の種類 `news`（既定で表示、`view_news`）、検索の種類 `news`（タイトル・サマリー・説明、添付のファイル名・説明）。
- **プロジェクトの概要とホーム**：概要に「ニュース」へのリンクと最新ニュース（5 件）、ホームに見えるニュースの最新 5 件（`WelcomeController#index`）。サイドの案内に「ニュース」。
- **REST API**（5.9）：`GET /news.json`・`/projects/{id}/news.json`（offset・limit・total_count）、`GET /news/{id}.json`（`include=attachments,comments`）、`POST /projects/{id}/news.json`（または `/news.json` と `project_id`）、`PUT`・`DELETE /news/{id}.json`（204）。あわせて、REST API の書き込み（チケット・作業時間・Wiki・ニュース）でも画面 API と同じく通知メールを送るようにした（T-401 では送っていなかった）。
- 確かめたこと：Redmine 7.0.3 と同じ DB で、REST API による作成（行・ウォッチャー）・検証エラー（数と順。文言は言語ファイルによる）・更新と添付・削除（コメント・ウォッチャー・添付の行）・一覧と表示（`include` を含む JSON が一致）・権限（メンバーでロールに権限がない人の 403、存在しないもの 404）が一致すること。通知メールの宛先（作成者の `no_self_notified`、モジュールのウォッチャー）・件名・Message-ID・References・本文が一致すること。検索の結果（種類・タイトルのみ・添付のみ）が一致すること。画面（一覧・表示・コメント・編集の検証・追加・ホーム・概要・活動・検索）をブラウザーで確認。

### 5.30 フォーラム（T-602）
Redmine 7.0.3 の `BoardsController`・`MessagesController`・`Board`・`Message`。テーブル（`boards`・`messages`・`watchers`・`attachments`・`reactions`）とプロジェクトのモジュール `boards` をそのまま使う。サービスは `BoardService`・`MessageService`、画面 API は `/api/boards/...`（`BoardsApi`）、画面は `/projects/{id}/boards[/{board}]`・`/projects/{id}/boards/new`・`/projects/{id}/boards/{board}/edit`・`/boards/{board}/topics/new`・`/boards/{board}/topics/{id}[/edit]`（Redmine と同じ URL、画面のまとまりは `boards`）。Redmine と同じく REST API はない。
- **権限**：見る `view_messages`、投稿・返信・引用 `add_messages`、編集 `edit_messages`（作成者は `edit_own_messages`）、削除 `delete_messages`（作成者は `delete_own_messages`）、ウォッチャー `view_message_watchers`・`add_message_watchers`・`delete_message_watchers`、フォーラムの管理 `manage_boards`。スティッキー・ロック・フォーラムの移動と添付の削除は `edit_messages` だけ。閉じたプロジェクト・アーカイブは読み取りだけ。見えないものは 403、ないもの・別のフォーラムのものは 404。
- **フォーラム**：名称（必須、30 文字まで）・説明（必須、255 文字まで）・親（同じプロジェクトの、自分と子孫以外）。並びは親ごとの `position`（`acts_as_positioned`）、設定のタブ「フォーラム」で上下に動かす。一覧は親の下に子を並べ、フォーラムが 1 つだけならそのフォーラムを表示する（Redmine と同じ）。削除するとメッセージ（返信・添付・ウォッチャー・リアクション）も消し、子は親なしにする。
- **トピック**：スティッキーを先に、並べ替えは作成日時・返答数・最新の投稿（既定、降順）。1 ページの件数は一覧の設定（25・50・100）。返答は 25 件ずつ古い順、`?r={id}` でその返答のページを開く。
- **投稿・返信・編集**：題名（必須、255 文字まで）・内容（必須）・添付。ロックされたトピックへの返信は誤り（`base`）。検証の順は Redmine と同じ。作成者はトピックのウォッチャーになる。カウンター（`replies_count`・`last_reply_id`・`topics_count`・`messages_count`・`last_message_id`）は Redmine の `reset_counters!` と同じに数え直す。トピックを別のフォーラムへ移すと返答も移り、両方のフォーラムを数え直す。Redmine の返信は誤りがあっても成功と表示して捨てるが、tamacat-tickets は誤りを返して入力を残す。
- **引用**：題名に「RE: 」（すでに付いていれば付けない）、内容は既定の言語で「X wrote:」（返答なら「X wrote in message#ID:」）と「> 」付きの本文（`<pre>` は「[...]」）。
- **削除**：トピックを消すと返答も消す。返答を消すとトピックとフォーラムを数え直す。
- **ウォッチ**：フォーラム（`Board`）とトピック（`Message`）。トピックの画面のウォッチャー欄（追加・削除）。
- **リアクション**（T-501）：メッセージ（`Message`）。
- **通知メール**（5.21）：`message_posted` は `project.notified_users`（`view_messages` のある人）とトピック・フォーラムのウォッチャー。件名「[プロジェクト - フォーラム - msg{トピックID}] 題名」、ヘッダー `X-Redmine-Project`・`X-Redmine-Topic-Id`、Message-ID・References（トピック）、本文（テキスト・HTML、添付の一覧）は Redmine と同じ形。
- **活動・検索**：活動の種類 `messages`（既定では表示しない、`view_messages`。トピックは「フォーラム: 題名」、返答はトピックとまとめる）、検索の種類 `messages`（題名・内容、添付のファイル名・説明）。
- **プロジェクトの概要**：フォーラムがあり `view_messages` があれば「フォーラム」へのリンク。
- 確かめたこと：Redmine 7.0.3 と同じ DB で、同じ操作（フォーラムの作成・親子・並べ替え、トピック・返答、ロック、返答の削除、トピックの移動）をしたあとの行（`boards`・`messages`・`watchers`、カウンター・位置）が一致すること。検証エラー（数と順）、通知メールの宛先（作成者の `no_self_notified`、フォーラム・トピックのウォッチャー）・件名・ヘッダー・Message-ID・References・本文、活動と検索の結果が一致すること。画面（一覧・フォーラム・トピック・引用・返信・ウォッチャー・新しいメッセージ・フォーラムの編集・設定の並べ替え）をブラウザーで確認。

### 5.31 文書（T-603）
Redmine 7.0.3 の `DocumentsController`・`Document`・`DocumentCategory`。テーブル（`documents`・`attachments`・`custom_values`）、列挙 `DocumentCategory`（管理画面の列挙で管理、5.19）とプロジェクトのモジュール `documents` をそのまま使う。サービスは `DocumentService`、画面 API は `/api/documents/...`（`DocumentsApi`）、画面は `/projects/{id}/documents`・`/projects/{id}/documents/new`・`/documents/{id}`・`/documents/{id}/edit`（Redmine と同じ URL、画面のまとまりは `documents`）。Redmine と同じく REST API はない。
- **権限**：見る `view_documents`、作成 `add_documents`、編集 `edit_documents`、削除と添付の削除 `delete_documents`、ファイルの追加 `add_documents` か `edit_documents`。閉じたプロジェクト・アーカイブは読み取りだけ。見えないものは 403、ないものは 404。
- **一覧**：カテゴリ（既定、カテゴリの位置順）・日付（新しい順）・タイトル（先頭の 1 文字）・作成者（最後のファイルの作成者。ファイルのない文書は出ない）でまとめる（`?sort_by=`）。文書の日付は最後のファイルの作成日時、なければ文書の作成日時（`Document#updated_on`）。説明は 250 文字とその行の終わりまで（`truncate_lines`）。日付のまとまりはブラウザーの時間帯で分ける（表示する時刻と同じ）。
- **作成・編集**：カテゴリ（有効なもの）・タイトル（必須、255 文字まで）・説明・カスタムフィールド（`DocumentCustomField`。表示はフィールドの「表示」かロール、管理者はすべて）、作成時は添付。作成でカテゴリがない・存在しないときは既定のカテゴリ（なければ最初のもの）にする（`Document#initialize`）。編集で存在しないカテゴリは誤り。検証の順は Redmine と同じ（カスタムフィールド、タイトル、カテゴリ、タイトルの長さ）。
- **削除**：添付（ほかで使われないファイルも消す）とカスタムフィールドの値も消す。
- **通知メール**（5.21）：`document_added` は `Document#notified_users`（プロジェクトの通知を受けるメンバーで `view_documents` のある人）。作成者は作った利用者。ファイルの追加は `attachments_added`（同じ宛先、`document_added` が通知対象のとき）。件名・本文（テキスト・HTML）は Redmine と同じ形で、Message-ID は付けない（Redmine と同じ）。
- **活動・検索**：活動の種類 `documents`（既定で表示、`view_documents`。文書は「文書: タイトル」で作成者は最初のファイルの作成者、利用者で絞ると文書は出ない。文書のファイルも出す）、検索の種類 `documents`（タイトル・説明、添付のファイル名・説明）。
- **プロジェクトの概要**：`view_documents` があれば「文書」へのリンク。
- 確かめたこと：Redmine 7.0.3 と同じ DB で、同じ操作（作成・添付・ファイルの追加・編集）のあとの行（`documents`・`attachments`）、検証エラー（存在しないカテゴリの扱いを含む）、通知メールの宛先・件名・本文（テキスト・HTML）、活動と検索の結果が一致すること。画面（一覧の 4 つのまとめ方・表示・編集）をブラウザーで確認。

### 5.32 ファイル（T-604）
Redmine 7.0.3 の `FilesController`。プロジェクトかそのバージョンに付いた添付（`attachments` の `container_type` が `Project`・`Version`）で、モジュール `files` のプロジェクトだけ。保存先は添付と同じ仕組み（5.6、local / S3）。サービスは `FileService`、画面 API は `/api/files`（`FilesApi`）、画面は `/projects/{id}/files`・`/projects/{id}/files/new`（Redmine と同じ URL、画面のまとまりは `files`）。
- **権限**：見る `view_files`、追加と削除 `manage_files`（`acts_as_attachable :view_permission => :view_files, :edit_permission => :manage_files, :delete_permission => :manage_files`）。閉じたプロジェクト・アーカイブは読み取りだけ。
- **一覧**：プロジェクトのファイル、続いてプロジェクトのバージョンごと（`Version#<=>` の逆順：日付のないもの、日付の新しいもの。同じ日付は名前の逆順）。ファイルのないまとまりは出さない。列はファイル名（説明をツールチップに）・日付・サイズ・ダウンロード数・チェックサム（`digest_type`：64 文字なら SHA256、ほかは MD5）。並べ替えはファイル名（既定、昇順）・日付・サイズ・ダウンロード数（この 3 つは初めは降順）で、`?sort=列[:desc]`。
- **追加**：バージョン（任意、`project.versions.sorted`）とファイル。付いたファイルがなければ「ファイル は不正な値です」。ほかのプロジェクトのバージョンは 404。
- **ダウンロード数**：プロジェクト・バージョンのファイルを `/attachments/download/...` で落とすと `downloads` を 1 増やす（`AttachmentsController#download`、権限の確認の後）。
- **通知メール**（5.21）：`file_added` が通知対象のとき `attachments_added`。宛先はプロジェクトの通知を受けるメンバーで `view_files` のある人、作成者は最初のファイルの作成者。本文の 1 行目は「プロジェクト: 名前」か「バージョン: 名前」、URL はファイルの一覧。文書のファイル（5.31）と同じ組み立て。
- **REST API**（5.9）：`GET /projects/{id}/files.json`（`files/index.api.rsb`：添付の属性に `version`・`digest`・`downloads`）、`POST /projects/{id}/files.json`（`file` の `token`・`version_id`、または `attachments` の配列かハッシュ。ハッシュは `save_attachments` と同じく数字でないキー、数字のキーの順）。成功は 204、付いたファイルがない（トークンの誤りを含む）ときは Redmine と同じく本文なしの 404。存在しないバージョンも 404（Redmine は 500）。
- **活動**：種類 `files`（T-207 からある）。検索の対象ではない（Redmine と同じ）。
- **プロジェクトの概要**：`view_files` があれば「ファイル」へのリンク。
- 確かめたこと：Redmine 7.0.3 と同じ DB で、同じ REST の操作（プロジェクトへ 2 件、バージョンへ 1 件、ハッシュで 3 件、誤りのトークン・ファイルなし・権限なし・存在しないプロジェクト）の答えと、両方の `files.json` が一致すること（並び・バージョン・説明の前後の空白の除去を含む）。行（`attachments`）、ダウンロード数、通知メールの宛先・件名・ヘッダー・本文（テキスト・HTML）も一致。画面（一覧・並べ替え・追加の画面・概要のリンク）をブラウザーで確認。

### 5.33 カレンダー（T-605）
Redmine 7.0.3 の `CalendarsController#show` と `Redmine::Helpers::Calendar`。読むだけ。サービスは `CalendarService`（チケットは `IssueQueryService#startingOrDue`）、画面 API は `GET /api/calendar`（`CalendarApi`）、画面は `/projects/{id}/issues/calendar`・`/issues/calendar`（Redmine と同じ URL、画面のまとまりは `calendar`）。Redmine と同じく REST API はない。
- **権限**：プロジェクトの `view_calendar`（モジュール `calendar`）。プロジェクトなしは、どこかのプロジェクトで `view_calendar` があること（`find_optional_project` の `global`）。サインインしていない利用者は、ほかの画面と同じく対象外（5.9）。
- **月**：`year`（1900 より大きいとき）と `month`（1〜12、`year` があるときだけ）、ほかは利用者の時間帯の今日の月。表示は月の最初の日を含む週の最初の日から、最後の日を含む週の最後の日まで。週の始まりは設定 `start_of_week` が 1・6・7 のときその曜日、ほかは日曜（英語・日本語の `general_first_day_of_week`）。週番号は `Calendar#week_number`。休日（`non_working_week_days`）と今日は色を変える。
- **絞り込み**：チケット一覧と同じ（`query_id` の保存したクエリ、フィルターのパラメーター、どちらもなければ既定のクエリか未完了）。グループと並べ替えは使わない。チケットは開始日か期日がその範囲にあるもの（`issues.id DESC`）。バージョンは、見えるもの（`view_issues`）でクエリのプロジェクト（サブプロジェクトの扱いを含む `project_statement`）の、期日がその範囲にあるもの。フィルターの値が誤っていればカレンダーの代わりにエラーを出す。
- **表示**：日ごとに、その日が期日のもの（チケット、続いてバージョン）、その日が開始日のチケットの順で、重ねて出さない（`Calendar#events_on`）。チケットは開始・終了・開始と終了の印、「トラッカー #番号: 題名（30 文字まで）」、ツールチップに Redmine と同じ項目（プロジェクト・ステータスと完了日・開始日・期日・担当者・優先度）。ほかのプロジェクトのものは「プロジェクト名 - 」を前に付ける。
- **画面**：フィルター（チケット一覧と共通の部品 `app/FilterRows.svelte` に移した）、前月・来月、月と年の選択、適用・クリア、保存したクエリの選択。保存・編集・削除はチケット一覧で行う（カレンダーからはしない）。プロジェクトの概要に「カレンダー」へのリンク。
- 確かめたこと：Redmine 7.0.3 と同じ DB で、全体・プロジェクト・翌月・全ステータス・保存したクエリ 2 件（見えないものは 404）・誤った月・月だけ・権限のないプロジェクト（403）・バージョンだけのプロジェクトの 10 通りについて、Redmine の画面の各日の内容（チケットとバージョン、順番、開始・終了の印、ほかの月の日、週番号）とこの API の結果が一致すること。画面をブラウザーで確認。

### 5.34 ガントチャート（T-606）
Redmine 7.0.3 の `GanttsController#show` と `Redmine::Helpers::Gantt`。読むだけ（Redmine と同じく画面からの日付の変更はしない）。PDF・PNG の書き出しはしない。サービスは `GanttService`（チケットは `IssueQueryService#ganttIssues`）、画面 API は `GET /api/gantt`（`GanttApi`）、画面は `/projects/{id}/issues/gantt`・`/issues/gantt`（Redmine と同じ URL、画面のまとまりは `gantt`）。Redmine と同じく REST API はない。
- **権限**：プロジェクトの `view_gantt`（モジュール `gantt`）。プロジェクトなしは、どこかのプロジェクトで `view_gantt` があること。サインインしていない利用者は対象外（5.9）。
- **期間**：`year`（1 以上のとき。`month` は 1〜12、ほかは 1 月）、ほかは今日の月から `months` か月（1〜設定 `gantt_months_limit`、ほかは 6）。拡大率 `zoom`（1〜4、ほかは 2。1 日 2^zoom ピクセル）。`zoom` と `months` はパラメーターがなければ利用者の個人設定（`gantt_zoom`・`gantt_months`）を使い、変わったときは個人設定に保存する（Redmine と同じ YAML）。
- **絞り込み**：チケット一覧と同じ（カレンダーと同じ選び方）。グループは使わない。チケットは `projects.lft, issues.id` の順に設定 `gantt_items_limit` 件まで。
- **行**：チケットのプロジェクトとその見える親プロジェクト（木）、その中にバージョンなしのチケット、続いてチケットのバージョン（`Version#<=>`）とそのチケット。チケットは祖先の開始日（なしは最も前）と番号の並び（`sort_issue_logic`）で、親の下に子を入れる。行が `gantt_items_limit` に達したら打ち切り、その旨を出す。
- **線**：プロジェクトは自分のチケット・共有バージョン・そのチケットの開始日と期日、バージョンはチケットの最小の開始日と期日、チケットは開始日と期日（なしはバージョンの期日）。位置（開始・終了の印、棒、進捗、遅れ）は `Gantt#coordinates` と同じ計算（進捗の日は日の端数を残す）。ラベルはプロジェクト名、「バージョン名 進捗%」（ほかのプロジェクトのものは「プロジェクト名 -」を前に付ける）、「ステータス 進捗%」（トラッカーで進捗率を使わないときは進捗なし）。期日超過・予定より遅れ・終了は題名の色と取り消し線。
- **関連**：表示するチケットどうしの「ブロック」と「先行」を矢印で描く（オプションで消せる。Redmine の「関連するチケット」）。イナズマ線と選択した項目の列は出さない。
- **画面**：フィルター、オプション、月数・開始月と年、適用・クリア、拡大・縮小、前月・来月、下に月数ぶんの前へ・次へ。行の折りたたみ。保存したクエリの選択。プロジェクトの概要に「ガントチャート」へのリンク。
- 確かめたこと：Redmine 7.0.3 と同じ DB に一時的な日付・バージョン・関連（終了したチケット、親子、サブプロジェクト、期間外の棒を含む）を入れ、全体・プロジェクト・拡大率 1〜4 と誤った値・月数 1〜12 と上限超え・誤った年と月・個人設定から・全ステータス・トラッカーの絞り込み・保存したクエリ 2 件（見えないものは 404）・権限のないプロジェクト（403）・ないプロジェクト（404）・件数の上限と月数の上限の設定について、Redmine の画面の行（種類・番号・位置・字下げ・展開の有無・題名の印）と線（棒・遅れ・進捗の位置と幅、印、ラベル、関連）がこの API の結果から作ったものと一致すること、個人設定の YAML が同じになること。画面をブラウザーで確認。確かめたあと日付と個人設定を元に戻した。

### 5.35 リポジトリ（T-607）
Redmine 7.0.3 の `RepositoriesController#revisions`・`#revision`、`Changeset`、`IssuesController` の「関係しているリビジョン」、活動と検索の `changesets`。読むだけで、DB にある `changesets`・`changes`・`changeset_parents`・`changesets_issues` を表示する。ファイルの閲覧・差分・注釈・取り込み（`fetch_changesets`）・リポジトリの設定・チケットとの関連付けの追加と削除は SCM のコマンドか Redmine の画面が要るため Redmine に残す。サービスは `RepositoryService`、画面 API は `GET /api/repository/revisions`・`GET /api/repository/revision`（`RepositoryApi`）、画面は `/projects/{id}/repository/{repository}/revisions`・`.../revisions/{rev}`・`.../revision?rev=`（Redmine と同じ URL、画面のまとまりは `revisions`・`revision`）。`/projects/{id}/repository[/{repository}]` はそのリポジトリのリビジョン一覧へ転送する。Redmine と同じく REST API はない。
- **権限**：プロジェクトの `view_changesets`（モジュール `repository`）。変更されたファイルの木は `browse_repository` があるときだけ出す。調べる順は Redmine と同じ（リポジトリがない・リビジョンがないは 404、権限がないは 403）。サインインしていない利用者は対象外（5.9）。
- **リポジトリの選び方**：`{repository}` は識別子、数字なら ID。なければメインリポジトリ、それもなければ並び（メインが先、続いて識別子）の最初。プロジェクトにリポジトリが 2 つ以上あれば画面で切り替えられる。
- **リビジョンの一覧**：`committed_on DESC, id DESC`、1 ページの件数は `per_page_options`。リビジョン（Git は先頭 8 文字、Mercurial は「番号:scmid の先頭 12 文字」、ほかは番号）、日付、作成者（利用者に結び付いていなければコミッターの `<` の前、30 文字で切る）、コメント（最初の改行で、255 文字を超えるときだけ切る `truncate_at_line_break`）。
- **リビジョン**：名前の探し方は Redmine と同じ（Git は番号の一致、なければ scmid の前方一致。Mercurial は数字だけで 8 文字以下なら番号、ほかは scmid。ほかは数字なら番号の一致、ほかは前方一致。LIKE の `%`・`_` は文字として扱う）。前・次（同じ日時は ID の順）、親・子、ID（scmid）、コメント（設定 `commit_logs_formatting` が off なら書式なし）、関連するチケット（見えるものだけ）、変更（パスの順に 1000 件まで、取り消されたパスからの追加は名称変更、ほかからの追加はコピー、名称変更の元の削除は出さない）。
- **チケット**：チケットの画面の下に「関係しているリビジョン」（`view_changesets` のあるプロジェクトのもの、`committed_on, id` の順、コメントを新しい順にする個人設定なら逆順、ほかのプロジェクトのものはプロジェクト名を前に付ける）。
- **活動・検索**：活動の種類に「更新履歴」（`committed_on`、既定で表示）、検索の対象に「更新履歴」（コメント、`committed_on` の順。添付ファイルはない）。題名は「リビジョン {リビジョン} ({リポジトリの識別子}): {コメントの 1 行目}」。
- 確かめたこと：Redmine 7.0.3 と同じ DB に一時的な Git リポジトリ 2 つ（マージ、名称変更・コピー・削除、日本語、複数行、同じ日時のコミット、利用者に結び付いたコミッターとそうでないもの、チケットへの参照）を取り込み、リビジョンの一覧（ページ、件数、ID での指定、ないリポジトリとリポジトリのないプロジェクトは 404）、リビジョン 9 件（前・次・親・子・ID・コメント・関連するチケット・変更、フォームからの指定、ないものは 404）、権限のない利用者（403）、活動 5 件と検索 9 件、チケットの「関係しているリビジョン」6 件（ほかのプロジェクトの差分の有無を含む）が Redmine の画面と一致すること。画面をブラウザーで確認。確かめたあとデータとリポジトリを消した。

## 6. セキュリティ
tamacat-monitor の方針（docs/SECURITY.md）をそのまま適用する。

- CSRF：状態を変える画面 API は `X-CSRF-Token` 必須。REST API（`.json`）は Redmine と同じく Cookie セッションを使わず、API キーか Basic 認証だけで利用者を決めるので、CSRF トークンを求めない（5.9）。
- レスポンスヘッダ：CSP（`script-src 'self'; style-src 'self'`）、X-Frame-Options DENY、X-Content-Type-Options、Referrer-Policy、Permissions-Policy、HSTS。
- 利用者が書いた HTML（本文・Wiki）は必ずサニタイズして表示する。添付ファイルのインライン表示は、画像・PDF・テキストなど許可した種類だけ、`Content-Disposition` と `X-Content-Type-Options: nosniff` を付け、HTML / SVG は常にダウンロード扱いにする。
- SQL は bind 専用（tamacat-dao 改良版）。クエリのフィルター（列名・演算子）は許可リストで SQL に変換する。
- 秘密情報：`database_cipher_key`（Redmine と共通の値が必要）、DB パスワード、S3 の認証情報は `*_FILE`（コンテナのシークレット）で受け取る。ログに出さない。
- 監査ログ：管理操作・認証イベントを `ttkt_audit_log` に記録する（拡張。T-307、5.24）。
- 診断：コードレビューと稼働中のコンテナへの試験の結果は [SECURITY.md](SECURITY.md)、負荷試験（Redmine 7.0.3 との比較）は [LOADTEST.md](LOADTEST.md)（T-309）。セッションはパスワードの変更・2 段階認証の有効化で他の端末のものも終わる（Redmine の `User#destroy_tokens`）。
- サプライチェーン：`mvn package` で CycloneDX の SBOM を 2 つ出力する（Java のライブラリ：`target/bom.json`、画面に同梱する npm パッケージ：`tamacat-tickets-ui/target/bom.json`。テスト用・開発用は含めない）。CI で成果物として保存する。
- SCA（依存の脆弱性）：CI で 2 つの SBOM を Trivy で調べ、修正版のある MEDIUM 以上の脆弱性があれば失敗にする（`trivy-action` はコミット SHA で固定）。ほかに `npm audit --omit=dev`、プルリクエストの `dependency-review-action`、Dependabot（Maven・npm・Docker・GitHub Actions）。CI は毎週も動かし、依存を変えていなくても新しい脆弱性に気づけるようにする。手元では `trivy sbom target/bom.json` で同じ確認ができる。
- SAST：GitHub CodeQL（`security-extended`）で Java と TypeScript を push・プルリクエスト・毎週に解析し、結果はリポジトリの Security タブ（Code scanning）に出る。

---

## 7. 運用・コンテナ

- イメージ：tamacat-httpd 1.7 イメージ（distroless、jlink 済み Java 25、UID 65532）に WAR と設定を追加する（tamacat-monitor と同じ Dockerfile 構成）。
- 添付のローカルストレージはボリューム（`/app/files`）をマウントする。Redmine と共存するときは Redmine コンテナの `/usr/src/redmine/files` と同じボリュームを使う（UID の違いに注意。Redmine 公式イメージは UID 999）。
- 設定：環境変数（接頭辞 `TTKT_`、仮）> 設定ファイル。主な項目：DB 接続、`TTKT_DATABASE_CIPHER_KEY(_FILE)`、ストレージ種別と各設定、SMTP（5.21）、WebAuthn の RP ID。
- ヘルスチェック：`/health`（DB、ストレージ、スキーマ検査の結果）。
- 新しい DB の作成：`TTKT_DB_INIT`（`ja` / `en`）を設定すると、DB に Redmine のテーブルがないときだけ起動時に作る（T-010。テーブルがある DB には何もしない）。コンテナ一式は `docker/`（tickets・MySQL 8.4・共存確認用の Redmine 7.0.3）。
- ローカル開発：H2（ファイルモード）+ ローカルストレージで `mvn` だけで起動できるようにする。互換性検証は podman で Redmine 7.0.3 + MySQL 8.4 を起動する（[reference/README.md](reference/README.md)）。

---

## 8. テスト方針

- **単体テスト**：YAML サブセット（Psych の出力との一致）、パスワード・暗号化・TOTP（Redmine で作った値を検証できる）、権限判定、ワークフロー、ネストセット、クエリの SQL 変換、テキスト整形。H2 で動かす。
- **正解比較テスト（compat-test）**：podman の Redmine 7.0.3 + MySQL に対して、**同じ操作を Redmine（REST API / rails runner）と tamacat-tickets の両方で行い、DB の行を比較する**。ID・時刻・乱数（salt、トークン）は正規化する。tamacat-monitor の `GoldenMaster`（全テーブルのチェックサム → 変わったテーブルを行単位で比較）を流用する。
  - 実装（T-011、`tamacat-tickets-compat-test`）：tamacat-monitor の `GoldenMaster` と違い、**同じ状態の DB を 2 つ用意して**比べる。基準の DB（`compat_base`：tamacat-tickets が作った Redmine 7.0.3 の DB に、Redmine が `docs/reference/sample-data.rb` でサンプルデータを書いたもの）を、AUTO_INCREMENT の値まで含めて 2 つに複製し、同じ操作を Redmine（検証コンテナでの `rails runner`）と tamacat-tickets（Java のサービス）で行い、変わった行を比べる。ID はそのまま比べられ、正規化は日時（`<time>`。小数秒の有無は残す）と乱数（salt・ハッシュ・トークン値）だけ。`ttkt_*` は比較から除く。変更の検出は正規化前の値で行う（書き直された日時は `<time> -> <time>` と出る）。両者が違う操作をしたときに差が出ること（陰性対照）もテストに含める。
  - `TTKT_COMPAT_JDBC_URL` を設定したときだけ動く（通常のビルドと CI では飛ばす）。`TTKT_COMPAT_DEBUG=1` で差分を表示、`TTKT_COMPAT_REBUILD=1` で基準の DB を作り直す。
- **相互運用テスト**：tamacat-tickets で作ったデータを Redmine の画面・REST API で開けること、Redmine で作ったデータを tamacat-tickets で開けることを確認する。
  - 実装（T-113、`InteropCompatTest`）：**1 つの DB を両方で共有**し、操作を交互に行う。tamacat-tickets で作成・更新・注記（非公開を含む）・注記の編集・添付・子チケット・関連・ウォッチャーを行ったチケットを、Redmine の REST API（`include=children,attachments,relations,journals,watchers`）・チケット画面（匿名ユーザー：非公開注記は見えない）・ダウンロードで確かめ、Redmine が続けて更新する。逆に Redmine で作ったチケットを tamacat-tickets で表示・更新し、Redmine がさらに更新する。各段階で両者の表示（属性・説明・カスタムフィールド・添付・履歴と変更項目・子・関連・ウォッチャー）が一致すること、ネストセットが Redmine の `rebuild_single_tree!` の結果と同じこと、古い `lock_version` の更新が両方で拒否されることを確認する。添付ファイルは呼び出しのたびに両方の保存先へ複写する（共有ボリュームの代わり）。
- **REST API 比較**：同じ DB に対する Redmine と tamacat-tickets の JSON 応答を比較する。
