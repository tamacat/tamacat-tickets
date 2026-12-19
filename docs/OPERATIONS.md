# 運用ガイド：Redmine からの切り替えと戻し（tamacat-tickets）

Redmine 7.0.3 を使っている環境で、tamacat-tickets に切り替える手順と、Redmine に戻す手順。
tamacat-tickets は Redmine と同じ DB・同じ添付ファイルのディレクトリをそのまま使い、Redmine のテーブルの形を変えない。そのため、切り替えも戻しも「どちらのアプリを動かすか」を変えるだけで、データの変換はない。

- 設計：[DESIGN.md](DESIGN.md)（4 互換性の方針、7 運用）、互換仕様：[COMPATIBILITY.md](COMPATIBILITY.md)
- 設定の一覧とコンテナでの動かし方：ルートの [README.md](../README.md)、[docker/README.md](../docker/README.md)

---

## 1. 前提と全体の流れ

| 段階 | Redmine | tamacat-tickets | 戻せるか |
|---|---|---|---|
| 0. 準備 | 動作中 | ― | ― |
| 1. 試用（共存） | 動作中 | 同じ DB で並行して動かす | tamacat-tickets を止めるだけ |
| 2. 切り替え | 停止（または管理者だけ） | 利用者の入口にする | Redmine を起動し、入口を戻す |
| 3. 戻し | 再開 | 停止 | ― |

- 対象は **Redmine 7.0.3**（`schema_migrations` が 7.0.3 と一致）の DB。MySQL 8.4 / 8.0 で確認している。古い Redmine の DB は先に Redmine を 7.0.3 に上げる（tamacat-tickets は `UNSUPPORTED` で起動しない）。
- 新しい Redmine やプラグインのマイグレーションがある DB では、tamacat-tickets は参照専用で動く（書き込みはできない）。このときは切り替えられない（試用の閲覧だけ）。
- 共存中・切り替え後のどちらでも、Redmine 7.0.3 で同じ DB を開いて読み書きできる（P1〜P3 の正解比較テストで、同じ操作で同じ行が変わることを確認している）。

## 2. 切り替える前に確かめること

### 2.1 tamacat-tickets にまだないもの

次の機能を日常的に使っている場合は、切り替えずに共存を続けるか、Redmine を「その機能だけの入口」として残す。データは DB に残り、Redmine に戻せばそのまま使える。

| 機能 | 状態 | 代わり |
|---|---|---|
| LDAP 認証（`auth_sources` のユーザー） | 既定で無効のためサインインできない（`TTKT_LDAP_ENABLED=true` で有効、T-404） | 有効にするか Redmine に残す |
| Atom フィード | なし（T-405 は見送り） | フィードの利用者がいれば Redmine を残す |
| リポジトリのファイル・差分・取り込み・設定 | なし（リビジョンの一覧と表示、チケットに関係するリビジョン、活動・検索は T-607 で対応） | Redmine で閲覧・設定する。新しいコミットは Redmine が取り込んだあとに表示される。Redmine の「コミットを自動取得する」は Redmine のリポジトリの画面を開いたときだけ動くため、Redmine のコンテナから cron で `bin/rails redmine:fetch_changesets` を実行するか、SCM のフックから `sys/fetch_changesets` を呼ぶ |
| メールの受信（`redmine:email:receive_*`） | なし（T-609 は保留） | Redmine の rake タスクを残す |
| Webhook | なし（T-608 は保留） | Redmine の個人設定で登録する。Redmine の Webhook は Redmine で行った変更でしか送られず、tamacat-tickets で行った変更では送られない |
| OAuth2（アプリケーションと API のトークン） | なし（T-610 は保留） | OAuth のクライアントは Redmine の REST API を使う（同じ DB なのでデータは共有される） |
| 期日のリマインダー（`redmine:send_reminders`） | なし | Redmine のコンテナから cron で実行する（4.3） |
| プラグイン | 動かない。プラグインのマイグレーションがあると参照専用 | `TTKT_SCHEMA_IGNORED_PLUGINS` で無視する（そのプラグインのデータは扱わない） |

画面の見た目と本文の書式（Textile・CommonMark）、マクロ、テーマ、メールの本文の文言は Redmine と同じではない（DESIGN.md 5.5、5.21）。

### 2.2 スキーマを検査する

本番の DB に対して読み取りだけの検査をする。結果が `NORMAL` なら切り替えられる。

