package pw.rozb.mc.threads.tracker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SendBufferTest {
	@Test
	void keepsOrderKindsAndForeignTrackers() {
		SendBuffer b = new SendBuffer();
		Object owner = "t0", other = "t1", filter = new Object();
		for (int i = 0; i < 5; i++) b.add(3, owner, owner, i % 2 == 0 ? SendBuffer.TRACKING : SendBuffer.SELF, "p" + i);
		b.add(3, owner, other, SendBuffer.TRACKING, "foreign");
		b.add(3, owner, owner, filter, "filtered");
		List<String> out = new ArrayList<>();
		int n = b.flush(3, owner, (t, k, p) -> out.add(t + ":" + (k == SendBuffer.TRACKING ? "T" : k == SendBuffer.SELF ? "S" : "F") + ":" + p));
		assertEquals(7, n);
		assertEquals(List.of("t0:T:p0", "t0:S:p1", "t0:T:p2", "t0:S:p3", "t0:T:p4", "t1:T:foreign", "t0:F:filtered"), out);
		assertTrue(b.empty(3));
		assertEquals(0, b.flush(3, owner, (t, k, p) -> out.add("again")));
		assertEquals(7, out.size());
	}

	@Test
	void slotsAreIndependentAndGrow() {
		SendBuffer b = new SendBuffer();
		b.ensure(1000);
		b.add(999, "a", "a", SendBuffer.TRACKING, 1);
		b.add(0, "b", "b", SendBuffer.TRACKING, 2);
		List<Object> out = new ArrayList<>();
		b.flush(0, "b", (t, k, p) -> out.add(p));
		b.drop(999);
		assertEquals(List.of(2), out);
		assertTrue(b.empty(999));
	}

	@Test
	void failedSendDoesNotRepeat() {
		SendBuffer b = new SendBuffer();
		b.add(1, "a", "a", SendBuffer.TRACKING, 1);
		assertThrows(IllegalStateException.class, () -> b.flush(1, "a", (t, k, p) -> {
			throw new IllegalStateException();
		}));
		assertTrue(b.empty(1));
	}
}
