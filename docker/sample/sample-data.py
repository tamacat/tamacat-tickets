"""Realistic Japanese sample data for trying the pages: prints SQL for a NEW, EMPTY tamacat-tickets database.

usage: python -I sample-data.py | mysql ... DATABASE     (see docker/README.md)

The database must have the tables and the Japanese default data (TTKT_DB_INIT=ja) and no project yet;
otherwise the SQL stops at its first statements and changes nothing. MySQL 8 only.

A fictitious company: an online shop's renewal with its app, the in-house portal and the servers.
All dates are relative to today, so overdue and upcoming issues look right whenever it is loaded.
Every user has the password of "taro" in docs/reference/sample-data.rb: for local use only.
"""
import datetime as dt
import hashlib
import io
import re
import sys

PASSWORD = 'Password123!'
JST = dt.timezone(dt.timedelta(hours=9))
TODAY = dt.datetime.now(JST).date()

NEW, DOING, RESOLVED, FEEDBACK, CLOSED, REJECTED = 1, 2, 3, 4, 5, 6
BUG, FEATURE, SUPPORT = 1, 2, 3
MANAGER, DEVELOPER, REPORTER = 3, 4, 5
PRIORITIES = ['lowest', 'default', 'high3', 'high2', 'highest']  # enumerations.position_name
LOW, NORMAL, HIGH, URGENT, NOW = range(5)

USERS = {  # key: id, last name, first name, days since the last sign-in
    'taro': (5, '山田', '太郎', 1),
    'misaki': (6, '佐藤', '美咲', 1),
    'kenta': (7, '鈴木', '健太', 1),
    'yumi': (8, '高橋', '由美', 2),
    'daisuke': (9, '田中', '大輔', 1),
    'aya': (10, '伊藤', '彩', 3),
}

PROJECTS = {  # key: id, parent, name, description, members
    'ec-renewal': (1, None, 'ECサイトリニューアル',
                   '自社通販サイトの全面刷新。フロントエンドの作り直し、決済の本人認証対応、検索の改善を行う。\n\n'
                   '- 一次リリース：会員・カート・決済\n- 二次リリース：レコメンド、定期購入\n\n定例：毎週火曜 10:00',
                   {'taro': MANAGER, 'misaki': DEVELOPER, 'kenta': DEVELOPER, 'aya': DEVELOPER, 'daisuke': DEVELOPER, 'yumi': REPORTER}),
    'ec-app': (2, 'ec-renewal', 'ECサイト スマートフォンアプリ',
               'iOS / Android アプリ。ECサイトの一次リリース後に公開する。',
               {'taro': MANAGER, 'kenta': DEVELOPER, 'aya': DEVELOPER, 'yumi': REPORTER}),
    'portal': (3, None, '社内ポータル運用',
               '社内ポータル（申請・お知らせ・施設予約）の問い合わせ対応と小規模な改修。',
               {'taro': MANAGER, 'misaki': DEVELOPER, 'daisuke': DEVELOPER, 'yumi': REPORTER}),
    'infra': (4, None, 'インフラ保守',
              'サーバー、ネットワーク、バックアップ、証明書の管理。定期作業と障害対応を記録する。',
              {'taro': MANAGER, 'daisuke': DEVELOPER, 'kenta': DEVELOPER, 'yumi': REPORTER}),
}

CATEGORIES = {
    'ec-renewal': ['会員・ログイン', '商品・検索', 'カート・決済', '管理画面', 'デザイン'],
    'ec-app': ['iOS', 'Android', 'プッシュ通知'],
    'portal': ['申請ワークフロー', '施設予約', 'アカウント'],
    'infra': ['サーバー', 'ネットワーク', 'バックアップ', 'セキュリティ'],
}

VERSIONS = {  # key: project, name, description, days from today, status
    'alpha': ('ec-renewal', '社内レビュー版', '主要な画面を社内で確認する', -45, 'closed'),
    'r1': ('ec-renewal', '一次リリース', '会員・カート・決済の切り替え', 28, 'open'),
    'r2': ('ec-renewal', '二次リリース', 'レコメンドと定期購入', 98, 'open'),
    'app1': ('ec-app', 'アプリ 1.0', 'ストア公開', 63, 'open'),
    'p-month': ('portal', '月次改修（今月分）', '', 10, 'open'),
}

