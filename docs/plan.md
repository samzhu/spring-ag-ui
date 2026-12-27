# 開發計畫與驗收狀態

本頁依 M0–M6 驗收定義記錄目前結果。2026-12-27 增加本機 Maven publication、獨立 POM consumer 和 M6 logging/observation 工作。M0–M5 達到各自列出的協定與建置範圍；M6 完成狀態以本輪完整驗收結果為準。M5 僅涵蓋本專案明確宣稱的文字 producer、event-level wire consumer helper 和 JSON forwarding helper。這不代表完整 AG-UI 1.0 producer、consumer 或 proxy 符合性。正式版為 `1.0.0`，本機 Maven repository 座標為 `io.github.samzhu:agui:1.0.0` 和 `io.github.samzhu:agui-mvc-starter:1.0.0`；本機驗收不代表外部發布。2026-12-28 完整驗收執行 102 個 JUnit tests，索引檢查涵蓋 81 個檔案；歷史研究頁的數據不代表本輪結果。

## 里程碑狀態

| 里程碑 | 狀態 | 已驗收內容 | 仍未驗證的範圍 |
| --- | --- | --- | --- |
| M0 無憑證建置 | 通過 | 本輪完整驗收執行 `clean test`，`check` 包含 JAR 邊界、Maven publication 檢查、獨立 POM consumer 和 composite consumer。測試總數見下方本輪結果。 | 本機 publication 不代表外部發布。 |
| M1 純 Java 核心 | 通過，限目前核心能力 | 不依賴 Spring 和 Jackson 的 event model、JSON codec、`Flow.Publisher` 文字 producer、正常與錯誤 run、sequence 與版本 helper 都在完整測試中執行。 | 這不是所有 AG-UI producer 功能的實作，也不是完整 producer conformance 宣告。 |
| M2 MVC SSE | 通過，限本機 servlet 測試範圍 | 自訂 producer 可透過 HTTP POST 串流；本機 demo 實際回傳五個有序 SSE event frames。測試涵蓋首幀、錯誤、UTF-8、heartbeat 和斷線取消。先前暫存副本另有 30 分鐘 producer timeout 實驗，細節和限制見[技術基線](research/stack.md)。 | 未測多種 servlet container、部署代理逾時或高併發負載。 |
| M3 Boot 自動設定 | 通過，限目前本機 POM、composite、Maven 3.10.3 CLI 和 mock ChatModel | Spring context 測試涵蓋 MVC 條件、bean 覆寫和選用 Spring AI 類別。HTTP 測試使用 mock `ChatModel` 建立 `ChatClient` bean，經真正 auto-configuration POST `/agent` 並收到完整 run。`check` 透過本機 POM consumer 和 composite consumer 各編譯 core、啟動 starter app，並 POST `/agent`。獨立 Maven 3.10.3 CLI 以單一 starter dependency 執行 `clean package` 和 `exec:java`。 | 未驗證其他 Gradle 或 Maven 版本、外部 repository。 |
| M4 Spring AI adapter | 通過，限文字 adapter 與目前案例 | 使用 mock `ChatModel` 和 `ChatClient` 的測試涵蓋文字輸出、錯誤、需求量、取消與重訂閱。另以 Spring AI 2.1.1 `OpenAiChatModel`、`ChatClient` 和 MVC auto-configuration 經 `/agent` 連本機 OpenAI HTTP mock；UTF-8 和多輪 fixture 逐筆比對原始 request/response bytes，再重播原始 `/agent` request。2026-12-27 的 OA1227-REAL 以真實 OpenAI provider 完成兩筆合成請求，核對並保存原始 SSE fixture，細節見[OpenAI HTTP 錄製研究](research/openai-http-recording.md)。 | 未驗證其他模型、錯誤 response 和工具呼叫；工具呼叫不在 adapter 支援範圍。 |
| M5 AG-UI 1.0 相容性 | 通過，限明確宣稱的角色及本頁所列案例 | 官方 schema event fixture、文字 producer 的適用規則、consumer wire sanitation、未知 closed string enum 的遞迴移除、malformed known value 拒絕、版本處理、未翻譯保留和翻譯轉送不改 lifecycle identity/outcome 都有測試證據；矩陣列出每個角色和限制。這不是完整 AG-UI 1.0 producer、consumer 或 proxy 符合性宣告。 | 未實作 SSE consumer、跨事件 consumer lifecycle、完整 UI consumer 或 HTTP proxy。`RunForwarder` 不能證明 callback 外部未重排來源，呼叫端要提供完整且已排序的 run；helper 不驗證跨事件 lifecycle 完整性。 |
| M6 Logging 與 Observation | 通過，限目前 MVC starter 與測試範圍 | MVC starter 使用 SLF4J 2 和可選 Micrometer Observation。HTTP 測試以 `SimpleMeterRegistry` 與 `DefaultMeterObservationHandler` 驗證真實 timer count 和固定 outcome tags；capture logs 驗證敏感值反例、timeout 最終 TRACE 序號和 DEBUG event 數。另驗證 parent association、MVC/virtual scope 關閉、取消後 trailing `RUN_ERROR`、producer/model/protocol/startup fault、timeout、client disconnect、多 registry 無 primary、輸出與取消雙重故障的 primary/first secondary，以及取消故障優先於先前 success 的 Observation outcome。Spring AI 測試驗證失敗後真正重訂閱的事件、run identity 和隔離狀態。 | 真實 provider 的 observation、tracing exporter、其他 servlet container、代理與負載未驗證。Reactor operator 和自訂非同步 publisher signal thread 的 context 傳遞界線見[Observation 研究](research/observability.md)。 |

