# Stream Source 0.8.0 研究

## 結論

截至 2026-12-27，`io.spring.streamsource:stream-source:0.8.0` 已有 Maven Central artifact、Git tag 和 GitHub release。它是 Spring 維護的獨立 Java library，支援 Java 17；Java 21 以上預設使用 virtual thread。GitHub release 的 `prerelease` 欄位為 `false`，但專案仍處於 1.0 前的 experimental 階段。Spring 官方公告稱 Spring AI 3.0 計畫採用它，並預計與 Spring AI 3.0 一起於 2027 年 5 月 GA。

本專案目前不應以 Stream Source 取代 `TextRunProducer` 或 `ChatClientRunProducer`。真實專案 producer 探針確認正常、錯誤和取消語意可經 `FlowSourceAdapter.toSource` 保留，但 Source 的 `receiveNext()` 會在取值後同步補一筆上游 demand。對同步 generator，第一次 receive 就可能在返回第一個事件前執行 generator。直接 Flow 的 `request(1)` 沒有觸發同一 generator。若 adapter 的 receive 與 SSE heartbeat 共用執行緒，這個 demand 差異會延後 heartbeat。現有 MVC 把逐筆 request 和 SSE 寫出分在不同執行緒，且目前不需要 Source。Stream Source 值得在未來 Spring AI imperative API 提供 `Source` 時再評估，不值得為目前 adapter 加正式依賴。

## 版本、發行與依賴

查核日期為 2026-12-27。官方公告日期為 2026-12-01。Maven Central metadata 只列 `0.8.0`，`latest` 與 `release` 均為 `0.8.0`，最後更新時間為 `20261129093400`。Git tag `v0.8.0` 指向 `628a3da0321f91524948a5b41b3a8fdd842d46ec`。GitHub release 發佈於 2026-11-29，沒有附件，release notes 列出 Flow adapter 修訂、Source 讀取時 cancel 的執行緒處理，以及 cancellation 文件。

查核指令：

```sh
pwd -P
git ls-remote --tags https://github.com/spring-projects-experimental/stream-source.git
curl -fsSL https://repo.maven.apache.org/maven2/io/spring/streamsource/stream-source/0.8.0/stream-source-0.8.0.pom
curl -fsSL https://repo.maven.apache.org/maven2/io/spring/streamsource/stream-source/maven-metadata.xml
curl -fsSL https://api.github.com/repos/spring-projects-experimental/stream-source/releases/tags/v0.8.0
./gradlew --no-daemon dependencyInsight --dependency io.spring.streamsource:stream-source --configuration runtimeClasspath
```

POM 座標是 `io.spring.streamsource:stream-source:0.8.0`，授權為 Apache License 2.0。POM 宣告 compile dependency `org.jspecify:jspecify:1.0.1` 和 `org.slf4j:slf4j-api:2.0.17`，沒有 Spring 或 Spring AI dependency。POM 提示 Gradle 優先採用附帶的 Gradle module metadata。專案預設 `runtimeClasspath` 的 `dependencyInsight` 回報找不到 Stream Source；`build.gradle` 未修改。

## API 行為與實驗

官方 `Source<T>` 是單一接收執行緒使用的 `AutoCloseable`。呼叫 `receiveNext()` 阻塞等待，成功後再呼叫 `next()` 取值；`try-with-resources` 負責釋放資源。`SourceTask` 用 producer thread 和有界 `Exchange` 分隔生產者與消費者。佇列滿時 producer 的 `Sink.send` 阻塞。關閉 `SourceTask.start()` 回傳的 source 會 interrupt producer，並等待 producer 結束。若 producer 忽略 interrupt，close 也會等待它。

`FlowSourceAdapter.toSource(flow, capacity)` 在第一次 `receiveNext()` 時訂閱 JDK `Flow.Publisher`。capacity 是初始 demand 與 queue 上限。每取走一項，adapter 會在同一個 `receiveNext()` 呼叫中同步向上游 request 一項。`PublisherSource.close()` 會取消 subscription 並關閉 queue。0.8.0 的 API 沒有承諾另一執行緒呼叫 `close()` 會喚醒已阻塞的 `receiveNext()`；`Source` 文件只規定 receive/next 由單一執行緒依序呼叫，cancellation guide 說 interrupt 是否解除等待取決於被呼叫的 API。`FlowSourceAdapter.toPublisher(source)` 在背景執行緒讀取 source；subscriber cancel 會 interrupt 該執行緒，執行緒退出前會 close source。

實驗由 [`scripts/stream-source-probe.sh`](../../scripts/stream-source-probe.sh) 建立臨時 Gradle 專案。它解析 Stream Source 0.8.0、Spring Boot 4.2.1 BOM、Spring AI 2.1.1 BOM 與對應 Reactor，並編譯本專案實際的 core 原始碼和 `ChatClientRunProducer`。stub `ChatModel` 不連網、不需要金鑰。JDK 實測版本為 25.0.1。腳本退出時刪除臨時目錄，不複製或修改本專案的建置檔，也不加正式依賴。從 repo 根目錄重跑：

```sh
./scripts/stream-source-probe.sh
```

