# 架構與整合邊界

本頁說明目前程式的依賴方向、執行流程和 Spring 整合條件。里程碑狀態與重跑方式列在[開發計畫](plan.md)，AG-UI 行為依據列在[協定研究](research/protocol.md)。

## 依賴方向

```mermaid
flowchart LR
  App[應用程式] --> MVC[MVC SSE adapter]
  MVC --> Core[純 Java 核心]
  AI[Spring AI adapter] --> Core
  Boot[Boot 自動設定] --> MVC
  Boot -. 選用 .-> AI
  Core --> Spec[AG-UI 1.0 規格與 schema]
```

`core` 只使用 Java API。它定義 AG-UI event 和 run input 型別、`Flow.Publisher` producer、run sequence 檢查、protocol version helper 與 JSON codec。核心不依賴 Spring、Jackson、Spring AI 或 A2UI。

Gradle 在同一專案產生核心 JAR 和 MVC starter feature JAR。核心原始碼位於 `src/main/java`，`mvcStarter` source set 的原始碼位於 `src/mvcStarter/java`，測試位於 `src/test/java`，demo 位於 `src/demo/java`。`mvcStarter` 放 MVC、Boot 自動設定、wire sanitation、forwarding helper 與 Spring AI adapter。starter 以核心作為 API dependency。這是 Gradle feature variant，不是兩個獨立 Gradle subproject，也尚未驗證發佈 metadata。

## HTTP run 流程

`POST /agent` 接受 JSON `RunAgentInput`，回傳 `text/event-stream`。Controller 先解析和檢查已知輸入，再呼叫 `RunProducer`。每收到一個事件，controller 先檢查文字 run lifecycle，再序列化成一個 UTF-8 `data:` frame 並 flush。producer failure 或錯誤事件順序會以 `RUN_ERROR` 結束串流。輸入錯誤在串流開啟前回 HTTP 400。

本機 Playground 位於 `src/demo/resources/static/index.html`，Spring Boot 會以 `/` 提供。頁面用同源 `fetch` POST `RunAgentInput`，透過 `ReadableStream` 和 UTF-8 `TextDecoder` 逐行讀取 SSE，忽略 comment heartbeat，並以 `RUN_FINISHED` 或 `RUN_ERROR` 判定 run 終止。AbortController 中止目前 request；run identity guard 阻止已停止或清除的舊 request 更新畫面。頁首複製的是最近一次實際送出的 JSON 字串，剪貼簿拒絕時會顯示可手動選取的內容。Enter 快捷鍵會檢查 `isComposing` 和 `keyCode === 229`，避免提交 IME 候選字。沒有 `forwardedProps.scenario` 的請求委派既有 `TextRunProducer`；Playground 的 `text`、`slow` 和 `error` 情境由 demo `RunProducer` 回傳與本次 user message 有關的本機示範回應或錯誤，不連線模型服務。文字情境分三段傳送，慢速情境每段等待約 1.45 秒。靜態頁面只在 demo resources，不進入已發布的 core 或 MVC starter JAR。

MVC adapter 以 demand-one 方式從 `Flow.Publisher` 讀事件。連線寫入失敗時會取消上游 subscription。Heartbeat 是 SSE comment，不是 AG-UI event；它讓閒置中的串流有寫入機會，從而偵測部分斷線。Controller 的 timeout 是單次回應的絕對時間上限。預設 heartbeat 為 15 秒，timeout 為 30 分鐘，兩者都由 `agui.sse` duration properties 設定。這些值不代表代理伺服器或 servlet container 的逾時設定。

## Boot 自動設定

Boot 透過 `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports` 載入設定。外層條件要求 servlet web application 和 MVC `StreamingResponseBody` 類別。應用程式提供自己的 `RunProducer` 時，預設 producer 會退讓。應用程式只有提供 `ChatClient`、沒有其他 `RunProducer`，且 Spring AI 類別可載入時，自動設定才建立 `ChatClientRunProducer`。應用程式也可自行提供 controller 或 codec bean 覆寫預設 bean。

Spring AI adapter 位於 MVC starter feature 中，但 `spring-ai-client-chat` 是 compile-only dependency。MVC starter 的 runtime 不會替應用程式選擇模型 provider，也不要求 OpenAI。應用程式自行加入適用的 Spring AI model integration、管理憑證，並可用既有 `ChatModel` 建立 `ChatClient`。目前 adapter 只把文字串流映射成 AG-UI 文字事件，不執行工具呼叫或轉換多模態內容。Adapter 將輸入的 `system` 和 `developer` message 當作高信任 system 指示送給模型；應用程式應只把受信任的指示放在這兩種角色，並把使用者內容保留為 `user` message。

## 驗收邊界

專案目前提供文字 producer、MVC SSE endpoint、條件式 Boot wiring、Spring AI text adapter、schema 驗證測試、consumer wire helper 與非 HTTP forwarding helper。它不是 AG-UI SDK、完整 event consumer 或 HTTP proxy。協定研究矩陣列出 producer、consumer 與 forwarding 的個別義務和缺口。

核心和 starter 的 consumer 用法、`includeBuild` 設定與可重跑命令見[README](../README.md)。版本來源與 Gradle 解析值見[技術基線](research/stack.md)。
