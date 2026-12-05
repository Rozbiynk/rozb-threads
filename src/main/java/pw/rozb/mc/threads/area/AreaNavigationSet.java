package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.ChunkPos;
import pw.rozb.mc.threads.mixin.area.AreaPathNavigationAccess;

import java.util.Collections;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Набор активных навигаций Lithium ({@code entity.inactive_navigations}) для фазы областей .
 * У Lithium это один {@code ReferenceOpenHashSet} на мир: мобы всех областей добавляют и убирают себя из него в своём
 * тике, а каждый {@code setBlock} обходит его целиком. Здесь содержимое лежит в потокобезопасном наборе, а обход из
 * потока области отдаёт только мобов внутри его замка 3×3 — пересчитывать путь чужого моба поток области не вправе.
 * Моб дальше замка (128 блоков при области 8) о блоке не узнает; путь он пересчитает по своим обычным причинам.
 */
public final class AreaNavigationSet extends ReferenceOpenHashSet<PathNavigation> {
	private final Set<PathNavigation> set = Collections.newSetFromMap(new ConcurrentHashMap<>());

	public AreaNavigationSet() {
		super(2);
	}

	@Override
	public boolean add(PathNavigation k) {
		return set.add(k);
	}

	@Override
	public boolean remove(Object k) {
		return set.remove(k);
	}

	@Override
	public boolean contains(Object k) {
		return set.contains(k);
	}

	@Override
	public int size() {
		return set.size();
	}

	@Override
	public boolean isEmpty() {
		return set.isEmpty();
	}

	@Override
	public void clear() {
		set.clear();
	}

	@Override
	public ObjectIterator<PathNavigation> iterator() {
		Iterator<PathNavigation> it = set.iterator();
		boolean filter = Thread.currentThread() instanceof AreaPhase.Worker;
		long area = filter ? ((AreaPhase.Worker) Thread.currentThread()).area() : 0;
		int size = filter ? AreaRuntime.areaSize() : 0;
		return new ObjectIterator<>() {
			private PathNavigation next;

			@Override
			public boolean hasNext() {
				while (next == null && it.hasNext()) {
					PathNavigation n = it.next();
					if (filter) {
						Mob mob = ((AreaPathNavigationAccess) n).rozbThreads$mob();
						ChunkPos p = mob.chunkPosition();
						if (!AreaGrid.owns(area, p.x(), p.z(), size)) continue;
					}
					next = n;
				}
				return next != null;
			}

			@Override
			public PathNavigation next() {
				if (!hasNext()) throw new NoSuchElementException();
				PathNavigation n = next;
				next = null;
				return n;
			}
		};
	}
}