2026-12-27 實測結果如下。這些是 JDK 25.0.1、Gradle Wrapper 9.9.4 與解析到的依賴版本上的觀察，不是跨 JDK 或所有 Publisher 實作的保證。

| 案例 | 結果 |
| --- | --- |
| 有限 publisher 正常結束 | `Flux.range(1, 2)` 經 JDK Flow 與 Source 得到 `[1, 2]`，capacity 1 的總 demand 是 2。 |
| 有限 publisher 錯誤結束 | 錯誤前已送出的 `7` 可讀；下一次 receive 以 runtime exception 傳回 `probe failure`。 |
| close 與上游取消 | capacity 2 的 `Flux.range` 讀取一項後關閉 Source，Reactor `doOnCancel` 回呼一次。 |
| blocked receive 與跨執行緒 close | 三次獨立腳本執行各含三次 `Flux.never()` close 試驗，共九次。另一執行緒 `close()` 都沒有讓 receive 在 300 ms 內返回。九次 close 都觸發上游 cancel。timeout 後 interrupt 使 reader 以 `InterruptedException` 退出，並在 2 秒內 join。 |
| 專案 producer 正常路徑 | 直接 Flow 與 `ChatClientRunProducer` → `FlowSourceAdapter.toSource` 都得到 `[RUN_STARTED, TEXT_MESSAGE_START, TEXT_MESSAGE_CONTENT, TEXT_MESSAGE_CONTENT, TEXT_MESSAGE_END, RUN_FINISHED]`。 |
| 專案 producer 錯誤路徑 | 直接 Flow 與 Source bridge 都得到 `[RUN_STARTED, TEXT_MESSAGE_START, TEXT_MESSAGE_CONTENT, TEXT_MESSAGE_END, RUN_ERROR]`。 |
| 專案 producer 取消 | 直接 Flow subscriber cancel 與 Source bridge 的 Flow subscriber cancel 都觸發 stub ChatModel 上游 `doOnCancel` 一次。 |
| 初始 demand 與同步 generator | 直接 Flow subscriber 的首次 `request(1)` 未進入 stub generator。capacity 4 的 Source 首次 receive 在返回前進入 generator。capacity 1 的 Source 首次 receive 也已進入 generator，因為 receive 取走 `RUN_STARTED` 後同步補 demand，producer 的 concat 會繼續訂閱模型回應。 |

**可依 API 與發行版程式碼保證的行為。** `Source` 規定呼叫 close 後後續 receive 回傳 false，且 close 可重複呼叫。0.8.0 `PublisherSource.handleClose` 會呼叫 Flow subscription 的 cancel，並關閉 exchange、丟棄尚未讀取的項目。這保證 adapter 發出上游 cancel 並關閉自己的 exchange，不保證任意 Publisher 已停止所有工作或釋放外部資源。`FlowSourceAdapter.toSource` 的 capacity 也是初始 demand 和 queue 上限；每取走一筆會 request 一筆。`Source` 文件沒有說已在另一執行緒阻塞的 receive 一定被 close 喚醒，也沒有給 `close()` 與 receive 的跨執行緒同步保證。Cancellation guide 明確把 interrupt 描述為合作式機制，阻塞呼叫可忽略 interrupt。

**本次單次或有限次觀察。** 在當前 JDK 25.0.1 執行環境中，三次獨立腳本執行各做三次 Source close。九次都觸發 Reactor `doOnCancel`，但 reader 都保持阻塞直到探針 interrupt。這證明本次 `BlockingQueueExchange.receiveNext()` 沒有被跨執行緒 close 喚醒；九次樣本不能推廣到其他 JDK、其他 executor 或其他 Publisher。探針用 300 ms 觀察窗，再 interrupt reader，並在最多 2 秒內 join，避免留下 reader。這些 publisher 是 `Flux.never()` 和 stub Flux，沒有 provider 或 socket 資源，因此 cancel callback 只證明上游收到取消訊號，沒有證明外部資源實際釋放。close 後的上游 cancel 與 receive reader 退出是兩個分開的結果。

初始 demand 實驗使用同步 `Flux.generate` stub 並直接呼叫專案 `ChatClientRunProducer`。capacity 1 的 Source receive 取到第一個 AG-UI 事件後，`PublisherSource` 會在 receive 返回前 request 下一項。專案 producer 的 `Flux.concat` 會在前置事件完成後訂閱下游，所以 generator 在第一個 receive 返回前就執行。直接 Flow 的單筆 request 實驗只發出第一個事件，未觸發 generator。實驗證明 adapter 會改變同步 generator 的執行時點；它沒有量測 SSE heartbeat 延遲。

## 對現有 producer 與 SSE 的影響

`TextRunProducer` 的 `request(1)` 會同步執行下一階段。generator 因而在呼叫 request 的執行緒執行；cancel 會 interrupt generator thread。MVC controller 另開 virtual thread 發出逐筆 request，SSE 寫出迴圈獨立等待 event，並在等待期間按設定輸出 heartbeat。這是現行路徑能在同步 generator 阻塞時繼續輸出 heartbeat 的程式結構。Source 探針只證明 demand 可能在 `receiveNext()` 內進入同步 generator，沒有把 Source 接到 MVC controller，也沒有測 heartbeat 延遲。

