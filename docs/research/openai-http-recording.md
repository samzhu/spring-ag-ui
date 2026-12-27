# OpenAI HTTP 錄製與重播

查核日期：2026-12-27。這份研究記錄 Spring AI OpenAI HTTP 測試方式、可讀 exchange fixture 格式、loopback 轉送器和未驗證範圍。

## 選用方式

測試以 `spring-ai-openai` 2.1.1 建立真正的 `OpenAiChatModel`，再以 `ChatClient.create(chatModel)` 連到 `ChatClientRunProducer`。Spring AG-UI 的 MVC auto-configuration 建立 `/agent` controller。測試沒有把 OpenAI starter 加入其他 test context，也沒有修改 production source。

另一種方式是直接使用 OpenAI Java SDK 呼叫 `/v1/chat/completions`。那會略過 Spring AI options、stream parser 和 `ChatClient`，無法驗證 Spring AG-UI 實際採用的整條路徑。本測試選用 `ChatModel` 加 `ChatClient`，從 `/agent` POST 一路驗證到 Spring AI HTTP client。

`./gradlew --no-daemon dependencyInsight --dependency spring-ai-openai --configuration testRuntimeClasspath` 解析為 `org.springframework.ai:spring-ai-openai:2.1.1`。本次查到的 Spring AI 2.1 官方文件列出 `OpenAiChatModel` 和 `stream` 呼叫方式。2.1 upgrade notes 說明 OpenAI auto-configuration 可用 `OpenAiConnectionDetails` 解析 base URL 和 API key。這項測試用 test bean 明確設定本機 base URL，因此不載入 OpenAI auto-configuration。

OpenAI 官方模型頁列出 GPT-4.1 mini 支援 `v1/chat/completions` 和 streaming，並指出模型不經 reasoning step。該頁在 2026-12-27 也標示模型已 deprecated，價格列為每百萬 input tokens `$0.40`、output tokens `$1.60`。本次測試選用 `gpt-4.1-mini`。正式 provider 測試仍需在模型停止服務前執行；此處不推定其未來可用性。

## Exchange fixture

每個情境使用一個 Jackson JSON 檔，檔案含 `/agent` 和 `/v1/chat/completions` 兩筆 `ExchangeRecord`。每筆記錄完整 HTTP method、path、status、允許的 request headers、允許的 response headers、原始 request body 和原始 response body。Body 以 UTF-8 JSON 字串保存，SSE 的空行和 `[DONE]` 保留在 response 字串。Authorization、cookie 和其他未列入 allowlist 的 header 不會進入 fixture。

`source` 欄位標明 fixture 來源。`synthetic-local-http-mock` 表示本機合成回應，不是真實 OpenAI 錄製。Live 測試只在真實 loopback proxy 成功回應後，以 `live-openai-through-user-loopback-proxy` 標記並更新同一份 fixture。兩種來源的 prompt 都是測試提供的合成短文字；live fixture 的 completion 是 OpenAI 回傳內容。

一般 `test` 從 `src/test/resources/openai-recordings/` 讀取 fixture。測試將原始 `/agent` request bytes 送入真實 controller，將 fixture 中的上游 request body 與 response bytes 送入 Spring AI adapter，再逐欄比對兩筆完整 exchange。測試解析每筆 OpenAI SSE 的 `choices[0].delta.content`，只收集非空文字，再與 `/agent` 的 `TEXT_MESSAGE_CONTENT` delta 逐段比對。固定回答字串只用於 `synthetic-local-http-mock` fixture；真實來源只依捕獲的 delta 驗證，不預設模型回答。接著重播相同的原始 `/agent` request bytes，並逐欄比對 SSE response。Live dry-run 的錄製檔只寫到 `build/openai-recordings/`，不覆寫 checked-in fixture。

`utf8.json` 的 synthetic upstream SSE 包含 assistant role-only frame、兩段 UTF-8 文字 delta、`finish_reason: stop`、`choices: []` usage-only frame、`[DONE]`。測試透過真實 `/agent` 驗證文字 delta 仍分成兩段，並檢查完整 lifecycle。另一個反例送入不同的 synthetic 回答，確認輸出來自捕獲到的 provider delta，而非 fixture 預設文字。

## Loopback proxy

