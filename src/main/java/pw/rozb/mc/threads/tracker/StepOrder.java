package pw.rozb.mc.threads.tracker;

import java.util.Arrays;

/**
 * Порядок задач шага пула: тяжёлые первыми. Пул раздаёт куски по порядку номеров, и тяжёлая задача, взятая последней,
 * растягивает шаг на всю свою длину, пока остальные потоки уже ждут; если тяжёлые идут первыми, в конце остаются
 * лёгкие и хвост короче. На результат шага порядок не влияет, если задачи пишут только своё. Чистая Java.
 */
final class StepOrder {
	private long[] keys = new long[16];

	/**
	 * Номера {@code 0..n-1} по убыванию веса, при равном весе — по возрастанию номера, в {@code out}. Вес — не
	 * отрицательный.
	 */
	void heavyFirst(int[] weight, int n, int[] out) {
		if (keys.length < n) keys = new long[Math.max(n, keys.length * 2)];
		for (int i = 0; i < n; i++) keys[i] = (long) (Integer.MAX_VALUE - Math.max(0, weight[i])) << 32 | i;
		Arrays.sort(keys, 0, n);
		for (int i = 0; i < n; i++) out[i] = (int) keys[i];
	}
}
