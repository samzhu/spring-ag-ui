# 貢獻指引

## 目標與範圍

以 Java 實作精簡的 AG-UI 1.0 producer protocol，整合 Spring Boot 與 Spring AI。讓協定行為不依賴 Spring adapter，並讓每個里程碑都能直接測試。依 AG-UI 1.0 規範中適用於本專案角色的要求實作。A2UI 是獨立專案，不是必要依賴。

公開入口是 `README.md`。由維護者手動更新 `docs/README.md` 索引。`python3 scripts/index.py` 只列出可索引檔案，`python3 scripts/index.py --check` 只檢查連結與索引涵蓋範圍；兩個命令都不寫入檔案。沒有證據時，不要宣稱里程碑完成或已發布。

## 設計前先研究

1. 閱讀 `README.md`、`docs/README.md`、相關程式與測試、`build.gradle`、`gradle/wrapper/gradle-wrapper.properties` 和 `LICENSE`。
2. 查明建置宣告版本與 Gradle 實際解析版本。把查詢指令和結果記在相關研究文件。
3. 先讀官方的版本文件、發行說明與遷移指南。行為仍不明時，再查該版本原始碼或 Javadoc。於 `docs/research/` 記錄查閱日期、版本、來源 URL、決定、證據與限制。
4. 區分目前觀察到的版本與專案選用版本。沒有相容性證據時，不升級依賴。
5. 依 AG-UI 1.0 行為規範與 JSON Schema 實作 producer 義務。檢查事件順序、run lifecycle、錯誤輸入、串流終止與向前相容性。不要以 SDK 行為取代規範。

## 實作與驗收

讓協定模型與序列化可在不依賴 Spring 時使用。只加入目前里程碑需要的功能。程式識別字使用英文；開發文件、Javadoc、註解與應用程式日誌使用繁體中文。保留協定與 API 原名。

依 `docs/plan.md` 順序工作。M0 讓建置與測試不依賴憑證。M1 實作可測試的最小 AG-UI 1.0 核心。M2 加入 MVC SSE。M3 加入 Spring Boot 自動設定。M4 整合 Spring AI。M5 依 1.0 schema 與行為規範驗收相容性。發行方式、專案改名與模組拆分待證據充分後再決定；`docs/decisions/README.md` 目前列的是提案，不是已接受決策。

從專案根目錄使用 Gradle Wrapper。`testClasses` 只證明編譯成功；完整測試聲明需要 `clean test`。不得跳過測試，也不得把編譯成功寫成測試通過。`README.md` 記錄了目前 `contextLoads()` 因缺少 OpenAI 憑證而失敗。調查時不得隱藏失敗或要求開發者提供個人憑證。

## 憑證與工作區

不得提交 API key、密碼、token 或其他憑證。不要把憑證寫入文件、設定、測試輸出或日誌。保留使用者既有及未提交的變更；不要覆寫或清理不屬於本次工作的檔案。未經明確要求，不要自行 commit 或 push。

## 文件與交接

新增、改名或刪除索引文件時，同步更新 `docs/README.md`。每份文件聚焦單一主題，以連結引用細節，不重複其他頁面的技術表。決策穩定後才更新 `docs/decisions/README.md`；尚未決定的事項要保留為提案。

交接時指向 `docs/README.md`，說明 `docs/plan.md` 的目前里程碑，並列出變更檔案、執行指令、結果、證據 URL 與未驗證事項。不要依賴聊天記錄、特定電腦、外部服務或特定 AI 工具。
