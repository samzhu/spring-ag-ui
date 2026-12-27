package io.github.samzhu.agui.core;

/** AG-UI producer 目前支援的事件型別。 */
public sealed interface AguiEvent permits RunStarted, TextMessageStart, TextMessageContent,
		TextMessageEnd, RunFinished, RunError {

	/** 回傳符合 AG-UI schema 的事件名稱。
	 *
	 * @return 事件名稱
	 */
	String type();
}
