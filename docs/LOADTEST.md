# 負荷試験（T-309）

2026-12-10 実施。手順とツールは `docker/loadtest/`（tamacat-monitor docs/LOADTEST.md と同じ方法）。同じデータで Redmine 7.0.3 も計測し、比べた。

## 条件

- 環境：Windows 11 の podman machine 上の検証用コンテナ。tamacat-tickets（tamacat-httpd 1.7 + Tomcat、Java 25、コネクションプール既定の 10）、Redmine 7.0.3（公式イメージ、Puma 既定）、MySQL 8.4（`innodb_buffer_pool_size` は既定の 128 MB）。すべて同じ PC 上で計測するため、絶対値より傾向と Redmine との比を見る。
- データ（`load-data.sql`、検証用 DB の複製に投入）：

| 対象 | 件数 |
|---|---|
| プロジェクト | 20（`load01`〜`load20`、公開。利用者は全員メンバー） |
| チケット | 100,000（各 5,000。3 分の 1 が終了） |
| 注記（`journals`）と変更（`journal_details`） | 300,000 ずつ |
| 作業時間 | 50,000 |
| Wiki ページ | 2,000（`load01`。開始ページに `{{child_pages}}`） |

- 負荷：`loadtest.py`、同時 10 セッション、各 API 100 リクエスト（`--write` / `--write-only` で注記の追加も）。一般利用者（`carol`）と管理者（`dave`）。
- Redmine との比較：同じ画面を 1 セッションで 5 回ずつ（`--redmine`。Redmine は HTML を、tamacat-tickets は画面が使う JSON API を計測）。

## 結果

### 1 リクエストずつ（Redmine との比較、p50、単位 ms）

| 画面 | tamacat-tickets | Redmine 7.0.3 |
|---|---|---|
| プロジェクト一覧 | 7 | 55 |
| プロジェクトの概要 | 26 | 71 |
| チケット一覧（未完了、全プロジェクト） | 779 | 624 |
| チケット一覧（未完了、1 プロジェクト 5,000 件） | 55 | 80 |
| チケット一覧（すべて、更新日の降順、50 ページ目） | 1,207 | 1,393 |
| チケット一覧（題名を含む、すべて） | 1,110 | 1,240 |
| チケット一覧（ステータスでグループ化、作業時間の合計） | 2,962 | 2,372 |
| CSV（1 プロジェクト、`issues_export_limit` 500 件） | 281 | 98 |
| チケット（注記 3 件） | 19 | 87 |
| 検索（チケット） | 865 | 958 |
| 活動（全プロジェクト、30 日） | 1,050 | 11,136 |
| 作業時間の集計 | 30 | 68 |
| Wiki ページ（子ページ 2,000 の一覧つき） | 1,998 | 1,685 |
| Wiki の索引（2,000 ページ） | 50 | 328 |

### 同時 10 セッション（一般利用者、単位 ms）

| API | p50 | p95 | req/s |
|---|---|---|---|
| プロジェクト一覧 | 19 | 34 | 255 |
| プロジェクトの概要 | 59 | 66 | 127 |
| チケット一覧（未完了、全プロジェクト） | 2,477 | 2,551 | 4.0 |
| チケット一覧（未完了、1 プロジェクト） | 141 | 152 | 62 |
| チケット一覧（すべて、更新日の降順、50 ページ目） | 4,454 | 4,764 | 2.2 |
| チケット一覧（題名を含む、すべて） | 4,252 | 4,372 | 2.3 |
| チケット一覧（グループ化、合計） | 10,490 | 10,981 | 0.9 |
| CSV | 522 | 536 | 18.5 |
| チケット | 38 | 43 | 172 |
| 検索 | 2,089 | 2,148 | 4.7 |
| 活動 | 10,613 | 11,165 | 0.9 |
| 作業時間の集計 | 69 | 140 | 102 |
| Wiki ページ（子ページ 2,000） | 3,736 | 3,814 | 2.7 |
| Wiki の索引 | 515 | 571 | 18.9 |

### 管理者・書き込み（同時 10 セッション、単位 ms）

管理者（可視性の条件なし）の一覧・検索・活動は、一般利用者とほぼ同じ（全プロジェクトの未完了 p50 2,635、更新日の降順 3,995、グループ化 10,414、活動 10,825）。エラーは 0 件。

| 操作 | p50 | p95 | 最大 | req/s | エラー |
|---|---|---|---|---|---|
| 注記の追加（`PUT /api/issues/{id}`、管理者、200 件） | 76 | 219 | 252 | 46.8 | 0 |
| 注記の追加（一般利用者、200 件） | 56 | 78 | 155 | 83.2 | 0 |

