# M6 Logging 與 Observation

查核日期：2026-12-27。M6 只在 MVC starter 加入 SLF4J 日誌和可選 Micrometer Observation。純 Java core 不增加 dependency。此頁記錄版本證據、行為決定和驗收界線。

## 版本與依賴證據

專案選用 Spring Boot 4.2.1、Spring Framework 7.1.1 和 Spring AI 2.1.1。`build.gradle` 宣告這些 BOM 版本。從 repository root 執行：

```sh
env -u OPENAI_API_KEY ./gradlew --no-daemon dependencyInsight --dependency micrometer-observation --configuration mvcStarterRuntimeClasspath
env -u OPENAI_API_KEY ./gradlew --no-daemon dependencyInsight --dependency slf4j-api --configuration mvcStarterRuntimeClasspath
env -u OPENAI_API_KEY ./gradlew --no-daemon dependencyInsight --dependency spring-ai-client-chat --configuration mvcStarterCompileClasspath
```

2026-12-27 的解析結果是 Micrometer Observation 1.18.1、SLF4J API 2.0.20 和 Spring AI client chat 2.1.1。Observation 由 Spring Framework 7.1.1 和 Spring Boot 4.2.1 的依賴圖帶入；SLF4J 2.0.20 由 Boot logging graph 選出。M6 明確將 Observation 宣告為 starter API dependency，並將 SLF4J API 宣告為 starter runtime dependency。沒有升級 BOM。

## 官方資料與決定

