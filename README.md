# Spring AG-UI

Spring AG-UI 提供 Java AG-UI 1.0 文字 producer，並以 Spring MVC Server-Sent Events 傳送 run。核心事件型別、`Flow.Publisher` API 和 JSON codec 不依賴 Spring 或 Jackson。Gradle build 會在 `build/repository` 產生 core 和 MVC starter 兩個獨立 Maven 座標：`io.github.samzhu:agui:1.0.0` 和 `io.github.samzhu:agui-mvc-starter:1.0.0`。這是本機試用 repository，沒有發布到網路或 `~/.m2`。

A2UI 是獨立專案，不是 Spring AG-UI 的必要依賴。本專案採用 MIT License，授權內容見 [LICENSE](LICENSE)。

## 啟動 demo

使用 JDK 25，從 repository root 執行：

```sh
env -u OPENAI_API_KEY ./gradlew --no-daemon runDemo
```

根目錄的 `runDemo` 先把兩個套件發布到 `build/repository`，再以獨立 Gradle build 啟動 `src/demo`。Demo 預設監聽 port 8080，不會呼叫模型服務，也不需要 OpenAI 金鑰。若 port 8080 已被使用，改用 `--args='--server.port=18080'`，並在下方請求使用相同 port。

在瀏覽器開啟 `http://localhost:8080/` 可使用本機 Playground。預設輸入會用三段逐步說明 `RUN_STARTED`、三個 `TEXT_MESSAGE_CONTENT` delta 和 `RUN_FINISHED`；展開時間線事件可閱讀 delta 文字。其他輸入以短句回顯。所有 demo 回覆都由本機 producer 產生，不呼叫模型。頁面以 `fetch` 讀取 `/agent` 的真實 SSE response。文字串流、慢速串流和錯誤情境都使用 `RunAgentInput.forwardedProps.scenario`；慢速模式約需五秒。按「停止」會取消目前 request；按「清空重設」會中止 run、清除對話和事件，並保留尚未送出的草稿。頁首複製按鈕會複製最後一次實際送出的 request body；尚未送出或清空後會停用。剪貼簿拒絕存取時，頁面會顯示已選取的 JSON，供手動複製。時間線可展開每個 event，文字 delta 會顯示在收合列。

`static/index.html` 位於 `src/demo/resources`，只會隨 demo 啟動，不會打包進 core 或 MVC starter。Playground 直接使用同源 HTTP，不需要前端建置或外部 CDN。

在另一個終端送出 `RunAgentInput`：

```sh
curl -N http://localhost:8080/agent \
	-H 'Content-Type: application/json' \
	-H 'Accept: text/event-stream' \
	-d '{"threadId":"thread-1","runId":"run-1","protocolVersion":"1.0","messages":[]}'
```

回應狀態為 HTTP 200，內容類型為 `text/event-stream`。每個空行結束一個 SSE frame，每行 `data:` 含一個 JSON event。正常回應依序包含 `RUN_STARTED`、`TEXT_MESSAGE_START`、`TEXT_MESSAGE_CONTENT`、`TEXT_MESSAGE_END` 和 `RUN_FINISHED`。

已知欄位格式錯誤時，endpoint 在串流開始前回 HTTP 400。例如把 `messages` 改成字串，回應不會包含 event frame。串流開始後若 producer 失敗，HTTP 200 stream 會以 `RUN_ERROR` event 呈現。傳輸中斷可能截斷串流，不代表 run 已完成。按 Ctrl+C 停止 demo。

## 使用 core 或 MVC starter

本機試用時，consumer 在 Maven Central 前加入本 repository 的 `build/repository`。例如 consumer 和本 repository 位於同一個 workspace：

```groovy
repositories {
	maven { url = uri('../spring-ag-ui/build/repository') }
	mavenCentral { content { excludeGroup 'io.github.samzhu' } }
}
```

核心 API 不需要 Spring。加入 core dependency：

```groovy
dependencies {
	implementation 'io.github.samzhu:agui:1.0.0'
}
```

要使用 `POST /agent`，加入獨立 MVC starter 座標：

```groovy
dependencies {
	implementation 'io.github.samzhu:agui-mvc-starter:1.0.0'
}
```

Starter POM 傳遞 core、Spring Boot MVC starter、Jackson、SLF4J API 和 Micrometer Observation。Spring AI 不會傳遞到應用程式。

Spring Boot 應用程式可自行提供 `RunProducer` bean：

```java
import io.github.samzhu.agui.core.RunProducer;
import io.github.samzhu.agui.core.TextRunProducer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class AgentConfiguration {
	@Bean
	RunProducer runProducer() {
		return new TextRunProducer(input -> "Hello from your agent.");
	}
}
```

