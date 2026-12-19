# tamacat-tickets

Redmine 7.0 とデータ互換のある課題管理 Web アプリケーション（Java 25、Spring 不使用、低依存）。

> tamacat-tickets は Redmine プロジェクトとは関係のない非公式のソフトウェアです。
> tamacat-tickets is an independent project and is not affiliated with or endorsed by the Redmine project.

- 設計・互換仕様・計画: [docs/](docs/README.md)
- 現在の段階: P5（要望のあった機能）。[ROADMAP](docs/ROADMAP.md)

## モジュール

| モジュール | 役割 |
|---|---|
| [tamacat-tickets-dao](tamacat-tickets-dao/README.md) | bind 専用 SQL、方言（MySQL / H2 / PostgreSQL）、トランザクション、コネクションプール |
| tamacat-tickets-ui | Svelte の画面バンドル（部品は [tamacat-svelte-ui](https://github.com/tamacat/tamacat-svelte-ui)、esbuild。ビルド時だけ npm を使う） |
| tamacat-tickets-web | Servlet / JSP / Filter / JSON API。`tickets.war` を作る |
| tamacat-tickets-httpd | tamacat-httpd の `TomcatHandler` の拡張。`?f[]=status_id`、`?tracker_id=1\|2` のようにエンコードしていないクエリを Redmine と同じく受け付ける。WAR ではなく tamacat-httpd のクラスパス（`/app/conf`）に置く |
| tamacat-tickets-compat-test | Redmine 7.0.3 との正解比較テスト（同じ操作で同じ行が変わるか）。検証環境があるときだけ動く |
| tamacat-tickets-core | 設定（`AppConfig`）、DB 接続の生成（`DatabaseFactory`）、新規 DB の作成（`DatabaseInitializer`）、スキーマ検査（`SchemaCheck` / `RedmineDatabase`）、拡張テーブルのマイグレーション（`Migrator`）、Redmine の YAML の読み書き（`RubyYaml`） |

## ビルド

Java 25、Maven 3.9、Node.js 24（UI のビルド）。

```
mvn verify                       # tamacat-tickets-web/target/tickets.war
mvn verify -Dskip.ui             # npm を動かさない（既存の dist/ を使う）
```

`package` で SBOM（CycloneDX、JSON）も出力する。

- `target/bom.json`：Java のライブラリ（テスト用は除く）
- `tamacat-tickets-ui/target/bom.json`：画面に同梱する npm パッケージ（開発用は除く）

CI では SBOM を Trivy で調べ（SCA）、CodeQL でコードを解析する（SAST）。手元で調べるときは `trivy sbom target/bom.json`。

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


## 動かす

コンテナ一式（tamacat-tickets・MySQL 8.4・共存確認用の Redmine 7.0.3）は [docker/README.md](docker/README.md)。

```
mvn -B package
docker compose -f docker/compose.yml up -d --build      # http://127.0.0.1:8080/tickets/
```

既存の環境では、`tickets.war` を tamacat-httpd 1.7 の `webapps/` に置く（`/tickets/`。Redmine と同じ URL にするなら `ROOT.war`）。設定例は `docker/tickets/conf/`。

- `GET /tickets/health`：`{"status":"UP","readOnly":false}`
- `TTKT_DB_INIT=ja`（または `en`）：DB が空のときだけ、起動時に Redmine 7.0.3 のテーブルと初期データを作る。
- `TTKT_SESSION_COOKIE_SECURE=false` は HTTP で試すときだけ（既定は Secure）。セッションの Cookie は `TTKTSESSION`（Redmine とは別にサインインする）。
- `TTKT_SESSION_SECRET`（または `TTKT_SESSION_SECRET_FILE`、32 文字以上）：セッションのトークンの署名に使う。設定しないと再起動でサインインし直しになる。複数台で動かすときは全台で同じ値にする（スティッキーセッションは不要。[docs/OPERATIONS.md](docs/OPERATIONS.md) 8 章）。無操作の期限 `TTKT_SESSION_TIMEOUT_MINUTES`（30）、サインインからの上限 `TTKT_SESSION_ABSOLUTE_TIMEOUT_HOURS`（12）。
- ロードバランサー・リバースプロキシの後ろ：そのアドレスを `TTKT_SECURITY_TRUSTED_PROXIES`（カンマ区切り、CIDR 可）に設定すると、監査ログと接続元ごとのサインイン制限が利用者のアドレスを使う。ロードバランサーは `X-Forwarded-For` に接続元を追加すること（[docs/OPERATIONS.md](docs/OPERATIONS.md) 8 章）。
- パスキー（拡張）：`TTKT_WEBAUTHN_RP_ID`（URL のホスト名）を設定すると使える。オリジンが `https://<ホスト名>` でなければ `TTKT_WEBAUTHN_ORIGINS` も（例 `https://tickets.example.com:8443`）。個人設定で登録し、パスキーだけでサインインするか、パスワードの後の 2 段階目に使う。
- サインインは Redmine のユーザーとパスワードで行う。新しく作った DB の `admin` は初回にパスワードの変更を求められる（`/my/password`）。
- ロックアウト（拡張）：`TTKT_SECURITY_MAX_LOGIN_FAILURES`（5）、`TTKT_SECURITY_LOCK_SECONDS`（900）、`TTKT_SECURITY_MAX_LOGIN_FAILURES_PER_IP`（20）、`TTKT_SECURITY_IP_WINDOW_SECONDS`（900）。0 で無効。
- LDAP 認証（Redmine の「LDAP認証」）は**既定で無効**。`TTKT_LDAP_ENABLED=true` で有効になり、管理画面の「LDAP認証」で設定する（その場登録も）。無効のときは LDAP のユーザーはサインインできない（Redmine を使う）。LDAP の認証方式のアカウントのパスワードと 2 段階認証のユーザーには、Redmine の `database_cipher_key` と同じ `TTKT_DATABASE_CIPHER_KEY` が要る。
- Redmine からの切り替えと戻しの手順は [docs/OPERATIONS.md](docs/OPERATIONS.md)。
- 公開ポートと待ち受けポート（`server.properties` の `Port`）は同じ番号にする（tamacat-httpd 1.7 の制約）。

## Redmine との正解比較テスト

同じ DB の複製 2 つに、同じ操作を Redmine 7.0.3 と tamacat-tickets で行い、変わった行が同じかを比べる（`tamacat-tickets-compat-test`、DESIGN.md 8）。検証環境（[docs/reference/README.md](docs/reference/README.md) の `redmine70` / `redmine70-db`）が動いているときに：

```
TTKT_COMPAT_JDBC_URL=jdbc:mysql://127.0.0.1:13306/ mvn verify
```

- 環境変数を設定しなければ、これらのテストは飛ばされる（CI も同じ）。
- 既定値は検証環境のもの：`TTKT_COMPAT_USER=root`、`TTKT_COMPAT_PASSWORD=rootpw`、`TTKT_COMPAT_REDMINE="podman exec redmine70"`、`TTKT_COMPAT_REDMINE_DB=redmine70-db:3306`。
- テスト用の DB は `compat_*` だけを作る・消す。基準の DB `compat_base` は一度作って使い回す（`TTKT_COMPAT_REBUILD=1` で作り直す）。`TTKT_COMPAT_DEBUG=1` で比べた差分を表示する。