```
TTKT_DB_URL=jdbc:mysql://db:3306/redmine TTKT_DB_USER=redmine TTKT_DB_PASSWORD_FILE=/run/secrets/db \
  mvn -pl tamacat-tickets-core exec:java -Dexec.mainClass=org.tamacat.tickets.store.schema.SchemaCheckCommand
```

`READ_ONLY` ならプラグインのマイグレーションの一覧が出る。そのプラグインを使っていなければ Redmine でアンインストール（`rake redmine:plugins:migrate NAME=… VERSION=0`）するか、`TTKT_SCHEMA_IGNORED_PLUGINS` に書く。

### 2.3 Redmine から引き継ぐ値

| Redmine | tamacat-tickets | 注意 |
|---|---|---|
| `config/database.yml` | `TTKT_DB_URL` / `TTKT_DB_USER` / `TTKT_DB_PASSWORD(_FILE)` | 同じ DB・同じユーザー。tamacat-tickets は `ttkt_*` テーブルを作るため、そのユーザーに `CREATE` の権限が要る（なければ `TTKT_EXTENSIONS_ENABLED=false`） |
| `files/`（`attachments_storage_path`） | `TTKT_ATTACHMENT_LOCAL_PATH` | **同じディレクトリ**を指す（コンテナなら同じボリューム）。両方のプロセスのユーザーが読み書きできるようにする（DESIGN.md 7）。月ごとのフォルダー（`2026/12`）は最初に保存した側が作るので、実行ユーザーをそろえるか（コンテナの tamacat-tickets は UID 65532）、共有のグループで書けるようにする。そうしないと、月の初めに片方の保存が失敗する（Redmine は 500） |
| `configuration.yml` の `database_cipher_key` | `TTKT_DATABASE_CIPHER_KEY(_FILE)` | Redmine で設定しているなら**必ず同じ値**。違うと 2 段階認証のユーザーと LDAP 認証のユーザーがサインインできず、tamacat-tickets で設定した鍵を Redmine が読めない |
| `configuration.yml` の `email_delivery` | `TTKT_MAIL_DELIVERY` / `TTKT_MAIL_SMTP_*` | README.md「設定」、DESIGN.md 5.21 |
| 管理画面の設定（`settings` テーブル） | そのまま使う | ホスト名・プロトコル（メールのリンク）、`mail_from`、通知の対象など |
| `tmp/thumbnails` | `TTKT_THUMBNAIL_PATH` | 作り直せるキャッシュ。共有しなくてよい |

秘密情報は環境変数より `*_FILE`（コンテナのシークレット）で渡す。

### 2.4 バックアップ

切り替えの前に、DB と添付ファイルのディレクトリの両方を同じ時点で取る（Redmine の通常のバックアップと同じ）。

```
mysqldump --single-transaction --routines --default-character-set=utf8mb4 redmine > redmine-YYYYMMDD.sql
tar czf files-YYYYMMDD.tar.gz -C /path/to/redmine files
```

## 3. 試用（Redmine と共存させる）

Redmine を止めずに、tamacat-tickets を同じ DB で並べて動かす。利用者は両方を使える。

1. tamacat-tickets を起動する（`TTKT_DB_INIT` は**設定しない**。テーブルのある DB には何もしないが、念のため）。
   ```
   docker run -d --name tickets -p 8080:8080 \
     -e TTKT_DB_URL=jdbc:mysql://db:3306/redmine -e TTKT_DB_USER=redmine -e TTKT_DB_PASSWORD_FILE=/run/secrets/db_password \
     -e TTKT_ATTACHMENT_LOCAL_PATH=/app/files -v redmine-files:/app/files \
     -e TTKT_DATABASE_CIPHER_KEY_FILE=/run/secrets/cipher_key \
     tamacat-tickets
   ```
   Windows の Git Bash から `podman` / `docker` を動かすときは `MSYS_NO_PATHCONV=1` を付ける。付けないと `/app/files` のような値が `C:/Program Files/Git/app/files` に書き換えられる。
