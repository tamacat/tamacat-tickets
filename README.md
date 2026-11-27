# tamacat-tickets

Redmine 7.0 とデータ互換のある課題管理 Web アプリケーション（Java 25、Spring 不使用、低依存）。

> tamacat-tickets は Redmine プロジェクトとは関係のない非公式のソフトウェアです。
> tamacat-tickets is an independent project and is not affiliated with or endorsed by the Redmine project.

- 設計・互換仕様・計画: [docs/](docs/README.md)
- 現在の段階: P0（基盤）。[ROADMAP](docs/ROADMAP.md)

## モジュール

| モジュール | 役割 |
|---|---|
| [tamacat-tickets-dao](tamacat-tickets-dao/README.md) | bind 専用 SQL、方言（MySQL / H2 / PostgreSQL）、トランザクション、コネクションプール |
| tamacat-tickets-ui | Cloudscape（React）の画面バンドル（esbuild。ビルド時だけ npm を使う） |
| tamacat-tickets-web | Servlet / JSP / Filter / JSON API。`tickets.war` を作る |
| tamacat-tickets-core | 設定（`AppConfig`）、DB 接続の生成（`DatabaseFactory`）、新規 DB の作成（`DatabaseInitializer`）、スキーマ検査（`SchemaCheck` / `RedmineDatabase`）、拡張テーブルのマイグレーション（`Migrator`）、Redmine の YAML の読み書き（`RubyYaml`） |

## ビルド

Java 25、Maven 3.9、Node.js 24（UI のビルド）。

```
mvn verify                       # tamacat-tickets-web/target/tickets.war
mvn verify -Dskip.ui             # npm を動かさない（既存の dist/ を使う）
mvn -Psbom -DskipTests package   # target/bom.json（CycloneDX SBOM）
```

## 設定

キーはドット区切りの小文字（`db.url`）。後のものが前のものを上書きする。

1. クラスパスの `tamacat-tickets.properties`（既定値）
2. システムプロパティ `ttkt.config` または環境変数 `TTKT_CONFIG` で指定したファイル
3. 環境変数：`db.url` → `TTKT_DB_URL`、`db.pool.max-size` → `TTKT_DB_POOL_MAX_SIZE`
4. システムプロパティ：`-Dttkt.db.url=...`

秘密情報は `key` のほか `key.file`（`TTKT_DB_PASSWORD_FILE` など、コンテナのシークレット）で渡せる。

| キー | 内容 |
|---|---|
| `db.url` | JDBC URL（必須、認証情報を含めない）。例：`jdbc:mysql://db:3306/redmine`、`jdbc:h2:file:./data/tickets` |
| `db.user` / `db.password(.file)` | 接続ユーザー / パスワード |
| `db.pool.min-idle` / `db.pool.max-size` | 既定 1 / 10 |
| `db.pool.connection-timeout` / `db.pool.leak-detection` | 秒。既定 30 / 0（無効） |
| `db.query-timeout` / `db.slow-query` | 秒。既定 30 / 1 |

- MySQL では、URL に関わらずセッションのタイムゾーンを UTC に固定し、`LOAD DATA LOCAL`・複数文・自動デシリアライズを無効にする。
- H2 では、`MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;TIME ZONE=UTC` を URL に足す（URL に同じ設定があればそちらを使う）。

## 新しい DB を作る

Redmine 7.0.3 の新規インストールと同じテーブル（60）・`schema_migrations`（327 件）・初期データ（英語 / 日本語）を空の DB に作る。作った DB は Redmine 7.0.3 でもそのまま使える。テーブルがある DB には何もしない。

```
mvn install -DskipTests
TTKT_DB_URL=jdbc:h2:file:./data/tickets TTKT_DB_USER=sa   mvn -pl tamacat-tickets-core exec:java -Dexec.args="--lang=ja"
```

- MySQL では先に空の DB を作っておく（`create database tickets character set utf8mb4 collate utf8mb4_0900_ai_ci`）。
- admin のパスワードは `TTKT_ADMIN_PASSWORD(_FILE)`。指定がなければ Redmine と同じ `admin`。どちらでも初回ログインで変更を求める。

## 既存の DB を検査する