將這條路徑接到 Source，至少會需要 `SourceTask` 或 `FlowSourceAdapter`。前者加入 producer task、exchange 和佇列；後者加入 blocking receive 和 Flow adapter。兩者都仍需要 controller 的 heartbeat，因為 heartbeat 由 SSE writer 在等待事件時輸出。`ChatClientRunProducer` 已從 Reactor `Flux` 轉成 JDK Flow publisher。探針確認 Source bridge 保留正常、錯誤與取消事件結果，但 `receiveNext()` 同步補 demand，讓同步 generator 比直接 Flow `request(1)` 更早執行。以目前 M5 範圍，這層 bridge 沒有提供可觀察的行為收益，且若 receive 與 heartbeat 共用執行緒會改變 heartbeat 的排程條件。

採用建議是保留目前實作及 optional dependency 邊界。當 Spring AI 3.0 對外提供 Stream Source API，且本專案要從該 imperative API 消費 model frames 時，再評估 adapter 方向和 thread-local、取消、錯誤語意。不要把目前的 Reactor bridge 探針當成 ChatClient mock 或 Spring AI 3.0 相容性證據。

## Spring AI 整合進度

2026-12-01 的 Stream Source 公告把 Spring AI 3.0 採用列為未來計畫。2026-12-03 的 Spring AI Agent 公告則證實第一個 Spring 專案已使用 Stream Source：`AgentRun` 以 `Source` 暴露 agent stream。公告並稱 Spring AI 3.0 計畫將所有 API 改用 virtual-thread-friendly programming model，移除 Reactor 強制依賴；這是計畫，不是已發布 Spring AI 3.0 的證據。

目前 Spring AI Agent 的設計文件描述其模型串流會把 Reactor `Flux` 轉成 `Source`，並把 Spring AI 3.0 的目標寫成以 Source 取代 Reactor-based infrastructure。這表示過渡期間仍有 Reactor bridge，而完整 Spring AI 3.0 採用狀態需以之後的正式版本文件和發布 artifact 再查。本專案採用版本仍是 Spring AI 2.1.1，見[技術基線](stack.md)；Stream Source 0.8.0 沒有加入本專案 runtime 或 compile dependency。

## 來源與限制

- [Spring 官方 Stream Source 公告](https://spring.io/blog/2026/12/01/stream-source-announcement/)。確認版本、Java baseline、API 方向及未來 roadmap。
- [Maven Central artifact 頁面](https://central.sonatype.com/artifact/io.spring.streamsource/stream-source)。確認座標和 POM metadata。
- [Maven Central POM](https://repo.maven.apache.org/maven2/io/spring/streamsource/stream-source/0.8.0/stream-source-0.8.0.pom) 及 [metadata](https://repo.maven.apache.org/maven2/io/spring/streamsource/stream-source/maven-metadata.xml)。確認依賴、版本清單和最後更新值。
- [GitHub v0.8.0 release](https://github.com/spring-projects-experimental/stream-source/releases/tag/v0.8.0)。確認 tag、發佈日期和 release notes。
- [v0.8.0 Source API](https://github.com/spring-projects-experimental/stream-source/blob/v0.8.0/src/main/java/io/spring/streamsource/Source.java)、[PublisherSource implementation](https://github.com/spring-projects-experimental/stream-source/blob/v0.8.0/src/main/java/io/spring/streamsource/flow/PublisherSource.java)、[FlowSourceAdapter](https://github.com/spring-projects-experimental/stream-source/blob/v0.8.0/src/main/java/io/spring/streamsource/flow/FlowSourceAdapter.java)、[cancellation guide](https://github.com/spring-projects-experimental/stream-source/blob/v0.8.0/CANCELLATION.md)。Source API 限定 receive/next 為單一執行緒順序使用。PublisherSource close 會 cancel subscription 並關閉 exchange。cancellation guide 說明 interrupt 限制。
- [Spring AI Agent 公告](https://spring.io/blog/2026/12/03/spring-ai-agent-announcement/) 及 [設計文件](https://github.com/spring-projects-experimental/spring-ai-agent/blob/main/DESIGN.md)。確認早期 Spring AI 整合與 Reactor bridge 狀態。

查核限制：Maven Central 的 artifact 頁面有可變的最新呈現，本研究另以指定版本 POM 和 metadata URL 固定核對 0.8.0。GitHub release API 的 `prerelease=false` 只代表該 GitHub release metadata，不代表 library 已達 1.0 或 production API 穩定。探針測試本機 JDK 25 與當日解析的 Boot 4.2.1、Spring AI 2.1.1 BOM，不涵蓋 Java 17/21 執行、Spring MVC 實際斷線、長期壓力、provider 網路或正式 Spring AI 3.0 release。ChatClient 比較使用 Mockito stub `ChatModel` 和 Reactor Flux，驗證專案 adapter 邏輯，不驗證 provider transport、外部資源釋放或實際 heartbeat latency。
