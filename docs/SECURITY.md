# セキュリティ診断（T-309）

2026-12-10、P3（T-308）時点のコードと開発環境（tamacat-httpd 1.7 + Tomcat、MySQL 8.4、Redmine 7.0.3 と同じ DB を共有）で実施。tamacat-monitor（docs/SECURITY.md）と同じく、外部の診断ツールではなく、設計書 6 章の方針に沿ったコードレビューと、稼働中のコンテナへの手動の試験による。試験に使ったのは一般利用者（非公開プロジェクトのメンバーではない）と管理者。

## 結果の概要

| 区分 | 結果 |
|---|---|
| 発見して修正したもの | 2 件（F-1、F-2） |
| 問題なし | 認証・セッション・CSRF・応答ヘッダ・認可（プロジェクト・チケット・Wiki・添付・管理 API）・本文の整形（XSS）・添付のパス・SQL 組み立て・エラー応答・依存ライブラリ |
| Redmine との互換のために残すもの | パスワードのハッシュ方式、CSV の数式（下記「受け入れたリスク」） |
| 未実施 | 外部の DAST ツール |

## 修正したもの

### F-1 `.pdf` の添付を HTML として表示できた（中）
- 内容：Redmine と同じく、ファイル名が `.pdf` の添付は `inline` で返し、Content-Type はアップロード時に送られた値（`POST /api/uploads?content_type=`）を使っていた。`x.pdf` を `text/html` としてアップロードすると、ダウンロードの URL で HTML として表示された（スクリプトは CSP `script-src 'self'` で止まるが、同じサイトの上に任意の HTML・フォームを出せる）。Redmine 7.0.3 も同じ判定（`AttachmentsController#disposition`・`#detect_content_type`）。
- 修正：`inline` で返すときは Content-Type を常に `application/pdf` にする（`AttachmentService.downloadType`）。それ以外の添付は従来どおり `attachment` で返す。`AttachmentPreviewServiceTest.downloadType` で確認。

### F-2 パスワードを変えても他のセッションが続いた（中）
- 内容：Redmine はパスワードの変更（本人・管理者・パスワード再設定）と 2 段階認証の有効化でログイン用トークン（`session`・`autologin`・`recovery`）を消し、他の端末のセッションを終わらせる（`User#destroy_tokens`）。tamacat-tickets はトークンを Redmine と同じく消していたが、自分のセッション（`TTKTSESSION`）は利用者が有効である限り続いていた。盗まれたセッションが、パスワードを変えた後も使えた。
- 修正：サインインした時刻をセッションに持ち、`users.passwd_changed_on` がそれより後なら、次の要求でセッションを無効にする。2 段階認証は、セッションの最初の要求のときに無効だった利用者が有効になったら無効にする（`WebSession.credentialsChanged`、`AuthFilter`）。変更した本人のセッションは、これまでどおりサインインし直すので続く。Redmine で変えた場合も同じ列を見るので効く。`FiltersTest.sessionsEndWhenThePasswordChangesOrTwofaIsActivated` で確認。

## 問題がなかった項目

