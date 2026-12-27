package io.github.samzhu.agui.core;

import java.util.concurrent.Flow;

/** 以 JDK Flow publisher 產生有序 AG-UI 事件；事件執行緒與排程由各實作決定。 */
@FunctionalInterface
public interface RunProducer {
	/**
	 * 建立輸入 run 的事件串流；實作須遵守 Flow demand、序列化事件並處理取消。
	 *
	 * @param input 已驗證的 run 輸入
	 * @return 依序發出 run 事件的 publisher
	 */
	Flow.Publisher<AguiEvent> run(RunAgentInput input);
}
