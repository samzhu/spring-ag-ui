package io.github.samzhu.agui.core;

import java.util.HashSet;
import java.util.Set;

/** 集中處理 run 與輸出文字訊息的識別碼。 */
public final class RunIdentity {
	private RunIdentity() { }

	/**
	 * 回傳不與輸入對話訊息重複的輸出 messageId。
	 *
	 * @param input run 輸入
	 * @return 可用於 assistant 輸出訊息的識別碼
	 */
	public static String availableMessageId(RunAgentInput input) {
		java.util.Objects.requireNonNull(input, "input 不可為 null");
		Set<String> used = new HashSet<>();
		input.messages().forEach(message -> used.add(message.id()));
		String base = input.runId() + "-message";
		if (!used.contains(base)) return base;
		int suffix = 2;
		while (used.contains(base + "-" + suffix)) suffix++;
		return base + "-" + suffix;
	}
}