| 項目 | 確認内容 |
|---|---|
| サインイン | 応答は理由によらず `error.login.invalid`（存在しないユーザー・パスワード誤りで同じ）。存在しないユーザー・ロック中でもダミーのハッシュ計算をする。アカウントごとのロック（5 回で 15 分）と接続元ごとの制限（15 分に 20 回）。2 段階認証はコードの入力まで未認証 |
| セッション | サーバーに状態を持たない署名付きトークン（T-407、JWT HS256、ヘッダー固定で `alg` の差し替え不可）。署名鍵は `TTKT_SESSION_SECRET` とユーザーごとのセッション鍵から導出し、サインアウトで作り直して全セッションを無効にする。サインインのたびに新しいトークンと CSRF トークン（固定化対策）。Cookie `TTKTSESSION` / `TTKTFLOW` は `HttpOnly; SameSite=Lax`（通知メールのリンクから開けるように Lax）、本番は `Secure`。無操作 30 分・サインインから 12 時間で失効。改ざん（ユーザー ID の書き換え）・別の鍵・`alg: none` の拒否を確認。利用者は要求ごとに DB から読み直し、ロック・無効化は次の要求から効く（パスワード変更は F-2） |
| パスキー（T-403） | WebAuthn の検証は自前（tamacat-monitor と同じ）：チャレンジ・オリジン・RP ID のハッシュ・UP / UV フラグ・署名・署名カウンター（減ったら拒否）。チャレンジは 1 回だけ（署名付き Cookie から取り出して消す）。ユーザー検証なし・別オリジン・別ブラウザーでの再送・削除済みのパスキーの拒否を確認。パスワードだけのサインインで、パスキーを持つユーザーは 2 段階目を求める。追加と削除は sudo モード |
| LDAP（T-404） | **既定で無効**（`TTKT_LDAP_ENABLED`）。無効のときはディレクトリに接続せず、管理 API と画面は 404、`auth_source_id` は API から変えられず、LDAP のユーザーのサインインは誤ったパスワードと同じ応答（以前は理由を返していたため、パスワードなしで LDAP のユーザーかどうかがわかった。修正）。有効のとき：ログイン ID は検索フィルタ（RFC 4515）と DN（`$login`）の両方でエスケープし、`*`・`)(uid=*` などで別の人に一致しないことを OpenLDAP で確認。空のパスワードは匿名バインドになるので拒否。応答は通常のサインインと同じ `error.login.invalid`（サーバーにつながらないときも）。アカウントのパスワードは `database_cipher_key` で暗号化して保存し、画面・API に返さない。認証方式の変更・削除は sudo モード。その場登録の続き（登録画面）はログイン ID と認証方式を署名付きの `TTKTFLOW` に置き、画面から送ったログイン ID・`admin` は使わない |
| CSRF | 状態を変える要求はすべてトークン必須（サインイン・サインアウトを含む）。トークンなし・誤ったトークンは 403 を確認 |
| 応答ヘッダ | CSP（`default-src 'self'`、インライン script・style なし、`object-src 'none'`、`frame-ancestors 'none'`）、`X-Frame-Options: DENY`、`nosniff`、`Referrer-Policy: no-referrer`、`Permissions-Policy`、`Cache-Control: no-store`、HTTPS では HSTS。TRACE は 405 |
| 認可 | 非公開プロジェクト・グループだけがメンバーのプロジェクト・アーカイブしたプロジェクトについて、一般利用者でチケット・プロジェクト・Wiki・活動・作業時間・バージョン・CSV・添付・クエリの参照が 403 / 404、チケットの更新・ウォッチャー追加・作成・添付の削除・他人の注記の編集が 403 / 404。一覧・検索の結果にも出ない。管理 API（ユーザー・監査ログ・情報・テストメール）は 403。権限の判定は正解比較テストで Redmine 7.0.3 と一致（T-101 以降） |
| 権限の昇格 | `PUT /api/my/account` に `admin`・`login`・`status` を送っても変わらない（許可した項目だけを読む） |
| sudo モード | 管理操作・パスワード・2 段階認証・API キーの変更はパスワードの再入力が必要（Redmine と同じ 15 分）。誤りは監査ログに記録（T-307） |
| 本文の整形（XSS） | CommonMark・Textile の両方で `<script>`、イベント属性、`javascript:` / `data:` の URL、`<iframe>` / `<form>` / `<style>`、`style` 属性の位置指定、マクロの引数、Wiki リンクを試し、すべて除去・エスケープを確認（jsoup の許可リスト、C-07 / C-11）。Wiki の差分は単語を HTML エスケープしてから組み立てる。画面が HTML をそのまま差し込むのはこの 2 か所だけ |
| 添付 | アップロードはサイズ上限（`attachment_max_size`）を本文を読む前と読みながらの両方で確認。ファイル名の `../` は除く。保存先は Redmine と同じ `年/月/タイムスタンプ_名前` で、パスは保存先の外に出ないことを確かめる。HTML・SVG などは常に `attachment`、`nosniff` を付ける。サムネイルは ImageIO で作り直した画像だけ |
| REST API（T-401） | Cookie セッションを使わない（API キーか Basic だけ。CSRF の対象外になるのはこのため）。不明なキー・ロック中の利用者は 401、`rest_api_enabled` が無効なら 403。Basic のパスワードはサインインと同じロックアウトを通る。2 段階認証の利用者は Basic のパスワードを使えない。見えないチケット・プロジェクト・利用者は 403 / 404 で、一覧にも出ない（`docker/restcompat/compare.py`）。書き込みは画面と同じサービスを通り、権限のないメンバーの更新・削除・メンバーでないプロジェクトへの作成は 403 / 422、アップロードは画面と同じ大きさ・拡張子の制限（`compare_writes.py` で Redmine と同じ応答を確認） |
| リダイレクト | サインイン後の `back_url` は自分のパス（`/tickets/` で始まり、`//`・`\`・制御文字を含まない）だけ |
| SQL | すべてバインド変数。並べ替え・グループ化・フィルターの列と演算子は許可リスト（不正な `sort` は既定に戻る）。LIKE はエスケープ |
| エラー応答 | 例外はメッセージキーに変換し、スタックトレース・SQL を返さない。Tomcat のエラーページにもバージョンを出さない。`WEB-INF` やパス横断は 404 / 400 |
| パスワード再設定 | 未登録のアドレスでも同じ応答。トークンは `SecureRandom` の 40 桁の 16 進で 1 日有効、使うと消す |
| 接続元 | tamacat-httpd が `X-Forwarded-For` を接続してきたアドレスに置き換えるため、既定では利用者は偽れない（`X-Forwarded-For`・`X-Reverse-Forwarded-For` を送っても変わらないことを確認）。ロードバランサーの後ろでは `TTKT_SECURITY_TRUSTED_PROXIES` を設定すると、接続してきたのがそのアドレスのときだけ、受け取った `X-Forwarded-For` を右から見て信頼するプロキシでない最初のアドレスを使う（左の値は偽れるので使わない。「偽の値, 実の値」で実の値になることを確認）。tamacat-monitor の `ClientAddress` と同じ |
| 秘密情報 | `database_cipher_key`・DB・SMTP のパスワードは `*_FILE` で渡せる。2 段階認証の鍵は Redmine と同じ形式で暗号化。情報画面（T-307）にも URL・パスワード・鍵を出さない |
| 依存ライブラリ | Trivy で 2 つの SBOM（Java 24、npm 43 コンポーネント）を調べ 0 件。`npm audit --omit=dev` も 0 件 |

## 受け入れたリスク（Redmine との互換のため）

- **パスワードのハッシュ**：Redmine 7.0.3 と同じ `SHA1(salt + SHA1(password))`。DB が漏れたときの総当たりに弱いが、Redmine と同じ DB を共有するため変えられない（変えると Redmine でサインインできなくなる）。DB のバックアップと接続を保護すること。
- **CSV の数式**：チケット・作業時間の CSV で `=`・`+`・`-`・`@` で始まる値をそのまま出す（Redmine と同じ）。表計算ソフトで開くときは、外部へのリンクや数式の実行の警告に注意する。
- **LDAPS（証明書を検証しない）**：Redmine の `ldaps_verify_none` と同じく、サーバーのどの証明書も受け入れる（中間者に弱い）。本番では「LDAPS」（検証する）を使う。
- **活動の件数**：活動の画面は Redmine と同じく期間（`activity_days_default`、既定 30 日）の全件を返す。とても多く更新されるサイトでは応答が大きくなる（LOADTEST.md）。

## 運用上の注意

- 本番では HTTPS を終端し、`TTKT_SESSION_COOKIE_SECURE=true`（既定）のままにする。
- ロードバランサー・リバースプロキシを置く場合は、そのアドレスを `TTKT_SECURITY_TRUSTED_PROXIES` に設定し、`X-Forwarded-For` に接続元を**必ず**追加させる。追加しないと、信頼するプロキシ経由の要求で利用者が `X-Reverse-Forwarded-For` を送り、接続元（接続元ごとのサインイン制限・監査ログ）を偽れる（tamacat-httpd 1.7 の `RewriteXFFHeaderFilter` は `X-Forwarded-For` が空のときこのヘッダーを消さない。確認済み）。
- 管理者アカウントでは 2 段階認証を使う（設定「2 段階認証」で管理者に必須にできる）。
- 「管理 → 監査ログ」でサインインの失敗と管理操作を定期的に確認する。
- Redmine と共存する間は、Redmine 側のセキュリティ更新も続ける（同じ DB を使うため）。