# key: (project, tracker, priority, subject, description, author, assignee, category, version,
#       created (days ago), start, due (days from today, None), estimated hours, parent, notes)
# notes: (days ago, user, text, {changed attribute: new value}); the issue's state is the result of them.
ISSUES = {
    # ---- EC site ----
    'login-epic': ('ec-renewal', FEATURE, HIGH, '会員登録・ログイン機能の刷新',
        '現行サイトの会員機能を新基盤へ移行する。作業は子チケットで管理する。\n\n'
        '## 範囲\n- メールアドレス＋パスワードのログイン\n- 多要素認証（任意）\n- パスワード再設定\n\n'
        '## 範囲外\n- ソーシャルログイン（二次リリースで検討）',
        'taro', 'misaki', '会員・ログイン', 'r1', 75, None, None, None, None, [
            (60, 'misaki', '設計レビューが終わったので着手します。', {'status_id': DOING}),
            (20, 'taro', '残りは移行と多要素認証です。一次リリースに間に合う見込みか、次の定例で確認させてください。', {}),
        ]),
    'login-form': ('ec-renewal', FEATURE, HIGH, 'ログイン画面の実装',
        'デザインカンプに沿って実装する。入力エラーは項目の下に表示し、どちらが誤りかは区別しない。',
        'taro', 'misaki', '会員・ログイン', 'r1', 70, -60, -40, 24, 'login-epic', [
            (58, 'misaki', None, {'status_id': DOING, 'done_ratio': 30}),
            (44, 'misaki', '実装とユニットテストが完了しました。検証環境に反映済みです。', {'status_id': RESOLVED, 'done_ratio': 100}),
            (39, 'aya', 'Chrome / Safari / Edge で確認しました。問題ありません。', {'status_id': CLOSED}),
        ]),
    'pw-reset': ('ec-renewal', FEATURE, NORMAL, 'パスワード再設定メールの文面変更と有効期限の短縮（24時間→1時間）',
        '情報セキュリティ部からの指摘対応。\n\n1. 有効期限を 1 時間にする\n2. 一度使ったリンクは無効にする\n3. 登録のないアドレスでも同じ完了画面を表示する',
        'yumi', 'misaki', '会員・ログイン', 'r1', 52, -40, -18, 12, 'login-epic', [
            (36, 'misaki', None, {'status_id': DOING, 'done_ratio': 50}),
            (22, 'misaki', '3 点とも対応しました。文面の最終確認をお願いします。', {'status_id': RESOLVED, 'done_ratio': 100}),
            (17, 'yumi', '文面を確認しました。これで進めてください。', {'status_id': CLOSED}),
        ]),
    'mfa': ('ec-renewal', FEATURE, HIGH, '多要素認証（認証アプリ）の設定画面を追加する',
        '会員情報の画面から、認証アプリの登録と解除をできるようにする。\n\n- QR コードと手入力用のキーを表示\n- バックアップコードを 10 個発行\n- 解除にはパスワードの再入力が必要',
        'taro', 'misaki', '会員・ログイン', 'r1', 48, -14, 7, 32, 'login-epic', [
            (12, 'misaki', None, {'status_id': DOING, 'done_ratio': 40}),
            (4, 'misaki', '登録側は動作しています。残りはバックアップコードと解除です。', {'done_ratio': 60}),
        ]),
    'member-migration': ('ec-renewal', FEATURE, URGENT, '既存会員データの移行（約12万件）：重複メールアドレスの統合ルールを決めて移行手順書を作成する',
        '現行 DB に同じメールアドレスの会員が **約 1,300 件** ある。\n\n| 区分 | 件数 |\n|---|---|\n| 大文字・小文字だけ違う | 912 |\n| 退会後に再登録 | 341 |\n| 原因不明 | 58 |\n\n'
        'ポイント残高の合算可否を業務側に確認したうえで、移行手順書に反映する。',
        'taro', 'kenta', '会員・ログイン', 'r1', 40, -25, -4, 40, 'login-epic', [
            (24, 'kenta', None, {'status_id': DOING, 'done_ratio': 20}),
            (11, 'kenta', '「退会後に再登録」のポイントの扱いが決まらず、手順書を確定できません。\n\n@yumi 合算してよいか、確認をお願いできますか。', {'status_id': FEEDBACK, 'done_ratio': 50}),
            (3, 'yumi', '経理に確認中です。今週中に回答をもらう予定です。', {}),
        ]),
    'search-slow': ('ec-renewal', BUG, NOW, '【至急】商品検索で絞り込み条件を3つ以上指定すると応答が30秒を超え、タイムアウトエラーになる',
        '## 現象\nカテゴリ・価格帯・在庫ありを同時に指定すると、30 秒後に 504 になる。\n\n## 再現手順\n1. 商品一覧を開く\n2. カテゴリ「食品」、価格 1,000〜3,000 円、在庫ありを選ぶ\n3. 「絞り込む」を押す\n\n## 発生環境\n検証環境（商品データは本番相当の 8.4 万件）',
        'aya', 'kenta', '商品・検索', 'r1', 6, -5, -1, 16, None, [
            (5, 'kenta', '再現しました。在庫テーブルの結合でインデックスが使われていません。\n\n```sql\nEXPLAIN SELECT ... FROM products p JOIN stocks s ON s.product_code = p.code\n```\n\n`stocks.product_code` の照合順序が異なるのが原因です。', {'status_id': DOING, 'done_ratio': 40}),
            (2, 'kenta', '照合順序を揃えると 0.4 秒になりました。影響範囲を確認してから検証環境に反映します。', {'done_ratio': 70}),
        ]),
    'double-charge': ('ec-renewal', BUG, NOW, '決済ボタンを連打すると注文が二重に登録される',
        '通信が遅いときに「注文を確定する」を続けて押すと、同じ内容の注文が 2 件できる。\n\n決済代行会社のテスト環境でも **2 回請求** になっていることを確認済み。一次リリースまでに必ず直す。',
        'aya', 'misaki', 'カート・決済', 'r1', 9, -7, 3, 12, None, [
            (7, 'misaki', 'ボタンの無効化に加えて、サーバー側でも注文キーの重複を拒否するようにします。', {'status_id': DOING, 'done_ratio': 50}),
            (1, 'misaki', '修正を検証環境に反映しました。確認をお願いします。', {'status_id': RESOLVED, 'done_ratio': 90, 'assigned_to_id': 'aya'}),
        ]),
    '3ds': ('ec-renewal', FEATURE, URGENT, 'クレジットカード決済の本人認証（3Dセキュア2.0）対応',
        '決済代行会社の新しい API に切り替える。\n\n- [x] 仕様書の入手\n- [x] テスト環境の申し込み\n- [ ] 認証失敗時の画面\n- [ ] 加盟店審査の書類',
        'taro', 'misaki', 'カート・決済', 'r1', 62, -30, 14, 56, None, [
            (29, 'misaki', None, {'status_id': DOING, 'done_ratio': 10}),
            (13, 'misaki', 'テスト用カードで正常系が通りました。失敗時の画面はデザイン待ちです。', {'done_ratio': 60}),
        ]),
    'coupon': ('ec-renewal', BUG, HIGH, 'クーポンを適用した後に数量を変更すると、割引額が再計算されない',
        '10% 引きクーポンを適用したまま数量を 1 → 3 に変えても、割引額が 1 個分のまま。\n\n期待する動作：数量を変えるたびに合計と割引額を計算し直す。',
        'yumi', 'kenta', 'カート・決済', 'r1', 15, None, -2, 6, None, []),
    'ship-date': ('ec-renewal', FEATURE, NORMAL, '配送日時の指定で、地域ごとの最短お届け日を表示する',
        '北海道・沖縄・離島は最短日が異なる。配送会社の CSV（月 1 回更新）を取り込んで判定する。',
        'yumi', 'kenta', 'カート・決済', 'r1', 33, 5, 18, 20, None, []),
    'image-upload': ('ec-renewal', BUG, NORMAL, '管理画面の商品画像アップロードで、5MBを超えるとエラーの理由が表示されない',
        '「エラーが発生しました」とだけ表示される。上限（5MB）と対応形式を案内してほしい。',
        'yumi', 'misaki', '管理画面', 'r1', 21, 4, 12, 4, None, [
            (19, 'misaki', 'サーバー側の応答にはすでに理由が入っていました。画面側の対応だけで済みます。', {}),
        ]),
    'csv-mojibake': ('ec-renewal', BUG, NORMAL, '受注CSVをExcelで開くと、商品名の「～」「－」が文字化けする',
        'Shift_JIS で出力したときに `～` と `－` が `?` になる。倉庫側の取り込みにも影響している。',
        'yumi', 'kenta', '管理画面', 'alpha', 66, -62, -52, 5, None, [
            (63, 'kenta', None, {'status_id': DOING, 'done_ratio': 50}),
            (57, 'kenta', '文字コードを CP932 に変更しました。', {'status_id': RESOLVED, 'done_ratio': 100}),
            (51, 'yumi', '倉庫側でも取り込めることを確認しました。ありがとうございます。', {'status_id': CLOSED}),
        ]),
    'a11y': ('ec-renewal', FEATURE, LOW, '商品一覧のキーボード操作と読み上げへの対応',
        '絞り込みのチェックボックスに Tab キーで移動できない。商品画像に代替テキストがない。\n\nアクセシビリティ診断の指摘 14 件のうち、商品一覧に関する 6 件。',
        'aya', 'misaki', 'デザイン', 'r2', 37, 35, 60, 16, None, []),
    'recommend': ('ec-renewal', FEATURE, NORMAL, '「この商品を買った人はこんな商品も買っています」の表示',
        '購入履歴（直近 1 年）から日次で集計する。リアルタイム性は求めない。',
        'yumi', None, '商品・検索', 'r2', 30, 42, 80, 48, None, []),
    'subscription': ('ec-renewal', FEATURE, NORMAL, '定期購入（毎月・隔月）の申し込みと停止',
        '消耗品を対象にする。次回発送日の 7 日前まで変更・停止ができること。\n\n詳細は Wiki の [[要件メモ]] を参照。',
        'yumi', 'taro', 'カート・決済', 'r2', 28, 45, 90, 80, None, []),
    'social-login': ('ec-renewal', FEATURE, LOW, 'SNSアカウントでのログイン',
        '競合サイトで対応が進んでいるため、導入を検討してほしい。',
        'yumi', 'taro', '会員・ログイン', None, 55, None, None, None, None, [
            (41, 'taro', '定例で検討し、一次・二次リリースでは見送ることになりました。利用率の見込みが出たら再提案をお願いします。', {'status_id': REJECTED}),
        ]),
    'top-design': ('ec-renewal', FEATURE, NORMAL, 'トップページのデザイン確定',
        '3 案を比較し、A 案をもとに季節の特集枠を追加する。',
        'taro', 'yumi', 'デザイン', 'alpha', 90, -88, -60, 16, None, [
            (80, 'yumi', 'A 案に決まりました。特集枠は最大 4 件とします。', {'status_id': DOING, 'done_ratio': 70}),
            (61, 'yumi', '最終版を共有フォルダに置きました。', {'status_id': CLOSED, 'done_ratio': 100}),
        ]),
    'load-test': ('ec-renewal', SUPPORT, HIGH, '一次リリース前の負荷試験（同時1,000接続）の計画と実施',
        '年末セールの実績（ピーク時 毎秒 180 リクエスト）の 1.5 倍を目標にする。\n\n検索の遅延（#@@search-slow@@）が直ってから実施する。',
        'taro', 'daisuke', None, 'r1', 18, 8, 15, 24, None, [
            (14, 'daisuke', '試験用の環境は来週から使えます。シナリオの案を作ります。', {}),
        ]),
    'privacy': ('ec-renewal', SUPPORT, NORMAL, 'プライバシーポリシー改定の文言確認（法務）',
        '外部送信に関する記載を追加する。法務の確認後に公開日を決める。',
        'taro', 'yumi', None, 'r1', 24, -20, 2, 4, None, [
            (19, 'yumi', '法務に確認を依頼しました。', {'status_id': DOING, 'done_ratio': 30}),
            (5, 'yumi', '第 3 条の表現に修正依頼がありました。反映して再提出しています。', {'done_ratio': 70}),
        ]),
    'stock-sync': ('ec-renewal', BUG, URGENT, '在庫連携バッチが夜間に失敗し、欠品中の商品が「在庫あり」と表示されることがある',
        '週に 1〜2 回、2:00 のバッチが途中で終了している。\n\n```\n02:14:07 ERROR StockSync - Read timed out (warehouse-api)\n02:14:07 WARN  StockSync - 18,220 / 84,113 rows processed, aborted\n```\n\n失敗時に再実行されず、翌日の 2:00 まで古い在庫が残る。',
        'daisuke', 'kenta', '商品・検索', 'r1', 12, -8, -3, 10, None, [
            (8, 'kenta', '倉庫側の API が 2 時台に遅くなるようです。再試行と、途中から再開する仕組みを入れます。', {'status_id': DOING, 'done_ratio': 30}),
        ]),

    # ---- mobile app ----
    'push': ('ec-app', FEATURE, NORMAL, '発送完了のプッシュ通知',
        '発送処理の完了から 10 分以内に通知する。通知を開くと注文詳細を表示する。',
        'taro', 'kenta', 'プッシュ通知', 'app1', 26, 10, 35, 24, None, []),
    'app-crash': ('ec-app', BUG, HIGH, 'iOSで商品画像を拡大したまま画面を回転すると、アプリが強制終了する',
        '- 端末：iPad（第10世代）\n- 再現率：5 回中 4 回\n- iPhone では発生しない',
        'aya', 'kenta', 'iOS', 'app1', 10, None, 9, 8, None, [
            (6, 'kenta', '再現しました。拡大表示の破棄後に座標を参照しています。', {'status_id': DOING, 'done_ratio': 20}),
        ]),
    'store-text': ('ec-app', SUPPORT, LOW, 'ストア掲載用の説明文とスクリーンショットの準備',
        '日本語と英語の両方を用意する。スクリーンショットは各 5 枚。',
        'taro', 'yumi', None, 'app1', 16, 30, 50, 10, None, []),
    'deep-link': ('ec-app', FEATURE, NORMAL, 'メール内のリンクからアプリの商品ページを直接開く',
        'アプリが入っていない場合は、ブラウザの商品ページを開く。',
        'yumi', 'kenta', 'Android', 'app1', 23, 14, 42, 16, None, []),

    # ---- portal ----
    'leave-approve': ('portal', BUG, HIGH, '休暇申請で承認者が異動していると、申請が誰にも届かないまま止まる',
        '10 月の組織変更の後、3 件の申請が「承認待ち」のまま止まっていた。\n\n承認者が無効になっている場合は、上位の承認者に回してほしい。',
        'yumi', 'misaki', '申請ワークフロー', 'p-month', 14, -9, -2, 8, None, [
            (13, 'daisuke', '止まっていた 3 件は、手作業で承認者を変更しました。', {}),
            (8, 'misaki', None, {'status_id': DOING, 'done_ratio': 50}),
        ]),
    'room-double': ('portal', BUG, NORMAL, '会議室予約で、終了時刻と開始時刻が同じ予約が重複扱いになる',
        '10:00〜11:00 の予約があると、11:00〜12:00 を登録できない。',
        'yumi', 'daisuke', '施設予約', 'p-month', 20, -15, -8, 3, None, [
            (12, 'daisuke', '境界の判定を修正しました。', {'status_id': RESOLVED, 'done_ratio': 100}),
            (9, 'yumi', '11:00 からの予約を登録できました。', {'status_id': CLOSED}),
        ]),
    'new-hires': ('portal', SUPPORT, HIGH, '来月入社の中途社員8名分のアカウント作成と権限設定',
        '人事からの一覧をもとに作成する。\n\n- 営業部：5 名\n- 物流部：2 名\n- 情報システム部：1 名（管理者権限は付けない）',
        'yumi', 'daisuke', 'アカウント', 'p-month', 4, -1, 6, 4, None, []),
    'manual': ('portal', SUPPORT, LOW, '経費精算の操作マニュアルを新画面に合わせて更新する',
        'スクリーンショットが旧画面のまま。問い合わせが月に 10 件ほど来ている。',
        'daisuke', 'yumi', '申請ワークフロー', None, 47, None, 25, 8, None, []),
    'notice-mail': ('portal', FEATURE, NORMAL, 'お知らせの掲載時に、対象部署へメールで通知する',
        '全社向けは対象外（通知が多くなりすぎるため）。',
        'yumi', 'misaki', None, 'p-month', 35, -12, 8, 12, None, [
            (11, 'misaki', None, {'status_id': DOING, 'done_ratio': 80}),
            (2, 'misaki', '差出人の表示名を「社内ポータル」にしてよいか、確認をお願いします。', {'status_id': FEEDBACK}),
        ]),
    'ie-mode': ('portal', SUPPORT, LOW, '旧ブラウザ向け表示の提供終了についての問い合わせ',
        '物流部の端末 2 台が旧ブラウザのままになっている。',
        'yumi', 'daisuke', None, None, 58, None, -50, 1, None, [
            (54, 'daisuke', '2 台とも更新しました。', {'status_id': CLOSED, 'done_ratio': 100}),
        ]),

    # ---- infrastructure ----
    'cert': ('infra', SUPPORT, NOW, 'ECサイトのSSL証明書の更新（今月末で期限切れ）',
        '手順は Wiki の [[証明書の更新手順]] を参照。\n\n作業時間帯：平日 6:00〜7:00（利用者が少ない時間）',
        'daisuke', 'daisuke', 'セキュリティ', None, 11, -3, 5, 3, None, [
            (3, 'daisuke', '証明書を申請しました。発行まで 2 営業日の予定です。', {'status_id': DOING, 'done_ratio': 30}),
        ]),
    'restore-test': ('infra', SUPPORT, HIGH, 'バックアップからの復元テスト（半年に1回）',
        '前回の所要時間は 2 時間 40 分。目標は 2 時間以内。\n\n復元後に件数と最終更新日時を照合する。',
        'taro', 'daisuke', 'バックアップ', None, 32, None, -6, 8, None, []),
    'disk': ('infra', BUG, URGENT, 'ログサーバーのディスク使用率が90%を超えている',
        'アクセスログの圧縮が 3 週間前から止まっていた。',
        'daisuke', 'daisuke', 'サーバー', None, 8, -8, -7, 2, None, [
            (8, 'daisuke', '古いログを退避して 61% まで下がりました。圧縮の設定も直しています。', {'status_id': RESOLVED, 'done_ratio': 100}),
            (6, 'taro', '翌日の圧縮が動いていることを確認しました。', {'status_id': CLOSED}),
        ]),
    'vpn': ('infra', SUPPORT, NORMAL, '在宅勤務用VPNの同時接続数の上限を200から300に引き上げる',
        '月曜の午前に上限へ達し、接続できない利用者が出ている。ライセンスの追加費用は見積もり済み。',
        'yumi', 'daisuke', 'ネットワーク', None, 17, 3, 13, 5, None, [
            (10, 'taro', '費用の承認が下りました。進めてください。', {}),
        ]),
    'db-upgrade': ('infra', FEATURE, NORMAL, 'データベースのマイナーバージョンアップ',
        '検証環境で 1 週間動かしてから、本番に適用する。切り戻し手順も用意する。',
        'daisuke', 'kenta', 'サーバー', None, 29, 20, 40, 16, None, []),
    'monitor': ('infra', FEATURE, LOW, '監視の通知先をメールからチャットに変更する',
        '夜間の重大な障害だけは、これまでどおり電話でも通知する。',
        'taro', 'daisuke', 'サーバー', None, 43, -38, -28, 6, None, [
            (35, 'daisuke', None, {'status_id': DOING, 'done_ratio': 50}),
            (30, 'daisuke', '切り替えました。1 週間は両方に通知します。', {'status_id': RESOLVED, 'done_ratio': 100}),
            (22, 'taro', '問題なさそうなので、メールの通知を止めて終了にします。', {'status_id': CLOSED}),
        ]),
}

