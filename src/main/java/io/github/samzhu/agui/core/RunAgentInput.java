package io.github.samzhu.agui.core;

import java.util.List;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 啟動單一 AG-UI run 的輸入資料。
 *
 * @param threadId 對話識別碼
 * @param runId 此次 run 的識別碼
 * @param messages 完整且有序的輸入訊息
 * @param protocolVersion 呼叫端宣告的 AG-UI 版本，可為 null
 * @param fields 其他已解析的輸入欄位
 */
public record RunAgentInput(String threadId, String runId, List<Message> messages, String protocolVersion,
		Map<String, Object> fields) {
	/**
	 * 驗證 run 識別碼並複製輸入集合。
	 *
	 * @param threadId 對話識別碼
	 * @param runId 此次 run 的識別碼
	 * @param messages 完整且有序的輸入訊息
	 * @param protocolVersion 呼叫端宣告的 AG-UI 版本，可為 null
	 * @param fields 其他已解析的輸入欄位
	 */
	public RunAgentInput {
		if (threadId == null || threadId.isBlank() || runId == null || runId.isBlank()) {
			throw new IllegalArgumentException("threadId 與 runId 不可為空白");
		}
		java.util.Objects.requireNonNull(messages, "messages 不可為 null");
		if (messages.stream().anyMatch(java.util.Objects::isNull)) {
			throw new IllegalArgumentException("messages 不可包含 null");
		}
		messages = List.copyOf(messages);
		fields = immutableMap(java.util.Objects.requireNonNull(fields, "fields 不可為 null"));
	}

	/**
	 * 建立不含額外輸入欄位的 run。
	 *
	 * @param threadId 對話識別碼
	 * @param runId 此次 run 的識別碼
	 * @param messages 完整且有序的輸入訊息
	 * @param protocolVersion 呼叫端宣告的 AG-UI 版本，可為 null
	 */
	public RunAgentInput(String threadId, String runId, List<Message> messages, String protocolVersion) {
		this(threadId, runId, messages, protocolVersion, Map.of());
	}

	/**
	 * 對話歷史中的單筆訊息。
	 *
	 * @param id 訊息識別碼
	 * @param role AG-UI 訊息角色
	 * @param content 文字或已解析的 JSON 內容
	 * @param fields 其他已解析的訊息欄位
	 */
	public record Message(String id, String role, Object content, Map<String, Object> fields) {
		/**
		 * 驗證訊息欄位並複製可變集合。
		 *
		 * @param id 訊息識別碼
		 * @param role AG-UI 訊息角色
		 * @param content 文字或已解析的 JSON 內容
		 * @param fields 其他已解析的訊息欄位
		 */
		public Message {
			if (id == null || id.isBlank() || role == null || !List.of("system", "developer", "assistant", "user", "tool", "activity", "reasoning").contains(role)
					|| (content == null && !"assistant".equals(role))) {
				throw new IllegalArgumentException("message 必須有 id、支援的 role，以及該 role 所需欄位");
			}
			content = immutableValue(content);
			fields = immutableMap(java.util.Objects.requireNonNull(fields, "fields 不可為 null"));
		}

		/**
		 * 建立不含額外欄位的訊息。
		 *
		 * @param id 訊息識別碼
		 * @param role AG-UI 訊息角色
		 * @param content 文字或已解析的 JSON 內容
		 */
		public Message(String id, String role, Object content) { this(id, role, content, Map.of()); }
	}

	private static Map<String, Object> immutableMap(Map<String, Object> source) {
		Map<String, Object> copy = new LinkedHashMap<>();
		source.forEach((key, value) -> copy.put(java.util.Objects.requireNonNull(key, "fields key 不可為 null"), immutableValue(value)));
		return Collections.unmodifiableMap(copy);
	}

	private static Object immutableValue(Object value) {
		if (value instanceof Map<?, ?> map) {
			Map<Object, Object> copy = new LinkedHashMap<>();
			map.forEach((key, nested) -> copy.put(key, immutableValue(nested)));
			return Collections.unmodifiableMap(copy);
		}
		if (value instanceof List<?> list) {
			List<Object> copy = new ArrayList<>(list.size());
			list.forEach(nested -> copy.add(immutableValue(nested)));
			return Collections.unmodifiableList(copy);
		}
		return value;
	}
}
