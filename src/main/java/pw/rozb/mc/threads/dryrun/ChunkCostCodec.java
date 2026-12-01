package pw.rozb.mc.threads.dryrun;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/**
 * Сжатая запись «чанк → наносекунды по категориям» одного мира за один тик. Формат (все числа — varint, со знаком —
 * zigzag): число чанков; для каждого чанка по возрастанию (x, z): x минус x прошлого чанка, z минус z прошлого чанка,
 * байт-маска категорий (бит — {@link DryRunCategory#ordinal()}), затем наносекунды по каждой категории из маски по
 * возрастанию номера. Обычный чанк занимает 4–8 байт. Чистая Java.
 */
public final class ChunkCostCodec {
	private ChunkCostCodec() {
	}

	/** Чанки одного мира за тик: координаты и наносекунды, {@code nanos[i * COUNT + категория]}. */
	public record Chunks(int n, int[] x, int[] z, long[] nanos) {
		public long nanos(int i, int cat) {
			return nanos[i * DryRunCategory.COUNT + cat];
		}

		/** Сумма по категориям маски у чанка {@code i}. */
		public long sum(int i, int catMask) {
			long s = 0;
			int base = i * DryRunCategory.COUNT;
			for (int c = 0; c < DryRunCategory.COUNT; c++) if ((catMask & (1 << c)) != 0) s += nanos[base + c];
			return s;
		}
	}

	/** Собирает чанки одного мира в любом порядке, повторы складывает. */
	public static final class Builder {
		private final LongLongMap index = new LongLongMap(256);
		private int n;
		private int[] x = new int[256];
		private int[] z = new int[256];
		private long[] nanos = new long[256 * DryRunCategory.COUNT];

		public void add(int cx, int cz, int cat, long ns) {
			long k = ((long) cx << 32) | (cz & 0xFFFFFFFFL);
			if (k == LongLongMap.EMPTY) k = LongLongMap.EMPTY + 1; // чанк (-2^31, 0) не встречается, но ключ не должен совпасть с пустым
			int i;
			if (index.contains(k)) {
				i = (int) index.get(k);
			} else {
				i = n++;
				if (i == x.length) {
					x = Arrays.copyOf(x, i * 2);
					z = Arrays.copyOf(z, i * 2);
					nanos = Arrays.copyOf(nanos, i * 2 * DryRunCategory.COUNT);
				}
				x[i] = cx;
				z[i] = cz;
				index.add(k, i);
			}
			nanos[i * DryRunCategory.COUNT + cat] += ns;
		}

		public int size() {
			return n;
		}

		public Chunks build() {
			Integer[] ord = new Integer[n];
			for (int i = 0; i < n; i++) ord[i] = i;
			Arrays.sort(ord, (a, b) -> x[a] != x[b] ? Integer.compare(x[a], x[b]) : Integer.compare(z[a], z[b]));
			int[] ox = new int[n], oz = new int[n];
			long[] on = new long[n * DryRunCategory.COUNT];
			for (int j = 0; j < n; j++) {
				int i = ord[j];
				ox[j] = x[i];
				oz[j] = z[i];
				System.arraycopy(nanos, i * DryRunCategory.COUNT, on, j * DryRunCategory.COUNT, DryRunCategory.COUNT);
			}
			return new Chunks(n, ox, oz, on);
		}
	}

	public static byte[] encode(Chunks c) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(16 + c.n() * 8);
		writeVar(out, c.n());
		int px = 0, pz = 0;
		for (int i = 0; i < c.n(); i++) {
			writeVar(out, zig(c.x()[i] - (long) px));
			writeVar(out, zig(c.z()[i] - (long) pz));
			px = c.x()[i];
			pz = c.z()[i];
			int mask = 0;
			for (int k = 0; k < DryRunCategory.COUNT; k++) if (c.nanos(i, k) != 0) mask |= 1 << k;
			out.write(mask);
			for (int k = 0; k < DryRunCategory.COUNT; k++) if ((mask & (1 << k)) != 0) writeVar(out, Math.max(0, c.nanos(i, k)));
		}
		return out.toByteArray();
	}

	public static Chunks decode(byte[] b) {
		int[] pos = {0};
		int n = (int) readVar(b, pos);
		int[] x = new int[n], z = new int[n];
		long[] nanos = new long[n * DryRunCategory.COUNT];
		long px = 0, pz = 0;
		for (int i = 0; i < n; i++) {
			px += unzig(readVar(b, pos));
			pz += unzig(readVar(b, pos));
			x[i] = (int) px;
			z[i] = (int) pz;
			int mask = b[pos[0]++] & 0xFF;
			for (int k = 0; k < DryRunCategory.COUNT; k++) {
				if ((mask & (1 << k)) != 0) nanos[i * DryRunCategory.COUNT + k] = readVar(b, pos);
			}
		}
		return new Chunks(n, x, z, nanos);
	}

	static long zig(long v) {
		return (v << 1) ^ (v >> 63);
	}

	static long unzig(long v) {
		return (v >>> 1) ^ -(v & 1);
	}

	static void writeVar(ByteArrayOutputStream out, long v) {
		while ((v & ~0x7FL) != 0) {
			out.write((int) ((v & 0x7F) | 0x80));
			v >>>= 7;
		}
		out.write((int) v);
	}

	static long readVar(byte[] b, int[] pos) {
		long v = 0;
		int shift = 0;
		while (true) {
			int x = b[pos[0]++] & 0xFF;
			v |= (long) (x & 0x7F) << shift;
			if ((x & 0x80) == 0) return v;
			shift += 7;
			if (shift > 63) throw new IllegalArgumentException("varint длиннее 10 байт");
		}
	}
}