尚未支援的 tool calls、reasoning、state/activity events、subagent orchestration 和 interrupt/resume 是產品功能範圍，不會單獨阻擋只輸出文字 run 的 producer 驗收。其適用條件和實作限制見[協定研究](research/protocol.md)。

## 重跑驗收

從專案根目錄執行無金鑰完整建置與索引檢查：

```sh
env -u OPENAI_API_KEY ./gradlew --no-daemon clean test check build javadoc mvcStarterJavadoc --warning-mode all
python3 scripts/index.py --check
```

`clean test` 執行測試；根測試保留 `AguiApplicationTests.contextLoads()`，並從 `src/demo/java` 載入 demo application。`check` 也檢查 JAR 邊界、Maven POM、sources/Javadoc JAR、獨立 POM consumer 和 composite consumer。索引檢查不會寫入文件。2026-12-27 本輪完整驗收為 14 份 JUnit XML、102 tests、0 failures、0 errors、0 skipped。獨立暫存副本以 `@RepeatedTest(100)` 重跑 `AguiObservationTests`，100 tests、0 failures、0 errors、0 skipped。`python3 scripts/index.py --check` 通過 83 個索引檔案與 Markdown 本機連結。

## 2026-12-27 demo 最終驗收

最後一次 `clean` 後執行指定 Gradle 完整驗收，再以 `env -u OPENAI_API_KEY ./gradlew --no-daemon runDemo --args='--server.port=18080'` 從本機 Maven repository 啟動獨立 demo，並以選用 Playwright 1.66.1 腳本操作桌面和手機頁面。腳本實際送出六個 `/agent` POST。預設輸入逐幀顯示七個有序 event，並核對三個 delta；複製 request 和 event JSON 時注入剪貼簿拒絕並檢查已選取的手動複製內容。另驗證清空保留草稿且停用舊 request 複製、合成 IME Enter 不送出、停止慢速串流、停止後重跑、多位元輸入回顯、錯誤終止時停止按鈕隱藏，以及 390px 手機視窗無水平溢位。桌面畫面為 1366px，手機畫面為 390px；檔案存於 `build/previews/desktop.png` 和 `build/previews/mobile.png`。

