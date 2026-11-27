# 互換性検証用の Redmine 7.0.3 環境

COMPATIBILITY.md の内容を確認した環境の作り方。podman（Windows は podman machine）で動かす。

## ファイル
| ファイル | 内容 |
|---|---|
| `redmine-7.0.3-schema-mysql.sql` | `mysqldump --no-data`（AUTO_INCREMENT 値は除去）。60 テーブル |
| `redmine-7.0.3-schema_migrations.txt` | `schema_migrations.version` の一覧（327 件、数値順） |
| `yaml-golden.rb` | `RubyYaml` の正解（Psych の出力）を作る `rails runner` スクリプト。出力は `tamacat-tickets-core/src/test/resources/yaml/psych-golden.txt` |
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

## 新規 DB の正解データ（T-004）
初期データの正解は、同じ MySQL に空の DB を作り、**`db/schema.rb` を退避してから**マイグレーションと `load_default_data` を実行して作る（Rails 8.1 は `schema.rb` があると空の DB にスキーマを読み込むだけで、マイグレーションが作る行ができない。COMPATIBILITY.md 3）。

```bash
export MSYS_NO_PATHCONV=1
podman exec redmine70 sh -c 'cp -p db/schema.rb /tmp/schema.rb.bak'
for l in en ja; do
  podman exec redmine70-db mysql -uroot -prootpw -e "create database ref_$l character set utf8mb4 collate utf8mb4_0900_ai_ci"
  podman exec redmine70 sh -c 'mv db/schema.rb db/schema.rb.aside 2>/dev/null; true'
  podman exec -e RAILS_ENV=production -e SECRET_KEY_BASE=devsecretdevsecretdevsecretdevsecret     -e DATABASE_URL="mysql2://root:rootpw@redmine70-db:3306/ref_$l" -e REDMINE_LANG=$l redmine70     sh -c 'bundle exec rake db:migrate && bundle exec rake redmine:load_default_data'
done
podman exec redmine70 sh -c 'cp -p /tmp/schema.rb.bak db/schema.rb; rm -f db/schema.rb.aside'
```

tamacat-tickets で作った DB（`InitDatabaseCommand`、ルートの README.md）と比べる：スキーマは `mysqldump --no-data` が参照 DDL と一致、行は `mysqldump --no-create-info --skip-extended-insert` の日時・admin の salt / hashed_password を正規化して一致（2026-11-28、ja で 512 行）。作った DB は Redmine 7.0.3 で開けて（`needs_migration? = false`）、admin でログインでき、プロジェクトとチケットを作れた。

## YAML の正解データ（T-007）
```bash
podman cp docs/reference/yaml-golden.rb redmine70:/tmp/yaml-golden.rb
MSYS_NO_PATHCONV=1 podman exec -e RAILS_ENV=production -e SECRET_KEY_BASE=devsecretdevsecretdevsecretdevsecret   -e GOLDEN_DB_USER=root -e GOLDEN_DB_PASSWORD=rootpw redmine70   sh -c 'bin/rails runner /tmp/yaml-golden.rb > /tmp/yaml-golden.txt'
podman cp redmine70:/tmp/yaml-golden.txt tamacat-tickets-core/src/test/resources/yaml/psych-golden.txt
```
`GOLDEN_SEED` / `GOLDEN_STRINGS` / `GOLDEN_VALUES` で乱数の種と件数を変えられる。違いは `tamacat-tickets-core/target/psych-golden-failures.txt` に全件出る。

## 正解比較テスト（T-011）
この環境が動いていれば、`TTKT_COMPAT_JDBC_URL=jdbc:mysql://127.0.0.1:13306/ mvn verify` で Redmine との正解比較テストが動く（ルートの README.md）。テストは `compat_*` の DB だけを作り、Redmine には `podman exec -i redmine70 bin/rails runner /dev/stdin`（コードは標準入力で渡す。Windows ではコマンドライン引数の引用符と改行が壊れるため）で操作させる。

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
