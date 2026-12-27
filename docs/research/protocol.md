# AG-UI 1.0 protocol research and evidence

查核日期：2026-12-27。本頁依 AG-UI 1.0 schema 和行為規格記錄本專案宣稱的範圍與證據。Schema 決定 JSON 形狀，規格正文決定事件順序、run lifecycle、錯誤處理和向前相容性。此處不以 SDK 行為取代規範。

## 角色範圍

[AG-UI 1.0 規格首頁](https://docs.ag-ui.com/spec/1.0)依角色區分 producer、consumer 和轉送情境。Producer 對 run lifecycle 必須負責；其他 event family 在 producer 有該類資料要表達時才適用。Consumer 必須接受 schema 定義的 event union，並依 processing 規則處理未知資料和錯誤的已知欄位。

本專案提供文字 `RunProducer`、MVC SSE producer endpoint、event-level wire consumer helper 和 JSON forwarding helper。M5 對這些明確宣稱的角色已有規格矩陣和測試證據。專案沒有宣稱完整 SSE consumer、跨事件 consumer lifecycle 或 HTTP proxy，也不以 helper 測試推論完整 SDK 或完整角色符合性。

## Producer 與 HTTP SSE

| 規範 | 本專案行為 | 證據與限制 |
| --- | --- | --- |
| [Lifecycle](https://docs.ag-ui.com/spec/1.0/events/lifecycle) | 文字 run 依序送 `RUN_STARTED`、文字訊息事件與 `RUN_FINISHED`。失敗以 `RUN_ERROR` 終止；錯誤可在 start 前出現，也可在 finish 後報告延遲失敗。 | core sequence tests 和 HTTP tests 驗證正常、錯誤及自訂 producer 的違序處理。此行為涵蓋目前可表達的 run 和文字事件。 |
| [Run identity](https://docs.ag-ui.com/spec/1.0/basic/run-input)、[Lifecycle](https://docs.ag-ui.com/spec/1.0/events/lifecycle) | `RUN_STARTED` 與 `RUN_FINISHED` 以輸入中的 `threadId` 和 `runId` 識別同一 run。新訊息 id 不與 input history 撞號。 | core producer、identity 和 HTTP sequence 測試涵蓋目前輸出路徑。 |
| [Versioning](https://docs.ag-ui.com/spec/1.0/basic/versioning) | Producer 在 `RUN_STARTED` 宣告自己的 `protocolVersion`，不沿用 input version。HTTP boundary 接受可解析的較新 minor、對無法解析的版本記 warning，並可在 stream 開始前拒絕 unsupported major。版本段以任意精度整數比較。 | 純 Java version tests 和 HTTP tests 驗證比較與 boundary 行為。 |
| [Run input](https://docs.ag-ui.com/spec/1.0/basic/run-input)、[Message schema](https://docs.ag-ui.com/spec/1.0/schema#message) | HTTP boundary 檢查已知欄位型別。未知 closed-object 欄位會移除並 warning；未知或無法使用的 content part 會按 sanitation 規則處理，不因單一不可用 part 直接拒絕整個 run。 | Wire tests 驗證 role、data、URL、opaque file reference、tools、context、resume、state 和 forwarded properties 的已測形狀。Spring AI adapter 只轉換可用文字；沒有把每種輸入欄位都映射到 ChatClient。 |
| [HTTP SSE request](https://docs.ag-ui.com/spec/1.0/basic/transports/http-sse) | Endpoint 接受 JSON POST，輸出 `text/event-stream`。malformed known input 在 stream 開始前回 HTTP 400。 | 本機 HTTP tests 和本輪 README demo 的合法請求、錯誤 input 實跑。Accept negotiation 的完整變體未驗。 |
| [HTTP SSE response](https://docs.ag-ui.com/spec/1.0/basic/transports/http-sse)、[Transport contract](https://docs.ag-ui.com/spec/1.0/basic/transports) | 每個 `data:` frame 含一個完整 JSON event，使用 UTF-8 和 LF。controller flush frame，保留 producer event 順序。Producer failure 發生在 HTTP response 開始後時，以 `RUN_ERROR` 事件呈現。 | HTTP tests 驗證 UTF-8、frame 邊界、順序、長串流、producer error 和完成。README demo 在隨機 port 實際回傳五個 event frames。 |
| [Cancellation and heartbeat](https://docs.ag-ui.com/spec/1.0/basic/transports/http-sse) | SSE comment heartbeat 預設每 15 秒寫入。寫入失敗時 controller 取消上游 subscription。`agui.sse.timeout` 預設 30 分鐘，是單次 stream 的絕對時間上限。 | HTTP tests 驗 heartbeat 和 disconnect cancellation。尚未測多種 servlet container、部署代理 timeout 或高負載。 |

`RUN_FINISHED` 不可留下尚未關閉的文字訊息。`RUN_ERROR` 可在訊息未關閉時結束失敗 run；失敗時不補造 `TEXT_MESSAGE_END`。Producer publisher 完成但沒有 terminal event 時，controller 送 `RUN_ERROR`，不把 EOF 當成功。HTTP write failure 會取消上游，不會合成 `RUN_FINISHED`。

`CancelledOutcome` 表示 producer 確認 run 因非失敗原因停止。它不代表 consumer 取消 subscription 或關閉 HTTP 連線，因為 producer 此時無法保證再送出 outcome。協定細節依 [lifecycle](https://docs.ag-ui.com/spec/1.0/events/lifecycle) 和 [HTTP SSE binding](https://docs.ag-ui.com/spec/1.0/basic/transports/http-sse)。

## 只有有資料時才適用的 producer 功能

[Event family index](https://docs.ag-ui.com/spec/1.0/events) 定義 run lifecycle 以外的事件類型。下表列出本專案目前不產生的內容及其觸發條件。缺少這些產品能力不會單獨阻擋文字 run 的 producer 驗收。

| Event family | 有對應資料時的義務 | 本專案範圍 |
| --- | --- | --- |
| Steps | 成對遵守 step lifecycle，run 結束前關閉已開啟的 step。 | 目前 producer 沒有 step 資料。 |
| Tool calls | 遵守 tool-call start/args/end 或 chunk pattern，不要求 run 中途回應。 | 不支援 tool execution 或 tool-call event translation。 |
| Reasoning | 遵守 span 和 reasoning message lifecycle，terminal 前關閉已開啟項目。 | Adapter 只輸出面向使用者的文字。 |
| State | Snapshot 和 RFC 6902 JSON Patch 依各自語意處理。 | Text producer 不輸出 state 或 messages snapshot。 |
| Activity | Activity delta 前要有 snapshot baseline。 | 目前無 activity output。 |
| Subagents | Invocation 先於 attributed events，避免 id 重用，terminal 前關閉 invocation。 | 沒有 child run orchestration。 |
| Interrupt and resume | 以 interrupt outcome 結束 run，後續 input 透過 resume entries 繼續。 | 沒有等待外部 input 的 workflow。 |

## Consumer 與 forwarding

| 規範 | 已有實作與測試 | 未涵蓋範圍 |
| --- | --- | --- |
| [Processing](https://docs.ag-ui.com/spec/1.0/basic/processing)、[Schema](https://docs.ag-ui.com/spec/1.0/schema) | `AguiWireCodec` 對 event-level input 做 schema shape enforcement。未知 event、closed object property、open-union member 和 closed string enum value 依規則忽略或移除；malformed known value 失敗。若未知 enum 在 optional 欄位，移除欄位；若在 required 欄位，移除包含它的物件，再由陣列移除該元素。非字串、缺少 required 欄位和已知 enum 以外的錯型仍 fatal。Warning 只含 schema path 和固定原因，不含未知值。31 個 schema event fixture 和目前 producer output 由 NetworkNT Draft 2020-12 validator 檢查。 | 這不是 SSE parser、跨 event lifecycle consumer、state patch applier 或 UI consumer。Fixture 代表 schema event shapes，不是所有欄位值組合的窮舉。 |
| [Run input](https://docs.ag-ui.com/spec/1.0/basic/run-input)、[Versioning](https://docs.ag-ui.com/spec/1.0/basic/versioning) | Consumer sanitation 移除 activity messages、保留 conversation 順序並設定 consumer `protocolVersion`。Caller 可明確表示 peer 早於 version field 時省略該欄位。 | Peer 版本由 caller 提供，helper 不做 peer discovery。 |
| [Transparent forwarding](https://docs.ag-ui.com/spec/1.0/basic/versioning) | `RunForwarder.forwardUnchanged` 保留未翻譯 JSON event 和 producer 版本，對輸入和輸出邊界做 deep copy。 | Helper 不管理 transport、lifecycle、replay 或 HTTP proxy。 |
| [Translated forwarding](https://docs.ag-ui.com/spec/1.0/basic/versioning)、[Processing](https://docs.ag-ui.com/spec/1.0/basic/processing)、[Schema](https://docs.ag-ui.com/spec/1.0/schema) | `RunForwarder.translate` 是 event-level downgrade helper。它先拒絕 malformed known input，未知 event 直接丟棄並 warning。Callback 可移除欄位或丟棄非 lifecycle event，不能新增或改寫值、event type、陣列順序或項目。Helper 以 schema enforcement 產生最終 1.0 event，再檢查最終 wire 結果仍是原始 event 的刪除投影。`RUN_STARTED.protocolVersion` 是唯一由 helper 設定的欄位。 | 輸出版本目前限 `1.0`。未知或無法投影的 `RUN_FINISHED.outcome` 明確失敗，避免被移除後讀成 implicit success。呼叫端必須提供完整且已排序的 run。Helper 不驗證跨事件 lifecycle 完整性，也不管理 transport，因此不是完整 HTTP proxy 保證。Loss warning 只描述 event shape，不輸出 wire value。 |
| [HTTP SSE consumer](https://docs.ag-ui.com/spec/1.0/basic/transports/http-sse) | 無。 | 沒有 SSE consumer parsing，也沒有 `event:`、`id:`、`retry:` 欄位或 comment 的消費端處理。 |

wire helper 的事件接受能力不代表完整 consumer lifecycle。`forwardUnchanged` 只複製資料，不驗證 schema 或版本。`translate` 只保證每筆輸出是對應輸入的有序刪除投影，並對 `RUN_STARTED` 設定輸出版本。兩個 helper 都不驗證跨事件 lifecycle、replay、peer negotiation 或 transport，因此不代表完整 HTTP proxy conformance。

## 官方查核與歷史證據

查核入口為[官方 AG-UI 1.0 index](https://docs.ag-ui.com/spec/1.0)和[Schema Reference](https://docs.ag-ui.com/spec/1.0/schema)。本次查閱 processing、versioning、transports、HTTP SSE、run input、metadata、patterns、text streaming、lifecycle、tool calls、reasoning、state、activity、subagents 和 event family index。官方 [Migrating to 1.0](https://docs.ag-ui.com/migrating-to-1-0.md) 在當日文件查核時無法開啟；本頁不推定其內容。AG-UI 1.0 規格本身沒有獨立 release notes。

2026-12-27 以 `curl -fsSL https://docs.ag-ui.com/spec/1.0/schema.json` 取得 repository 內 `schema-1.0.json`，SHA-256 為 `4b5c93226838a0e72d88e6c5df20633c686c49fcb75d9be2815c6cbf9e48e71a`。Schema 宣告 Draft 2020-12。NetworkNT 2.0.1 僅供測試作 schema oracle。專案 MIT License 不替代外部 schema 或規格的上游授權條件。

2026-12-27 重新查閱官方 [Processing](https://docs.ag-ui.com/spec/1.0/basic/processing)、[Versioning](https://docs.ag-ui.com/spec/1.0/basic/versioning)和[Schema](https://docs.ag-ui.com/spec/1.0/schema)。Versioning 規定 downgrade 不可改 run outcome、identifier 或事件順序，且不得捏造意義。Processing 規定未知 event、property 和 union member 可忽略或移除，但 malformed known value 必須失敗。Schema 將 `RUN_FINISHED.outcome` 定義為 closed union；Versioning 也指出未識別 outcome 被舊 consumer 移除後會呈現為 success。基於不得改變 outcome 的規則，本 helper 遇到不可辨識的 `RUN_FINISHED.outcome` 明確拒絕 downgrade，而不輸出可能被解讀為成功的 event。這是 helper 的保守政策，不是規格要求所有 consumer 都拒絕未知 outcome。

### 歷史建置基線和本輪結果

2026-12-27 依專案要求重新確認建置解析值，沒有改動依賴版本。四項命令均從 repository root 執行並成功：

```sh
env -u OPENAI_API_KEY ./gradlew --no-daemon dependencyInsight --dependency spring-webmvc --configuration mvcStarterCompileClasspath
env -u OPENAI_API_KEY ./gradlew --no-daemon dependencyInsight --dependency spring-ai-client-chat --configuration mvcStarterCompileClasspath
env -u OPENAI_API_KEY ./gradlew --no-daemon dependencyInsight --dependency spring-boot-autoconfigure --configuration mvcStarterCompileClasspath
env -u OPENAI_API_KEY ./gradlew --no-daemon dependencyInsight --dependency jackson-databind --configuration mvcStarterRuntimeClasspath
```

專案選用版本和解析版本分別見[技術基線](stack.md)。本次觀察為 Spring Framework 7.1.1、Spring AI 2.1.1、Spring Boot 4.2.1 和 Jackson 3.1.9。依賴值只是當日解析結果，不代表額外的相容版本承諾。

| 日期與時點 | 指令 | 結果與解讀 |
| --- | --- | --- |
| 2026-12-27，先前 protocol 驗證 | `env -u OPENAI_API_KEY ./gradlew --no-daemon clean test verifyJarBoundaries verifyExternalConsumer` | 歷史紀錄為 65 tests，0 failures、0 errors、0 skipped。這是當時 build，不代表目前結果。 |
| 2026-12-27，後續 protocol 驗證 | `env -u OPENAI_API_KEY ./gradlew --no-daemon clean test verifyJarBoundaries verifyExternalConsumer` | 歷史紀錄為 69 tests，0 failures、0 errors、0 skipped。外部 consumer POST 通過。 |
| 2026-12-27，先前根目錄 build | `env -u OPENAI_API_KEY ./gradlew --no-daemon clean test check build` | 歷史紀錄為 70 tests。`check` 執行 JAR boundary 和獨立 consumer POST。 |
| 2026-12-27，AGUI-1227-INVARIANTS 驗收 | `env -u OPENAI_API_KEY ./gradlew --no-daemon clean test check build` | 歷史紀錄為 74 tests，0 failures、0 errors、0 skipped。包含 enum sanitation、forwarding lifecycle invariant 和 mock ChatModel 經 auto-configuration HTTP POST。這不是本輪總數。 |
| 2026-12-27，本輪驗收 | `env -u OPENAI_API_KEY ./gradlew --no-daemon clean test check build javadoc mvcStarterJavadoc` | BUILD SUCCESSFUL。JUnit XML、JAR、Javadoc 和 composite consumer POST 證據已直接檢查；最新 test 和 index 總數集中列於[開發計畫](../plan.md)。 |
| 2026-12-27，本輪冷啟動副本 | 新暫存副本和空白 `GRADLE_USER_HOME` 執行 `clean test check build` | BUILD SUCCESSFUL。`contextLoads()` 和 composite consumer POST 通過。副本與 cache 已清理；總數集中列於[開發計畫](../plan.md)。 |
| 2026-12-27，本輪 demo | `./gradlew --no-daemon runDemo --args='--server.port=0'`，再以 `curl -i -N` 呼叫 `/agent` | 本機 demo 回 200 和 `text/event-stream`，輸出五個有序事件 frame。第二次呼叫以錯誤 `messages` shape 驗證 HTTP 400、無 SSE frame。兩個 demo 程序均已停止。 |
| 2026-12-27，本輪 docs index | `python3 scripts/index.py --check` | 通過；最新索引數量集中列於[開發計畫](../plan.md)。 |

本輪 schema keyword、consumer sanitation 和 forwarding cases 由完整測試執行，但沒有新增完整 consumer 或 HTTP proxy。表中較早的 test 數量是歷史證據；目前數量只在[開發計畫](../plan.md)維護。

## 未實作且未宣稱的範圍

- 未實作 SSE consumer parsing、完整 consumer lifecycle、state patch application、多 run reconciliation 或 UI behavior。
- Producer 沒有 tool-call execution、reasoning、state/activity output、subagent orchestration、interrupt/resume 或 run replay。
- Spring AI adapter 使用 mock `ChatModel` 和 `ChatClient`；未驗真實 provider prompt/runtime、各 provider 多模態行為或 tool calling。
- `RunForwarder` 是 wire helper，不是 HTTP proxy。它沒有 peer negotiation、舊版 schema registry 或完整語意 loss classifier。
- HTTP 已有本機 servlet 測試；多種 servlet container、部署代理 timeout 和高併發負載仍未驗證。
