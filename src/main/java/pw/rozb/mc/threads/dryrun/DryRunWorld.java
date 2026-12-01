package pw.rozb.mc.threads.dryrun;

/**
 * Номер мира в сухом прогоне. Реализует {@code ServerLevel} через миксин {@code DryRunServerLevelMixin}: номер
 * заводится при первом обращении и хранится в поле мира, чтобы обработчики не искали мир по имени на каждом вызове.
 */
public interface DryRunWorld {
	int rozbThreads$dryRunWorld();
}
