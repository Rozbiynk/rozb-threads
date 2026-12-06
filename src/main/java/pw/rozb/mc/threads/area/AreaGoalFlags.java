package pw.rozb.mc.threads.area;

/**
 * Битовая маска флагов {@code Goal.Flag} цели ИИ (идея Paper 0018). Позволяет {@code GoalSelector} проверять
 * пересечение и перебирать флаги битовыми операциями по {@code long} без создания итераторов {@code EnumSet}.
 */
public interface AreaGoalFlags {
	long rozbThreads$flagMask();
}
