# 技術決策

本目錄記錄會影響協定符合性、依賴方向、公開 API、相容版本或維護成本的提案。每份紀錄標註狀態與日期。提案須附官方文件或原始碼連結、版本、可重現命令與結果；未實測的內容標為未驗證。只有證據足以回答問題時才採納，否則保留現況並列出下一個研究任務。

## 文件導覽

階段順序與驗收見[開發計畫](../plan.md)，依賴方向見[架構與邊界](../architecture.md)。

## 提案：採用 AG-UI 1.0 核心

狀態：提案。原提案背景（2026-12-25）：尚未實作。2026-12-27 已有 M1 核心與 M5 限定角色驗收證據，見[開發計畫](../plan.md)及[協定研究](../research/protocol.md)。

範圍：依 [AG-UI 1.0 規格](https://docs.ag-ui.com/spec/1.0)與其 JSON Schema 定義 Java 核心。M1 先驗證 producer 的正常與錯誤文字 run；M5 才逐項列出並驗收所有宣稱角色的適用 MUST/MUST NOT。核心不依賴 Spring 或 A2UI。完整相容性驗收通過前，不宣稱符合 AG-UI 1.0。

理由：規格將事件結構交由 Schema、行為交由正文，並依實作者角色判定符合性。Versioning 規定 consumer 必須承受未知事件、欄位與 union member，格式錯誤的已知值則失敗。未翻譯的轉送者保留原 producer 的版本聲明；翻譯者聲明輸出內容的版本，且丟失有意義內容時必須警告。見 [Versioning and Compatibility](https://docs.ag-ui.com/spec/1.0/basic/versioning)。A2UI 是獨立 UI 規格，加入核心會擴大依賴和相容性範圍。

剩餘限制：M5 只涵蓋已宣稱的文字 producer、event-level wire consumer helper 和 JSON forwarding helper，不代表完整 producer、consumer 或 proxy 符合性。Schema 欄位組合未窮舉；完整 SSE consumer、跨事件 lifecycle 和 HTTP proxy 尚未實作。

## 提案：先採 Spring MVC SSE，再加入 optional 整合

狀態：提案。原提案背景（2026-12-25）：各整合階段尚未實作。2026-12-27 已有 M2 MVC SSE、M3 Boot 自動設定和 M4 Spring AI mock provider 驗收證據，見[開發計畫](../plan.md)及[技術基線](../research/stack.md)。

範圍：M2 提供 MVC SSE；M3 加 Boot 自動設定；M4 才加 Spring AI adapter。Core 不帶 Spring 依賴，AI 整合不成為 MVC 或核心的必要依賴。

理由：Spring MVC 支援以 `text/event-stream` 回傳多值串流，但回應寫入仍可能阻塞。M2 必須以控制閘門測試證明第一個事件在工作完成前已送達。Spring AI 的串流型態及 provider 條件須按解析版本確認。分階段可獨立測試協定、傳輸和模型轉換。

剩餘限制：驗收限本機 servlet、embedded Tomcat 和 mock provider。真實 provider、其他 servlet container、部署代理和高併發尚未驗證；工具呼叫不在 adapter 支援範圍。

## 決策紀錄模板

```markdown
# 提案：<具體決定>

狀態：提案 | 已採納 | 已否決 | 已取代。日期：YYYY-MM-DD。

## 問題
說明要做的決定與限制。

## 提案
列出變更範圍及明確不處理的項目。

## 證據
- 官方文件或原始碼 URL，適用版本。
- 命令：`...`
- 結果：實際輸出或觀察。未驗證項目明列。

## 取捨
說明候選方案、成本、相容性和安全影響。

## 驗收與後續
列出可重現的驗收條件、負責階段與相關決策連結。
```