自訂 `RunProducer` 優先於 Spring AI adapter。自動設定只會在 servlet web application、MVC 類別和 `RunProducer` 或 `ChatClient` bean 都存在時註冊 controller。目前的座標只發布到 repository 的 `build/repository`。這不代表已發布到外部 repository。

獨立 Maven POM consumer 驗證位於 `src/consumer-check`。從 repository root 執行下列命令，會先發布到 `build/repository`，再只透過 POM 編譯 core consumer，啟動 starter consumer，並實際 POST `/agent`：

```sh
./gradlew --no-daemon verifyExternalConsumer
```

Maven POM consumer 不使用 `includeBuild`、class directory substitution 或 Maven Local。它明確忽略 Gradle metadata redirect，並檢查 runtime dependency graph 不含 Spring AI。`check` 也以 `-PuseComposite=true verifyCompositeConsumer` 驗證原有 Gradle capability 路徑。

要用 Apache Maven CLI 3.10.3 重跑同一個 POM consumer，先發布本機套件，再執行 Maven build 和 HTTP POST：

```sh
./gradlew --no-daemon publishAllPublicationsToLocalBuildRepository
mkdir -p build
printf '<settings xmlns="http://maven.apache.org/SETTINGS/1.2.0"/>\n' > build/maven-settings.xml
MAVEN_BIN=/path/to/apache-maven-3.10.3/bin/mvn
"$MAVEN_BIN" -s build/maven-settings.xml -Dmaven.repo.local="$PWD/build/maven-repo-isolated" -f src/consumer-check/pom.xml clean package
"$MAVEN_BIN" -s build/maven-settings.xml -Dmaven.repo.local="$PWD/build/maven-repo-isolated" -f src/consumer-check/pom.xml exec:java
```