RELATIONS = [('search-slow', 'load-test', 'blocks'), ('member-migration', 'mfa', 'relates'), ('cert', '3ds', 'relates'),
             ('stock-sync', 'search-slow', 'relates')]

WATCHERS = [('search-slow', 'taro'), ('search-slow', 'yumi'), ('double-charge', 'taro'), ('member-migration', 'taro'),
            ('cert', 'taro'), ('stock-sync', 'taro'), ('leave-approve', 'daisuke')]

TIMES = [  # issue, days ago, user, hours, activity (position in the default data), comment
    ('login-form', 57, 'misaki', 6, 1, '画面の実装'), ('login-form', 50, 'misaki', 7.5, 1, '入力チェックとテスト'),
    ('pw-reset', 34, 'misaki', 5, 1, ''), ('mfa', 12, 'misaki', 3, 0, '画面遷移の整理'), ('mfa', 5, 'misaki', 6.5, 1, '登録処理'),
    ('member-migration', 23, 'kenta', 4, 0, '重複データの調査'), ('member-migration', 12, 'kenta', 6, 1, '移行スクリプト'),
    ('search-slow', 5, 'kenta', 3.5, 1, '原因調査'), ('search-slow', 2, 'kenta', 4, 1, '照合順序の変更と計測'),
    ('double-charge', 7, 'misaki', 4, 1, ''), ('double-charge', 1, 'misaki', 3, 1, '重複拒否の実装'),
    ('3ds', 26, 'misaki', 5, 0, 'API 仕様の確認'), ('3ds', 14, 'misaki', 7, 1, 'テスト用カードでの確認'),
    ('csv-mojibake', 58, 'kenta', 2.5, 1, ''), ('stock-sync', 8, 'kenta', 2, 1, 'ログの確認'),
    ('app-crash', 6, 'kenta', 3, 1, '再現確認'), ('leave-approve', 8, 'misaki', 4, 1, ''),
    ('room-double', 12, 'daisuke', 1.5, 1, ''), ('disk', 8, 'daisuke', 1.5, 1, 'ログの退避'), ('cert', 3, 'daisuke', 0.5, 1, '申請'),
    ('monitor', 34, 'daisuke', 3, 1, '通知設定'), ('notice-mail', 10, 'misaki', 5.5, 1, ''),
]