| 查核日期 | 選用版本 | 官方來源 | 決定與限制 |
| --- | --- | --- | --- |
| 2026-12-27 | Spring Boot 4.2.1 | [4.2.1 release](https://github.com/spring-projects/spring-boot/releases/tag/v4.2.1)、[4.2 release notes](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.2-Release-Notes)、[observability reference](https://docs.spring.io/spring-boot/4.2/reference/actuator/observability.html)、[tracing reference](https://docs.spring.io/spring-boot/4.2/reference/actuator/tracing.html) | Boot 的觀測功能以 Micrometer Observation 為介面。Actuator 和 tracer/exporter 是應用程式選配，本 starter 不加入。官方文件說明 OpenTelemetry OTLP 需要 Boot 的 OpenTelemetry starter。 |
| 2026-12-27 | Spring Framework 7.1.1 | [7.1 release notes](https://github.com/spring-projects/spring-framework/wiki/Spring-Framework-7.1-Release-Notes)、[7.1.1 `StreamingResponseBodyReturnValueHandler`](https://github.com/spring-projects/spring-framework/blob/v7.1.1/spring-webmvc/src/main/java/org/springframework/web/servlet/mvc/method/annotation/StreamingResponseBodyReturnValueHandler.java)、[async MVC reference](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-async.html) | Handler 將 `StreamingResponseBody` 包成 `Callable` 並交給 `WebAsyncManager`。Starter 用 callable completion interceptor 作未執行 body 的收尾保險。沒有宣稱所有 servlet container 的取消時序相同。 |
| 2026-12-27 | Micrometer Observation 1.18.1 | [Observation introduction](https://docs.micrometer.io/micrometer/reference/1.18/observation/introduction.html)、[Observation instrumentation](https://docs.micrometer.io/micrometer/reference/1.18/observation/instrumenting.html)、[1.18 release notes](https://github.com/micrometer-metrics/micrometer/releases/tag/v1.18.1) | 一個 `agui.run` Observation 同時供已配置的 meter 和 tracing handlers 使用。沒有 handler 的 registry 不產生外部 metric 或 trace。Context Propagation 文件將跨 ThreadLocal、Reactor 和其他 context 機制列為明確橋接工作；starter 不安裝 Reactor hook。 |
| 2026-12-27 | SLF4J 2.0.20 | [SLF4J Logger API](https://www.slf4j.org/apidocs/org/slf4j/Logger.html)、[SLF4J FAQ](https://www.slf4j.org/faq.html) | Starter 使用參數化日誌，不將 Throwable 傳入 logging API。Boot logging starter 在目前應用提供 SLF4J provider；若應用替換 logging backend，需保留相容的 SLF4J 2 provider。 |
| 2026-12-27 | Spring AI 2.1.1 | [2.1.1 release](https://spring.io/blog/2026/12/18/spring-ai-2-1-1-and-2-0-4-available-now/)、[2.1 upgrade notes](https://docs.spring.io/spring-ai/reference/upgrading/spring-ai-2-1.html)、[2.1.1 release notes](https://github.com/spring-projects/spring-ai/releases/tag/v2.1.1) | Adapter 仍以 `.stream().content()` 取得文字。錯誤處理記錄固定中文訊息並輸出既有 `MODEL_ERROR`，不記錄 provider exception。OA1227-REAL 另以真實 OpenAI provider 驗證兩筆文字串流；本頁的 Observation、錯誤和安全日誌案例仍只由本機測試涵蓋。 |

## Run lifecycle 與隱私界線

每個合法輸入建立一個 `agui.run` Observation。它在 request thread 建立，讓 Micrometer 從目前 observation 關聯 parent。MVC streaming thread、虛擬 requester 的 `subscribe` 和每次 `request(1)` 都明確開啟並關閉該 run scope。Run 結束後 stop 一次；MVC callable completion callback 會替未執行或提前完成的 body 收尾。

Observation 僅加一個低基數 tag `outcome`。固定值為 `success`、`cancelled`、`client_disconnect`、`timeout`、`producer_error`、`model_error`、`protocol_error` 和 `startup_error`。Observation 名稱和 tag 沒有 request、run、provider 或 exception 值。任意 registry bean 不存在或有多個且無唯一候選時，controller 使用 Micrometer NOOP registry。

SLF4J INFO 每個 controller bean 寫一次設定摘要，含 Observation registry 狀態及 SSE timeout/heartbeat，不含 UUID。DEBUG 記錄 server-side UUID 的 run 起訖、結果、成功 flush 數和耗時。TRACE 在成功 flush 後記錄 UUID、遞增序號和受控 event type。Run 內的 WARN 和 ERROR 也帶同一 server-side UUID，方便高併發時對照該 run。版本相容 WARN 發生在 run 建立前，不帶 UUID 或版本字串。Client disconnect 只記 DEBUG 結果，不記 ERROR。

日誌和 Observation 不包含原始 `threadId`、`runId`、prompt、message、request header、原始 exception、外部 error code 或任意輸入字串。Server-side UUID 只進 DEBUG/TRACE 日誌，不進 metric tags。錯誤物件不傳給 `Observation.error` 或 SLF4J，避免 tracing handler 或 backend 自動附上敏感 exception message。

## 診斷日誌欄位與排查

查核日期：2026-12-27。`FailureLog` 只輸出 `id`、`phase`、`outcome`、`exception`、`cause`、`source`、`sent_events`、`duration_ms`，以及可選的 `secondary_phase`。`exception` 和 `cause` 只接受 `IllegalStateException`、`IllegalArgumentException`、`NullPointerException`、`IOException`、`TimeoutException`、`RuntimeException`、`Error`；其他型別記為 `unknown`。Cause chain 最多走八層，並以物件 identity 阻止循環。

`source` 只接受 controller 和 Spring AI adapter 的指定類別、檔名、方法及有效行號；其他 frame 回報 `unknown`。這個值是 stack 中找到的第一個受信任 frame，不表示該行是根因。日誌不帶例外訊息或 stack trace。`sent_events` 只計算已成功 flush 的 AG-UI event，不計 heartbeat comment。次要 failure 只記一個 `secondary_phase`，保留第一個 failure 的 phase 和 outcome。

目前 phase 對應如下。`producer_run` 表示建立 publisher；`subscribe` 和 `request` 表示 Flow 訂閱與需求量；`on_error` 和 `complete` 表示 Flow 終止訊號；`local_deadline` 表示本地絕對逾時；`sequence` 表示 AG-UI event 順序檢查；`reported_error`、`model` 和 `upstream_timeout` 表示 producer 或 Spring AI event 的錯誤分類；`encode`、`write` 和 `flush` 表示 SSE event 編碼與傳輸；`mvc_async_init` 表示 MVC async 初始化；`cancel` 表示上游取消。Heartbeat 是串流 comment，不是 phase 或 event，且不計入 `sent_events`。

`startup_error` 是 Observation outcome，不是 phase。未知 `IOException` 以 `producer_error` 同時記錄在 FailureLog 和 Observation；Spring 已辨識的 client disconnect 以 `client_disconnect` 記錄，FailureLog 維持 DEBUG。輸出或 producer 故障會在 subscription 清理前成為 primary；若取消再失敗，只加入 `secondary_phase=cancel`。取消丟出的 `Error` 仍向外傳播。

Java 25 的 `Flow.Subscriber` 契約規定，`onError` 和 `onComplete` 後不得再呼叫其他 subscriber 方法。`Flow.Subscription.cancel()` 是 best effort，取消後不保證收到終止訊號。Controller 記錄 terminal signal，並在下一次 request 前檢查 terminal 狀態；取消則走獨立 stop 路徑。依據：[Java 25 Flow.Subscriber](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Flow.Subscriber.html)、[Java 25 Flow.Subscription](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Flow.Subscription.html)。這些規則定義 Flow API 契約，不保證違反契約的 publisher 或每種 servlet container 都有相同的非同步收尾時序。

套件使用者可以用同一 server-side `id` 串起單次 run 的日誌。`source` 和 phase 用於定位程式路徑，不能單獨證明根因。應用程式仍需檢查自己的 publisher、模型 provider、代理和 servlet container 日誌。Starter 只提供 SLF4J API 呼叫，不選擇應用的 provider、logging backend、輸出格式或第三方套件日誌設定。SLF4J 2.0.20 的 fluent API 和 provider 載入說明見[官方手冊](https://www.slf4j.org/manual.html)及[2.0.20 發行說明](https://www.slf4j.org/news.html)。

## 傳遞與限制

MVC scope 在各自工作執行緒內以 try-with-resources 關閉，不依賴虛擬執行緒繼承 ThreadLocal。Virtual requester 的 `subscribe` 和每次 `request(1)` 都在 run scope 內；若自訂 `Flow.Publisher` 在其他執行緒非同步呼叫 signal callback，callback 執行緒不會自動取得該 scope。Spring AI 的 Reactor publisher 仍由其自身排程執行。Run observation 的 parent 在 request thread 建立時決定；跨 Reactor operator 的 ThreadLocal 關聯要由應用加入並設定 Micrometer Context Propagation 或 Spring Boot 支援，starter 不註冊全域 Reactor hook。Starter 不設定 tracing exporter、採樣率、Actuator endpoint 或全域 logging backend。

HTTP 測試用 mock model、capture handler 和 `SimpleMeterRegistry` 驗證 Observation 次數、實際 timer count、固定 outcome tags、日誌敏感值排除、timeout、producer/model/protocol fault、取消及斷線。測試另檢查 local timeout 的最後一筆 `RUN_ERROR` TRACE 序號等於 DEBUG `sent_events`。這些測試不代表真實模型 provider、trace exporter、其他 servlet container 或部署代理已驗證。

上述 HTTP 測試證據來自 `AguiHttpTests`；本輪新增輸出失敗加取消失敗、model failure 型別脫敏與 Observation outcome 斷言。完整驗收結果只記於[開發計畫](../plan.md)。

既有 `AguiObservationTests` 重複執行證據為 `./gradlew --no-daemon test --tests '*AguiObservationTests'`。未修正 fixture 時 100 次有 2 次失敗；修正 fixture 後 100 次全數通過。驗收範圍包含三個精確 scope，controller 之後另加入 terminal guard。這是指定測試類別的歷史結果，不等於完整 `clean test` 驗收。