`scripts/openai-record-proxy.py` 只用 Python standard library。它以無回顯 `getpass` 讀 key，或從明確指定的環境變數名稱讀取。它只綁定 `127.0.0.1` 的隨機 port，固定連到 `https://api.openai.com/v1/chat/completions`，不跟隨 redirect、不重試、不記錄 HTTP body 或 header。它最多接受三次 POST，預設存活十分鐘。

Proxy 只接受 GPT-4.1 mini、`stream: true`、`max_completion_tokens` 介於 1 到 128、指定形狀的 `stream_options` 和最多四筆純文字 `system`、`user` 或 `assistant` messages。它拒絕 tool 欄位、其他模型、過長文字和非 JSON request。`X-Client-Request-Id` 僅接受 1 到 128 個 ASCII 英數字、句點、底線、冒號或連字號，其他值回傳空白 400。上游非 200 response 只會保留 status 和固定錯誤分類，不會轉送或保存上游錯誤本文。

Spring AI 2.1.1 SDK 的本機 probe 捕獲兩種 request。UTF-8 單輪和四筆多輪 request 都含 `model`, `messages`, `max_completion_tokens`, `stream_options`, `stream`。兩者都含 `stream_options.include_usage: true`，都指定 128 個 completion token，且都沒有 `tools`。`scripts/openai-record-proxy-test.py` 讀取這兩份實際 SDK fixture，驗證 validator 接受它們，並拒絕 129 tokens 和工具欄位。測試也以 fake HTTPS connection 對真正 loopback proxy 送兩次 POST，核對 SSE 原始 bytes、完成最後一筆後 server 結束，以及非 200 response 的固定安全本文和 response header allowlist。

## 驗證與限制

`AGUI_OPENAI_DRY_RUN=true ./gradlew --no-daemon openAiLiveTest` 以本機假上游走完整 test 路徑和 replay。它不連線 OpenAI、不讀 key，且只把產物寫入 `build/openai-recordings/`。成功只證明本機 Spring AI、MVC、fixture 和轉送程式協作，不代表 provider 已實測。

正式錄製由使用者啟動 Python proxy，再將 proxy URL 放入 `AGUI_OPENAI_RECORD_PROXY_URL` 執行 `openAiLiveTest`。Live task 最多送兩筆合成短文字 request，要求兩筆都收到 200、至少一個非空文字 delta、完整 AG-UI lifecycle 與 `[DONE]`。每個 HTTP 200 exchange 先立即寫到 `build/openai-recordings/`，即使另一筆或後續 fixture 驗收失敗，也保留已收到的原文供調查，避免重送 provider request。兩組完成後會讀回比對並離線重播；只有全部成功後才更新 checked-in fixture。Task 排除 UP-TO-DATE 和 build cache。一般 `test` 以 JUnit tag 排除 live method，不會列出 skipped test。

`gpt-4.1-mini` 已被 OpenAI 標為 deprecated；未查明的 shutdown date 或後續 replacement 不在本文件推定範圍。OA1227-REAL 已取得兩筆成功的真實 provider response；模型錯誤 response、其他模型及其他 provider 尚未實測。

## OA1227-REAL live 結果

2026-12-27 收到使用者授權後，只執行一次 live task。loopback URL 由本機 proxy 腳本產生，再由主控提供給測試程序；此 URL 不記入文件或終端摘要。命令先移除 `OPENAI_API_KEY` 和 `AGUI_OPENAI_DRY_RUN`，並將 `AGUI_OPENAI_RECORD_PROXY_URL` 設為該本機 endpoint。專用 `GRADLE_USER_HOME` 暖機 `testClasses` 成功，live task 隨後 `BUILD SUCCESSFUL`。Proxy 在兩筆請求後正常退出。無金鑰命令 `env -u OPENAI_API_KEY ./gradlew --no-daemon clean test check build javadoc mvcStarterJavadoc --warning-mode all` 也成功；14 份 JUnit XML 合計 102 tests、0 failures、0 errors、0 skipped。`python3 -B scripts/openai-record-proxy-test.py` 的 5 項測試全過，`python3 scripts/index.py --check` 通過 83 個索引檔案。

