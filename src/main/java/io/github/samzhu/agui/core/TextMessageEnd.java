package io.github.samzhu.agui.core;

/**
 * 關閉一筆串流文字訊息。
 *
 * @param messageId 已開啟訊息的識別碼
 */
public record TextMessageEnd(String messageId) implements AguiEvent {
	/** 驗證訊息識別碼不可為 null。 */
	public TextMessageEnd {
		java.util.Objects.requireNonNull(messageId, "messageId 不可為 null");
	}

	@Override
	public String type() { return "TEXT_MESSAGE_END"; }
}
