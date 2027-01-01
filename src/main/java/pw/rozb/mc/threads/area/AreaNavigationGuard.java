package pw.rozb.mc.threads.area;

/**
 * Проверка границ замка 3×3 для пересчёта пути и высоты опоры в {@code PathNavigation}.
 *
 * <p>{@code AreaNavigationSet} пропускает на пересчёт при {@code sendBlockUpdated} мобов всего замка 3×3, чтобы
 * соседние мобы узнавали об изменённых блоках. Однако при пересчёте пути у моба из внешнего кольца замка 3×3
 * {@code PathNavigationRegion} захватывает до {@code followRange + 16} блоков и выходит за пределы замка 3×3.
 * Поэтому немедленный пересчёт допускается только для мобов из центральной области 1×1, а для мобов в соседних
 * областях замка 3×3 выставляется флаг отложенного пересчёта ({@code hasDelayedRecomputation}) — он выполнится,
 * когда тикать начнёт уже область самого моба.
 */
public final class AreaNavigationGuard {
	/** Действие для {@code PathNavigation.recomputePath} в потоке области. */
	public enum RecomputeAction {
		/** Моб в центральной области 1×1 — можно пересчитать путь сейчас. */
		RUN_NOW,
		/** Моб в соседней области своего замка 3×3 — отложить через {@code hasDelayedRecomputation}. */
		DEFER,
		/** Моб за пределами замка 3×3 — не трогать чужое состояние. */
		SKIP
	}

	private AreaNavigationGuard() {
	}

	/** Определяет, как потоку области {@code area} поступить с {@code recomputePath} моба в чанке {@code (mobChunkX, mobChunkZ)}. */
	public static RecomputeAction recomputeAction(long area, int mobChunkX, int mobChunkZ, int size) {
		if (AreaGrid.ofChunk(mobChunkX, mobChunkZ, size) == area) {
			return RecomputeAction.RUN_NOW;
		}
		if (AreaGrid.owns(area, mobChunkX, mobChunkZ, size)) {
			return RecomputeAction.DEFER;
		}
		return RecomputeAction.SKIP;
	}

	/** Можно ли потоку области {@code area} читать блок под точкой {@code (x, z)} внутри {@code getGroundY}. */
	public static boolean canReadGroundY(long area, double x, double z, int size) {
		if (!Double.isFinite(x) || !Double.isFinite(z)) return false;
		int cx = Math.floorDiv((int) Math.floor(x), 16);
		int cz = Math.floorDiv((int) Math.floor(z), 16);
		return AreaGrid.owns(area, cx, cz, size);
	}

	/** Можно ли потоку области {@code area} читать блок или POI с координатами {@code (blockX, blockZ)}. */
	public static boolean canReadBlock(long area, int blockX, int blockZ, int size) {
		return AreaGrid.owns(area, blockX >> 4, blockZ >> 4, size);
	}

	/** Можно ли потоку области {@code area} читать блок {@code (blockX, blockZ)} и его окрестность 3×3 по XZ. */
	public static boolean canReadBlockWithNeighbors(long area, int blockX, int blockZ, int size) {
		return AreaGrid.owns(area, (blockX - 1) >> 4, (blockZ - 1) >> 4, size)
			&& AreaGrid.owns(area, (blockX + 1) >> 4, (blockZ + 1) >> 4, size);
	}
}
