# tamacat-tickets ドキュメント

Redmine 7.0 とデータ互換のある課題管理 Web アプリケーション（Java、Spring 不使用、低依存）。

> tamacat-tickets は Redmine プロジェクトとは関係のない非公式のソフトウェアです。

| ドキュメント | 内容 |
|---|---|
| [DESIGN.md](DESIGN.md) | 設計書（目的、技術スタック、アーキテクチャ、互換性の方針、主要機能、セキュリティ、運用、テスト） |
| [COMPATIBILITY.md](COMPATIBILITY.md) | Redmine 7.0.3 で確認したデータ互換仕様（保存形式、YAML、認証、ネストセット、ジャーナル、添付、Wiki、REST API） |
| [ROADMAP.md](ROADMAP.md) | 段階的な実装計画（P0 基盤 → P1 MVP → P2 チーム利用 → P3 置き換え → P4 連携） |
| [OPERATIONS.md](OPERATIONS.md) | 運用ガイド（Redmine からの切り替え、Redmine への戻し） |
| [SECURITY.md](SECURITY.md) | セキュリティ診断の結果 |
| [LOADTEST.md](LOADTEST.md) | 負荷試験の結果（Redmine 7.0.3 との比較） |
| [ISSUES.md](ISSUES.md) | 未決事項と決定事項 |
| [reference/](reference/README.md) | 検証用 Redmine 7.0.3 環境の作り方、スキーマ DDL、`schema_migrations` 一覧 |

参考にした実装: [tamacat-monitor](https://github.com/tamacat/tamacat-monitor)（技術スタック、DAO、認証・パスキー、Cloudscape UI、コンテナ構成）