Consumer POM 只直接宣告 `agui-mvc-starter`，不匯入自己的 Boot BOM，並重用 Gradle consumer 的 Java 驗證程式。Maven build output 寫入已忽略的 `build/maven-consumer`，不與其他 checkout 共用系統暫存路徑。`check` 不需要安裝 Maven CLI。驗收結果與 Maven 3.10.3 官方下載 checksum 見[技術基線](docs/research/stack.md#gradle-wrapper-maven-cli-與依賴管理)。

## 接上 Spring AI

Spring AG-UI 不選擇模型服務，也不要求 OpenAI。應用程式加入 `spring-ai-client-chat` 和所選模型的 Spring AI integration，設定該 integration 需要的連線資訊，再以既有 `ChatModel` 建立 `ChatClient` bean：

```java
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class ChatConfiguration {
	@Bean
	ChatClient chatClient(ChatModel chatModel) {
		return ChatClient.builder(chatModel).build();
	}
}
```

Adapter 只串流文字，不執行工具呼叫，也不轉換多模態內容。AG-UI `system` 和 `developer` message 會送到模型作為高信任指示。只把應用程式維護的指示放在這兩種角色；使用者提供的文字應保留為 `user` message。實際可用的模型和憑證由應用程式選擇與管理。專案選用版本和 Spring AI 測試範圍見[技術基線](docs/research/stack.md)。

## 設定 SSE 時間

Heartbeat 預設每 15 秒一次。等待期間沒有 event 時，controller 寫入 SSE comment `: keep-alive`。Heartbeat 寫入可察覺部分已斷線的 client，並取消上游 subscription。

`agui.sse.timeout` 預設為 30 分鐘，是單次 response stream 的絕對時間上限，不是閒置逾時。超過上限時，controller 寫入 code 為 `PRODUCER_TIMEOUT` 的 `RUN_ERROR`，再關閉串流。MVC async request timeout 會設為該上限加一個 heartbeat interval，保留送出 timeout event 的時間。這不會更改應用程式其他 MVC endpoint 的全域 async timeout。

兩項設定使用 Spring Boot duration 格式：

```yaml
agui:
  sse:
    heartbeat-interval: 15s
    timeout: 30m
```

兩個值都必須大於零。部署時也要協調代理和 ingress timeout。使用 Nginx 時，可在 `/agent` location 設定 `proxy_buffering off;` 和 `proxy_read_timeout 60s;`。此處以預設 15 秒 heartbeat 為例。另確認 ingress 的絕對連線上限至少 30 分鐘。`proxy_read_timeout` 限制兩次讀取之間的時間，不限制整個 response 時長。其他代理也要將 idle timeout 設在 heartbeat 以上，並將絕對連線上限設為至少 `agui.sse.timeout`。MVC 和 Tomcat 的版本、timeout 行為與實測限制見[技術基線](docs/research/stack.md)。

## Logging 與 Observation

MVC starter 以 SLF4J 2 輸出繁體中文日誌。每個 controller bean 在 INFO 輸出一次 Observation registry 狀態、heartbeat 和 timeout。將 `io.github.samzhu.agui` 設為 `DEBUG` 可檢視 server-side run UUID、結果、成功送出 event 數和耗時；設為 `TRACE` 可檢視每筆成功送出的序號和受控 event type。run 內的 WARN 和 ERROR 也帶相同 UUID，版本相容 WARN 不帶 UUID。

失敗日誌使用固定欄位。以下是格式示例，phase 和行號會依故障而變：

```text
AG-UI 串流失敗 id=9b3f5c1a-2c74-4a0c-9e1c-3c1a8d5f7b20 phase=on_error outcome=producer_error exception=IllegalStateException cause=IllegalStateException source=unknown sent_events=2 duration_ms=84
```

先用 `id` 找同一 run 的起訖和 event 記錄，再按 `phase` 定位處理階段。`source` 是受信任 stack frame 的提示，不保證是根因；它可能指向捕捉錯誤或轉換錯誤的位置，也可能是 `unknown`。`cause` 和 `exception` 只會顯示白名單型別，日誌不輸出訊息或 stack trace。若後續清理也失敗，`secondary_phase` 會指出次要階段。

| phase | 優先檢查 |
| --- | --- |
| `producer_run`、`subscribe`、`request`、`on_error` | 自訂 `RunProducer` 的建立、訂閱和 demand 處理；若使用 Spring AI，再核對模型設定和 provider 可用性。日誌不含 provider 訊息。 |
| `mvc_async_init`、`internal` | MVC async request 設定、timeout、request lifecycle 和 controller 內部錯誤。 |
| `local_deadline` | `agui.sse.timeout`、heartbeat 設定，以及代理 idle timeout。Heartbeat 本身是串流 comment，不計入 `sent_events`。 |
| `sequence`、`complete`、`reported_error`、`model`、`upstream_timeout` | producer event 順序、終止 event，以及 Spring AI 或上游回報的錯誤。 |
| `encode`、`write`、`flush` | event JSON 編碼、servlet response 寫入和 client 連線。若 `outcome=client_disconnect`，先看 client、代理和連線狀態。 |
| `cancel` | 上游 subscription 的取消處理；若有 `secondary_phase`，先處理原始 failure。 |

先以同一 `id` 的 `phase`、`outcome`、`sent_events` 和 `duration_ms` 縮小範圍，再檢查應用程式與部署環境的日誌。不要把 `source` 當成根因證明。

```yaml
logging:
  level:
    io.github.samzhu.agui: DEBUG
```

每個 HTTP run 建立一個名為 `agui.run` 的 Micrometer Observation，並帶固定低基數 tag `outcome`。值為 `success`、`cancelled`、`client_disconnect`、`timeout`、`producer_error`、`model_error`、`protocol_error` 或 `startup_error`。應用提供唯一的 `ObservationRegistry` bean 後，starter 會用它；沒有 registry 或有多個 registry 且沒有唯一候選時，starter 使用 NOOP registry。沒有 Observation handler 時不會建立 timer 或 trace。

應用可選擇加入 Spring Boot Actuator 和 Micrometer registry，讓既有 handler 輸出 metrics。若要匯出 OpenTelemetry traces，可依 Spring Boot [Tracing 文件](https://docs.spring.io/spring-boot/4.2/reference/actuator/tracing.html)加入 Boot OpenTelemetry starter 並設定 OTLP。Starter 不加入 Actuator、exporter 或全域 Reactor hook。MVC async 和虛擬 requester scope 會明確傳遞 run observation；Reactor operator 內的 ThreadLocal 傳遞依應用的 Micrometer Context Propagation 設定。細節和限制見[Logging 與 Observation 研究](docs/research/observability.md)。

Starter 只透過 SLF4J API 發出自身日誌。實際 provider、格式、輸出目的地和第三方套件的日誌層級由應用程式管理；Spring AG-UI 不會替應用設定全域 logging backend。第三方 provider 或模型錯誤可能另有自己的日誌，請分開檢查。

## 驗證與文件

從 repository root 執行無金鑰完整建置與文件索引檢查：

```sh
env -u OPENAI_API_KEY ./gradlew --no-daemon clean test check build javadoc mvcStarterJavadoc --warning-mode all
python3 scripts/index.py --check
```

`clean test` 會執行測試。`check` 也會檢查 JAR 邊界、兩份 Maven POM 與 sources/Javadoc JAR，並執行獨立 POM 和 composite consumers。兩個 Javadoc task 會產生 core 和 MVC starter 文件。`testClasses` 只編譯測試，不能作為測試通過證據。冷啟動複製完整 Git 可見骨架並使用空白 Gradle user home 重跑建置的方式，見[開發計畫](docs/plan.md)。

一般 `test` 使用 checked-in OpenAI HTTP fixture，透過 Spring AI 2.1.1 `OpenAiChatModel`、`ChatClient` 和 MVC auto-configuration 實際 POST `/agent`，不需要 OpenAI key。Fixture 同時記錄 `/agent` 和 `/v1/chat/completions` 的 method、path、status、allowlist headers、原始 UTF-8 request body 和原始 SSE response body。測試比對兩側完整內容，再以原始 `/agent` request bytes 重播。fixture 來源欄位會分辨本機 synthetic mock 和真實 provider 錄製；查詢目前範圍和限制見[OpenAI HTTP 錄製研究](docs/research/openai-http-recording.md)。

要無 key 演練專用 live task，從 repository root 執行：

```sh
AGUI_OPENAI_DRY_RUN=true ./gradlew --no-daemon openAiLiveTest
```

這個 dry-run 由本機假上游回 SSE，不連線 OpenAI。產物寫到 `build/openai-recordings/`，不覆蓋預設 fixture。測試最多執行兩筆合成文字情境，並在本機重播兩筆錄製 exchange。

要錄製真實 OpenAI HTTP，先在本機專用程序啟動 opt-in loopback proxy。它會以無回顯提示讀取 key，或從指定環境變數讀取。Proxy 只連線 `https://api.openai.com/v1/chat/completions`，最多三筆請求，預設十分鐘後退出：

```sh
python3 scripts/openai-record-proxy.py --max-requests 2 --lifetime-seconds 600
```

Proxy 會顯示隨機 loopback URL。把該 URL 指定給 Gradle task：

```sh
AGUI_OPENAI_RECORD_PROXY_URL=http://127.0.0.1:PORT/v1/chat/completions ./gradlew --no-daemon openAiLiveTest
```

Live task 發出兩筆合成短文字 request，檢查每個 OpenAI 文字 delta 與 `/agent` 輸出逐段一致，並要求完整文字 lifecycle 和 `[DONE]`。每筆成功配對 exchange 會先寫入 `build/openai-recordings/`，之後讀回比對並離線重播；全部成功後才更新 `src/test/resources/openai-recordings/`，供後續一般測試離線使用。Live task 不會因 UP-TO-DATE 或 build cache 而略過。只有使用者啟動 proxy 和提供 URL 時才會向 proxy 發送 request。OpenAI 官方目前標記本次測試選用的 `gpt-4.1-mini` 已 deprecated，模型頁仍列出 Chat Completions 和 streaming 支援；狀態與限制見[OpenAI HTTP 錄製研究](docs/research/openai-http-recording.md)。

2026-12-27 的 OA1227-REAL 已以真實 OpenAI provider 完成兩筆合成 request，保存並離線重播兩組 exchange fixture。兩筆上游與 `/agent` 狀態皆為 200，文字 delta 逐段相同，run 以 `RUN_FINISHED` 結束，OpenAI SSE 以 `[DONE]` 結束。未保存 API key 或敏感 header；本次 loopback URL 不記入文件。模型、usage、frame 數及範圍限制見[OpenAI HTTP 錄製研究](docs/research/openai-http-recording.md)。

檢查 proxy 的 request validator 和 SDK probe fixture：

```sh
python3 scripts/openai-record-proxy-test.py
```

可選的瀏覽器驗收需要 Node.js、Playwright 和 Chromium，不屬於 `check`。先啟動 demo，再於另一個終端執行：

```sh
npm install --prefix build/playwright --no-save playwright@1.66.1
build/playwright/node_modules/.bin/playwright install chromium
node scripts/demo-playwright.cjs
```

測試以使用者可見的控制項操作 demo，逐幀檢查事件、複製備援、草稿、IME、停止後重跑、錯誤與手機溢位；會把 1366px 和 390px 正常完成狀態存到 `build/previews/desktop.png`、`build/previews/mobile.png`。可用 `DEMO_URL` 指向其他本機 demo URL。一般 `check` 不需要 npm 或瀏覽器。Playwright 官方依據和實測限制見[技術基線](docs/research/stack.md#demo-瀏覽器驗收)。

- [文件索引](docs/README.md)
- [里程碑計畫與驗收狀態](docs/plan.md)
- [架構與整合邊界](docs/architecture.md)
- [AG-UI 1.0 協定證據與限制](docs/research/protocol.md)
- [選用版本與建置證據](docs/research/stack.md)
- [Logging 與 Observation 研究](docs/research/observability.md)
- [決策提案](docs/decisions/README.md)

Repository 內的 schema 副本取自 AG-UI 1.0 規格。MIT License 涵蓋本專案軟體，不代表本專案擁有外部規格或 schema，也不授予其使用權。
