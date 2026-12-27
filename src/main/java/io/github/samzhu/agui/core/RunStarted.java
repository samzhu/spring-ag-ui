package io.github.samzhu.agui.core;

/** 宣告 producer 開始 AG-UI run。
 *
 * @param threadId 對話識別碼
 * @param runId 此次 run 的識別碼
 * @param protocolVersion producer 宣告的協定版本，可為 null
 */
public record RunStarted(String threadId, String runId, String protocolVersion) implements AguiEvent {
	/** 驗證必要的 run 識別碼。 */
	public RunStarted {
		java.util.Objects.requireNonNull(threadId, "threadId 不可為 null");
		java.util.Objects.requireNonNull(runId, "runId 不可為 null");
	}

	@Override
	public String type() { return "RUN_STARTED"; }
}
