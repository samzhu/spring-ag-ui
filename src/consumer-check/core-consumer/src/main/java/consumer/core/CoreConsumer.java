package consumer.core;

import io.github.samzhu.agui.core.RunAgentInput;
import io.github.samzhu.agui.core.RunProducer;
import io.github.samzhu.agui.core.TextRunProducer;
import java.util.List;

public final class CoreConsumer {
	public static void main(String[] args) {
		RunProducer producer = new TextRunProducer(input -> "core consumer");
		if (producer.run(new RunAgentInput("thread", "run", List.of(), "1.0")) == null) {
			throw new AssertionError("core producer returned no publisher");
		}
	}
}