NEWS = [  # project, days ago, author, title, summary, text
    ('ec-renewal', 7, 'taro', '一次リリースまで5週間を切りました', '残作業と体制の確認',
     '一次リリースに向けて、優先度「急いで」以上のチケットを先に進めてください。\n\n仕様変更の受け付けは来週末で締め切ります。'),
    ('ec-renewal', 43, 'taro', '社内レビュー版を公開しました', '検証環境でご確認ください',
     'ご意見は、この案件のチケットに登録してください。'),
    ('portal', 5, 'daisuke', '年末年始のポータル停止について', '定期メンテナンスのお知らせ',
     '年末に、サーバーの定期メンテナンスで半日停止します。経費精算は早めに申請してください。'),
]

WIKI = [  # project, title, parent, author, days ago of each version, text
    ('ec-renewal', 'Wiki', None, 'taro', [85, 20],
     '# ECサイトリニューアル\n\n## 資料\n- [[要件メモ]]\n- [[リリース手順]]\n\n## 環境\n| 環境 | 用途 |\n|---|---|\n| 開発 | 各自の動作確認 |\n| 検証 | 受け入れ確認、負荷試験 |\n| 本番 | 一次リリースで切り替え |\n\n## 連絡\n障害を見つけたら、優先度「今すぐ」でチケットを登録し、担当者に直接連絡してください。'),
    ('ec-renewal', '要件メモ', 'Wiki', 'yumi', [70, 27],
     '# 要件メモ\n\n## 定期購入（二次リリース）\n- 対象：消耗品のうち約 300 品\n- 間隔：毎月・隔月\n- 次回発送日の 7 日前まで、変更・停止ができる\n\n関連：#@@subscription@@'),
    ('ec-renewal', 'リリース手順', 'Wiki', 'daisuke', [25],
     '# リリース手順\n\n1. 前日 18:00 に変更を凍結\n2. 2:00 メンテナンス画面へ切り替え\n3. データベースのバックアップ\n4. 会員データの移行（#@@member-migration@@）\n5. 動作確認（チェックリスト 24 項目）\n6. 6:00 公開\n\n> 5:00 までに 4 が終わらない場合は、切り戻す。'),
    ('infra', 'Wiki', None, 'daisuke', [80], '# インフラ保守\n\n- [[証明書の更新手順]]\n\n緊急時の連絡先は、共有フォルダの一覧を参照。'),
    ('infra', '証明書の更新手順', 'Wiki', 'daisuke', [79, 11],
     '# 証明書の更新手順\n\n1. 秘密鍵と CSR を作る\n2. 認証局に申請する（発行まで 2 営業日）\n3. 検証環境に適用し、期限を確認する\n4. 本番に適用する（平日 6:00〜7:00）\n5. 監視の期限日を更新する'),
]