2. 起動ログに `tamacat-tickets started (context path '/tickets', NORMAL, extensions READY)` が出ることを確かめる。`GET /tickets/health` が `{"status":"UP","readOnly":false}`。
3. 管理者でサインインし、「管理 → 情報」で次を確かめる（T-307）。
   - チェックがすべて「はい」（デフォルトの管理者アカウントの変更、添付ファイルのディレクトリへの書き込み、スキーマ、拡張テーブル、メール送信）。
   - 添付ファイルの保存先の場所が Redmine と同じディレクトリで、件数が `attachments` の行数と合っていること。
   - メール送信が `smtp`（共存中にテストメールを送る：管理 → 設定 → メール通知）。
4. 利用者に試してもらう。共存中の注意：
   - **サインインは別々**（Cookie が `TTKTSESSION` と `_redmine_session`）。パスワードは同じ。
   - 通知メールは、操作した側のアプリが送る。同じ変更で 2 通届くことはない。
   - 同じチケットを両方で同時に編集すると、後から保存したほうが `lock_version` の衝突になる（Redmine 同士と同じ）。
   - 設定の変更は両方に効く。Redmine は設定をキャッシュするため、tamacat-tickets で変えた設定が Redmine に反映されるまで少しかかることがある。
   - tamacat-tickets の拡張テーブル（`ttkt_*`）は Redmine から見えない。Redmine の `rake db:migrate` は何もしない（確認済み）。

## 4. 切り替える

### 4.1 手順

1. 利用者に切り替えの日時を知らせる（Redmine で作業中の編集は保存してもらう）。
2. Redmine を止める（停止の直前にバックアップを取る。2.4）。メールの受信やリマインダーなど Redmine にしかない仕事を残す場合は、Redmine のコンテナは止めずに、入口（リバースプロキシ）から外すだけにする。
3. 入口を tamacat-tickets に向ける。
   - 同じ URL にする場合は、`tickets.war` を `ROOT.war` として置く（`/issues/123`・`/projects/foo/wiki/Bar` など Redmine の主な画面の URL は同じ形で開ける。古いメールやブックマークのリンクが生きる）。
   - パスを分ける場合は、Redmine の URL を tamacat-tickets にリダイレクトする（`/issues/123` → `/tickets/issues/123`）。
   - 管理画面の設定「ホスト名とパス」を新しい URL にする（通知メールのリンクに使われる）。
   - リバースプロキシの公開ポートと tamacat-httpd の待ち受けポートは同じ番号にする（README.md「動かす」）。
   - tamacat-httpd を自分で構成する場合は、`tamacat-tickets-httpd` のクラスをクラスパス（`conf/`）に置き、`components.xml` の `TomcatHandler` のクラスを `org.tamacat.tickets.httpd.QueryEncodingTomcatHandler` にする（`docker/tickets/` の例を参照）。しないと、Redmine で使えた `?f[]=status_id` や `?tracker_id=1|2` のような URL が 400 / 404 になる。
4. HTTPS で公開する。`TTKT_SESSION_COOKIE_SECURE` は既定（`true`）のままにする。
5. 管理画面の「情報」と「監査ログ」で、サインインとメール送信が動いていることを確かめる。

### 4.2 切り替えた後に見るもの

- 「管理 → 情報」のメールキュー：失敗したメールがあれば SMTP の設定を直し、「再送信」する。
- 「管理 → 監査ログ」：サインインの失敗や管理操作の記録（保存期間 `TTKT_AUDIT_RETENTION_DAYS`、既定 365 日）。
- ログ：`tamacat-logging.properties`（`Audit` ロガーに監査ログ、遅いクエリは `db.slow-query` 秒以上）。

### 4.3 Redmine の定期タスクを残す場合

期日のリマインダーやメールの受信は Redmine の rake タスクで動く。Redmine の Web は止めても、同じ DB を指す Redmine のコンテナ（またはインストール）から cron で実行できる。

```
docker exec redmine sh -c 'SECRET_KEY_BASE=$(cat /run/secrets/redmine_secret_key_base) bin/rake redmine:send_reminders days=7'
```

このメールのリンクは設定の「ホスト名とパス」を使うため、tamacat-tickets の URL を指す（同じ URL の形で開けるのはチケットの画面）。

## 5. Redmine に戻す

tamacat-tickets で行った変更は Redmine 7.0.3 と同じ形で DB と添付ファイルのディレクトリに書かれている。そのため、戻すときにデータを変換する作業はない。

### 5.1 手順

