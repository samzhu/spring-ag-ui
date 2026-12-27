package io.github.samzhu.agui.core;

import java.math.BigInteger;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AG-UI protocol version，以數值比較 major 與 minor。
 *
 * @param major 主版本號
 * @param minor 次版本號
 */
public record ProtocolVersion(BigInteger major, BigInteger minor) implements Comparable<ProtocolVersion> {
	private static final Pattern FORMAT = Pattern.compile("([0-9]+)\\.([0-9]+)");

	/**
	 * 建立非負的 major 與 minor 版本。
	 *
	 * @param major 主版本號
	 * @param minor 次版本號
	 * @throws IllegalArgumentException 任一版本號為負數時
	 */
	public ProtocolVersion {
		Objects.requireNonNull(major, "major 不可為 null");
		Objects.requireNonNull(minor, "minor 不可為 null");
		if (major.signum() < 0 || minor.signum() < 0) {
			throw new IllegalArgumentException("版本號不可為負數");
		}
	}

	/**
	 * 解析純數字的 MAJOR.MINOR；格式不符時回傳空值。
	 *
	 * @param value 版本字串
	 * @return 解析結果；輸入為 null 或格式不符時為空
	 */
	public static java.util.Optional<ProtocolVersion> parse(String value) {
		if (value == null) return java.util.Optional.empty();
		Matcher match = FORMAT.matcher(value);
		if (!match.matches()) return java.util.Optional.empty();
		return java.util.Optional.of(new ProtocolVersion(new BigInteger(match.group(1)), new BigInteger(match.group(2))));
	}

	/**
	 * 依 major、minor 數值順序比較版本。
	 *
	 * @param other 比較對象
	 * @return 小於、等於或大於零的比較結果
	 */
	@Override
	public int compareTo(ProtocolVersion other) {
		Objects.requireNonNull(other, "other 不可為 null");
		int majorOrder = major.compareTo(other.major);
		return majorOrder != 0 ? majorOrder : minor.compareTo(other.minor);
	}

	@Override
	public String toString() {
		return major + "." + minor;
	}
}