兩個 fixture 的 `/v1/chat/completions` 與 `/agent` status 都是 200。上游回報 model id `gpt-4.1-mini-2025-04-14`。UTF-8 情境 usage 是 14 prompt、19 completion、33 total tokens；OpenAI 與 AG-UI 各有 23 個 SSE frames。多輪情境 usage 是 38 prompt、15 completion、53 total tokens；兩側各有 18 個 SSE frames。兩個上游 SSE 都以 `finish_reason: stop` 和 `[DONE]` 結束；AG-UI 都依序以 `RUN_STARTED`、文字 lifecycle、`RUN_FINISHED` 結束。逐段比較顯示 OpenAI 文字 delta 與 AG-UI `TEXT_MESSAGE_CONTENT` 完全相同。

Fixture 的 request/response header 僅保存程式 allowlist 欄位；檢查確認沒有 Authorization、cookie、Set-Cookie、proxy authorization 或 API key 類 header。測試沒有讀取或保存 API key。Prompt 是測試程式提供的合成短文字；completion 是 OpenAI 對該 prompt 的真實回傳，不含使用者對話。本次只證明這兩筆 `gpt-4.1-mini` streaming 路徑；沒有測錯誤回應、其他模型、tracing/Observation 的 provider 行為或重試。

2026-12-27 從 repository root 執行 `GRADLE_USER_HOME=/private/tmp/oa1227-gradle ./gradlew --no-daemon dependencyInsight --dependency spring-ai-openai --configuration testRuntimeClasspath`，解析結果為 `spring-ai-openai:2.1.1`。同日以 `AGUI_OPENAI_DRY_RUN=true GRADLE_USER_HOME=/private/tmp/oa1227-gradle ./gradlew --no-daemon openAiLiveTest` 跑本機假上游、兩個情境和 replay，`BUILD SUCCESSFUL`。捕獲的 Spring AI request JSON 含 `stream_options.include_usage: true` 和 `max_completion_tokens: 128`。兩個 fixture 都通過 `scripts/openai-record-proxy-test.py` 的 request validator。Python proxy 測試共 5 項，包含假 HTTPS 上游加 loopback POST 的 SSE bytes、非 200 隱私清理、request ID allowlist、兩筆後退出。

同日較早的驗收執行 `GRADLE_USER_HOME=/private/tmp/oa1227-gradle ./gradlew --no-daemon clean test check build javadoc mvcStarterJavadoc --warning-mode all`。Gradle 顯示 `BUILD SUCCESSFUL`。14 份 JUnit XML 合計 102 tests、0 failures、0 errors、0 skipped；獨立 consumer 和 composite consumer 都實際 POST `/agent`。`python3 scripts/index.py --check` 通過 83 個索引檔案。Clean 前將桌機和手機預覽複製到 `/private/tmp`，之後還原並比對 SHA-256。當時真實 OpenAI provider 尚未測試；後續 OA1227-REAL 結果見本節。

2026-12-27 另用 `ssl.create_default_context()` 對 `api.openai.com:443` 執行 TLS handshake，結果為 TLS 1.3。該探測沒有送出 HTTP request 或 body，沒有提供憑證，也沒有停用憑證驗證。這只驗證 TLS 可連線，不驗證 API key、HTTP status、模型存取或 streaming response。

## 官方來源

| 日期 | 來源 | 證據與限制 |
| --- | --- | --- |
| 2026-12-27 | [Spring AI 2.1 OpenAI Chat](https://docs.spring.io/spring-ai/reference/integrations/models/openai/chat.html) | OpenAI ChatModel、streaming、base URL、重試與 test 用 auto-configuration 設定。頁面會隨目前文件版本更新。 |
| 2026-12-27 | [Spring AI 2.1 upgrade notes](https://docs.spring.io/spring-ai/reference/upgrading/spring-ai-2-1.html) | `OpenAiConnectionDetails` 和 model-level base URL/API key override。 |
| 2026-12-27 | [OpenAI GPT-4.1 mini model](https://developers.openai.com/api/docs/models/gpt-4.1-mini) | 列出 Chat Completions、Streaming、不含 reasoning step、價格與 deprecated 狀態。 |
| 2026-12-27 | [OpenAI Chat Completions API](https://developers.openai.com/api/reference/resources/chat) | Chat Completions request 與 streaming API。 |