書き込みは、個人設定の行がない利用者から始めた（下の不具合の確認のため）。

## 所見

- **Redmine とほぼ同じ速さ**：同じ DB に同じ形の SQL（可視性の条件・件数・ページ）を出すため、全件にかかる一覧は Redmine と同程度。1 件の表示・プロジェクト・作業時間・Wiki の索引は数倍速い（画面は JSON で、HTML を組み立てない）。活動は Redmine の約 10 分の 1（Redmine は 30 日分のイベントごとにオブジェクトを作る）。
- **時間がかかるのは全プロジェクトを横断する一覧**：未完了 66,000 件を数えて並べるため、1 リクエストで約 0.8 秒、すべての状態の 10 万件では約 1.2 秒。同時 10 では DB の CPU を分け合うため、ほぼ 10 倍になる。1 プロジェクトに絞れば 0.06 秒。グループ化と合計は件数・合計の集計を別に行うため最も重い（Redmine も同じ）。日常の入口は「プロジェクトのチケット」か保存済みクエリにし、全体の一覧では状態や担当者で絞ることを推奨する。
- **活動**：Redmine と同じく期間（`activity_days_default`、既定 30 日）の全件を返す。このデータでは 30 日に数万件のイベント（チケット・注記・作業時間）があり、応答は 4.5 MB。とても多く更新されるサイトでは、設定で日数を短くする。
- **Wiki の `{{child_pages}}`**：2,000 ページの木を組み立てるため約 2 秒（Redmine も 1.7 秒）。大きな Wiki の開始ページでは避ける。
- **同時実行**：コネクションプールは既定 10（`TTKT_DB_POOL_MAX_SIZE`）。同時に重い一覧を多く受ける場合は、MySQL の CPU と合わせて増やす。

## 見つけて直した不具合

- **個人設定の行の重複で 500**：`user_preferences` の行がない利用者で同時に要求が来ると、各要求が行を作り、`user_id` が重複した（Redmine のスキーマは一意でない）。その後、その利用者のチケット一覧などが「2 行以上」で 500 になった。
  - 読むときは重複があっても最初の行を使う（Redmine の `has_one` と同じ。Redmine で重複した DB でも動く）。
  - 作るときは、トランザクションの最初に利用者の行をロックしてから読み、1 行だけ作る（`AccountService.ensurePreferences`、`AccountServiceTest.concurrentRequestsCreateOnePreferencesRow`）。行のない個人設定をロック付きで読むと MySQL の隙間ロックで別の利用者の作成とデッドロックするため、ロックは利用者の行にだけかける。チケットの保存では、操作した本人の行を保存のトランザクションの前に作る。担当者の行は Redmine と同じく注記を保存するときに作るので、同時に来るとまれに重複する（読み方は上のとおりで動作に影響しない）。
- **接続の待ち合わせで 30 秒の失敗**：チケットの保存のトランザクションの中で、利用者・マスタ・設定などを別の接続で読んでいた。注記の追加が同時に 10 件来ると、プールの 10 本をトランザクションが持ったまま 2 本目を待ち、30 秒で失敗した（T-106 からある構造）。`Database` を、トランザクションの間は同じスレッドの呼び出しにその接続を使うようにした（Rails と同じくスレッドごとに 1 本。入れ子の `inTransaction` は外側に合流する。`DatabaseTest.callsInsideATransactionUseItsConnection`）。1 つの要求が使う接続は 1 本になり、トランザクションの中の読み取りはその書き込みも見る（Redmine と同じ）。

## 再実行の手順

```bash
# 検証用 DB の複製（compat_demo は docs/reference の検証環境）に投入する。数秒
podman exec redmine70-db sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -e "create database compat_load character set utf8mb4 collate utf8mb4_0900_ai_ci" && mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction compat_demo | mysql -uroot -p"$MYSQL_ROOT_PASSWORD" compat_load'
podman exec -i redmine70-db sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" compat_load' < docker/loadtest/load-data.sql
# compat_load を指す tamacat-tickets（例：8091）と Redmine 7.0.3（例：3091）を起動して
python -I docker/loadtest/loadtest.py http://127.0.0.1:8091/tickets carol <パスワードのファイル> 10 100 --write
python -I docker/loadtest/loadtest.py http://127.0.0.1:3091 carol <パスワードのファイル> 1 5 --redmine
# 終わったら
podman exec redmine70-db sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -e "drop database compat_load"'
```

**使い捨ての DB にだけ使うこと。** `--write` は注記を追加する。接続元ごとのサインイン失敗の制限に当たらないよう、試験中は `TTKT_SECURITY_MAX_LOGIN_FAILURES_PER_IP=0` にしてよい。
