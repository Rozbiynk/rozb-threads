package pw.rozb.mc.threads.tracker;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StepOrderTest {
	@Test
	void heavyFirstStableOnTies() {
		StepOrder o = new StepOrder();
		int[] out = new int[6];
		o.heavyFirst(new int[] {5, 900, 0, 900, 17, 5}, 6, out);
		assertArrayEquals(new int[] {1, 3, 4, 0, 5, 2}, out);
	}

	@Test
	void permutationSortedByWeight() {
		StepOrder o = new StepOrder();
		Random rnd = new Random(3);
		for (int round = 0; round < 200; round++) {
			int n = rnd.nextInt(300);
			int[] w = new int[n + 3];
			for (int i = 0; i < w.length; i++) w[i] = rnd.nextInt(round % 2 == 0 ? 10 : 1_000_000);
			int[] out = new int[n];
			o.heavyFirst(w, n, out);
			boolean[] seen = new boolean[n];
			for (int k = 0; k < n; k++) {
				assertTrue(!seen[out[k]], "повтор номера");
				seen[out[k]] = true;
				if (k > 0) {
					int a = out[k - 1], b = out[k];
					assertTrue(w[a] > w[b] || w[a] == w[b] && a < b, "порядок на " + k);
				}
			}
		}
	}
}
