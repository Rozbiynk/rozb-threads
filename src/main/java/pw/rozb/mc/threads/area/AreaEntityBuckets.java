package pw.rozb.mc.threads.area;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.vehicle.minecart.MinecartTNT;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.entity.EntityTickList;
import net.minecraft.world.phys.Vec3;
import pw.rozb.mc.threads.area.EntityClassRules.Rule;
import pw.rozb.mc.threads.mixin.area.AreaPrimedTntAccess;

import java.util.ArrayList;
import java.util.concurrent.ConcurrentLinkedQueue;

import static pw.rozb.mc.threads.area.EntityClassRules.RULES;

/**
 * Переиспользуемые буферы раскладки сущностей по областям, перенос областей с TNT и очередь отложенных сущностей для
 * {@link AreaEntities}.
 */
final class AreaEntityBuckets {
	private static Long2ObjectLinkedOpenHashMap<AreaEntities.Bucket> byAreaBuf = new Long2ObjectLinkedOpenHashMap<>(256);
	private static ArrayList<AreaEntities.Bucket> bucketPool = new ArrayList<>(256);
	private static int bucketsUsed;
	private static final ArrayList<Entity> mainBuf = new ArrayList<>(128);
	private static final ArrayList<MainReasons.Slot> whyBuf = new ArrayList<>(128);
	private static final AreaTntOrder TNT_ORDER = new AreaTntOrder();
	private static final ArrayList<Entity> mergedMain = new ArrayList<>(128);
	private static final ArrayList<MainReasons.Slot> mergedWhy = new ArrayList<>(128);
	private static ConcurrentLinkedQueue<Entity> deferredBuf = new ConcurrentLinkedQueue<>();

	private AreaEntityBuckets() {
	}

	static Long2ObjectLinkedOpenHashMap<AreaEntities.Bucket> byArea() {
		return byAreaBuf;
	}

	static ConcurrentLinkedQueue<Entity> deferred() {
		return deferredBuf;
	}

	static ArrayList<Entity> mainBuf() {
		return mainBuf;
	}

	static ArrayList<Entity> main(boolean promoted) {
		return promoted ? mergedMain : mainBuf;
	}

	static ArrayList<MainReasons.Slot> why(boolean promoted) {
		return promoted ? mergedWhy : whyBuf;
	}

	private static AreaEntities.Bucket bucketFor(Long2ObjectLinkedOpenHashMap<AreaEntities.Bucket> byArea, long area) {
		AreaEntities.Bucket b = byArea.get(area);
		if (b != null) return b;
		if (bucketsUsed < bucketPool.size()) {
			b = bucketPool.get(bucketsUsed);
		} else {
			b = new AreaEntities.Bucket();
			bucketPool.add(b);
		}
		bucketsUsed++;
		byArea.put(area, b);
		return b;
	}

	static void releaseBuckets(boolean keep) {
		mainBuf.clear();
		whyBuf.clear();
		if (TNT_ORDER.active()) {
			mergedMain.clear();
			mergedWhy.clear();
			TNT_ORDER.clear();
		}
		if (!keep) {
			// таймаут фазы: зависший поток мог остаться со старыми списками — отдаём их GC и заводим чистые
			byAreaBuf = new Long2ObjectLinkedOpenHashMap<>(256);
			bucketPool = new ArrayList<>(256);
			deferredBuf = new ConcurrentLinkedQueue<>();
			bucketsUsed = 0;
			return;
		}
		for (int i = 0; i < bucketsUsed; i++) {
			ArrayList<Entity> b = bucketPool.get(i);
			b.clear();
		}
		bucketsUsed = 0;
		byAreaBuf.clear();
		deferredBuf.clear();
	}

	/** Один проход по списку мира, без промежуточного снимка и барьера пула. */
	static int layoutDirect(EntityTickList list, double speedLimit, int size, boolean reasonsOn, MainReasons reasons) {
		Long2ObjectLinkedOpenHashMap<AreaEntities.Bucket> byArea = byAreaBuf;
		int[] count = {0};
		list.forEach(e -> {
			Rule rule = RULES.get(e.getClass());
			MainReasons.Slot reason = AreaEntityClassifier.classify(e, rule, speedLimit, size, reasons);
			AreaEntities.Bucket bucket = null;
			if (reason != null) {
				mainBuf.add(e);
				if (reasonsOn) whyBuf.add(reason);
			} else {
				ChunkPos p = e.chunkPosition();
				bucket = bucketFor(byArea, AreaGrid.ofChunk(p.x(), p.z(), size));
				bucket.append(e, rule.border);
				count[0]++;
			}
			if (rule.tnt) {
				if (bucket != null) bucket.hasTnt = true;
				Entity root = e.getRootVehicle();
				Vec3 v = root.getDeltaMovement();
				TNT_ORDER.tnt(size, bucket == null, root.getX(), root.getY(), root.getZ(), v.x, v.y, v.z,
					((AreaPrimedTntAccess) e).rozbThreads$explosionPower());
			}
		});
		return count[0];
	}

	static int promoteTnt() {
		return TNT_ORDER.promote(byAreaBuf, mainBuf, AreaEntityBuckets::checkTntTarget);
	}

	/** У пассажира тоже есть очередь в списке: после взрыва он может потерять транспорт и тикнуть сам. */
	private static void checkTntTarget(Entity e, long from) {
		if (e instanceof PrimedTnt) return;
		double extra = 0;
		if (e instanceof ServerPlayer || e instanceof Projectile) extra = 8;
		else if (e instanceof EndCrystal) extra = 16;
		else if (e instanceof MinecartTNT cart) extra = AreaTntOrder.minecartExtra(cart.explosionPowerBase, cart.explosionSpeedFactor);
		Vec3 v = e.getDeltaMovement();
		TNT_ORDER.entity(from, e.getX(), e.getZ(), v.x, v.z, e.getBbWidth(), extra);
	}

	static void mergeMain(EntityTickList list, int size, int moved, boolean reasonsOn, MainReasons reasons) {
		// Между раскладкой и этим обходом тиков не было. У оставшихся в областях не трогаем ни список, ни биты полосы.
		TNT_ORDER.merge(list::forEach, mainBuf, e -> {
			ChunkPos p = e.chunkPosition();
			return AreaGrid.ofChunk(p.x(), p.z(), size);
		}, (e, mi) -> {
			mergedMain.add(e);
			if (reasonsOn) mergedWhy.add(mi >= 0 ? whyBuf.get(mi)
				: reasons.slot(MainReasons.Kind.TNT_ORDER, RULES.get(e.getClass()).name));
		});
		if (mergedMain.size() != mainBuf.size() + moved)
			throw new IllegalStateException("Не сошлось число сущностей при переносе областей с TNT");
	}
}
