package pw.rozb.mc.threads.area;

/**
 * Порог скорости («сущность со скоростью больше запаса замка в этом тике тикает
 * главным потоком»). Замок 3×3 даёт сущности не меньше {@code 16 × N} блоков от края её области до края замка.
 * Дальние выборки (цели, POI) моб делает в ИИ — в {@code LivingEntity.aiStep} это до перемещения, со старого места;
 * после перемещения остаются столкновения, блоки под ногами, толчки соседей, подбор предметов, вибрации и цепочки
 * соседских обновлений — по это не дальше 48 блоков. Значит, за тик сущность может пройти
 * {@code 16 × N − 48} блоков и всё ещё не выйти за замок: 80 при области 8, 16 при области 4. Быстрее — только пушки
 * (взрывы складываются) и отдача от зачарования большого уровня: {@code Motion} из NBT больше 10 по оси ваниль
 * обнуляет при загрузке. Обычный моб по горизонтали не разгоняется и до 4 блоков за тик (один взрыв добавляет около 1).
 *
 * <p>Считается скорость по горизонтали, по осям: области — квадраты в плоскости X/Z, падение из замка не выводит.
 * Скорость, которую моб набирает в своём же тике и тут же проходит ({@code LivingEntity.travel}: {@code moveRelative}
 * добавляет до {@code getSpeed} блоков, потом {@code move}), до тика не видна в {@code getDeltaMovement}. Её предел
 * берётся из атрибутов ({@link #SELF_BOOST}): моб с {@code movement_speed} из {@code /attribute} (до 1024) иначе ушёл бы
 * за замок прямо из потока области.
 * Чистая Java.
 */
public final class AreaSpeed {
	/** Сколько блоков замка должно остаться сущности после перемещения. */
	static final int RESERVE_BLOCKS = 48;

	private AreaSpeed() {
	}

	/** Наибольшая скорость по оси (блоков за тик), с которой сущность ещё тикает в области размером {@code areaSizeChunks}. */
	public static double limit(int areaSizeChunks) {
		int lock = 16 * areaSizeChunks;
		// у маленьких областей запас меньше резерва: четверть замка, чтобы порог не стал нулём
		return Math.max(lock / 4, lock - RESERVE_BLOCKS);
	}

	/**
	 * Ширина полосы у границы области, блоков. Предмет в полосе тикает главный поток: пара «предмет — предмет» или
	 * «предмет — воронка» по разные стороны границы тогда всегда идёт в одном порядке (сначала область, потом главный
	 * поток), а не в порядке раздачи областей. Слияние предметов достаёт на 0,5 блока (ServerCore может увеличить
	 * радиус), запас — с избытком.
	 */
	static final int BORDER_BLOCKS = 3;

	/**
	 * Точка {@code x}, {@code z} со скоростью {@code dx}, {@code dz} ближе {@link #BORDER_BLOCKS} плюс путь за тик к
	 * границе своей области. Не-число считается «у границы»: его место — главный поток.
	 */
	public static boolean nearBorder(double x, double z, double dx, double dz, int areaSizeChunks) {
		return nearBorder(x, z, dx, dz, areaSizeChunks, 0);
	}

	/**
	 * То же с полосой шире на {@code extra} блоков: динамит достаёт взрывом на коробку {@code 2 × сила + 1}. Не-число
	 * в {@code extra} — «у границы».
	 */
	public static boolean nearBorder(double x, double z, double dx, double dz, int areaSizeChunks, double extra) {
		double side = 16.0 * areaSizeChunks;
		double margin = BORDER_BLOCKS + Math.abs(extra) + Math.max(Math.abs(dx), Math.abs(dz));
		double fx = x - Math.floor(x / side) * side;
		double fz = z - Math.floor(z / side) * side;
		return !(fx >= margin && side - fx >= margin && fz >= margin && side - fz >= margin);
	}

	/**
	 * Во сколько раз атрибут скорости моба может превысить то, что он добавит себе за тик. Ходьба: {@code MoveControl}
	 * ставит {@code speed = speedModifier × movement_speed}, у целей ИИ множитель до 2,5 (паника 2, кролик 2,2); у
	 * свиньи под морковкой {@code getRiddenSpeed} даёт до 0,5 атрибута. Трение блока скорость только уменьшает
	 * ({@code getFrictionInfluencedSpeed}). Запас — с избытком.
	 */
	static final double SELF_BOOST = 4;

	/** Сущность со скоростью {@code dx}, {@code dz} быстрее порога. Не-число считается быстрой: его место — главный поток. */
	public static boolean fast(double dx, double dz, double limit) {
		return !(Math.abs(dx) <= limit && Math.abs(dz) <= limit);
	}

	/**
	 * То же с добавкой за тик: {@code speed} — текущая скорость хода моба ({@code getSpeed()}), {@code attribute} —
	 * наибольший из атрибутов {@code movement_speed} и {@code flying_speed}. Моб может прибавить к скорости по оси
	 * {@code max(|speed|, SELF_BOOST × attribute)} и пройти её в том же тике. Не-число считается быстрым.
	 */
	public static boolean fast(double dx, double dz, double speed, double attribute, double limit) {
		// отрицательная скорость — ход назад, та же величина; не-число дойдёт до fast и даст «быстрая»
		double boost = Math.max(Math.abs(speed), SELF_BOOST * Math.abs(attribute));
		return fast(Math.abs(dx) + boost, Math.abs(dz) + boost, limit);
	}
}
