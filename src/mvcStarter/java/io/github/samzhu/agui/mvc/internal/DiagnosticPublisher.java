package io.github.samzhu.agui.mvc.internal;

import io.github.samzhu.agui.core.AguiEvent;
import java.util.concurrent.Flow;
import java.util.function.Consumer;

/**
 * Starter 內部支援 API：只供 starter 元件在訂閱範圍傳遞原始失敗物件，
 * 不供應用程式 publisher 設定診斷 phase 或 outcome。
 */
public interface DiagnosticPublisher extends Flow.Publisher<AguiEvent> {

	/**
	 * 以一般 Flow 訂閱語意訂閱 publisher。
	 * @param subscriber 接收事件的 subscriber
	 */
	@Override
	default void subscribe(Flow.Subscriber<? super AguiEvent> subscriber) {
		subscribeWithDiagnostics(subscriber, ignored -> { });
	}

	/**
	 * 訂閱並將轉換前的上游失敗交給 starter 內部觀察者。
	 * @param subscriber 接收事件的 subscriber
	 * @param failures 接收未格式化的上游錯誤；僅限 starter 內部使用，不得記錄原始物件
	 */
	void subscribeWithDiagnostics(Flow.Subscriber<? super AguiEvent> subscriber, Consumer<Throwable> failures);
}
