package io.github.samzhu.agui.core;

/**
 * 開啟一筆串流文字訊息。
 *
 * @param messageId 訊息識別碼
 * @param role AG-UI 文字訊息角色
 */
public record TextMessageStart(String messageId, String role) implements AguiEvent {
	/** 驗證訊息識別碼和 AG-UI 文字角色。 */
	public TextMessageStart {
		java.util.Objects.requireNonNull(messageId, "messageId 不可為 null");
		java.util.Objects.requireNonNull(role, "role 不可為 null");
		if (!java.util.List.of("developer", "system", "assistant", "user").contains(role)) {
			throw new IllegalArgumentException("role 不符合 AG-UI 1.0 TextMessageRole");
		}
	}

	@Override
	public String type() { return "TEXT_MESSAGE_START"; }
}
