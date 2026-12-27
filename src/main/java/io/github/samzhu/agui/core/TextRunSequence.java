package io.github.samzhu.agui.core;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 驗證單一 RunAgentInput 對應的文字 run 事件順序；呼叫端須序列化所有呼叫。 */
public final class TextRunSequence {
	private final RunAgentInput input;
	private final Map<String, String> messageRoles = new HashMap<>();
	private final Set<String> openMessages = new HashSet<>();
	private boolean started;
	private boolean terminal;
	private boolean finished;

	/**
	 * 建立單一 run 的順序驗證器。
	 *
	 * @param input 預期的 run 輸入與識別碼
	 */
	public TextRunSequence(RunAgentInput input) {
		this.input = Objects.requireNonNull(input, "input 不可為 null");
	}

	/**
	 * 接受下一個事件；不符合單一文字 run 順序時拋出 IllegalArgumentException。
	 *
	 * @param event 下一個 AG-UI 事件
	 * @throws IllegalArgumentException 事件順序、識別碼或開啟項目狀態不符合規格時
	 */
	public void accept(AguiEvent event) {
		Objects.requireNonNull(event, "event 不可為 null");
		if (terminal) {
			if (finished && event instanceof RunError) {
				finished = false;
				return;
			}
			throw new IllegalArgumentException("終止事件後不可再有事件");
		}
		if (!started) {
			if (event instanceof RunError) {
				terminal = true;
				return;
			}
			if (!(event instanceof RunStarted start)
					|| !input.threadId().equals(start.threadId()) || !input.runId().equals(start.runId())
					|| !"1.0".equals(start.protocolVersion())) {
				throw new IllegalArgumentException("run 必須以相符的 RUN_STARTED 或 RUN_ERROR 開始");
			}
			started = true;
			return;
		}
		if (event instanceof RunError) {
			terminal = true;
			return;
		}
		if (event instanceof RunStarted) throw new IllegalArgumentException("run 不可重複開始");
		if (event instanceof TextMessageStart start) {
			String role = messageRoles.get(start.messageId());
			if (!openMessages.add(start.messageId()) || role != null && !role.equals(start.role())) {
				throw new IllegalArgumentException("文字訊息重複開啟或角色與先前不符");
			}
			messageRoles.putIfAbsent(start.messageId(), start.role());
			return;
		}
		if (event instanceof TextMessageContent content) {
			if (!openMessages.contains(content.messageId())) throw new IllegalArgumentException("文字內容沒有開啟中的訊息");
			return;
		}
		if (event instanceof TextMessageEnd end) {
			if (!openMessages.remove(end.messageId())) throw new IllegalArgumentException("文字訊息結束事件沒有開啟中的訊息");
			return;
		}
		if (event instanceof RunFinished finished) {
			if (!input.threadId().equals(finished.threadId()) || !input.runId().equals(finished.runId())
					|| !openMessages.isEmpty()) {
				throw new IllegalArgumentException("run 結束時識別碼不符或仍有開啟中的文字訊息");
			}
			terminal = true;
			this.finished = true;
			return;
		}
		throw new IllegalArgumentException("不支援的事件");
	}

	/** 回報是否已接受終止事件。
	 *
	 * @return 已接受 run 終止事件時為 true
	 */
	public boolean terminal() { return terminal; }
}