1. tamacat-tickets の「管理 → 情報」で、メールキューの送信待ちが 0 になるのを待つ（送信待ちのメールは Redmine では送られない。急ぐときは失敗・送信待ちの件名を控えておく）。
2. tamacat-tickets を止める（直前にプロジェクトを削除した場合は、一覧から消えたことを確かめてから。削除はバックグラウンドで行う）。
3. 戻す直前のバックアップを取る（2.4）。
4. Redmine 7.0.3 を起動する（または入口を Redmine に戻す）。`rake db:migrate` は未実行のマイグレーションなしで終わる（`ttkt_*` テーブルは Redmine から無視される）。
5. 設定の「ホスト名とパス」を Redmine の URL に戻す（同じ URL にしていたなら不要）。
6. 利用者は Redmine にサインインし直す（tamacat-tickets のセッションは引き継がれない）。

### 5.2 戻した後に残るもの

| もの | 扱い |
|---|---|
| `ttkt_*` テーブル（スキーマの版・ロックアウト・メールキュー・監査ログ） | 残しておいてよい（Redmine は使わない）。もう一度 tamacat-tickets に切り替えるときにそのまま使う。消すなら下の SQL |
| tamacat-tickets で設定した 2 段階認証・バックアップコード | Redmine と同じ列・同じ形式。`database_cipher_key` が同じなら Redmine でそのまま使える |
| tamacat-tickets で作った API キー・パスワード再設定のトークン | Redmine の `tokens` と同じ形式で、そのまま使える |
| 添付ファイル・サムネイル | 添付は同じディレクトリ。サムネイルは Redmine が作り直す |
| Textile で書いた本文 | 変換していない（表示だけ tamacat-tickets が HTML にする）。Redmine でも同じ本文として表示される |

拡張テーブルを消すとき（tamacat-tickets を使わなくなったとき）：

```sql
drop table if exists ttkt_audit_log, ttkt_mail_queue, ttkt_login_attempts, ttkt_login_failures, ttkt_schema_version;
```

もう一度 tamacat-tickets を起動すると作り直される（監査ログ・キューの中身は戻らない）。

### 5.3 バックアップから戻す場合

DB や添付ファイルが壊れた場合だけ、2.4 のバックアップから DB と `files/` を**同じ時点のもの**に戻す。バックアップの後に行った変更（どちらのアプリで行ったものも）は失われる。

## 6. 確かめたこと（2026-12-10）

開発環境（MySQL 8.4、Redmine 7.0.3 の `redmine70-demo` と tamacat-tickets の `ttkt-dev` が同じ DB `compat_demo` と添付のボリュームを共有）で：

- 拡張テーブル V001〜V003 が適用された DB で、Redmine 7.0.3 のマイグレーションは未実行なし（`needs_migration? = false`）。
- 既存の添付 4 件を、Redmine の `files/` と同じボリュームから tamacat-tickets で取り出せる。
- 互換テスト（`tamacat-tickets-compat-test`）で、チケット・注記・添付・Wiki・作業時間・クエリ・一括操作・プロジェクト・管理・メール・アカウント・2 段階認証の操作が Redmine 7.0.3 と同じ行を変えること。

## 7. 添付を S3 互換ストレージに移す（T-402）

S3 に移すと Redmine からは添付が見えなくなる（DESIGN.md 2.4）。Redmine と共存させている間は移さない。

### 7.1 移す

1. バケットを用意する（既存のものか、`S3Copy create-bucket`）。権限は対象のプレフィックスへの `GetObject` / `PutObject` / `DeleteObject` と、バケットの `ListBucket`。
2. 設定（`TTKT_ATTACHMENT_S3_*`、DESIGN.md 5.6）を環境変数に入れ、アプリを止めずに一度コピーする：

   ```sh
   mvn -o -q exec:java -pl tamacat-tickets-storage-s3 -Dexec.args="to-s3 /path/to/files --dry-run"
   mvn -o -q exec:java -pl tamacat-tickets-storage-s3 -Dexec.args="to-s3 /path/to/files"
   ```

   JAR から動かす場合は `java -cp tamacat-tickets-storage-s3.jar:tamacat-tickets-core.jar:<core の依存> org.tamacat.tickets.storage.s3.S3Copy to-s3 /path/to/files`。
3. アプリを止め、もう一度 `to-s3` を流す（増えた分だけコピーされる。最後の行が `0 failed` であること）。
4. `TTKT_ATTACHMENT_STORAGE=s3` にして起動する。管理画面の情報で保存先が `s3://…` で書き込み可になっていること、既存の添付を開けることを確かめる。

