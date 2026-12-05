package pw.rozb.mc.threads;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Кэш прав Axiom (этап 0, п. 0.8) — то, что делают обработчики {@code AxiomServerMixin}. Axiom в конце каждого тика
 * обходит всех онлайн-игроков (и ботов) и для каждого не-оператора заново считает права {@code calculatePermissions}:
 * 97 узлов {@code axiom.*}, на каждый — {@code Permissions.getPermissionValue(Entity, …)} из fabric-permissions-api,
 * то есть новый {@code CommandSourceStack} (с ником через {@code NameDecor}) и запрос в LuckPerms. Свой кэш
 * {@code playerPermissions} Axiom чистит в начале того же обработчика, то есть он живёт один тик.
 *
 * <p>Здесь итог {@code calculatePermissions} (объект {@code AxiomPermissionSet}, тип не нужен — {@code Object})
 * берётся из {@link AxiomPermCache} на {@link AxiomPermStats#TTL_MILLIS}. Оператор кэш обходит: у него Axiom сам
 * отдаёт «всё», и выдача или снятие оператора действуют сразу. Сброс — события LuckPerms ({@link LuckPermsHook}),
 * вход, выход и смена мира ({@code RozbThreads}).
 *
 * <p>Выключатель выключен — проверка идёт как без мода, пишется только её время. Сверка для стенда
 * ({@code -Drozb.threads.axiomVerify=true}): при попадании в кэш настоящая проверка всё равно идёт и Axiom получает
 * её результат, а с кэшем он только сравнивается (по {@code toString}: разрешённые, запрещённые и итог).
 */
public final class AxiomPerms {
	public static final String VERIFY_PROPERTY = "rozb.threads.axiomVerify";
	private static final boolean VERIFY = Boolean.getBoolean(VERIFY_PROPERTY);
	private static final int MAX_MISMATCH_LOGS = 20;

	private static final AxiomPermCache<Object> CACHE =
		new AxiomPermCache<>(TimeUnit.MILLISECONDS.toNanos(AxiomPermStats.TTL_MILLIS));
	private static final AtomicInteger MISMATCH_LOGS = new AtomicInteger();

	/** Что решил обработчик в начале проверки. */
	private enum Mode {
		/** Кэш выключен: только время. */
		MEASURE,
		/** Промах: настоящая проверка, результат — в кэш. */
		STORE,
		/** Оператор: настоящая проверка без кэша (Axiom сразу отдаёт «всё»). */
		BYPASS,
		/** Сверка: в кэше есть результат, но проверка идёт по-настоящему и сравнивается с ним. */
		VERIFY
	}

	/** Состояние одной проверки между началом и концом метода; своё у каждого потока, без выделения памяти. */
	private static final class Call {
		Mode mode;
		long start;
		long seq;
		Object cached;
		long cachedAge;
	}

	private static final ThreadLocal<Call> CALL = ThreadLocal.withInitial(Call::new);
	/** Начало обработчика конца тика Axiom; только главный поток. */
	private static long tickStart;

	private AxiomPerms() {
	}

	public static AxiomPermCache<Object> cache() {
		return CACHE;
	}

	public static boolean verify() {
		return VERIFY;
	}

	/** Начало {@code AxiomServer.calculatePermissions(player)}: из кэша — отменить метод с готовым результатом. */
	public static void head(ServerPlayer player, CallbackInfoReturnable<Object> cir) {
		AxiomPermStats stats = ThreadsState.axiomPerm();
		PhaseTimer timer = ThreadsState.timer();
		Call c = CALL.get();
		c.cached = null;
		c.start = timer.now();
		if (!stats.enabled()) {
			c.mode = Mode.MEASURE;
			return;
		}
		// та же проверка оператора, что у Axiom в начале метода (AxiomServer.isOp)
		if (player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) {
			c.mode = Mode.BYPASS;
			return;
		}
		UUID id = player.getUUID();
		c.seq = CACHE.begin();
		Object hit = CACHE.get(id, c.start);
		if (hit == null) {
			c.mode = Mode.STORE;
			return;
		}
		stats.hit();
		if (VERIFY) {
			c.mode = Mode.VERIFY;
			c.cached = hit;
			c.cachedAge = CACHE.ageNanos(id, c.start);
			return;
		}
		cir.setReturnValue(hit);
		timer.record(AxiomPermStats.PHASE_HIT, timer.now() - c.start);
	}

	/** Конец настоящей проверки (любой {@code return} метода): время, а при промахе — результат в кэш. */
	public static void ret(ServerPlayer player, CallbackInfoReturnable<Object> cir) {
		Call c = CALL.get();
		if (c.mode == null) return;
		Mode mode = c.mode;
		c.mode = null;
		AxiomPermStats stats = ThreadsState.axiomPerm();
		PhaseTimer timer = ThreadsState.timer();
		Object result = cir.getReturnValue();
		if (mode == Mode.VERIFY) {
			Object cached = c.cached;
			c.cached = null;
			boolean same = Objects.equals(String.valueOf(cached), String.valueOf(result));
			long ageMs = TimeUnit.NANOSECONDS.toMillis(c.cachedAge);
			stats.verified(same, ageMs);
			if (!same && MISMATCH_LOGS.getAndIncrement() < MAX_MISMATCH_LOGS) {
				RozbThreads.LOG.warn("Кэш прав Axiom, сверка: у {} кэш (возраст {} мс) расходится с настоящей проверкой",
					player.getPlainTextName(), ageMs);
			}
			return;
		}
		stats.check();
		if (mode == Mode.STORE && result != null && !CACHE.put(player.getUUID(), result, c.seq, c.start)) stats.discarded();
		timer.record(AxiomPermStats.PHASE_CHECK, timer.now() - c.start);
	}

	/** Начало обработчика конца тика Axiom (главный поток). */
	public static void tickHead() {
		tickStart = ThreadsState.timer().now();
	}

	/** Конец обработчика конца тика Axiom: время всего обхода игроков за тик. */
	public static void tickReturn() {
		PhaseTimer timer = ThreadsState.timer();
		timer.record(AxiomPermStats.PHASE_TICK, timer.now() - tickStart);
	}

	/** Права игрока сменились (событие LuckPerms, смена мира, вход). */
	public static void invalidate(UUID id) {
		if (!ThreadsState.axiomPerm().enabled()) return;
		CACHE.invalidate(id, ThreadsState.timer().now());
		ThreadsState.axiomPerm().playerReset();
	}

	/** Сменились права группы: сбросить всех. */
	public static void invalidateAll() {
		if (!ThreadsState.axiomPerm().enabled()) return;
		CACHE.invalidateAll();
		ThreadsState.axiomPerm().allReset();
	}

	/** Игрок вышел. */
	public static void forget(UUID id) {
		CACHE.forget(id);
	}

	/** Убрать устаревшие записи; зовётся фоновым потоком сводки. */
	public static void prune() {
		CACHE.prune(ThreadsState.timer().now());
	}
}
