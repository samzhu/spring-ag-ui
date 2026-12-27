package io.github.samzhu.agui.core;

/** RUN_FINISHED 的結束原因。 */
public sealed interface RunFinishedOutcome permits CancelledOutcome {
	/** 回傳 AG-UI outcome 名稱。
	 *
	 * @return outcome 名稱
	 */
	String type();
}
