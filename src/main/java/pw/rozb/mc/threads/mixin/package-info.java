/**
 * Миксины rozb-threads. Все — с {@code require = 0}, конфиг миксинов не обязательный: конфликт с другим модом не
 * роняет сервер, а {@code ThreadsMixinPlugin} отмечает «не применился» в сводке и в логе, и правка выключается.
 * Здесь кэш {@code createState} (этап 0), кэш прав Axiom (цель — чужой мод, {@code @Pseudo}:
 * без Axiom миксин молча пропускается) и точки сухого прогона ({@code DryRun*}; логика — пакет
 * {@code pw.rozb.mc.threads.dryrun}). Подпакет {@code tracker} — этап 1, фаза трекера поверх VMP (логика — пакет
 * {@code pw.rozb.mc.threads.tracker}); его миксины ставятся только при {@code stages.tracker = true}.
 */
package pw.rozb.mc.threads.mixin;
