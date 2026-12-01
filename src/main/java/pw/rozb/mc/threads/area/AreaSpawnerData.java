package pw.rozb.mc.threads.area;

/**
 * Спавнер ({@code BaseSpawner}) глазами этапа 2.2: есть ли в его данных спавна абсолютные координаты. Ставит миксин в
 * {@code BaseSpawner}; читает главный поток при раскладке.
 */
public interface AreaSpawnerData {
	/**
	 * В следующих или возможных данных спавна стоит {@code Pos}: ваниль ставит моба в эти координаты, а не в
	 * ±{@code SpawnRange} от спавнера, — где угодно в мире, в том числе за замком 3×3.
	 */
	boolean rozbThreads$absolutePos();
}
