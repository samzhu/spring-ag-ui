package io.github.samzhu.agui.core;

/** AG-UI 1.0 的非失敗取消結果。 */
public record CancelledOutcome() implements RunFinishedOutcome {
	@Override
	public String type() { return "cancelled"; }
}
