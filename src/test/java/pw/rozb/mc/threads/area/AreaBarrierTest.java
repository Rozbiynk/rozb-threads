package pw.rozb.mc.threads.area;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AreaBarrierTest {
	private final List<String> ran = new ArrayList<>();

	@BeforeEach
	void empty() {
		// очереди общие на процесс: остатки других тестов
		AreaBarrier.apply();
	}

	private void fillAll() {
		AreaBarrier.data(() -> ran.add("data"));
		AreaBarrier.world(() -> ran.add("world"));
		AreaBarrier.blocks(() -> ran.add("blocks"));
		AreaBarrier.tracking(() -> ran.add("tracking"));
		AreaBarrier.tickList(() -> ran.add("tickList"));
	}

	@Test
	void applyRunsAllInOrder() {
		fillAll();
		assertEquals(5, AreaBarrier.apply());
		assertEquals(List.of("tickList", "tracking", "blocks", "world", "data"), ran);
	}

	@Test
	void afterTimeoutDropsWorldWriters() {
		fillAll();
		AreaBarrier.world(() -> ran.add("world2"));
		AreaBarrier.Partial p = AreaBarrier.applyAfterTimeout();
		assertEquals(3, p.applied());
		assertEquals(3, p.dropped());
		assertEquals(List.of("tickList", "tracking", "data"), ran);
		// отброшенное не всплывает на следующем барьере
		assertEquals(0, AreaBarrier.apply());
	}
}
