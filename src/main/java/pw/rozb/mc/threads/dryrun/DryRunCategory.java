package pw.rozb.mc.threads.dryrun;

import java.util.Locale;

/**
 * Категории работы, которую сухой прогон привязывает к чанку (этап 0, п. 0.5). Порядок — номер категории в данных
 * (в ключе записи и в маске формата {@link ChunkCostCodec}), менять только с версией формата. Чистая Java.
 *
 * <p>{@link #stage2} и {@link #stage3} — уходит ли категория в потоки областей на этапе 2 (сущности и тик чанков, блоки
 * — на главном потоке после барьера) и на этапе 3 (всё в областях). Сущности главного потока (игроки и список из
 * «Сущности главного потока» плана) не уходят в области ни на одном этапе.
 */
public enum DryRunCategory {
	ENTITY("entity", "сущности", true, true),
	ENTITY_MAIN("entityMain", "сущности главного потока", false, false),
	BLOCK_ENTITY("blockEntity", "блок-сущности", false, true),
	CHUNK("chunk", "тик чанка: случайные тики, лёд и снег", true, true),
	SPAWN("spawn", "спавн в чанке и молния", true, true),
	BLOCK_TICK("blockTick", "отложенные блок-тики", false, true),
	FLUID_TICK("fluidTick", "отложенные флюид-тики", false, true),
	BLOCK_EVENT("blockEvent", "block events", false, true);

	public static final int COUNT = values().length;
	private static final DryRunCategory[] ALL = values();

	private final String id;
	private final String ru;
	private final boolean stage2;
	private final boolean stage3;

	DryRunCategory(String id, String ru, boolean stage2, boolean stage3) {
		this.id = id;
		this.ru = ru;
		this.stage2 = stage2;
		this.stage3 = stage3;
	}

	public static DryRunCategory of(int index) {
		return ALL[index];
	}

	public String id() {
		return id;
	}

	public String ru() {
		return ru;
	}

	public boolean stage2() {
		return stage2;
	}

	public boolean stage3() {
		return stage3;
	}

	/** Маска категорий, которые в варианте уходят в потоки областей (бит — {@link #ordinal()}). */
	public static int areaMask(Variant v) {
		int m = 0;
		for (DryRunCategory c : ALL) if (v == Variant.STAGE2 ? c.stage2 : c.stage3) m |= 1 << c.ordinal();
		return m;
	}

	/** Вариант фазы областей для прогноза. */
	public enum Variant {
		/** Этап 2: сущности и тик чанков в областях; блоки, блок-сущности и сущности главного потока — после барьера. */
		STAGE2,
		/** Этап 3: всё в областях, кроме сущностей главного потока. */
		STAGE3;

		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}

		public String ru() {
			return this == STAGE2 ? "этап 2 — сущности и чанки в областях, блоки после барьера"
				: "этап 3 — всё в областях";
		}
	}
}