QUERIES = [  # name, filters, columns, sort, group by
    ('期日を過ぎた未完了チケット', [('status_id', 'o', ['']), ('due_date', '<t-', ['1'])],
     ['project', 'status', 'priority', 'subject', 'assigned_to', 'due_date'], [('due_date', 'asc')], None),
    ('期日順（未完了）', [('status_id', 'o', [''])],
     ['tracker', 'status', 'priority', 'subject', 'assigned_to', 'due_date'], [('due_date', 'desc'), ('priority', 'desc')], None),
    ('担当者別（未完了）', [('status_id', 'o', [''])],
     ['project', 'status', 'priority', 'subject', 'due_date', 'done_ratio'], [('priority', 'desc')], 'assigned_to'),
    ('すべてのチケット（優先度順）', [('status_id', '*', [''])],
     ['tracker', 'status', 'priority', 'subject', 'assigned_to', 'due_date'], [('priority', 'desc'), ('updated_on', 'desc')], None),
]

MODULES = ['issue_tracking', 'time_tracking', 'news', 'documents', 'files', 'wiki', 'boards', 'calendar', 'gantt']


# ---- SQL ----------------------------------------------------------------------------------------

class Raw(str):
    """An SQL expression."""


def day(offset):
    """The date `offset` days from today; weekends move to the Friday before."""
    d = TODAY + dt.timedelta(days=offset)
    return d - dt.timedelta(days=max(0, d.weekday() - 4))