`schema_migrations` を Redmine 7.0.3 の 327 件と比べ、tamacat-tickets がその DB をどう使うかを表示する（読み取りのみ）。起動時にも同じ検査を行う。

```
TTKT_DB_URL=jdbc:mysql://db:3306/redmine TTKT_DB_USER=redmine TTKT_DB_PASSWORD_FILE=/run/secrets/db   mvn -pl tamacat-tickets-core exec:java -Dexec.mainClass=org.tamacat.tickets.store.schema.SchemaCheckCommand
```

| 結果 | 意味 | 終了コード |
|---|---|---|
| `NORMAL` | Redmine 7.0.3 と一致。読み書きできる | 0 |
| `READ_ONLY` | 新しい Redmine かプラグインのマイグレーションがある。参照専用で起動する | 3 |
| `UNSUPPORTED` | Redmine 7.0.3 のマイグレーションが足りない（古い Redmine）。起動しない | 1 |
| `EMPTY` | Redmine のテーブルがない。起動しない | 1 |

プラグインのマイグレーション（`1-redmine_agile` など）は `TTKT_SCHEMA_IGNORED_PLUGINS=redmine_agile` で無視できる（そのプラグインのテーブルは読み書きしない）。

## 拡張テーブル（`ttkt_*`）

パスキー・監査ログ・ロックアウトなど Redmine に無い機能のデータは、同じ DB の `ttkt_*` テーブルに置く。起動時（スキーマ検査が `NORMAL` のとき）に `db/ttkt/` のスクリプトを適用する。Redmine のテーブルは変えない（変える文があれば実行前に止まる）。

- `TTKT_EXTENSIONS_ENABLED=false`：`ttkt_*` を作らない純互換モード（拡張機能は使えない）
- 参照専用モードでは適用しない

MySQL を使うテスト（`MySqlSchemaIT`）は通常のビルドでは動かない。空の DB を `TTKT_TEST_MYSQL_URL` / `_USER` / `_PASSWORD` で渡し、`mvn verify -Dtest=MySqlSchemaIT -Dsurefire.failIfNoSpecifiedTests=false` で動かす（正解比較テストの基盤 T-011 で compat-test に移す予定）。

## 動かす

`tickets.war` を tamacat-httpd 1.7 の `webapps/` に置く（`/tickets/`。Redmine と同じ URL にするなら `ROOT.war`）。設定例は `docker/tickets/conf/`（コンテナ一式は T-010）。

```
podman run -d --name tickets -p 127.0.0.1:8080:8080   -v ./docker/tickets/conf/url-config.xml:/app/conf/url-config.xml:ro   -v ./docker/tickets/conf/tomcat/components.xml:/app/conf/tomcat/components.xml:ro   -v ./tamacat-tickets-web/target/tickets.war:/app/webapps/tickets.war:ro   -e TTKT_DB_URL=jdbc:mysql://db:3306/redmine -e TTKT_DB_USER=redmine -e TTKT_DB_PASSWORD_FILE=/run/secrets/db   -e TTKT_SESSION_COOKIE_SECURE=false docker.io/tamacat/tamacat-httpd:1.7
```

- `GET /tickets/health`：`{"status":"UP","readOnly":false}`
- `TTKT_SESSION_COOKIE_SECURE=false` は HTTP で試すときだけ（既定は Secure）。セッションの Cookie は `TTKTSESSION`（Redmine とは別にサインインする）。
- サインインは Redmine のユーザーとパスワードで行う。新しく作った DB の `admin` は初回にパスワードの変更を求められる（`/my/password`）。
- ロックアウト（拡張）：`TTKT_SECURITY_MAX_LOGIN_FAILURES`（5）、`TTKT_SECURITY_LOCK_SECONDS`（900）、`TTKT_SECURITY_MAX_LOGIN_FAILURES_PER_IP`（20）、`TTKT_SECURITY_IP_WINDOW_SECONDS`（900）。0 で無効。
- LDAP のユーザーと 2 段階認証を設定済みのユーザーは、まだ tamacat-tickets にサインインできない（Redmine を使う）。
- 公開ポートと待ち受けポート（`server.properties` の `Port`）は同じ番号にする（tamacat-httpd 1.7 の制約）。
