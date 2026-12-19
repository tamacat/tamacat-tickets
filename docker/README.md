# コンテナ開発環境

## 構成

| サービス | 内容 |
|---|---|
| `tickets-db` | Redmine 7.0.3 互換の DB（MySQL 8.4、`utf8mb4` / `utf8mb4_0900_ai_ci`） |
| `tickets` | tamacat-httpd 1.7 + `tickets.war`。http://127.0.0.1:8080/tickets/ |
| `redmine` | 同じ DB を使う Redmine 7.0.3（共存の確認用）。http://127.0.0.1:3000/ 。`--profile redmine` のときだけ起動 |

`tamacat-tickets` イメージは、tamacat-httpd 1.7 のイメージに WAR と設定（`docker/tickets/conf`）を足したもの（`docker/tickets/Dockerfile`）。

- httpd はコンテナ内で **8080** を待ち受け、内部の Tomcat は 127.0.0.1:8081。
- JSON API が PUT / DELETE を使うため、`conf/tomcat/components.xml` で TomcatHandler の `allowMethods` を広げている。
- `TomcatHandler` は `tamacat-tickets-httpd` のクラス（`?f[]=status_id` のようなエンコードしていないクエリも受け付ける）。イメージでは `/app/conf` に入る。リポジトリの `components.xml` を素の tamacat-httpd のイメージにマウントするときは、`tamacat-tickets-httpd/target/classes/org` も `/app/conf/org` にマウントする（ないと `/tickets/` が動かない）。
- **公開ポートも 8080 にそろえる**（`-p 8080:8080`）。tamacat-httpd 1.7 は、外から見たポートと待ち受けポートが違うと Host ヘッダを壊し、Tomcat が 400 を返す。別の番号で公開するときは `server.properties` の `Port` も同じ番号にしたファイルを `/app/conf/server.properties` にマウントする。
- ビルドの文脈はリポジトリのルート。`.dockerignore` で設定と WAR 以外を除いている（`node_modules` を送らない）。

## 1. シークレット

`docker/secrets/` に次のファイルを作る（Git 管理外）。

```bash
openssl rand -base64 24 | tr -d '\r\n' > docker/secrets/db_password.txt
openssl rand -base64 24 | tr -d '\r\n' > docker/secrets/mysql_root_password.txt
# 新しい DB の admin のパスワード（初回サインインで変更を求められる）
openssl rand -base64 18 | tr -d '\r\n' > docker/secrets/admin_password.txt
# Redmine を起動するときだけ使う
openssl rand -hex 64 | tr -d '\r\n' > docker/secrets/redmine_secret_key_base.txt
```

`tr -d '\r\n'` で改行を除く。Windows の openssl は Git Bash からでも行末に CRLF を書き、MySQL イメージは CR を残してパスワードの一部として登録するため、接続できなくなる。

## 2. Docker Compose で起動

```bash
mvn -B package
docker compose -f docker/compose.yml up -d --build
```

- DB が空なら、起動時に Redmine 7.0.3 のテーブル・`schema_migrations`・初期データ（`TTKT_DB_INIT`、既定 `ja`）を作る。テーブルがある DB には何もしない。
- 確認：http://127.0.0.1:8080/tickets/health → `{"status":"UP","readOnly":false}`
- 画面：http://127.0.0.1:8080/tickets/ に `admin` と `admin_password.txt` のパスワードでサインインし、パスワードを変更する。

Redmine 7.0.3 を同じ DB で動かす（tamacat-tickets が DB を作った**後で**起動する）：

```bash
docker compose -f docker/compose.yml --profile redmine up -d
```

Redmine の起動時の `rake db:migrate` は、マイグレーションがそろっているので何もしない。Redmine の画面（http://127.0.0.1:3000/ ）にも同じ `admin` でサインインできる。2 つのアプリが同時に空の DB へテーブルを作ると衝突するので、どちらか一方に作らせる（Redmine に作らせる場合は `TTKT_DB_INIT=` を空にする）。

## 2'. Podman で起動（Windows の podman machine）

`podman compose` が外部プロバイダ（docker-compose.exe）を呼んでも podman に接続できない環境では、同じ構成を個別に起動する。Git Bash では `/run/secrets/...` が Windows のパスに変換されるため、`MSYS_NO_PATHCONV=1` を付ける（`curl` など Windows のコマンドを使うときは外す）。