def moment(days_ago, seed):
    """A time in office hours (JST), given in UTC as Redmine stores it."""
    t = dt.datetime.combine(day(-days_ago), dt.time(9), JST) + dt.timedelta(minutes=(seed * 97) % 530, seconds=(seed * 37) % 60)
    return t.astimezone(dt.timezone.utc).replace(tzinfo=None)


def lit(v):
    if v is None:
        return 'null'
    if isinstance(v, Raw):
        return str(v)
    if isinstance(v, (int, float)):
        return repr(v)
    s = str(v).replace('\\', '\\\\').replace("'", "''").replace('\n', '\\n')
    return f"'{s}'"


def insert(table, **row):
    out.append(f"insert into {table} ({', '.join(row)}) values ({', '.join(lit(v) for v in row.values())});")


def uid(key):
    return None if key is None else USERS[key][0]


def priority(level):
    return Raw(f"(select id from enumerations where type = 'IssuePriority' and position_name = '{PRIORITIES[level]}')")


def query_filters(filters):
    s = '---\n'
    for field, op, values in filters:
        s += f'{field}:\n  :operator: "{op}"\n  :values:\n' + ''.join(f"  - '{v}'\n" for v in values)
    return s


out = []
out.append('set names utf8mb4;')
out.append("set session time_zone = '+00:00';")
out.append("set session sql_mode = 'STRICT_ALL_TABLES,NO_ZERO_DATE,NO_ZERO_IN_DATE';")
out.append('start transaction;')
out.append('-- stops here unless the database is new: no project, and the default data is there')
out.append('create temporary table ttkt_sample_guard (projects int check (projects = 0), priorities int check (priorities = 5));')
out.append("insert into ttkt_sample_guard select (select count(*) from projects), (select count(*) from enumerations where type = 'IssuePriority');")

