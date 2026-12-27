package io.github.samzhu.agui.core;

/** 關閉未失敗的 AG-UI run。
 *
 * @param threadId 對話識別碼
 * @param runId 此次 run 的識別碼
 * @param outcome 結束原因；省略時代表成功
 */
public record RunFinished(String threadId, String runId, RunFinishedOutcome outcome) implements AguiEvent {
	/** 驗證必要的 run 識別碼。 */
	public RunFinished {
		java.util.Objects.requireNonNull(threadId, "threadId 不可為 null");
		java.util.Objects.requireNonNull(runId, "runId 不可為 null");
	}

	/**
	 * 建立成功結束的 run；省略 outcome 代表成功。
	 *
	 * @param threadId 對話識別碼
	 * @param runId 此次 run 的識別碼
	 */
	public RunFinished(String threadId, String runId) {
		this(threadId, runId, null);
	}

	@Override
	public String type() { return "RUN_FINISHED"; }
}