Playwright 用合成鍵盤事件驗證 IME 防護，沒有用作業系統的實際注音或其他 IME 產生候選字；剪貼簿拒絕由測試注入，未驗證真實權限提示。瀏覽器驗收使用本機 Chromium，未涵蓋其他瀏覽器。demo 回應是依輸入組成的本機說明文字，沒有連線模型服務。可重跑步驟與官方文件見[技術基線](research/stack.md#demo-瀏覽器驗收)。

## 2026-12-27 package publication 驗收

本次實作將本機 `build/repository` 作為唯一發布目標。Maven 座標為 `io.github.samzhu:agui:0.0.1-SNAPSHOT` 和 `io.github.samzhu:agui-mvc-starter:0.0.1-SNAPSHOT`。Core POM 無 Spring dependency；starter POM 傳遞 core、Boot MVC starter 和 Jackson，不傳遞 Spring AI。兩個一般 JAR 都附 sources 和 Javadoc。

`check` 發布後執行獨立 Gradle consumer，透過 `mavenPom()` 和 `ignoreGradleMetadataRedirection()` 讀取 POM。Gradle POM consumer 分別編譯 core consumer 和 starter consumer，檢查 runtime graph 不含 Spring AI，並實際 POST `/agent`。Apache Maven CLI consumer 只直接宣告 starter 座標，重用 starter consumer 的 Java 驗證程式。Composite consumer 保留 `includeBuild` 和 starter capability 驗證，並實際 POST `/agent`。`runDemo` 從本機 repository 啟動獨立 demo build。

此段記錄 2026-12-27 package publication 驗收：當時 12 份 XML 有 85 tests，Maven build output 使用系統暫存目錄。其後 Maven POM 將 output 移至 `build/maven-consumer`；12 月 27 日該輪完整測試為 86 tests，Maven 3.10.3 和索引結果記於當時的[技術基線](research/stack.md#gradle-wrapper-maven-cli-與依賴管理)。該輪以官方 SHA-512 驗證 Maven 3.10.3，使用 repository 內獨立 settings 和 local repository 執行 `clean package` 及 `exec:java`；兩者成功並 POST 收到五個 event，沒有讀寫 `~/.m2`。本頁上方列出 2026-12-28 最新驗收結果。尚未驗證正式發布、外部 Maven repository、離線環境、其他 Gradle 或 Maven 版本，以及 Windows Wrapper 分支。

## 2026-12-28 1.0.0 收尾

本輪將 Gradle 專案版本與獨立 POM consumer 更新為 `1.0.0`，並將 README 範例和本頁現行座標同步更新。`verifyMavenPublications` 對正式版直接檢查固定版本產物，對 `-SNAPSHOT` 版本仍讀取 Maven snapshot metadata；本輪實際驗證正式版 core 與 MVC starter 的一般、sources 和 Javadoc JAR。產物位於本機 `build/repository`；沒有外部發布證據。

從乾淨的 `git checkout-index` 暫存副本，以隔離 Gradle user home 執行 `env -u OPENAI_API_KEY GRADLE_USER_HOME="$PWD/.gradle-user-home-isolated" ./gradlew --no-daemon clean test check build javadoc mvcStarterJavadoc --warning-mode all`。Gradle 9.9.4 和 Java 25.0.1 執行成功。JUnit 共 102 tests、14 suites，failures、errors 和 skipped 均為 0。`check` 通過 JAR 邊界與 Maven publication 驗證；獨立 POM consumer 和 composite consumer 的 HTTP POST 都回 HTTP 200，各收到 5 個有序 SSE frames。Core 和 MVC starter 各產生一般、sources、Javadoc JAR，以及 `1.0.0` POM。接著執行 `python3 -B scripts/openai-record-proxy-test.py`，5 tests 通過。原工作樹執行 `python3 scripts/index.py --check`，通過 81 個索引檔案與 Markdown 本機連結檢查。尚未驗證外部 Maven 發布、其他 Gradle 或 Maven 版本、其他 servlet container、部署代理、高併發和 Windows Wrapper 執行分支。

## 2026-12-27 冷啟動交接歷史

M0–M5 已在本頁列出的範圍通過。實作涵蓋純 Java 核心、MVC SSE、Boot 自動設定、Spring AI 文字 adapter、本機 Maven publication、獨立 Maven POM consumer、本機套件 demo 與 AG-UI 1.0 wire helper。完整驗收命令、測試數量、產物和限制以本頁與[技術基線](research/stack.md)為準。

本次工作變更包含 `build.gradle`；`src/` 下核心、MVC starter、測試、demo 和 composite consumer；`README.md`；`docs/` 下研究、架構、計畫和索引；Stream Source probe script；新增 `.audit/` 紀錄及 `.agents/skills/herdr-lead/SKILL.md`。`settings.gradle`、Gradle Wrapper、`scripts/index.py`、`.gitattributes`、`.gitignore`、`AGENTS.md` 和 `HELP.md` 是原有檔案，不列為本次變更。另移除已由 `src/consumer-check` 取代且無程式引用的 `src/externalConsumer/.../ExternalConsumerVerification.java`。

在 2026-12-27 冷啟動交接記錄所述的 checkout 狀態中，只有 `LICENSE` 已追蹤。工作區變更當時尚未 commit 或 push。根目錄 `AGENTS.md` 對 `contextLoads()` 的失敗描述是歷史基線；該輪 XML 有實際結果，沒有修改 `AGENTS.md` 或 `HELP.md`。發佈方式、專案改名與模組拆分仍是提案，見[決策索引](decisions/README.md)。

此段是較早的 2026-12-27 冷啟動交接記錄。後續 package publication 驗收取代了當時的 composite-only consumer 狀態。未驗證範圍包括真實模型 provider、發佈後 metadata、其他 Gradle 版本和 servlet container、部署代理與高併發、完整 SSE consumer、HTTP proxy，以及 Windows Wrapper 分支。M5 也不驗證所有 schema 欄位值組合；`RunForwarder` 不檢查跨事件 lifecycle 完整性。

## M5 完成條件

M5 的相容性判定以 AG-UI 1.0 schema 和行為規範為準，不以 SDK 行為代替規範。對每個明確宣稱的 producer、consumer 或 forwarding 角色，先列適用 MUST 和 MUST NOT，再用可重跑案例提供證據。若要新增完整 SSE consumer 或 HTTP proxy 的支援宣告，再依該角色補足對應規則和案例。現有角色、證據與邊界列在[協定矩陣](research/protocol.md)。

## 版本與決策

專案選用版本、解析結果和官方版本文件見[技術基線](research/stack.md)。本計畫不把觀察到的官方新版本當升級依據。發佈方式、專案改名和模組拆分仍是提案，見[決策索引](decisions/README.md)。
