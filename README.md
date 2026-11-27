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
| tamacat-tickets-core | 設定（`AppConfig`）、DB 接続の生成（`DatabaseFactory`） |

## ビルド

```
mvn verify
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
