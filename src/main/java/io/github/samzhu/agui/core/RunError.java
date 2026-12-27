package io.github.samzhu.agui.core;

/**
 * 宣告 AG-UI run 以失敗結束。
 *
 * @param message 不含敏感資料的錯誤說明
 * @param code 可選的穩定錯誤代碼
 */
public record RunError(String message, String code) implements AguiEvent {
	/** 驗證錯誤說明不可為 null。 */
	public RunError {
		java.util.Objects.requireNonNull(message, "message 不可為 null");
	}

	@Override
	public String type() { return "RUN_ERROR"; }
}
