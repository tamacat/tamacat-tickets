# 互換性検証用の Redmine 7.0.3 環境

COMPATIBILITY.md の内容を確認した環境の作り方。podman（Windows は podman machine）で動かす。

## ファイル
| ファイル | 内容 |
|---|---|
| `redmine-7.0.3-schema-mysql.sql` | `mysqldump --no-data`（AUTO_INCREMENT 値は除去）。60 テーブル |
| `redmine-7.0.3-schema_migrations.txt` | `schema_migrations.version` の一覧（327 件、数値順） |
| `sample-data.rb` | 確認用のサンプルデータを作る `rails runner` スクリプト（プロジェクト、ユーザー、カスタムフィールド、親子チケット、注記、添付、Wiki 2 版、クエリ、作業時間、バージョン、ウォッチャー） |

## 起動
Git Bash の場合は、コンテナ内のパスが変換されないよう `MSYS_NO_PATHCONV=1` を付ける。パスワードは検証専用の値。

```bash
podman network create redmine70

podman run -d --name redmine70-db --network redmine70 -p 127.0.0.1:13306:3306 \
  -e MYSQL_ROOT_PASSWORD=rootpw -e MYSQL_DATABASE=redmine \
  -e MYSQL_USER=redmine -e MYSQL_PASSWORD=redminepw \
  docker.io/library/mysql:8.4 --character-set-server=utf8mb4 --collation-server=utf8mb4_0900_ai_ci

podman run -d --name redmine70 --network redmine70 -p 127.0.0.1:13000:3000 \
  -e REDMINE_DB_MYSQL=redmine70-db -e REDMINE_DB_DATABASE=redmine \
  -e REDMINE_DB_USERNAME=redmine -e REDMINE_DB_PASSWORD=redminepw \
  -e REDMINE_SECRET_KEY_BASE=devsecretdevsecretdevsecretdevsecret \
  docker.io/library/redmine:7.0.3
```

初回起動でマイグレーションが実行される（1〜2 分）。画面は http://127.0.0.1:13000/ （`admin` / `admin`、初回に変更を求められる）。

## 初期データとサンプルデータ
`rake` / `rails runner` にも `SECRET_KEY_BASE` が必要（コンテナの環境変数 `REDMINE_SECRET_KEY_BASE` は起動スクリプトだけが使う）。

```bash
podman exec -e RAILS_ENV=production -e SECRET_KEY_BASE=devsecretdevsecretdevsecretdevsecret -e REDMINE_LANG=ja \
  redmine70 bundle exec rake redmine:load_default_data

podman cp docs/reference/sample-data.rb redmine70:/tmp/sample-data.rb
MSYS_NO_PATHCONV=1 podman exec -e RAILS_ENV=production -e SECRET_KEY_BASE=devsecretdevsecretdevsecretdevsecret \
  redmine70 bin/rails runner /tmp/sample-data.rb
```

## 確認に使ったコマンド
```bash
# テーブル定義
MSYS_NO_PATHCONV=1 podman exec redmine70-db mysqldump -uroot -prootpw --no-data --skip-comments --skip-add-drop-table redmine \
  | sed 's/ AUTO_INCREMENT=[0-9]*//' > docs/reference/redmine-7.0.3-schema-mysql.sql

# 行の確認
MSYS_NO_PATHCONV=1 podman exec redmine70-db mysql -uroot -prootpw --default-character-set=utf8mb4 redmine -e "select * from journal_details"

# REST API（rest_api_enabled はサンプルデータで有効にしている）
KEY=$(MSYS_NO_PATHCONV=1 podman exec redmine70-db mysql -uroot -prootpw -N redmine -e "select value from tokens where action='api'")
curl -H "X-Redmine-API-Key: $KEY" "http://127.0.0.1:13000/issues/1.json?include=journals,attachments,children,relations,watchers"

# Redmine のソースを読む（仕様確認のみ。コードは複製しない）
podman exec redmine70 sh -c 'cd /usr/src/redmine; grep -n "def salt_password" -A5 app/models/user.rb'
```

## 片付け
```bash
podman rm -f redmine70 redmine70-db
podman network rm redmine70
```
