package io.github.samzhu.agui.core;

/**
 * 為開啟中的文字訊息附加內容。
 *
 * @param messageId 已開啟訊息的識別碼
 * @param delta 本次新增文字
 */
public record TextMessageContent(String messageId, String delta) implements AguiEvent {
	/** 驗證訊息識別碼和文字內容不可為 null。 */
	public TextMessageContent {
		java.util.Objects.requireNonNull(messageId, "messageId 不可為 null");
		java.util.Objects.requireNonNull(delta, "delta 不可為 null");
	}

	@Override
	public String type() { return "TEXT_MESSAGE_CONTENT"; }
}
