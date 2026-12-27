package io.github.samzhu.agui.core;

/** 使用 JDK 字串操作將核心 AG-UI 事件編碼為 JSON。 */
public final class AguiJsonCodec {

	/** 建立不依賴外部 JSON 函式庫的事件編碼器。 */
	public AguiJsonCodec() { }

	/**
	 * 將支援的 AG-UI 事件編碼為 JSON 字串。
	 * @param event 要編碼的 AG-UI 事件
	 * @return 單一 JSON object
	 * @throws NullPointerException event 為 null 時
	 * @throws IllegalArgumentException event 型別不受支援時
	 */
	public String encode(AguiEvent event) {
		java.util.Objects.requireNonNull(event, "event 不可為 null");
		if (event instanceof RunStarted value) {
			return "{\"type\":\"RUN_STARTED\",\"threadId\":" + quote(value.threadId())
					+ ",\"runId\":" + quote(value.runId())
					+ (value.protocolVersion() == null ? "" : ",\"protocolVersion\":" + quote(value.protocolVersion())) + "}";
		}
		if (event instanceof TextMessageStart value) {
			return "{\"type\":\"TEXT_MESSAGE_START\",\"messageId\":" + quote(value.messageId())
					+ ",\"role\":" + quote(value.role()) + "}";
		}
		if (event instanceof TextMessageContent value) {
			return "{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":" + quote(value.messageId())
					+ ",\"delta\":" + quote(value.delta()) + "}";
		}
		if (event instanceof TextMessageEnd value) {
			return "{\"type\":\"TEXT_MESSAGE_END\",\"messageId\":" + quote(value.messageId()) + "}";
		}
		if (event instanceof RunFinished value) {
			return "{\"type\":\"RUN_FINISHED\",\"threadId\":" + quote(value.threadId())
					+ ",\"runId\":" + quote(value.runId())
					+ (value.outcome() == null ? "" : ",\"outcome\":{\"type\":" + quote(value.outcome().type()) + "}") + "}";
		}
		if (event instanceof RunError value) {
			return "{\"type\":\"RUN_ERROR\",\"message\":" + quote(value.message())
					+ (value.code() == null ? "" : ",\"code\":" + quote(value.code())) + "}";
		}
		throw new IllegalArgumentException("不支援的事件型別");
	}

	private String quote(String value) {
		StringBuilder result = new StringBuilder("\"");
		for (int i = 0; i < value.length(); i++) {
			char character = value.charAt(i);
			switch (character) {
				case '"' -> result.append("\\\"");
				case '\\' -> result.append("\\\\");
				case '\b' -> result.append("\\b");
				case '\f' -> result.append("\\f");
				case '\n' -> result.append("\\n");
				case '\r' -> result.append("\\r");
				case '\t' -> result.append("\\t");
				default -> {
					if (character < 0x20) result.append("\\u%04x".formatted((int) character));
					else result.append(character);
				}
			}
		}
		return result.append('"').toString();
	}
}
