/**
 * Миксины rozb-threads. Все — с {@code require = 0}, конфиг миксинов не обязательный: конфликт с другим модом не
 * роняет сервер, а {@code ThreadsMixinPlugin} отмечает «не применился» в сводке и в логе, и правка выключается.
 * Точка, которой нет в игре этой версии, при старте молча не встаёт, поэтому цели всех миксинов (метод, вызов с полным
 * дескриптором, поле, параметры обработчика, {@code @Shadow}/{@code @Accessor}) сверяет с байткодом игры тест
 * {@code MixinTargetsTest} — в сборке каждой версии ({@code :threads}, {@code :mc-26.2}).
 * Здесь кэш {@code createState} (этап 0, п. 0.7), кэш прав Axiom (п. 0.8; цель — чужой мод, {@code @Pseudo}:
 * без Axiom миксин молча пропускается) и точки сухого прогона ({@code DryRun*}, п. 0.5; логика — пакет
 * {@code pw.rozb.mc.threads.dryrun}). Подпакет {@code tracker} — этап 1, фаза трекера поверх VMP (логика — пакет
 * {@code pw.rozb.mc.threads.tracker}); его миксины ставятся только при {@code stages.tracker = true}.
 */
package pw.rozb.mc.threads.mixin;