# users
start = moment(120, 1)
for key, (id_, last, first, seen) in USERS.items():
    salt = hashlib.md5(f'sample-{key}'.encode()).hexdigest()
    hashed = hashlib.sha1((salt + hashlib.sha1(PASSWORD.encode()).hexdigest()).encode()).hexdigest()
    insert('users', id=id_, login=key, hashed_password=hashed, salt=salt, firstname=first, lastname=last, admin=0, status=1,
           language='ja', created_on=start, updated_on=start, type='User', mail_notification='only_my_events',
           last_login_on=moment(seen, id_), passwd_changed_on=start)
    insert('email_addresses', user_id=id_, address=f'{key}@example.com', is_default=1, notify=1, created_on=start, updated_on=start)
# Japanese name order
out.append("delete from settings where name = 'user_format';")
insert('settings', name='user_format', value='lastname_firstname', updated_on=start)

# projects (a nested set in the order of their names), members, modules, trackers, categories, versions
bounds, n = {}, 0


def walk(parent):
    global n
    for k in sorted((k for k, p in PROJECTS.items() if p[1] == parent), key=lambda k: PROJECTS[k][2]):
        n += 1
        left = n
        walk(k)
        n += 1
        bounds[k] = (left, n)


walk(None)
for key, (id_, parent, name, text, members) in PROJECTS.items():
    insert('projects', id=id_, name=name, description=text, homepage='', is_public=0,
           parent_id=PROJECTS[parent][0] if parent else None, created_on=start, updated_on=start, identifier=key, status=1,
           lft=bounds[key][0], rgt=bounds[key][1], inherit_members=0)
    for m in MODULES:
        insert('enabled_modules', project_id=id_, name=m)
    for tr in (BUG, FEATURE, SUPPORT):
        insert('projects_trackers', project_id=id_, tracker_id=tr)
    for user, role in members.items():
        insert('members', user_id=uid(user), project_id=id_, created_on=start, mail_notification=0)
        out.append(f'insert into member_roles (member_id, role_id) values (last_insert_id(), {role});')
    insert('wikis', id=id_, project_id=id_, start_page='Wiki', status=1)

category_ids = {}
for project, names in CATEGORIES.items():
    for name in names:
        category_ids[project, name] = len(category_ids) + 1
        insert('issue_categories', id=category_ids[project, name], project_id=PROJECTS[project][0], name=name)
version_ids = {}
for key, (project, name, text, due, status) in VERSIONS.items():
    version_ids[key] = len(version_ids) + 1
    insert('versions', id=version_ids[key], project_id=PROJECTS[project][0], name=name, description=text, effective_date=day(due),
           created_on=start, updated_on=start, status=status, sharing='none')

# issues: numbered in the order they were created
FIELDS = ('project', 'tracker', 'priority', 'subject', 'description', 'author', 'assignee', 'category', 'version', 'created',
          'start', 'due', 'hours', 'parent', 'notes')
issues = {}
for i, (key, values) in enumerate(ISSUES.items()):
    issue = dict(zip(FIELDS, values, strict=True))
    issue['at'] = moment(issue['created'], i + 1)
    issues[key] = issue
for number, key in enumerate(sorted(issues, key=lambda k: issues[k]['at']), 1):
    issues[key]['id'] = number


def refs(text):
    return None if text is None else re.sub(r'@@([\w-]+)@@', lambda m: str(issues[m[1]]['id']), text)


journals = []
for key, issue in issues.items():
    project = issue['project']
    for user in {issue['author'], issue['assignee'], *(note[1] for note in issue['notes'])} - {None}:
        if user not in PROJECTS[project][4]:
            raise ValueError(f'{key}: {user} is not a member of {project}')
    state = {'status_id': NEW, 'done_ratio': 0, 'assigned_to_id': uid(issue['assignee'])}
    at, closed = issue['at'], None
    for j, (ago, user, text, changes) in enumerate(issue['notes']):
        at = max(at + dt.timedelta(minutes=23), moment(ago, issue['id'] * 5 + j))
        details = []
        for attr, value in changes.items():
            value = uid(value) if attr == 'assigned_to_id' else value
            details.append((attr, state[attr], value))
            state[attr] = value
        if 'status_id' in changes:
            closed = at if state['status_id'] in (CLOSED, REJECTED) else None
        journals.append((at, issue['id'], uid(user), refs(text), details))
    issue.update(state=state, updated=at, closed=closed, start=None if issue['start'] is None else day(issue['start']),
                 due=None if issue['due'] is None else day(issue['due']))

