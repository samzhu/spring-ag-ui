# 專案索引

從任務入口找到 Spring AG-UI 的操作方式、架構說明、驗收狀態和研究證據。公開入口是[專案 README](../README.md)。

| 任務 | 文件 |
| --- | --- |
| 啟動 demo、呼叫 SSE endpoint 或在本機 checkout 中選用 core 和 MVC starter | [README](../README.md) |
| 查看 1.0.0 版本變更 | [變更記錄](../CHANGELOG.md) |
| 查看 M0–M6 驗收、冷啟動交接、重跑指令與缺口 | [開發計畫](plan.md) |
| 了解目前依賴方向、SSE 流程和 Boot 條件 | [架構與整合邊界](architecture.md) |
| 查 AG-UI 1.0 producer、consumer、forwarding 義務和證據 | [協定研究](research/protocol.md) |
| 查專案選用版本、Gradle 解析版本和官方文件來源 | [技術基線](research/stack.md) |
| 查 Spring AI OpenAI HTTP 錄製、可讀 fixture、loopback proxy 和官方模型限制 | [OpenAI HTTP 錄製研究](research/openai-http-recording.md) |
| 查 M6 SLF4J 日誌、Micrometer Observation、版本研究和傳遞限制 | [Logging 與 Observation 研究](research/observability.md) |
| 查 Stream Source 隔離實驗 | [Stream Source 研究](research/stream-source.md)、[probe script](../scripts/stream-source-probe.sh) |
| 選用瀏覽器驗收 demo 的串流與互動 | [Playwright 測試步驟](../README.md#驗證與文件)、[測試腳本](../scripts/demo-playwright.cjs)、[官方依據與限制](research/stack.md#demo-瀏覽器驗收) |
| 查看技術決策提案 | [決策索引](decisions/README.md) |
| 瀏覽程式、測試、build 設定與官方 schema 副本 | [Java 與測試](../src/main/java/io/github/samzhu/agui/core/RunProducer.java)、[MVC controller](../src/mvcStarter/java/io/github/samzhu/agui/mvc/AguiSseController.java)、[Boot auto-configuration](../src/mvcStarter/java/io/github/samzhu/agui/autoconfigure/AguiAutoConfiguration.java)、[Gradle build](../build.gradle)、[AG-UI schema](../src/mvcStarter/resources/ag-ui/schema-1.0.json) |
| 查看索引檢查方式 | [scripts/index.py](../scripts/index.py) |

## 維護索引

新增、移動或刪除文件時，手動更新本頁任務表。從專案根目錄執行 `python3 scripts/index.py` 可列出 Git 已追蹤和未忽略的未追蹤檔案。這個命令不會寫檔。

執行 `python3 scripts/index.py --check` 可檢查一般行內 Markdown 本機連結及 `docs/` 文件是否列在本頁。檢查命令也不會修改索引。

腳本以 `git ls-files -co --exclude-standard -z` 列出檔案，再排除 `.DS_Store`、`build/`、`.gradle/` 和常見憑證檔名。Git 忽略的未追蹤檔案不會列出。預設輸出是即時清單，不會建立快照。

`--check` 支援反斜線跳脫、尖括號目標、含空白路徑、查詢字串和錨點。它略過 fenced code、外部 URL 和純錨點；不檢查錨點是否對應標題，也不解析參考式連結或 HTML。相對目標必須存在且留在專案目錄內。除了本頁以外的 `docs/` Markdown 文件都要由本頁直接連結。

本頁只負責導覽。版本和建置結果以[技術基線](research/stack.md)為準，協定義務以[規格研究](research/protocol.md)為準，里程碑狀態以[開發計畫](plan.md)為準。
