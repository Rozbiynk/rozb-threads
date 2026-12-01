package pw.rozb.mc.threads.tracker;

/**
 * Отметки задач шага пула ({@link TrackerPool}) без общих записей: задачи куска выполняет один поток подряд по
 * возрастанию номера, поэтому у каждого куска свой счётчик и свой отрезок массива. После барьера главный поток читает
 * отметки в нужном порядке — по возрастанию или по убыванию номера задачи, независимо от того, какой поток какой
 * кусок взял. Чистая Java.
 */
final class ChunkMarks {
	private int[] at = new int[0];
	private int[] count = new int[0];
	private int chunk = 1, chunks;

	/** Перед шагом (главный поток): {@code items} задач кусками по {@code chunk} — как их режет {@link TrackerPool#run}. */
	void reset(int items, int chunk) {
		this.chunk = Math.max(1, chunk);
		chunks = (items + this.chunk - 1) / this.chunk;
		if (at.length < chunks * this.chunk) at = new int[chunks * this.chunk];
		if (count.length < chunks) count = new int[Math.max(chunks, count.length * 2)];
		java.util.Arrays.fill(count, 0, chunks, 0);
	}

	/** Отметить задачу {@code i}: зовёт поток, выполняющий её кусок. */
	void mark(int i) {
		int c = i / chunk;
		at[c * chunk + count[c]++] = i;
	}

	int chunks() {
		return chunks;
	}

	/** Отметок в куске {@code c}. */
	int count(int c) {
		return count[c];
	}

	/** {@code k}-я по возрастанию отметка куска {@code c}. */
	int at(int c, int k) {
		return at[c * chunk + k];
	}

	/** Сколько всего отметок. */
	int size() {
		int n = 0;
		for (int c = 0; c < chunks; c++) n += count[c];
		return n;
	}
}
