package pw.rozb.mc.threads.area;

import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.Behavior;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.behavior.EntityTracker;
import net.minecraft.world.entity.ai.behavior.GateBehavior;
import net.minecraft.world.entity.ai.behavior.PositionTracker;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.ambient.Bat;
import net.minecraft.world.entity.monster.Vex;
import net.minecraft.world.entity.monster.creaking.Creaking;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import pw.rozb.mc.threads.mixin.area.AreaBatAccess;
import pw.rozb.mc.threads.mixin.area.AreaBrainBehaviorsAccess;
import pw.rozb.mc.threads.mixin.area.AreaGateBehaviorAccess;
import pw.rozb.mc.threads.mixin.area.AreaMobGoalsAccess;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Перенесённые сущности (см. {@link AreaMoved}): место конца тика, проверка переноса при раскладке и условие выхода.
 * Всё, кроме {@link #ticked}, — главный поток при раскладке.
 */
final class AreaMovedEntities {
	/** Перенос заведён: до какого игрового времени ещё считаются поля стоящих целей и чужие идущие цели. */
	private record Moved(long graceUntil) {
	}

	/**
	 * Памяти мозга, которые ваниль читает у сохранённой позиции без проверки расстояния и которые не закрыты своими
	 * вставками (разбор — , «Перенесённая сущность»): узлы пути ({@code InteractWithDoor} открывает по
	 * ним двери), кровать детёныша ({@code JumpOnBed}), цель взгляда аксолотля ({@code isWaterAt}).
	 */
	private static final List<MemoryModuleType<?>> MEMORIES = List.of(MemoryModuleType.PATH, MemoryModuleType.NEAREST_BED,
		MemoryModuleType.LOOK_TARGET);

	/**
	 * Ссылки на место среди типов полей: блок, точка в мире, путь, узел, сущность, блок-сущность, цель взгляда или ходьбы.
	 * Записи из пакетов сущностей обходятся (цель медного голема — запись с блоком и блок-сущностью).
	 */
	private static final AreaMovedRefs REFS = new AreaMovedRefs(type -> {
		if (BlockPos.class.isAssignableFrom(type) || GlobalPos.class == type || Path.class == type || Node.class.isAssignableFrom(type)
			|| Entity.class.isAssignableFrom(type) || BlockEntity.class.isAssignableFrom(type)
			|| PositionTracker.class.isAssignableFrom(type) || WalkTarget.class.isAssignableFrom(type)) {
			return AreaMovedRefs.Kind.REF;
		}
		return type.isRecord() && type.getName().startsWith("net.minecraft.world.entity.") ? AreaMovedRefs.Kind.WALK
			: AreaMovedRefs.Kind.SKIP;
	});

	private AreaMovedEntities() {
	}

	/** После тика сущности (поток области — своей, главный — любой): место конца тика, её и пассажиров. */
	static void ticked(Entity e) {
		((AreaMovedEntity) e).rozbThreads$ticked(e.getX(), e.getZ());
		if (e.isVehicle()) {
			for (Entity p : e.getIndirectPassengers()) ((AreaMovedEntity) p).rozbThreads$ticked(p.getX(), p.getZ());
		}
	}

	/**
	 * Несёт ли сущность старое место — тогда её тик главному потоку. Дальний перенос с конца прошлого тика (или с места
	 * до телепорта посреди тика) заводит перенос и даёт «да»; короткий — только если хоть одна ссылка уже за замком.
	 * Дальше «да», пока держит {@link #holds}, потом перенос снимается. Повторный вызов в той же раскладке даёт тот же
	 * ответ: место конца тика до тика не меняется.
	 */
	static boolean check(Entity e, double limit, int areaSize) {
		AreaMovedEntity m = (AreaMovedEntity) e;
		AreaMoved.Jump jump = AreaMoved.jump(m.rozbThreads$tickedX(), m.rozbThreads$tickedZ(), e.getX(), e.getZ(), limit);
		if (jump != AreaMoved.Jump.NONE) {
			// раскладка увидела прыжок: место до телепорта больше не нужно (иначе следующий тик увидел бы его снова)
			m.rozbThreads$jumpSeen();
			long now = e.level().getGameTime();
			Moved fresh = new Moved(now + AreaMoved.GRACE_TICKS);
			if (jump == AreaMoved.Jump.FAR || holds(e, fresh, areaSize, now)) {
				m.rozbThreads$moved(fresh);
				return true;
			}
		}
		Object s = m.rozbThreads$moved();
		if (s == null) return false;
		if (holds(e, (Moved) s, areaSize, e.level().getGameTime())) return true;
		m.rozbThreads$moved(null);
		return false;
	}

	/**
	 * Держит ли сущность старое место: опорный блок, последняя лестница, перемещения прошлого тика, узел пути навигации,
	 * кровать спящего, памяти {@link #MEMORIES}, поля моба, которые читают его цели, — за замком области, в которой она
	 * будет тикать; или цель, поведение держит по {@link AreaMoved#holdsRun}.
	 */
	private static boolean holds(Entity e, Moved s, int areaSize, long now) {
		ChunkPos c = e.chunkPosition();
		long area = AreaGrid.ofChunk(c.x(), c.z(), areaSize);
		Check blocks = new Check(e, area, areaSize, false), all = new Check(e, area, areaSize, true);
		if (!blocks.in(e.mainSupportingBlockPos)) return true;
		if (!((AreaMovedEntity) e).rozbThreads$movementsInLock(area, areaSize, AreaMoved.MARGIN_BLOCKS)) return true;
		boolean grace = now < s.graceUntil();
		if (e instanceof LivingEntity le) {
			if (!blocks.in(le.getLastClimbablePos()) || !blocks.in(le.getSleepingPos())) return true;
			Brain<?> brain = le.getBrain();
			for (MemoryModuleType<?> type : MEMORIES) {
				Optional<?> memory = brain.getMemoryInternal(type);
				if (memory != null && memory.isPresent() && !REFS.valueInLock(memory.get(), all)) return true;
			}
			// поля моба, которые его цели читают у сохранённой позиции: точка полёта мыши (~30 тиков), место вызова вредины
			// (случайные точки вокруг него), сердце скрипуна (каждый тик)
			if (e instanceof Bat bat && !blocks.in(((AreaBatAccess) bat).rozbThreads$targetPosition())) return true;
			if (e instanceof Vex vex && !blocks.in(vex.getBoundOrigin())) return true;
			if (e instanceof Creaking creaking && !blocks.in(creaking.getHomePos())) return true;
			Map<Integer, ? extends Map<?, ? extends Set<?>>> byPriority = ((AreaBrainBehaviorsAccess) brain).rozbThreads$behaviors();
			for (Map<?, ? extends Set<?>> byActivity : byPriority.values()) {
				for (Set<?> set : byActivity.values()) for (Object b : set) if (behavior(b, blocks, all, grace)) return true;
			}
		}
		if (e instanceof Mob mob) {
			Path path = mob.getNavigation().getPath();
			if (path != null && !all.in(path)) return true;
			if (goals(mob.getGoalSelector(), blocks, all, grace)) return true;
			if (goals(((AreaMobGoalsAccess) mob).rozbThreads$targetSelector(), blocks, all, grace)) return true;
		}
		return false;
	}

	private static boolean goals(GoalSelector selector, Check blocks, Check all, boolean grace) {
		for (WrappedGoal g : selector.getAvailableGoals()) if (run(g.getGoal(), g.isRunning(), blocks, all, grace)) return true;
		return false;
	}

	/** Поведение мозга; составное ({@code GateBehavior}, {@code RunOne}) своих позиций не держит — смотрятся вложенные. */
	private static boolean behavior(Object b, Check blocks, Check all, boolean grace) {
		if (b instanceof GateBehavior<?> gate) {
			for (Object child : ((AreaGateBehaviorAccess) gate).rozbThreads$behaviors()) if (behavior(child, blocks, all, grace)) return true;
			return false;
		}
		if (!(b instanceof BehaviorControl<?> control)) return false;
		return run(b, control.getStatus() == Behavior.Status.RUNNING, blocks, all, grace);
	}

	private static boolean run(Object o, boolean running, Check blocks, Check all, boolean grace) {
		// стоящее после срока не держит — поля можно не обходить
		if (!running && !grace) return false;
		boolean vanilla = o.getClass().getName().startsWith("net.minecraft.");
		return AreaMoved.holdsRun(running, vanilla, REFS.inLock(o, running ? all : blocks), grace);
	}

	/**
	 * Ссылка в замке области с полосой {@link AreaMoved#MARGIN_BLOCKS}. Сущность сама на себя (цель держит своего
	 * моба) не ссылка; без {@code entities} ссылки на сущности не считаются: стоящая цель ищет сущность заново.
	 */
	private record Check(Entity self, long area, int size, boolean entities) implements AreaMovedRefs.Refs {
		@Override
		public boolean in(Object ref) {
			return switch (ref) {
				case BlockPos p -> in(p);
				case GlobalPos g -> in(g.pos());
				case Path path -> in(path);
				case Node n -> xz(n.x + 0.5, n.z + 0.5);
				case Entity other -> other == self || !entities || xz(other.getX(), other.getZ());
				case BlockEntity be -> in(be.getBlockPos());
				case EntityTracker t -> in(t.getEntity());
				case PositionTracker t -> in(t.currentBlockPosition());
				case WalkTarget w -> in(w.getTarget());
				default -> true;
			};
		}

		boolean in(Optional<BlockPos> p) {
			return p.isEmpty() || in(p.get());
		}

		boolean in(BlockPos p) {
			return p == null || xz(p.getX() + 0.5, p.getZ() + 0.5);
		}

		/** Путь: цель и все узлы. */
		boolean in(Path path) {
			if (!in(path.getTarget())) return false;
			for (int i = 0, n = path.getNodeCount(); i < n; i++) {
				Node node = path.getNode(i);
				if (!xz(node.x + 0.5, node.z + 0.5)) return false;
			}
			return true;
		}

		private boolean xz(double x, double z) {
			return AreaMoved.inLock(area, x, z, size, AreaMoved.MARGIN_BLOCKS);
		}
	}
}
