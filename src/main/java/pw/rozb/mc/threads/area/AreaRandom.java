package pw.rozb.mc.threads.area;

import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;

/**
 * Случайность мира на поток : в поле {@code Level.random} стоит эта обёртка. Поток области
 * получает свой экземпляр, все остальные потоки — прежний экземпляр мира. Ванильный {@code LegacyRandomSource} при
 * одновременном обращении двух потоков бросает исключение, поэтому общий экземпляр потокам областей давать нельзя.
 */
public final class AreaRandom implements RandomSource {
	private final RandomSource world;

	public AreaRandom(RandomSource world) {
		this.world = world;
	}

	private RandomSource pick() {
		if (Thread.currentThread() instanceof AreaPhase.Worker w) {
			Object r = w.local;
			if (r == null) w.local = r = RandomSource.create();
			return (RandomSource) r;
		}
		return world;
	}

	@Override
	public RandomSource fork() {
		return pick().fork();
	}

	@Override
	public PositionalRandomFactory forkPositional() {
		return pick().forkPositional();
	}

	@Override
	public void setSeed(long seed) {
		pick().setSeed(seed);
	}

	@Override
	public int nextInt() {
		return pick().nextInt();
	}

	@Override
	public int nextInt(int bound) {
		return pick().nextInt(bound);
	}

	@Override
	public int nextIntBetweenInclusive(int min, int maxInclusive) {
		return pick().nextIntBetweenInclusive(min, maxInclusive);
	}

	@Override
	public long nextLong() {
		return pick().nextLong();
	}

	@Override
	public boolean nextBoolean() {
		return pick().nextBoolean();
	}

	@Override
	public float nextFloat() {
		return pick().nextFloat();
	}

	@Override
	public double nextDouble() {
		return pick().nextDouble();
	}

	@Override
	public double nextGaussian() {
		return pick().nextGaussian();
	}

	@Override
	public double triangle(double mean, double spread) {
		return pick().triangle(mean, spread);
	}

	@Override
	public float triangle(float mean, float spread) {
		return pick().triangle(mean, spread);
	}

	@Override
	public void consumeCount(int rounds) {
		pick().consumeCount(rounds);
	}

	@Override
	public int nextInt(int origin, int bound) {
		return pick().nextInt(origin, bound);
	}
}