```bash
export MSYS_NO_PATHCONV=1
podman network create tickets-net
for s in db_password mysql_root_password admin_password redmine_secret_key_base; do
  podman secret create $s docker/secrets/$s.txt
done

podman run -d --name tickets-db --network tickets-net -v tickets-db:/var/lib/mysql \
  --secret db_password --secret mysql_root_password \
  -e MYSQL_DATABASE=redmine -e MYSQL_USER=redmine \
  -e MYSQL_PASSWORD_FILE=/run/secrets/db_password -e MYSQL_ROOT_PASSWORD_FILE=/run/secrets/mysql_root_password \
  docker.io/library/mysql:8.4 --character-set-server=utf8mb4 --collation-server=utf8mb4_0900_ai_ci

podman build -f docker/tickets/Dockerfile -t localhost/tamacat-tickets:dev .
podman run -d --name tickets --network tickets-net -p 127.0.0.1:8080:8080 \
  --secret db_password --secret admin_password \
  -e TTKT_DB_URL=jdbc:mysql://tickets-db:3306/redmine -e TTKT_DB_USER=redmine \
  -e TTKT_DB_PASSWORD_FILE=/run/secrets/db_password -e TTKT_DB_INIT=ja \
  -e TTKT_ADMIN_PASSWORD_FILE=/run/secrets/admin_password -e TTKT_SESSION_COOKIE_SECURE=false \
  localhost/tamacat-tickets:dev

# 共存の確認（tickets が DB を作った後で）
podman run -d --name redmine --network tickets-net -p 127.0.0.1:3000:3000 -v redmine-files:/usr/src/redmine/files \
  --secret db_password --secret redmine_secret_key_base \
  -e REDMINE_DB_MYSQL=tickets-db -e REDMINE_DB_DATABASE=redmine -e REDMINE_DB_USERNAME=redmine \
  -e REDMINE_DB_PASSWORD_FILE=/run/secrets/db_password \
  -e REDMINE_SECRET_KEY_BASE_FILE=/run/secrets/redmine_secret_key_base \
  docker.io/library/redmine:7.0.3
```

`rails runner` を `podman exec` で動かすときは `SECRET_KEY_BASE` が必要（起動スクリプトはサーバーのプロセスにしか渡さない）：

```bash
podman exec redmine sh -c 'SECRET_KEY_BASE=$(cat /run/secrets/redmine_secret_key_base) bin/rails runner "puts User.count"'
```

## 3. 既存の Redmine の DB を使う

`TTKT_DB_INIT` を設定せず、`TTKT_DB_URL` / `TTKT_DB_USER` / `TTKT_DB_PASSWORD_FILE` で Redmine の DB を指す。起動時にスキーマを検査し、Redmine 7.0.3 と一致すれば読み書き、新しい Redmine やプラグインのマイグレーションがあれば参照専用で動く（ルートの README.md「既存の DB を検査する」）。

## 確認した内容（2026-11-28）

空の MySQL 8.4 から起動し、`TTKT_DB_INIT=ja` で DB が作られ、拡張テーブルのマイグレーションが適用され、`/health` が UP。その後に起動した Redmine 7.0.3 は未実行のマイグレーションなしと判断し、`admin_password.txt` の `admin` のパスワードを Redmine と tamacat-tickets の両方が受け付けた。

## REST API の比較（T-401）

同じ DB を使う tamacat-tickets と Redmine 7.0.3 に同じ要求を送り、REST API の応答（ステータスと、キーの順序まで含めた JSON）を比べる。`content_url` などのホスト部分だけは置き換えて比べる。

```bash
python3 docker/restcompat/compare.py --tickets http://127.0.0.1:8080/tickets --redmine http://127.0.0.1:3000 \
  --key admin=<管理者の API キー> --key carol=<一般利用者の API キー> --carol-password '<carol のパスワード>'
```

- `--key` は何人でも指定できる。利用者ごとに、組み込みの約 90 の URL を比べる。
- `--carol-password` を渡すと、HTTP Basic の確認も行う。
- `--url` で URL を絞り、`--show` で違った応答の両方を表示する。違いがあれば終了コード 1。

書き込み（作成・更新・削除）は `compare_writes.py` で比べる。両方の側で同じ手順（作成 → 変更 → 読み直し → 削除）を実行し、各側が作った id・日時・ページ名の印を置き換えてから比べる。422 はメッセージの件数だけを比べる（文言は tamacat-tickets のもの）。**DB に書き込むので、試験用の DB で実行する。**

```bash
python3 docker/restcompat/compare_writes.py --tickets http://127.0.0.1:8080/tickets --redmine http://127.0.0.1:3000 \
  --key admin=<管理者の API キー> --key carol=<メンバーの API キー> --key dave=<権限の少ないメンバーの API キー>
```

- シナリオは検証用のデータ（`pub` プロジェクトに carol と dave がメンバー、作業分類 8・9、カスタムフィールド 1）を前提にしている。
- `PATCH` は比べない（tamacat-httpd 1.7 が 501 を返す。DESIGN.md 5.9）。

## サンプルデータ（画面の確認用）

`docker/sample/sample-data.py` は、画面を確かめるための現実的な日本語データを SQL で出力する（架空の会社の EC サイト刷新、アプリ、社内ポータル、インフラ保守。4 プロジェクト、チケット 36 件、履歴、作業時間、ニュース、Wiki、カスタムクエリ）。日付は投入した日が基準なので、期日超過や今後の予定がいつでも自然に見える。

**新しく作った DB 専用。** `TTKT_DB_INIT=ja` で初期データができた後、プロジェクトを作る前に 1 回だけ投入する。プロジェクトがある DB では最初のチェックで止まり、何も変更しない。

```bash
# tickets-db は DB のコンテナ、redmine は DB 名
python -I docker/sample/sample-data.py | podman exec -i tickets-db \
  sh -c 'MYSQL_PWD="$(cat /run/secrets/mysql_root_password)" mysql -uroot redmine'
```

利用者は `taro`（全プロジェクトの管理者）、`misaki`、`kenta`、`daisuke`、`aya`（開発者）、`yumi`（報告者）。パスワードは全員共通で、スクリプトの `PASSWORD`。**公開する環境では使わないこと。**
