# 技術基線與建置證據

查核日期：2026-12-27。此頁區分專案選用版本、Gradle 解析版本和當日實際執行結果。版本聲明以 `build.gradle` 和 `gradle/wrapper/gradle-wrapper.properties` 為準；依賴解析以 Gradle Wrapper 的 `dependencyInsight` 為準。

## 專案選用與解析版本

| 元件 | 專案設定 | 2026-12-27 觀察結果 | 證據 |
| --- | --- | --- | --- |
| Java | Toolchain 設為 25，沒有固定 patch。 | JDK 25.0.1。 | `./gradlew --version`；`build.gradle`。 |
| Gradle | Wrapper `9.9.4`。 | Gradle 9.9.4。 | `gradle/wrapper/gradle-wrapper.properties`；[Gradle 9.9.4 release](https://gradle.org/releases/)。 |
| Spring Boot | BOM `4.2.1`。 | `spring-boot-autoconfigure` 4.2.1。 | `dependencyInsight --dependency spring-boot-autoconfigure --configuration mvcStarterCompileClasspath`；[Boot 4.2.1 release](https://github.com/spring-projects/spring-boot/releases/tag/v4.2.1)、[4.2 release notes](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.2-Release-Notes)。 |
| Spring Framework | 由 Spring Boot dependency management 管理。 | `spring-webmvc` 7.1.1。 | `dependencyInsight --dependency spring-webmvc --configuration mvcStarterCompileClasspath`；[Framework releases](https://github.com/spring-projects/spring-framework/releases)、[Boot 4.2.1 managed dependency coordinates](https://docs.spring.io/spring-boot/4.2.1/appendix/dependency-versions/coordinates.html)。 |
| Embedded Tomcat | 由 Spring Boot dependency management 管理。 | `tomcat-embed-core` 11.0.30。 | `dependencyInsight --dependency tomcat-embed-core --configuration mvcStarterRuntimeClasspath`；[Tomcat 11 HTTP connector reference](https://tomcat.apache.org/tomcat-11.0-doc/config/http.html)。 |
| Spring AI | BOM `2.1.1`；starter source set 對 `spring-ai-client-chat` 使用 compile-only。 | `spring-ai-client-chat` 2.1.1。 | `dependencyInsight --dependency spring-ai-client-chat --configuration mvcStarterCompileClasspath`；[Spring AI reference](https://docs.spring.io/spring-ai/reference/)、[2.1 upgrade notes](https://docs.spring.io/spring-ai/reference/upgrading/spring-ai-2-1.html)。 |
| Jackson | MVC starter runtime 使用 `tools.jackson.core:jackson-databind`。核心 codec 不依賴 Jackson。 | Jackson 3.1.9。 | `dependencyInsight --dependency jackson-databind --configuration mvcStarterRuntimeClasspath`。 |
| SLF4J | Starter runtime 宣告 `org.slf4j:slf4j-api`。 | SLF4J API 2.0.20。 | `dependencyInsight --dependency slf4j-api --configuration mvcStarterRuntimeClasspath`；[SLF4J 2.0.20 release notes](https://www.slf4j.org/news.html)。 |
| AG-UI | 專案依據 AG-UI 1.0 schema 和規格正文。 | Repository 內 schema 副本來自當日取得的官方 schema。 | [AG-UI 1.0 specification](https://docs.ag-ui.com/spec/1.0)、[schema reference](https://docs.ag-ui.com/spec/1.0/schema)、[schema.json](https://docs.ag-ui.com/spec/1.0/schema.json)。 |

上列 Gradle 查詢均由專案根目錄執行。Spring AI、Boot 和 Gradle 是專案選用值，不代表跨版本支援承諾，也不是將來升級建議。

## JDK 25 Flow 終止與 JAR 授權檔

查核日期：2026-12-27。Java toolchain 保持 25。本輪從專案根目錄執行 `./gradlew --no-daemon --version`，輸出 Gradle 9.9.4、Launcher JVM 25.0.1 (BellSoft 25.0.1+11-LTS)。本輪另執行 `dependencyInsight`，解析值為 Spring Framework 7.1.1、Spring AI 2.1.1、Spring Boot 4.2.1、Tomcat 11.0.30 和 Jackson 3.1.9。指令和本輪 M6 整合驗收結果見[開發計畫](../plan.md)。

Java 25 `Flow.Subscriber` Javadoc 規定 `onError` 和 `onComplete` 是終止訊號，後續不得再呼叫 subscriber 方法。`Flow.Subscription.cancel()` 只要求 publisher 最終停止傳送，不保證 cancellation 後會呼叫 `onComplete` 或 `onError`。Controller 以 terminal guard 避免收到終止訊號後再呼叫 `request`，並將取消作為獨立停止路徑。依據：[Java 25 Flow.Subscriber](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Flow.Subscriber.html) 和 [Java 25 Flow.Subscription](https://docs.oracle.com/en/java/javase/25/docs/api/java.base/java/util/concurrent/Flow.Subscription.html)。Javadoc 定義 API 契約，不提供對違規 publisher 或 servlet container 排程的保證。

Wrapper 選用 Gradle 9.9.4。該版本的 [Jar DSL](https://docs.gradle.org/9.9.4/dsl/org.gradle.api.tasks.bundling.Jar.html) 將 `from(...)` 定義為加入 archive input，並以 `into(...)` 指定 archive 內的路徑。`build.gradle` 對 core 和 starter 的一般與 sources JAR 加入根目錄 `LICENSE`，並放在 `META-INF/LICENSE`。`verifyMavenPublications` 檢查發布的四個 JAR 各有恰好一個該 entry，且 bytes 與根目錄 `LICENSE` 相同；缺少或改寫內容會使檢查失敗。此證據涵蓋兩個一般 JAR 和兩個 sources JAR，不涵蓋 Javadoc JAR。

SLF4J API 選用解析版本 2.0.20。根目錄曾執行 `./gradlew --no-daemon dependencyInsight --dependency slf4j-api --configuration mvcStarterRuntimeClasspath`，觀察結果為 2.0.20。SLF4J 官方文件記載 2.0 fluent logging API；Starter 使用 SLF4J，不選擇 consumer 的 logging provider 或 backend。依據：[SLF4J manual](https://www.slf4j.org/manual.html)和[SLF4J release notes](https://www.slf4j.org/news.html)。解析結果只描述該次 Gradle dependency graph。

## 無金鑰建置基線

2026-12-27 以 `env -u OPENAI_API_KEY` 執行完整測試，並在新暫存副本和空白 `GRADLE_USER_HOME` 重跑 `clean test check build`。兩次都成功。XML 確認 `AguiApplicationTests.contextLoads()` 通過；最新測試總數集中記在[開發計畫](../plan.md)。這個 context 不需要模型 provider 或 OpenAI 金鑰。先前曾有未指定 `@SpringBootTest` 主類別導致多個 `@SpringBootConfiguration` 候選的初始化失敗；該失敗不是 OpenAI 憑證問題，後續明確指定 demo `AguiApplication` 後已排除。

| 時點 | 實際命令 | 結果 |
| --- | --- | --- |
| 2026-12-27 11:33 台北，本輪 Maven package 驗收 | `env -u OPENAI_API_KEY ./gradlew --no-daemon clean test check build javadoc mvcStarterJavadoc`；`python3 scripts/index.py --check` | BUILD SUCCESSFUL。11 份 XML 共 80 tests，0 failures、0 errors、0 skipped。Maven POM 和 composite consumers 均編譯並 POST `/agent`；publication POM、一般 JAR、sources 和 Javadoc JAR 通過檢查。`--warning-mode all check` 沒有 Gradle deprecation warning。索引通過 68 個檔案。詳細結果見[開發計畫](../plan.md)。 |
| 2026-12-27 06:32 台北，本輪收尾驗收 | `env -u OPENAI_API_KEY ./gradlew --no-daemon clean test check build javadoc mvcStarterJavadoc` | BUILD SUCCESSFUL。11 份 JUnit XML 合計 80 tests，0 failures、0 errors、0 skipped。JAR boundary 和獨立 composite consumer POST 通過；core 與 MVC starter JAR，以及兩份 Javadoc `index.html` 均存在。索引檢查另見[開發計畫](../plan.md)。 |
| 2026-12-27，歷史 context 初始化失敗 | `env -u OPENAI_API_KEY ./gradlew --no-daemon clean test` | `contextLoads()` 初始化失敗。JUnit XML 顯示同一 package 有三個 `@SpringBootConfiguration` 候選，並非缺少 OpenAI 金鑰。 |
| 2026-12-27，本輪完整驗收 | `env -u OPENAI_API_KEY ./gradlew --no-daemon clean test check build javadoc mvcStarterJavadoc` | BUILD SUCCESSFUL。`AguiApplicationTests.contextLoads()` 載入 demo `AguiApplication`，並確認 demo `TextRunProducer` 與 MVC controller bean 存在。`check` 完成 JAR 邊界檢查及獨立 composite consumer HTTP POST。Javadoc tasks 成功。最新 XML 數量見[開發計畫](../plan.md)。 |
| 2026-12-27，本輪冷啟動副本 | 新暫存副本、空白 `GRADLE_USER_HOME`，`env -u OPENAI_API_KEY ./gradlew --no-daemon clean test check build` | BUILD SUCCESSFUL。從零下載 Wrapper 與依賴；XML 確認 `contextLoads()`，`check` 的 JAR boundary 和獨立 composite consumer POST 成功。最新 XML 數量見[開發計畫](../plan.md)。副本和暫存 Gradle home 已清理。 |
| 2026-12-27，本輪 demo 實跑 | `env -u OPENAI_API_KEY ./gradlew --no-daemon runDemo --args='--server.port=0'`，再以 `curl -fsS -N` POST `/agent` | 本機 demo 啟動於隨機 port，回傳五個有序 SSE frame，沒有使用模型服務或 OpenAI 金鑰。程序已停止。 |
| 2026-12-27，本輪 index 檢查 | `python3 scripts/index.py --check` | 通過；最新索引數量集中記在[開發計畫](../plan.md)。 |

本輪沒有使用模型服務。乾淨副本的檔案清單取自 `git ls-files -co --exclude-standard -z`，保留未追蹤骨架但排除 `.DS_Store` 和憑證類檔名；副本執行 `git init`，沒有建立 commit。`testClasses` 只編譯測試，不構成測試通過證據。

## 公開 API 與編譯警告檢查

2026-12-27 執行 `./gradlew --no-daemon dependencyInsight --dependency spring-ai-client-chat --configuration mvcStarterCompileClasspath`。Gradle 選用 Spring AI `spring-ai-client-chat` 2.1.1，與 `build.gradle` 的 BOM 設定一致。

使用暫存、未提交的 Gradle init script，對 `compileJava`、`compileMvcStarterJava` 和 `compileTestJava` 加入 `-Xlint:deprecation`、`-Xlint:unchecked`，再以 `./gradlew --no-daemon -I <暫存 init script> compileJava compileMvcStarterJava compileTestJava` 編譯。初次編譯找到 Jackson 3 `JsonNode.isTextual()`、`fields()` 三處 deprecation，以及兩個測試中的 unchecked cast 和 Mockito captor conversion。移除這些呼叫後重跑，兩類警告都為零。

另以 `-Xlint:all` 編譯，核心沒有警告。MVC 編譯只回報 annotation processing 的 `No processor claimed` 訊息；Boot configuration processor 仍產生設定 metadata。沒有加入 suppression。`./gradlew --no-daemon javadoc mvcStarterJavadoc` 成功，兩個 Javadoc task 都沒有警告。

為驗證 consumer task 的空白路徑處理，將 checkout 複製到名稱含空白的暫存目錄並執行 `verifyExternalConsumer`。獨立 consumer 編譯成功，啟動 MVC app 並完成 HTTP POST。Windows `gradlew.bat` 分支未在 Windows 主機執行。

## Composite consumer 歷史證據

前一版 `check` 執行 `includeBuild('../..')` composite consumer，測試 project substitution 和 feature capability。那項結果沒有驗證 Maven POM。2026-12-27 起，`src/consumer-check` 改用本機 Maven publication。現在的設定與驗收方式見[本機 Maven publication 與獨立 consumer](#本機-maven-publication-與獨立-consumer)及[開發計畫](../plan.md)。

## 本機 Maven publication 與獨立 consumer

查核日期：2026-12-27。專案選用 Gradle 9.9.4，來源見上方版本表。官方文件說明 `maven-publish` 可從 Java component 建立 publication，feature variant 在 Maven POM 中會映射成帶 classifier 的 artifact 與 optional dependency；Gradle Module Metadata 才保留完整 variant。參考 [Maven Publish Plugin](https://docs.gradle.org/9.9.4/userguide/publishing_maven.html)、[feature variants](https://docs.gradle.org/9.9.4/userguide/how_to_create_feature_variants_of_a_library.html) 和 [publication customization](https://docs.gradle.org/9.9.4/userguide/publishing_customization.html)。

因此 build 對 core 使用 Java component publication，並從 core Maven publication 排除 MVC feature variant。Starter 使用獨立 `io.github.samzhu:agui-mvc-starter:0.0.1-SNAPSHOT` publication、未帶 classifier 的 JAR，以及 Gradle `MavenPublication` 產生的 POM。Gradle 原生 platform 匯入 Spring Boot BOM，POM 依賴項從 `mvcStarterApi` 和 `mvcStarterImplementation` 設定產生，避免另一份手寫依賴清單。POM 透過 Spring Boot 4.2.1 BOM 管理版本，傳遞 core、`spring-boot-starter-web` 和 Jackson。Starter 的 Spring AI dependency 保持 compile-only，不列入 POM。兩個 publication 都附 sources 和 Javadoc JAR。輸出只寫入 `build/repository`。

`verifyMavenPublications` 讀取 repository 的 POM 和 snapshot metadata，檢查座標、依賴和六個 JAR。`verifyExternalConsumer` 先產生 publication，再從 `src/consumer-check` 執行獨立 Gradle build。該 build 不使用 composite、Maven Local 或 class directory substitution。Repository 設定只讀 `build/repository` 和 Maven Central，並排除 Maven Central 上的 `io.github.samzhu` group。Gradle metadata redirect 被明確忽略，讓這項檢查實際讀取 POM。Consumer 編譯 core，啟動 starter app，檢查沒有 Spring AI artifact，並 POST `/agent` 驗證完整 SSE run。

根目錄 `runDemo` 依賴本機 publication，再從 `src/demo` 啟動獨立 Gradle build。Demo 只依賴 starter Maven 座標，使用現有 `src/demo/java` 和 `src/demo/resources`，不讀 root project class output。

本地結果和時間戳 snapshot artifact 路徑以[開發計畫](../plan.md)記錄的最新驗收為準。這項證據涵蓋 Gradle 9.9.4 與 Apache Maven CLI 3.10.3 讀取本機 Maven POM、JDK 25 和目前選用 dependencies。沒有驗證其他 Gradle 版本、外部 repository 或正式發佈流程。

## Gradle Wrapper、Maven CLI 與依賴管理

查核日期：2026-12-27。專案維持已選用的 Gradle 9.9.4、Spring Boot 4.2.1 和 Spring AI 2.1.1，不因官方文件顯示版本較新而升級。Gradle 9.9.4 release notes 建議使用該版本並列出該 patch 的修正；本專案 Wrapper 已選用 9.9.4。Gradle Wrapper 文件支援 `distributionSha256Sum`，官方 9.9.4 binary ZIP checksum 為 `b2e9488498a2495d12f499d55c9a16fc48b1961ef051d384e13276e333de9f9b`。新建空白 `GRADLE_USER_HOME` 後首次執行 Wrapper，完成 ZIP 下載與 checksum 驗證，再通過 `verifyExternalConsumer`。

Gradle publishing customization 文件說明 Maven publication 可從 component 與 variant 建立，並可調整 POM；platform 文件說明 Gradle 原生 BOM 支援會將 platform constraints 映射至 Maven POM dependency management。Spring Boot 4.2.1 Gradle dependency management 文件指出，原生 `platform` 對其所在 configuration 及繼承該 configuration 的範圍生效。因此本 build 在 starter API 和 annotation processor configurations 使用 Boot platform，starter compile-only 使用 Spring AI platform，測試則使用兩個 platform。Maven POM 仍匯入 Boot BOM，並從 starter API、implementation configurations 取得一般依賴座標。API dependencies 輸出 Maven compile scope；implementation dependencies 輸出 runtime scope。這保留 Maven 消費者的版本管理和既有 compile/runtime 範圍。官方文件沒有承諾任意自訂 publication 都能自動匯出完全符合產品需求的 POM；本專案以生成 POM 檢查及 Maven consumer 實跑驗證目前結果。

Apache Maven 官方下載頁於查核日列 Maven 3.10.3 為 Maven 3 release，並提供官方 SHA-512。官方 `apache-maven-3.10.3-bin.tar.gz` SHA-512 是 `7d3df2acfb4fd2a6e0e2bd19509e336484cc7c205e6c26bdba4cf5656a6513ee64d97e8de0350eb484b8e905c9b4b0058b9a14086293fed788599b593a3c16ff`。本輪重新下載並逐字比對 SHA-512，解壓到忽略的 `build/tools`，使用 `build/maven-settings.xml` 和 `build/maven-repo-isolated`，實際執行 `clean package` 和 `exec:java`。沒有讀寫 `~/.m2`。Maven consumer POM 只直接宣告 starter 座標，沒有自己的 dependency management 或 parent，因此解析 starter 的 transitive dependencies 時使用 starter 發布 POM。它也沒有 Spring AI dependency 或第二份 consumer Java source。POM 的 `project.build.directory` 是 checkout 內的 `build/maven-consumer`，不與其他 checkout 共用目錄。這證明目前本機 publication、Maven 3.10.3、JDK 25 和網路可用條件下的 package 與 HTTP POST。沒有驗證離線建置、外部發布 repository、Windows 或其他 Maven 版本。

官方來源：

| 日期 | 來源 | 依據與限制 |
| --- | --- | --- |
| 2026-12-27 | [Gradle 9.9.4 release notes](https://docs.gradle.org/9.9.4/release-notes.html) | 9.9.4 patch release 說明和 upgrade instructions。保留現有專案 Wrapper 版本，不推論其他版本相容性。 |
| 2026-12-27 | [Gradle Wrapper](https://docs.gradle.org/9.9.4/userguide/gradle_wrapper.html)、[Gradle release checksums](https://gradle.org/release-checksums/) | `distributionSha256Sum` 驗證下載的 distribution。空白 `GRADLE_USER_HOME` 首次下載實測通過。 |
| 2026-12-27 | [Maven publication customization](https://docs.gradle.org/9.9.4/userguide/publishing_customization.html)、[Gradle platforms](https://docs.gradle.org/9.9.4/userguide/platforms.html) | Component、variant、Maven POM 自訂和 BOM platform 行為。最終 POM 另外以 Gradle task 與真實 Maven CLI 驗證。 |
| 2026-12-27 | [Spring Boot 4.2.1 Gradle dependency management](https://docs.spring.io/spring-boot/4.2.1/gradle-plugin/managing-dependencies.html) | BOM 可用 native `platform` 引入。平台只影響宣告 configuration 及其繼承範圍。 |
| 2026-12-27 | [Apache Maven 3.10.3 release notes](https://maven.apache.org/docs/3.10.3/release-notes.html)、[官方下載與 SHA-512](https://maven.apache.org/download.cgi) | Maven 3.10.3 要求執行環境為 Java 8 以上，並列出當日官方 binary 和 checksum。實測使用 Maven 3.10.3、Java 25。 |

## 官方文件與版本決定

| 日期 | 版本 | 查閱來源 | 決定和限制 |
| --- | --- | --- | --- |
| 2026-12-27 | Spring Boot 4.2.1 | [release](https://github.com/spring-projects/spring-boot/releases/tag/v4.2.1)、[4.2 release notes](https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-4.2-Release-Notes)、[auto-configuration guide](https://docs.spring.io/spring-boot/reference/features/developing-auto-configuration.html)、[4.2.1 resolved source `WebMvcAutoConfiguration`](https://github.com/spring-projects/spring-boot/blob/v4.2.1/module/spring-boot-webmvc/src/main/java/org/springframework/boot/webmvc/autoconfigure/WebMvcAutoConfiguration.java) | 保留目前 BOM。Boot 將 `spring.mvc.async.request-timeout` 設為 MVC 預設值。本 controller 只設定目前 response 的 request timeout，不更改這項全域設定。Auto-configuration 使用 `AutoConfiguration.imports`、`@ConditionalOnClass`、`@ConditionalOnBean` 和 `@ConditionalOnMissingBean`。適用條件也由本機 context 測試驗證。 |
| 2026-12-27 | Spring Framework 7.1.1 | [7.1 release notes](https://github.com/spring-projects/spring-framework/wiki/Spring-Framework-7.1-Release-Notes)、[7.1.1 原始碼 `StreamingResponseBodyReturnValueHandler`](https://github.com/spring-projects/spring-framework/blob/v7.1.1/spring-webmvc/src/main/java/org/springframework/web/servlet/mvc/method/annotation/StreamingResponseBodyReturnValueHandler.java)、[async request 文件](https://docs.spring.io/spring-framework/reference/web/webmvc/mvc-ann-async.html) | `StreamingResponseBody` 使用 MVC async request。若 request 沒有指定 timeout，Framework 會採用 servlet container timeout。controller 現在只設定目前 request 的 timeout，不會覆寫全域 `WebMvcConfigurer` 或 MVC executor 設定。 |
| 2026-12-27 | Apache Tomcat 11.0.30 | [11.0.30 原始碼 `AbstractProtocol`](https://github.com/apache/tomcat/blob/11.0.30/java/org/apache/coyote/AbstractProtocol.java)、[HTTP connector 文件](https://tomcat.apache.org/tomcat-11.0-doc/config/http.html) | Tomcat 的 servlet async timeout 預設為 30,000 ms。`connectionTimeout` 管理 request line 和 request body 的接收，不限制已開始的 async response 存活時間。MVC per-request timeout 不再依賴 connector 的 async 預設值。 |
| 2026-12-27 | Spring AI 2.1.1 | [2.1 upgrade notes](https://docs.spring.io/spring-ai/reference/upgrading/spring-ai-2-1.html)、[ChatClient 建立方式](https://docs.spring.io/spring-ai/reference/chatclient/basics.html)、[ChatClient API](https://docs.spring.io/spring-ai/reference/api/chatclient.html) | 保留目前 BOM。應用程式可用既有 `ChatModel` 呼叫 `ChatClient.builder(chatModel).build()`。Adapter 使用 `ChatClient` streaming API 串流文字；測試使用 mock，未驗證真實 provider runtime。 |
| 2026-12-27 | AG-UI 1.0 | [specification](https://docs.ag-ui.com/spec/1.0)、[JSON Schema](https://docs.ag-ui.com/spec/1.0/schema.json)、[HTTP SSE binding](https://docs.ag-ui.com/spec/1.0/basic/transports/http-sse)、[versioning](https://docs.ag-ui.com/spec/1.0/basic/versioning) | Schema 決定資料形狀，規格正文決定行為。實作聲明和缺口見[協定研究](protocol.md)，不以 SDK 行為取代規範。 |

Feature variant 規則見 [Gradle 9.9.4 文件](https://docs.gradle.org/9.9.4/userguide/how_to_create_feature_variants_of_a_library.html)。目前的 core 與 starter publication 實作見上方。本地 JAR 內容由 `check` 的邊界任務驗證。

AG-UI 1.0 規格首頁連結到官方 schema。2026-12-27 以 `curl -fsSL https://docs.ag-ui.com/spec/1.0/schema.json` 取得 repo 內副本，SHA-256 為 `4b5c93226838a0e72d88e6c5df20633c686c49fcb75d9be2815c6cbf9e48e71a`。Schema 宣告 JSON Schema Draft 2020-12。測試使用 NetworkNT 2.0.1 作 schema oracle，不是 runtime dependency。專案的 MIT License 不取代 schema 上游授權或授權條件。

## 版本查詢命令

從專案根目錄重查目前解析值：

```sh
./gradlew --no-daemon --version
./gradlew --no-daemon dependencyInsight --dependency spring-webmvc --configuration mvcStarterCompileClasspath
./gradlew --no-daemon dependencyInsight --dependency spring-ai-client-chat --configuration mvcStarterCompileClasspath
./gradlew --no-daemon dependencyInsight --dependency spring-boot-autoconfigure --configuration mvcStarterCompileClasspath
./gradlew --no-daemon dependencyInsight --dependency tomcat-embed-core --configuration mvcStarterRuntimeClasspath
./gradlew --no-daemon dependencyInsight --dependency jackson-databind --configuration mvcStarterRuntimeClasspath
```

`./gradlew --no-daemon --version` 和五項 `dependencyInsight` 命令已在 2026-12-27 實際執行。Gradle 查詢結果是 9.9.4；依賴結果分別是 Spring Framework 7.1.1、Spring AI 2.1.1、Spring Boot 4.2.1、Tomcat 11.0.30 和 Jackson 3.1.9。官方版本狀態會變動；此文件記錄查核日觀察值，不用「最新」描述未查核的未來狀態。

## MVC SSE timeout 實測

Spring Framework 7.1.1 的 `StreamingResponseBodyReturnValueHandler` 透過 `WebAsyncManager` 啟動 async request。Spring MVC 文件說明，未指定 request timeout 時會採用 servlet container timeout。Tomcat 11.0.30 的 HTTP connector 文件記錄 async timeout 預設為 30,000 ms。Tomcat `connectionTimeout` 管理 request line 和 request body 讀取，不能延長已開始的 async response。

先前修正前在自行清理的暫存專案副本中執行 `runDemo`，將 demo generator 設為阻塞 35 秒，並設 `agui.sse.timeout=40s`、`agui.sse.heartbeat-interval=1s`。`curl -N --max-time 34` 在約 31 秒收到 EOF，收到 30 個 heartbeat，沒有 `RUN_FINISHED`。這證明 Tomcat 的預設 async timeout 先結束 response。

先前修正後以相同的暫存副本和設定重跑。`curl -N --max-time 38` 在 35 秒收到 34 個 heartbeat，接著收到內容、訊息結束和 `RUN_FINISHED`，然後正常結束。controller 將目前 request 的 MVC async timeout 設為 `agui.sse.timeout` 加一個 heartbeat interval，保留時間送出 `PRODUCER_TIMEOUT`。此修正不更動全域 MVC timeout 或 executor。

另一位驗收者在 2026-12-27 05:48:28–06:18:28 台北時間做了先前實驗。實驗只在暫存副本的 `127.0.0.1` 執行；只讓指定 `runId` 的 generator 以 `Thread.sleep` 阻塞，並記錄 `InterruptedException`。實驗沒有覆寫 `agui.sse` 設定。HTTP 回應為 200，串流實際持續 1800.061 秒，送出 120 個 heartbeat，最後送出 `RUN_ERROR`，code 為 `PRODUCER_TIMEOUT`，隨後 EOF。generator 的中斷紀錄與終止 event 在同一毫秒。同期正常請求收到五個 event frame 並到達 `RUN_FINISHED`。原始暫存副本已清理。這項證據只描述該暫存副本和本機 loopback 實驗，不代表其他環境。

短整合測試另以同一個 embedded Tomcat app 並行送出成功 run、producer error、model error 和 client disconnect，驗證 run identity 不交錯，且斷線會中斷阻塞 generator。UTF-8 request、empty body、錯型、timeout 和 frame flush 由 HTTP 測試覆蓋。這些測試不代表其他 servlet container、代理、Ingress 或高併發容量已通過驗收。

## Demo 瀏覽器驗收

查核日期：2026-12-27。Playwright 官方文件建議以 role 和 label 等使用者可見 locator 操作頁面，使用自動等待檢查互動結果；本 repository 的選用腳本採用這種方式，不把 HTML 內部 JS 名稱當成 UI 行為證據。依據：[Playwright locators](https://playwright.dev/docs/locators)、[Playwright tests](https://playwright.dev/docs/writing-tests)、[Locator API](https://playwright.dev/docs/api/class-locator)。

以 `npm install --prefix build/playwright --no-save playwright@1.66.1` 安裝；Chromium 由該套件的 `playwright install chromium` 安裝。`node scripts/demo-playwright.cjs` 對本機 package demo 執行六個 `/agent` POST，檢查預設七個 event 按順序逐幀呈現、三個 delta 文字、request 和 event JSON 的複製拒絕備援、清空保留草稿、合成 IME Enter、慢速 run 停止及重跑、錯誤終止，以及 390px 無水平溢位。通過後在 1366px 和 390px viewport 擷取正常完成狀態畫面。這是選用驗收，不加入 Gradle `check`，不要求一般開發者安裝 Node、npm 或瀏覽器。測試腳本和重跑指令見[README](../../README.md#驗證與文件)。

IME 由 synthetic `KeyboardEvent` 覆蓋 `isComposing` 和 `keyCode === 229`，沒有用作業系統實際 IME 輸入；剪貼簿拒絕由測試注入，不代表測量了各瀏覽器的權限提示。實測只用 Playwright Chromium，沒有涵蓋其他瀏覽器或真實使用者 IME。
