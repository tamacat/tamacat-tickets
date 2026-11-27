# 未決事項・決定事項（tamacat-tickets）

- ステータス: 設計（2026-11-27）
- 決めたものは「決定事項」に移し、DESIGN.md に反映する。

---

## 未決事項

| # | 内容 | 選択肢 | 推奨 |
|---|---|---|---|
| Q-02 | **ライセンスと Redmine の資産の扱い** | Redmine は GPL-2.0。本体は Apache-2.0 にしたい | Redmine のコード・ビュー・CSS・翻訳は複製しない。スキーマ DDL（事実情報）と観察した保存形式に基づいて実装する。同梱する互換 DDL の扱いは公開前に再確認する。初期データ（`default-data.sql`、`default-data-{en,ja}.properties`）も、Redmine が作った DB の行を観察したもので、日本語の表示名 28 個（「バグ」「新規」など）は Redmine の翻訳に由来する短い語である。公開前にこの扱いも再確認する |
| Q-03 | **拡張テーブル `ttkt_*` を Redmine の DB に作るか** | (a) 同じ DB に作る (b) 別スキーマ / 別 DB に作る (c) 作らない（純互換モード） | (a) を既定、(c) も選べる。Redmine は知らないテーブルを無視し、`rake db:migrate` にも影響しない。バックアップ・リストアが 1 つで済む |
| Q-04 | **テキスト整形の実装** | CommonMark：(a) commonmark-java（BSD-2、依存なし）(b) 自前。Textile：(a) 自前のサブセット (b) 表示のみ（エスケープ） | CommonMark は (a)。Textile は P1 で (b)、P3 で (a)。既存 DB の Textile 本文の量を見て優先度を決める |
| Q-05 | **S3 互換ストレージと Redmine の共存** | Redmine 本体は S3 を読めない | S3 を使う構成は「Redmine を止めて置き換えた後」に限定する。Redmine に戻すときは S3 → ローカルへコピーするツールを用意する（キーの組み立てを同じにしているのでコピーだけで戻せる） |
| Q-06 | **メール送信の実装** | (a) Jakarta Mail（Angus Mail）(b) 自前の SMTP クライアント | (a)。SMTP の TLS・認証・国際化メールを自前で持つのは保守負担が大きい。依存は 2 つ（API と実装）に収まる |
| Q-07 | **パスワードハッシュの強化** | Redmine 互換の SHA-1 二重ハッシュは弱い。(a) 互換を優先してそのまま (b) `ttkt_user_credentials` に PBKDF2 を持ち、`hashed_password` には Redmine でログインできない値を入れる (c) パスキー / 2 段階認証の利用を推奨して (a) | (a)+(c) を既定。Redmine に戻せることを優先し、ロックアウト・接続元制限・2 段階認証・パスキーで補う。Redmine を完全に止めた後のために (b) を設定で選べるようにする |
| Q-08 | **画面の URL を Redmine とそろえる範囲** | 主要画面のみ / すべて | 主要画面（DESIGN.md 5.8）をそろえる。本文中のリンク（`/issues/123`、`/projects/x/wiki/Page`）が切れないことを優先する |
| Q-09 | **チケット一覧の絞り込みをどこで行うか** | tamacat-monitor はブラウザーで絞り込み | チケットは件数が多いため、サーバー側（SQL）で絞り込み・並べ替え・ページ分割する。マスタ系の一覧はブラウザー側でよい |
| Q-10 | **共存運用時のメール通知の担当** | Redmine / tamacat-tickets | P1〜P2 は Redmine に任せたいが、tamacat-tickets で更新したチケットの通知は Redmine からは送られない。P1 から「通知しない」と明示し、P3 で tamacat-tickets に移す |
| Q-12 | **配備する URL（コンテキストパス）** | (a) `/tickets/`（`tickets.war`）(b) ルート（`ROOT.war`） | Redmine から切り替えて本文中・ブックマークのリンク（`/issues/123`）を生かすなら (b)。共存期間中に同じホストで並べるなら (a)。設定で選べるようにし、既定は (a) |
| Q-11 | **Redmine のバージョンアップへの追従** | 7.0.x の範囲 / 7.1 以降 | 7.0.x のパッチ版はマイグレーションが増えない限りそのまま対応。マイナー版はマイグレーション差分を調べて対応表に追加する（それまでは参照専用） |

---

## 決定事項

| # | 内容 | 日付 |
|---|---|---|
| D-01 | 互換対象は Redmine 7.0.3（検証環境で確認）。Redmine のテーブルには DDL を実行しない | 2026-11-27 |
| D-02 | 技術スタックは tamacat-monitor と同じ（Java 25、tamacat-httpd 1.7 + secure-embed、tamacat-logging、tamacat-dao 改良版、JSP + Cloudscape）。Spring は使わない | 2026-11-27 |
| D-03 | DB は MySQL 8.4 互換、ローカル開発・テストは H2（MySQL モード） | 2026-11-27 |
| D-04 | 添付ファイルは `AttachmentStorage` SPI（ServiceLoader）で local / S3 互換を切り替える | 2026-11-27 |
| D-05 | 主要機能から段階的に実装する（ROADMAP.md の P0〜P4） | 2026-11-27 |
| D-06 | 製品名は **tamacat-tickets**（パッケージ `org.tamacat.tickets`、接頭辞 `TTKT_` / `ttkt_` / `ttkt.`、Cookie `TTKTSESSION`、`tickets.war`）。「Redmine」は製品名・識別子・ロゴに使わず、互換対象の説明にだけ使う（DESIGN.md 1.5） | 2026-11-27 |
