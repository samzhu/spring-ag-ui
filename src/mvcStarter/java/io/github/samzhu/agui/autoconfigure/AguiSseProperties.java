package io.github.samzhu.agui.autoconfigure;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 設定 AG-UI SSE heartbeat 與單次 response 的絕對逾時。 */
@ConfigurationProperties(prefix = "agui.sse")
public class AguiSseProperties {

	private Duration heartbeatInterval = Duration.ofSeconds(15);
	private Duration timeout = Duration.ofMinutes(30);

	/** 建立預設 SSE 設定。 */
	public AguiSseProperties() { }

	/** 回傳 heartbeat 間隔。
	 *
	 * @return heartbeat 間隔，預設 15 秒
	 */
	public Duration getHeartbeatInterval() { return heartbeatInterval; }

	/** 設定 heartbeat 間隔。
	 *
	 * @param heartbeatInterval heartbeat 間隔，必須大於零
	 */
	public void setHeartbeatInterval(Duration heartbeatInterval) { this.heartbeatInterval = heartbeatInterval; }

	/** 回傳單次 SSE response 的上限。
	 *
	 * @return 絕對逾時，預設 30 分鐘
	 */
	public Duration getTimeout() { return timeout; }

	/** 設定單次 SSE response 的上限。
	 *
	 * @param timeout 絕對逾時，必須大於零
	 */
	public void setTimeout(Duration timeout) { this.timeout = timeout; }
}