ローカルの `files/` は戻すときのために残しておく。

### 7.2 戻す

アプリを止め、`to-local /path/to/files` で S3 にしかないもの（移した後に追加された添付）をローカルに戻してから、`TTKT_ATTACHMENT_STORAGE=local` で起動する。コンテナの UID（65532）で書けるよう、戻したファイルの所有者をそろえる（3 章）。S3 で削除した添付はローカルに残るが、DB に行がないので表示されない。

### 7.3 確かめたこと（2026-12-10）

RustFS で：開発環境の添付 4 件を `to-s3` でコピー（2 回目は 4 件とも飛ばす）、`TTKT_ATTACHMENT_STORAGE=s3` の 2 台目から既存の添付のダウンロード、REST API での画像のアップロード・添付・ダウンロード（同じ内容）・サムネイル・削除（オブジェクトも消える）、署名付き URL へのリダイレクト（日本語名の Content-Disposition を含む）と未ログインのときのログイン画面へのリダイレクト、`to-local --dry-run`。

## 8. 複数台で動かす（T-407）

セッションはサーバーに状態を持たない署名付きトークンなので、ロードバランサーは単純な振り分け（スティッキーセッションなし）でよい。

- 全台で同じ `TTKT_SESSION_SECRET`（または `_FILE`、32 文字以上の乱数。例：`openssl rand -base64 48`）と同じ DB を使う。拡張テーブル（`ttkt_session_keys` など）が要る。純互換モード・読み取り専用モードでもセッションは共有できるが、サインアウトでほかの端末のセッションは終わらない。
- 秘密鍵を変えると全員のサインインが切れる。漏れたときはすぐ変える。
- 添付は共有のディレクトリ（同じボリューム）か S3 互換ストレージ（7 章）に置く。サムネイルのキャッシュ（`TTKT_THUMBNAIL_PATH`）は台ごとでよい。
- チケットのインポート（T-502）はファイルをサーバーに置かない（ブラウザーがリクエストごとに送る）ので、共有の置き場所は要らない。ファイルは 5 MiB まで。前段のプロキシで本文の大きさを制限している場合は、7 MiB 程度まで通す（Base64 で約 4/3 倍になる）。
- ノードの時計を NTP で合わせる（ずれは 60 秒まで）。
- 通知メールは全台で送ってよい：送信待ち（`ttkt_mail_queue`）から取り出すときに 10 分間確保するので、同じメールを 2 台が送ることはない。送信中に台が止まったときは、10 分後にほかの台が送る（その場合だけ二重に届くことがある）。`TTKT_MAIL_DELIVERY=none` の台は通知を作らない（送信待ちにも入らない）ので、全台で同じ設定にする。
- **接続元の IP アドレス**：ロードバランサー（またはリバースプロキシ）のアドレスを `TTKT_SECURITY_TRUSTED_PROXIES`（カンマ区切り、CIDR 可。例 `10.0.0.0/8`。同じホストのプロキシなら `127.0.0.1`）に設定する。設定しないと全員がロードバランサーのアドレスに見え、接続元ごとのサインイン制限が全員をまとめて数え、監査ログもロードバランサーのアドレスになる。
  - ロードバランサーは**必ず `X-Forwarded-For` に接続元を追加する**こと（nginx の `proxy_add_x_forwarded_for`、HAProxy の `option forwardfor`、AWS ALB の既定）。追加しない構成では、利用者が `X-Reverse-Forwarded-For` を送って接続元を偽れる（tamacat-httpd の `RewriteXFFHeaderFilter` は `X-Forwarded-For` がないとこのヘッダーを消さない）。できればロードバランサーで `X-Reverse-Forwarded-For` を消す。
  - tamacat-httpd の設定（`conf/tomcat/components.xml`）に `RewriteXFFHeaderFilter`（`append`）が要る（`docker/tickets/conf/` の例を参照）。

確かめたこと（2026-12-10）：同じ秘密鍵の 2 台（8091・8092）に要求を交互に送り、サインイン・CSRF・言語・2 段階認証（パスワードとコードを別の台で）・改ざんの拒否・サインアウトによる別のブラウザーの切断、2 台を再起動した後もサインインが続くこと、画面で 8091 でサインインして 8092 で個人設定を開けること。