children = {}
for key, issue in issues.items():
    if issue['parent']:
        children.setdefault(issue['parent'], []).append(key)
for parent, keys in children.items():
    # what Redmine derives from the subtasks: dates, priority (the open ones') and % done
    p, kids = issues[parent], sorted((issues[k] for k in keys), key=lambda c: c['id'])
    if p['at'] > kids[0]['at']:
        raise ValueError(f'{parent}: created after its subtask')
    p['start'], p['due'] = min(c['start'] for c in kids), max(c['due'] for c in kids)
    p['priority'] = max([c['priority'] for c in kids if not c['closed']] or [p['priority']])
    total = sum(c['hours'] for c in kids)
    p['state']['done_ratio'] = int(sum(c['hours'] * (100 if c['closed'] else c['state']['done_ratio']) for c in kids) / total)
    p['lft'], p['rgt'] = 1, 2 * len(kids) + 2
    for i, c in enumerate(kids):
        c['lft'], c['rgt'] = 2 * i + 2, 2 * i + 3

for key, issue in sorted(issues.items(), key=lambda e: e[1]['id']):
    parent = issues[issue['parent']]['id'] if issue['parent'] else None
    project = issue['project']
    insert('issues', id=issue['id'], tracker_id=issue['tracker'], project_id=PROJECTS[project][0], subject=issue['subject'],
           description=refs(issue['description']), due_date=issue['due'],
           category_id=category_ids[project, issue['category']] if issue['category'] else None,
           status_id=issue['state']['status_id'], assigned_to_id=issue['state']['assigned_to_id'], priority_id=priority(issue['priority']),
           fixed_version_id=version_ids[issue['version']] if issue['version'] else None, author_id=uid(issue['author']),
           lock_version=len(issue['notes']), created_on=issue['at'], updated_on=issue['updated'], start_date=issue['start'],
           done_ratio=issue['state']['done_ratio'], estimated_hours=issue['hours'], parent_id=parent, root_id=parent or issue['id'],
           lft=issue.get('lft', 1), rgt=issue.get('rgt', 2), is_private=0, closed_on=issue['closed'])
for id_, (at, issue_id, user, text, details) in enumerate(sorted(journals, key=lambda j: j[:2]), 1):
    insert('journals', id=id_, journalized_id=issue_id, journalized_type='Issue', user_id=user, notes=text or '', created_on=at,
           updated_on=at, private_notes=0)
    for attr, old, new in details:
        insert('journal_details', journal_id=id_, property='attr', prop_key=attr, old_value=old if old is None else str(old), value=str(new))

for a, b, kind in RELATIONS:
    insert('issue_relations', issue_from_id=issues[a]['id'], issue_to_id=issues[b]['id'], relation_type=kind)
for key, user in WATCHERS:
    insert('watchers', watchable_type='Issue', watchable_id=issues[key]['id'], user_id=uid(user))
for i, (key, ago, user, hours, activity, comment) in enumerate(TIMES):
    d, at = day(-ago), moment(ago, i + 11)
    insert('time_entries', project_id=PROJECTS[issues[key]['project']][0], author_id=uid(user), user_id=uid(user), issue_id=issues[key]['id'],
           hours=hours, comments=comment, spent_on=d, tyear=d.isocalendar()[0], tmonth=d.month, tweek=d.isocalendar()[1], created_on=at, updated_on=at,
           activity_id=Raw(f"(select id from enumerations where type = 'TimeEntryActivity' order by position limit 1 offset {activity})"))

for i, (project, ago, user, title, summary, text) in enumerate(NEWS):
    insert('news', project_id=PROJECTS[project][0], title=title, summary=summary, description=text, author_id=uid(user),
           created_on=moment(ago, i + 5), comments_count=0)

pages = {}
for i, (project, title, parent, user, versions, text) in enumerate(WIKI, 1):
    pages[project, title] = i
    insert('wiki_pages', id=i, wiki_id=PROJECTS[project][0], title=title, created_on=moment(versions[0], i), protected=0,
           parent_id=pages[project, parent] if parent else None)
    insert('wiki_contents', id=i, page_id=i, author_id=uid(user), text=refs(text), comments='', updated_on=moment(versions[-1], i),
           version=len(versions))
    for v, ago in enumerate(versions, 1):
        # an earlier version: without its last paragraph
        data = refs(text) if v == len(versions) else refs(text).rsplit('\n\n', 1)[0]
        insert('wiki_content_versions', wiki_content_id=i, page_id=i, author_id=uid(user), data=data, compression='',
               comments='' if v == 1 else '内容を追加', updated_on=moment(ago, i), version=v)

for name, filters, columns, sort, group in QUERIES:
    insert('queries', project_id=None, name=name, filters=query_filters(filters), user_id=uid('taro'),
           column_names='---\n' + ''.join(f'- :{c}\n' for c in columns), sort_criteria='---\n' + ''.join(f'- - {c}\n  - {d}\n' for c, d in sort),
           group_by=group, type='IssueQuery', visibility=2)
out.append('commit;')

io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', newline='\n').write('\n'.join(out) + '\n')
