// Потоки Рубильника: интерактив страницы. Без библиотек, всё рисуется своим кодом.
(() => {
'use strict';

const RM = matchMedia('(prefers-reduced-motion: reduce)');
const $ = (s, r = document) => r.querySelector(s);
const $$ = (s, r = document) => Array.from(r.querySelectorAll(s));
const fmt = (n, d = 1) => n.toLocaleString('ru-RU', {minimumFractionDigits: d, maximumFractionDigits: d});
const el = (tag, cls, text) => { const e = document.createElement(tag); if (cls) e.className = cls; if (text != null) e.textContent = text; return e; };
const clamp = (v, a, b) => Math.max(a, Math.min(b, v));
// подпись, которая не влезает в полоску, прячем целиком, а не обрезаем
function fit(root = document) {
  for (const b of $$('.seg-b, .stack button span', root)) {
    b.classList.toggle('tight', false);
    if (b.clientWidth && b.scrollWidth > b.clientWidth + 1) b.classList.toggle('tight', true);
  }
}
let fitT = 0;
addEventListener('resize', () => { clearTimeout(fitT); fitT = setTimeout(() => fit(), 120); });

/* ---------- сегменты-переключатели (radiogroup) ---------- */
function radioGroup(root, onChange) {
  const btns = $$('button[role=radio]', root);
  const set = (b, focus) => {
    btns.forEach(x => { const on = x === b; x.setAttribute('aria-checked', on); x.tabIndex = on ? 0 : -1; });
    if (focus) b.focus();
    onChange(b);
  };
  btns.forEach(b => {
    b.tabIndex = b.getAttribute('aria-checked') === 'true' ? 0 : -1;
    b.addEventListener('click', () => set(b, false));
    b.addEventListener('keydown', e => {
      const i = btns.indexOf(b);
      let j = null;
      if (e.key === 'ArrowRight' || e.key === 'ArrowDown') j = (i + 1) % btns.length;
      else if (e.key === 'ArrowLeft' || e.key === 'ArrowUp') j = (i - 1 + btns.length) % btns.length;
      else if (e.key === 'Home') j = 0; else if (e.key === 'End') j = btns.length - 1;
      if (j != null) { e.preventDefault(); set(btns[j], true); }
    });
  });
  return { set: k => { const b = btns.find(x => Object.values(x.dataset).includes(k)); if (b) set(b, false); } };
}

/* ---------- 1. Секунда сервера ---------- */
function initSecond() {
  const range = $('#sec-range'), out = $('#sec-ms'), bar = $('#sec-bar'), verdict = $('#sec-verdict');
  if (!range) return;
  const draw = () => {
    const ms = +range.value;
    out.textContent = ms;
    bar.replaceChildren();
    for (let s = 50; s < 1000; s += 50) { const l = el('div', 'sl'); l.style.left = (s / 10) + '%'; bar.append(l); }
    const step = Math.max(50, ms);
    for (let t = 0; t < 1000; t += step) {
      const b = el('div', 'tk' + (ms > 50 ? ' over' : '') + (t + ms > 1000 ? ' half' : ''));
      b.style.left = (t / 10) + '%';
      b.style.width = `calc(${Math.min(ms, 1000 - t) / 10}% - 2px)`;
      bar.append(b);
    }
    const tps = Math.min(20, 1000 / ms);
    if (ms <= 50) {
      verdict.innerHTML = '';
      verdict.append(el('b', null, 'TPS 20'), ` — тик укладывается в 50 мс, остаток каждого отрезка сервер ждет следующего тика.`);
    } else {
      verdict.innerHTML = '';
      verdict.append(el('b', null, `TPS ${fmt(tps)}`), ` — тик не влезает в 50 мс, и мир идет со скоростью ${Math.round(tps / 20 * 100)}% от нормальной: ферма за минуту дает столько же меньше.`);
    }
  };
  range.addEventListener('input', draw);
  draw();
}

/* ---------- 2. Профиль тика ---------- */
const PROFILE = [
  {pct: 42.8, c: '--t1', short: 'Фазы областей', name: 'Ожидание пула областей (сущности и чанки)', text: 'Главный поток раздал области шести рабочим потокам и ждет барьера: в пуле в это время идет ~115 мс работы (ИИ и движение мобов, спавн, случайные тики).', stage: 'Этап 2.2 — параллельно на 6 потоках, на живом'},
  {pct: 11.4, c: '--t3', short: 'Раскладки', name: 'Раскладки мода и пересчет спавна', text: 'Подготовка раскладок сущностей и чанков по областям и пересчет мобов для спавна перед запуском пула (5,2 мс на тик).', stage: 'Ускорено 1 декабря (fastLayouts, areaChunkCache)'},
  {pct: 11.2, c: '--t2', short: 'Трекер', name: 'Трекер сущностей (ChunkMap.tick)', text: 'Вычисление видимости и отправка обновлений игрокам (5,1 мс); расчет пар и тик трекеров уже идут в пуле.', stage: 'Этап 1 — параллельно поверх VMP, на живом'},
  {pct: 7.0, c: '--t5', short: 'Игроки', name: 'Сущности главного потока', text: 'Сами игроки, снаряды, падающие блоки и сущности в полосе у границ областей (3,2 мс на тик).', stage: 'Остаются на главном потоке после барьера'},
  {pct: 5.2, c: '--t4', short: 'Блоки', name: 'Блок-сущности (печи, воронки)', text: 'Печи, воронки, сундуки и другие блок-сущности — всего 2,4 мс из 46 (5% тика), поэтому этап 3 отменен.', stage: 'Этап 3 отменен — остаются у главного потока'},
  {pct: 22.4, c: '--main', short: 'Остальное', name: 'Сеть, отложенные тики и обвязка', text: 'Прием и отправка сетевых пакетов, отложенные тики блоков и жидкостей, загрузка чанков и ~3 мс обвязки теста ботов.', stage: 'Главный поток и фоновые потоки C2ME'},
];
function initProfile() {
  const bar = $('#prof-bar'), info = $('#prof-info');
  if (!bar) return;
  const btns = PROFILE.map((p, i) => {
    const b = el('button');
    b.type = 'button';
    b.style.flex = `${p.pct} 1 0`;
    b.style.setProperty('--c', `var(${p.c})`);
    if (p.c === '--main') b.style.color = 'var(--main-ink)';
    b.setAttribute('aria-pressed', 'false');
    b.setAttribute('aria-label', `${p.name}, ${fmt(p.pct)}%`);
    if (p.pct >= 9) b.append(el('span', null, p.short));
    b.addEventListener('click', () => pick(i));
    bar.append(b);
    return b;
  });
  fit(bar);
  const pick = i => {
    btns.forEach((b, j) => b.setAttribute('aria-pressed', i === j));
    const p = PROFILE[i];
    info.replaceChildren();
    const h = el('h4'); h.append(el('span', 'pct num', fmt(p.pct) + '%'), document.createTextNode(p.name));
    info.append(h, el('p', null, p.text), el('span', 'stage-tag', p.stage));
  };
  pick(0);
}

/* ---------- 3. Модель областей ---------- */
const COLS = 9, ROWS = 9, AC = 8, R = 5, POOL = 4, CELL = 40, CPX = CELL / AC;
const W = COLS * AC, H = ROWS * AC;
const THREAD_C = ['--t1', '--t2', '--t3', '--t4'];
const areaName = a => 'ABCDEFGHI'[a % COLS] + (Math.floor(a / COLS) + 1);
const conflict = (a, b) => Math.abs(a % COLS - b % COLS) <= 2 && Math.abs(Math.floor(a / COLS) - Math.floor(b / COLS)) <= 2;

function areaWork(players) {
  const w = new Array(COLS * ROWS).fill(0);
  const seen = new Set();
  for (const p of players) {
    const cx = Math.floor(p.x), cz = Math.floor(p.z);
    for (let x = cx - R; x <= cx + R; x++) for (let z = cz - R; z <= cz + R; z++) {
      if (x < 0 || z < 0 || x >= W || z >= H) continue;
      const k = z * W + x;
      if (seen.has(k)) continue;
      seen.add(k);
      w[Math.floor(z / AC) * COLS + Math.floor(x / AC)] += 1;
    }
    w[Math.floor(p.z / AC) * COLS + Math.floor(p.x / AC)] += 30;
  }
  return w;
}
function schedule(w) {
  const queue = [];
  w.forEach((v, i) => { if (v > 0) queue.push(i); });
  queue.sort((a, b) => w[b] - w[a] || a - b);
  const running = [], segs = [], free = [0, 1, 2, 3], events = new Set([0]);
  let t = 0;
  while (queue.length || running.length) {
    free.sort((a, b) => a - b);
    let progress = true;
    while (free.length && progress) {
      progress = false;
      for (let qi = 0; qi < queue.length; qi++) {
        const a = queue[qi];
        if (running.every(r => !conflict(r.a, a))) {
          const s = {a, th: free.shift(), start: t, end: t + w[a]};
          running.push(s); segs.push(s); queue.splice(qi, 1); progress = true;
          break;
        }
      }
    }
    if (!running.length) break;
    t = Math.min(...running.map(r => r.end));
    events.add(t);
    for (let i = running.length - 1; i >= 0; i--) if (running[i].end <= t) { free.push(running[i].th); running.splice(i, 1); }
  }
  const S = w.reduce((a, b) => a + b, 0);
  const ev = [...events].sort((a, b) => a - b);
  let max = 0;
  for (const e of ev) max = Math.max(max, segs.filter(s => s.start <= e && s.end > e).length);
  return {segs, T: t, S, avg: t ? S / t : 0, max, events: ev, work: w, n: segs.length};
}

const PRESETS = {
  bases: [[35, 35], [37, 36], [36, 38], [34, 37], [38, 34], [11, 10], [61, 12], [12, 60], [59, 61]],
  spread: [[12, 12], [36, 12], [60, 12], [12, 36], [60, 36], [12, 60], [36, 60], [60, 60]],
  crowd: [[34, 34], [37, 33], [39, 36], [35, 38], [33, 36], [38, 39], [36, 35], [40, 34]],
};
const toPlayers = k => PRESETS[k].map(([x, z]) => ({x: x + .5, z: z + .5}));

class AreaMap {
  constructor(fig, {editable}) {
    this.fig = fig; this.editable = editable;
    this.svg = $('[data-map]', fig);
    this.lanesEl = $('[data-lanes]', fig);
    this.statsEl = $('[data-stats]', fig);
    this.players = [];
    this.t = 0; this.mode = 'players'; this.sel = 40; this.lastPlayer = -1;
    this.raf = 0; this.timer = 0;
    this.svg.innerHTML = '<g data-l="base"></g><g data-l="dyn"></g><g data-l="sel"></g><g data-l="pl"></g>';
    this.gBase = $('[data-l=base]', this.svg); this.gDyn = $('[data-l=dyn]', this.svg);
    this.gSel = $('[data-l=sel]', this.svg); this.gPl = $('[data-l=pl]', this.svg);
    if (editable) this.bindEdit();
  }
  load(players) { this.stop(); this.players = players; this.recalc(); }
  recalc() {
    this.sim = schedule(areaWork(this.players));
    this.t = 0;
    this.drawBase(); this.drawPlayers(); this.drawLanes(); this.drawStats(); this.frame();
  }
  drawBase() {
    const w = this.sim.work, mw = Math.max(1, ...w);
    let s = '';
    for (let a = 0; a < COLS * ROWS; a++) {
      const x = (a % COLS) * CELL, y = Math.floor(a / COLS) * CELL;
      s += `<rect class="cell" x="${x}" y="${y}" width="${CELL}" height="${CELL}"/>`;
      if (w[a]) s += `<rect class="heat" x="${x + 1}" y="${y + 1}" width="${CELL - 2}" height="${CELL - 2}" fill-opacity="${(.03 + .14 * w[a] / mw).toFixed(3)}"/>`;
    }
    for (const p of this.players) {
      const x0 = clamp(Math.floor(p.x) - R, 0, W), x1 = clamp(Math.floor(p.x) + R + 1, 0, W);
      const z0 = clamp(Math.floor(p.z) - R, 0, H), z1 = clamp(Math.floor(p.z) + R + 1, 0, H);
      s += `<rect class="zone" x="${x0 * CPX}" y="${z0 * CPX}" width="${(x1 - x0) * CPX}" height="${(z1 - z0) * CPX}" rx="4"/>`;
    }
    this.gBase.innerHTML = s;
  }
  drawPlayers() {
    let s = '';
    this.players.forEach((p, i) => {
      const cx = p.x * CPX, cy = p.z * CPX;
      const lab = `Игрок ${i + 1}, область ${areaName(Math.floor(p.z / AC) * COLS + Math.floor(p.x / AC))}`;
      s += `<g class="player" data-i="${i}" ${this.editable ? `tabindex="0" role="button" aria-label="${lab}. Стрелки двигают, Delete убирает."` : ''} transform="translate(${cx.toFixed(1)} ${cy.toFixed(1)})"><circle class="hit" r="17"/><circle class="body" r="6.5"/></g>`;
    });
    this.gPl.innerHTML = s;
  }
  stateAt(t) {
    const run = [], done = new Set(), started = new Set();
    for (const s of this.sim.segs) {
      if (s.start <= t) started.add(s.a);
      if (s.start <= t && t < s.end) run.push(s);
      else if (s.end <= t) done.add(s.a);
    }
    if (t >= this.sim.T) for (const s of this.sim.segs) done.add(s.a);
    const waitLock = [], waitThread = [];
    for (const s of this.sim.segs) {
      if (started.has(s.a) || t >= this.sim.T) continue;
      if (run.some(r => conflict(r.a, s.a))) waitLock.push(s.a); else waitThread.push(s.a);
    }
    return {run, done, waitLock, waitThread};
  }
  frame() {
    const st = this.stateAt(this.t);
    let s = '';
    const box = (a, inset) => { const x = (a % COLS) * CELL + inset, y = Math.floor(a / COLS) * CELL + inset; return `x="${x}" y="${y}" width="${CELL - 2 * inset}" height="${CELL - 2 * inset}"`; };
    for (const a of st.done) { const x = (a % COLS) * CELL + 14, y = Math.floor(a / COLS) * CELL + 21; s += `<path class="donemark" d="M${x} ${y}l4 4l8 -8"/>`; }
    for (const a of st.waitThread) s += `<rect class="queuebox" ${box(a, 5)} rx="4"/>`;
    for (const a of st.waitLock) s += `<rect class="waitbox" ${box(a, 4)} rx="4"/>`;
    for (const r of st.run) {
      const c = `var(${THREAD_C[r.th]})`;
      s += `<rect class="run" ${box(r.a, 3)} rx="5" fill="${c}" fill-opacity=".85"/>`;
      const ax = r.a % COLS, az = Math.floor(r.a / COLS);
      const x0 = Math.max(0, ax - 1) * CELL, y0 = Math.max(0, az - 1) * CELL;
      const x1 = Math.min(COLS, ax + 2) * CELL, y1 = Math.min(ROWS, az + 2) * CELL;
      s += `<rect class="lockbox" x="${x0 + 2}" y="${y0 + 2}" width="${x1 - x0 - 4}" height="${y1 - y0 - 4}" rx="7" stroke="${c}"/>`;
    }
    this.gDyn.innerHTML = s;
    this.drawSel();
    // курсор на дорожках
    if (this.cursorLines) { const x = (this.sim.S ? this.t / this.sim.S * 100 : 0) + '%'; this.cursorLines.forEach(c => { c.style.left = x; }); }
    const scrub = $('[data-scrub]', this.fig);
    if (scrub) scrub.value = Math.round(this.sim.T ? this.t / this.sim.T * 1000 : 0);
    if (this.laneSegs) for (const [seg, b] of this.laneSegs) b.classList.toggle('hl', seg.start <= this.t && this.t < seg.end);
  }
  drawSel() {
    if (!this.editable || this.mode !== 'lock') { this.gSel.innerHTML = ''; return; }
    const a = this.sel, ax = a % COLS, az = Math.floor(a / COLS);
    const r = (d, cls) => {
      const x0 = Math.max(0, ax - d) * CELL, y0 = Math.max(0, az - d) * CELL;
      const x1 = Math.min(COLS, ax + d + 1) * CELL, y1 = Math.min(ROWS, az + d + 1) * CELL;
      return `<rect class="${cls}" x="${x0 + 2}" y="${y0 + 2}" width="${x1 - x0 - 4}" height="${y1 - y0 - 4}" rx="8"/>`;
    };
    this.gSel.innerHTML = r(2, 'sel5') + r(1, 'sel3') + `<rect class="selcell" x="${ax * CELL + 4}" y="${az * CELL + 4}" width="${CELL - 8}" height="${CELL - 8}" rx="5"/>`;
  }
  drawLanes() {
    const L = this.lanesEl; if (!L) return;
    L.replaceChildren();
    const S = this.sim.S || 1;
    this.laneSegs = []; this.cursorLines = [];
    const wrap = el('div', 'lanes-overlay');
    for (let th = 0; th < POOL; th++) {
      const lane = el('div', 'lane'), tr = el('div', 'track');
      lane.append(el('span', 'lane-name', `Поток ${th + 1}`), tr);
      for (const s of this.sim.segs.filter(x => x.th === th)) {
        const b = el('div', 'seg-b', areaName(s.a));
        b.style.left = (s.start / S * 100) + '%';
        b.style.width = `calc(${(s.end - s.start) / S * 100}% - 1px)`;
        b.style.setProperty('--c', `var(${THREAD_C[th]})`);
        tr.append(b); this.laneSegs.push([s, b]);
      }
      const end = el('div', 'barrier-line'); end.style.left = (this.sim.T / S * 100) + '%'; tr.append(end);
      const c = el('div', 'cursor-line'); tr.append(c); this.cursorLines.push(c);
      wrap.append(lane);
    }
    const one = el('div', 'lane'), tr = el('div', 'track');
    one.append(el('span', 'lane-name', '1 поток'), tr);
    const b = el('div', 'seg-b main', 'вся работа подряд'); b.style.left = '0'; b.style.width = 'calc(100% - 1px)';
    tr.append(b);
    wrap.append(one);
    L.append(wrap);
    const ax = el('div', 'axis'); ax.append(el('span'), (() => { const s = el('span'); s.append(el('span', null, 'начало фазы'), el('span', null, 'пунктир — конец фазы')); return s; })());
    L.append(ax);
    fit(L);
  }
  drawStats() {
    const d = this.statsEl, sim = this.sim;
    if (!d) return;
    d.replaceChildren();
    const add = (v, t) => { const w = el('div'); w.append(el('dt', null, t), el('dd', null, v)); d.append(w); };
    add(String(sim.n), 'областей с работой');
    add(fmt(sim.avg), 'тикают одновременно в среднем');
    add(`${sim.max} из ${POOL}`, 'максимум одновременно');
    add(sim.T ? `в ${fmt(sim.S / sim.T)} раза` : '—', 'фаза короче, чем в один поток');
  }
  play() {
    if (this.raf || this.timer) { this.stop(); return; }
    const btn = $('[data-play]', this.fig);
    if (this.t >= this.sim.T) this.t = 0;
    if (btn) btn.textContent = 'Пауза';
    if (RM.matches) {
      const tick = () => {
        const nx = this.sim.events.find(e => e > this.t);
        if (nx == null) { this.stop(); return; }
        this.t = nx; this.frame();
        this.timer = setTimeout(tick, 650);
      };
      this.timer = setTimeout(tick, 300);
      return;
    }
    const dur = 6000, t0 = performance.now(), from = this.t;
    const step = now => {
      this.t = Math.min(this.sim.T, from + (now - t0) / dur * this.sim.T);
      this.frame();
      if (this.t >= this.sim.T) { this.stop(); return; }
      this.raf = requestAnimationFrame(step);
    };
    this.raf = requestAnimationFrame(step);
  }
  stop() {
    cancelAnimationFrame(this.raf); clearTimeout(this.timer); this.raf = 0; this.timer = 0;
    const btn = $('[data-play]', this.fig);
    if (btn) btn.textContent = this.sim && this.t >= this.sim.T ? 'Проиграть снова' : 'Проиграть фазу';
  }
  stepNext() {
    this.stop();
    const nx = this.sim.events.find(e => e > this.t);
    this.t = nx == null ? 0 : nx;
    this.frame(); this.stop();
  }
  svgPoint(e) {
    const m = this.svg.getScreenCTM();
    if (!m) return {x: 0, y: 0};
    const p = new DOMPoint(e.clientX, e.clientY).matrixTransform(m.inverse());
    return {x: p.x, y: p.y};
  }
  bindEdit() {
    const svg = this.svg;
    let drag = null, moved = false, suppress = false;
    svg.addEventListener('pointerdown', e => {
      const g = e.target.closest('.player');
      if (!g || this.mode !== 'players' || e.button !== 0) return;
      e.preventDefault();
      this.stop();
      drag = {i: +g.dataset.i, id: e.pointerId, x0: e.clientX, y0: e.clientY};
      moved = false;
      svg.setPointerCapture(e.pointerId);
      g.classList.add('drag');
    });
    svg.addEventListener('pointermove', e => {
      if (!drag || e.pointerId !== drag.id) return;
      if (!moved && Math.hypot(e.clientX - drag.x0, e.clientY - drag.y0) < 4) return;
      moved = true;
      const p = this.svgPoint(e);
      const pl = this.players[drag.i];
      pl.x = clamp(p.x / CPX, .5, W - .5); pl.z = clamp(p.y / CPX, .5, H - .5);
      this.sim = schedule(areaWork(this.players)); this.t = 0;
      this.drawBase(); this.drawLanes(); this.drawStats(); this.frame();
      const g = $(`.player[data-i="${drag.i}"]`, svg);
      g.setAttribute('transform', `translate(${(pl.x * CPX).toFixed(1)} ${(pl.z * CPX).toFixed(1)})`);
    });
    const end = e => {
      if (!drag || (e && e.pointerId !== drag.id)) return;
      if (moved) { suppress = true; setTimeout(() => { suppress = false; }, 80); }
      moved = false;
      this.lastPlayer = drag.i;
      drag = null;
      this.drawPlayers();
    };
    svg.addEventListener('pointerup', end);
    svg.addEventListener('pointercancel', end);
    svg.addEventListener('lostpointercapture', end);
    svg.addEventListener('click', e => {
      if (suppress) return;
      if (e.target.closest('.player')) return;
      const p = this.svgPoint(e);
      if (p.x < 0 || p.y < 0 || p.x > COLS * CELL || p.y > ROWS * CELL) return;
      if (this.mode === 'lock') {
        this.sel = Math.floor(p.y / CELL) * COLS + Math.floor(p.x / CELL);
        this.drawSel(); this.lockHint();
        return;
      }
      if (this.players.length >= 14) { this.hint('Хватит: в этой модели не больше 14 игроков. Уберите кого-нибудь.'); return; }
      this.players.push({x: clamp(p.x / CPX, .5, W - .5), z: clamp(p.y / CPX, .5, H - .5)});
      this.lastPlayer = this.players.length - 1;
      this.recalc();
    });
    svg.addEventListener('keydown', e => {
      const g = e.target.closest && e.target.closest('.player');
      const dirs = {ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1]};
      if (g) {
        const i = +g.dataset.i;
        if (dirs[e.key]) {
          e.preventDefault();
          const k = e.shiftKey ? AC : 1, pl = this.players[i];
          pl.x = clamp(pl.x + dirs[e.key][0] * k, .5, W - .5); pl.z = clamp(pl.z + dirs[e.key][1] * k, .5, H - .5);
          this.lastPlayer = i; this.recalc();
          const ng = $(`.player[data-i="${i}"]`, svg); if (ng) ng.focus();
        } else if (e.key === 'Delete' || e.key === 'Backspace') {
          e.preventDefault(); this.players.splice(i, 1); this.lastPlayer = -1; this.recalc(); svg.focus();
        }
        return;
      }
      if (e.target === svg && this.mode === 'lock' && dirs[e.key]) {
        e.preventDefault();
        const ax = clamp(this.sel % COLS + dirs[e.key][0], 0, COLS - 1), az = clamp(Math.floor(this.sel / COLS) + dirs[e.key][1], 0, ROWS - 1);
        this.sel = az * COLS + ax; this.drawSel(); this.lockHint();
      }
    });
    // на телефоне палец на игроке не должен прокручивать страницу
    svg.addEventListener('touchstart', e => { if (this.mode === 'players' && e.target.closest && e.target.closest('.player')) e.preventDefault(); }, {passive: false});

    radioGroup($('[data-map-preset]', this.fig), b => this.load(toPlayers(b.dataset.preset)));
    radioGroup($('[data-map-mode]', this.fig), b => {
      this.mode = b.dataset.mode;
      this.fig.classList.toggle('mode-lock', this.mode === 'lock');
      if (this.mode === 'lock') this.lockHint();
      else this.hint('Нажмите на пустое место — появится игрок, перетащите игрока пальцем или мышью. С клавиатуры: Tab до игрока, стрелки двигают, Delete убирает.');
      this.drawSel();
    });
    $('[data-play]', this.fig).addEventListener('click', () => this.play());
    $('[data-step]', this.fig).addEventListener('click', () => this.stepNext());
    $('[data-remove]', this.fig).addEventListener('click', () => {
      if (!this.players.length) return;
      const i = this.lastPlayer >= 0 && this.lastPlayer < this.players.length ? this.lastPlayer : this.players.length - 1;
      this.players.splice(i, 1); this.lastPlayer = -1; this.recalc();
    });
    $('[data-scrub]', this.fig).addEventListener('input', e => { this.stop(); this.t = +e.target.value / 1000 * this.sim.T; this.frame(); });
  }
  hint(t) { const h = $('[data-map-hint]', this.fig); if (h) h.textContent = t; }
  lockHint() {
    const a = this.sel;
    this.hint(`Область ${areaName(a)}: зеленый квадрат — ее замок 3×3 (она и восемь соседей). Пока она тикает, не может тикать ни одна область внутри пунктирного квадрата 5×5 — их замки пересекутся. С клавиатуры: фокус на карте, стрелки.`);
  }
}

function initMaps() {
  const f = $('#fig-map');
  if (f) { const m = new AreaMap(f, {editable: true}); m.load(toPlayers('bases')); }
  const c = $('#fig-crowd');
  if (c) {
    const m = new AreaMap(c, {editable: false});
    const avg = $('[data-crowd-avg]', c), max = $('[data-crowd-max]', c);
    const show = k => { m.load(toPlayers(k)); avg.textContent = fmt(m.sim.avg); max.textContent = String(m.sim.max); };
    radioGroup($('[data-crowd-preset]', c), b => show(b.dataset.preset));
    show('crowd');
  }
}

/* ---------- 3а. Пара областей: накладываются ли замки ---------- */
function initPair() {
  const fig = $('#fig-pair'); if (!fig) return;
  const svg = $('[data-pair]', fig), out = $('[data-pair-verdict]', fig);
  const PC = 9, PR = 5, C = 40, ax = 2, az = 2;
  let bx = 4, bz = 2;
  const btns = $$('[data-pair-preset] button', fig);
  const lock = (x, z, cls) => {
    const x0 = Math.max(0, x - 1) * C, y0 = Math.max(0, z - 1) * C, x1 = Math.min(PC, x + 2) * C, y1 = Math.min(PR, z + 2) * C;
    return `<rect class="lk ${cls}" x="${x0 + 2}" y="${y0 + 2}" width="${x1 - x0 - 4}" height="${y1 - y0 - 4}" rx="8"/>`;
  };
  const area = (x, z, cls, t) => `<rect class="ar ${cls}" x="${x * C + 5}" y="${z * C + 5}" width="${C - 10}" height="${C - 10}" rx="6"/><text x="${x * C + C / 2}" y="${z * C + C / 2 + 6}" text-anchor="middle">${t}</text>`;
  const draw = () => {
    let s = '', n = 0, ov = '';
    for (let z = 0; z < PR; z++) for (let x = 0; x < PC; x++) {
      s += `<rect class="cell" x="${x * C}" y="${z * C}" width="${C}" height="${C}"/>`;
      if (Math.abs(x - ax) <= 1 && Math.abs(z - az) <= 1 && Math.abs(x - bx) <= 1 && Math.abs(z - bz) <= 1) {
        n++; ov += `<rect class="over" x="${x * C + 3}" y="${z * C + 3}" width="${C - 6}" height="${C - 6}" rx="5"/>`;
      }
    }
    svg.innerHTML = s + lock(ax, az, 'lk-a') + lock(bx, bz, 'lk-b') + ov + area(ax, az, 'ar-a', 'A') + area(bx, bz, 'ar-b', 'B');
    const d = Math.max(Math.abs(bx - ax), Math.abs(bz - az));
    out.replaceChildren();
    const head = el('b', d >= 3 ? 'ok' : 'no', d >= 3 ? 'Можно одновременно. ' : 'Одновременно нельзя. ');
    let t;
    if (d === 1) t = 'B — сосед A и сама лежит внутри ее замка. Пока поток считает A, область B занята целиком и ждет.';
    else if (d === 2) t = `A и B не соседи, но их замки накладываются: общих областей ${n} (оранжевые). Моб на этой полосе оказался бы под рукой у двух потоков сразу. Поэтому B ждет, пока A закончит.`;
    else t = 'Замки не касаются: между A и B минимум две области. Их считают два разных потока в одно и то же время.';
    out.append(head, document.createTextNode(t));
    btns.forEach(b => { const on = bz === az && bx === ax + +b.dataset.d; b.setAttribute('aria-checked', on); });
  };
  radioGroup($('[data-pair-preset]', fig), b => { bx = ax + +b.dataset.d; bz = az; draw(); });
  const place = (x, z) => { if (x === ax && z === az) return; bx = clamp(x, 0, PC - 1); bz = clamp(z, 0, PR - 1); draw(); };
  svg.addEventListener('click', e => {
    const m = svg.getScreenCTM(); if (!m) return;
    const p = new DOMPoint(e.clientX, e.clientY).matrixTransform(m.inverse());
    place(Math.floor(p.x / C), Math.floor(p.y / C));
  });
  svg.addEventListener('keydown', e => {
    const dir = {ArrowLeft: [-1, 0], ArrowRight: [1, 0], ArrowUp: [0, -1], ArrowDown: [0, 1]}[e.key];
    if (!dir) return;
    e.preventDefault();
    let x = clamp(bx + dir[0], 0, PC - 1), z = clamp(bz + dir[1], 0, PR - 1);
    if (x === ax && z === az) { x = clamp(x + dir[0], 0, PC - 1); z = clamp(z + dir[1], 0, PR - 1); }
    place(x, z);
  });
  draw();
}

/* ---------- 4. Дорожки с шагами (тик и точка безопасности) ---------- */
class StepLanes {
  constructor(root, data, ui) {
    this.root = root; this.d = data; this.ui = ui; this.i = 0; this.n = 0; this.raf = 0; this.playing = false;
    root.replaceChildren();
    this.items = [];
    const wrap = el('div', 'lanes-overlay');
    data.lanes.forEach((name, li) => {
      const lane = el('div', 'lane'), tr = el('div', 'track');
      lane.append(el('span', 'lane-name', name), tr);
      for (const s of data.segs.filter(x => x.lane === li)) {
        const b = el('div', 'seg-b ' + (s.kind || ''), s.label || '');
        if (s.c) b.style.setProperty('--c', `var(${s.c})`);
        b.style.left = s.s + '%';
        b.style.width = `calc(${s.e - s.s}% - 1px)`;
        tr.append(b);
        this.items.push({s, b});
      }
      for (const x of data.barriers || []) { const bl = el('div', 'barrier-line'); bl.style.left = x + '%'; tr.append(bl); }
      wrap.append(lane);
    });
    root.append(wrap);
    fit(root);
    this.go(0, false);
  }
  render(now) {
    for (const {s, b} of this.items) {
      if (s.e <= now) { b.classList.remove('fade'); b.style.clipPath = ''; }
      else if (s.s >= now) { b.classList.add('fade'); b.style.clipPath = ''; }
      else { b.classList.remove('fade'); const vis = (now - s.s) / (s.e - s.s); b.style.clipPath = `inset(0 ${((1 - vis) * 100).toFixed(1)}% 0 0)`; }
    }
  }
  go(i, animate = true) {
    cancelAnimationFrame(this.raf);
    this.i = clamp(i, 0, this.d.steps.length - 1);
    const st = this.d.steps[this.i];
    for (const {s, b} of this.items) b.classList.toggle('cur', s.s < st.e && s.e > st.s && s.kind !== 'wait' && s.kind !== 'idle');
    this.ui.onStep && this.ui.onStep(this.i, st);
    if (!animate || RM.matches) { this.n = st.e; this.render(this.n); this.done(); return; }
    const from = st.s, dur = Math.max(500, (st.e - st.s) * 55), t0 = performance.now();
    const f = now => {
      const k = Math.min(1, (now - t0) / dur);
      this.n = from + (st.e - from) * k; this.render(this.n);
      if (k < 1) this.raf = requestAnimationFrame(f); else this.done();
    };
    this.raf = requestAnimationFrame(f);
  }
  done() {
    if (this.playing) {
      if (this.i < this.d.steps.length - 1) { this.timer = setTimeout(() => this.go(this.i + 1), RM.matches ? 1400 : 350); }
      else this.setPlaying(false);
    }
  }
  setPlaying(v) { this.playing = v; clearTimeout(this.timer); this.ui.onPlay && this.ui.onPlay(v); }
  togglePlay() {
    if (this.playing) { this.setPlaying(false); cancelAnimationFrame(this.raf); this.render(this.d.steps[this.i].e); return; }
    this.setPlaying(true);
    this.go(this.i >= this.d.steps.length - 1 ? 0 : this.i + (this.n >= this.d.steps[this.i].e ? 1 : 0));
  }
}

const TICK = {
  lanes: ['Главный', 'Поток 1', 'Поток 2', 'Поток 3', 'Поток 4'],
  barriers: [42, 74],
  segs: [
    {lane: 0, s: 0, e: 10, kind: 'main', label: 'подготовка', step: 0},
    {lane: 0, s: 10, e: 16, kind: 'main', label: 'раскладка', step: 1},
    {lane: 0, s: 16, e: 42, kind: 'wait', label: 'ждет', step: 2},
    {lane: 1, s: 16, e: 28, c: '--t1', label: 'A3'}, {lane: 1, s: 28, e: 40, c: '--t1', label: 'D7'},
    {lane: 2, s: 16, e: 31, c: '--t2', label: 'G2'}, {lane: 2, s: 31, e: 39, c: '--t2', label: 'B8'},
    {lane: 3, s: 16, e: 25, c: '--t3', label: 'E5'}, {lane: 3, s: 25, e: 41, c: '--t3', label: 'H8'},
    {lane: 4, s: 16, e: 34, c: '--t4', label: 'A6'}, {lane: 4, s: 34, e: 40, c: '--t4', label: 'H5'},
    {lane: 0, s: 42, e: 47, kind: 'main', label: 'барьер'},
    {lane: 0, s: 47, e: 74, kind: 'wait', label: 'ждет'},
    {lane: 1, s: 47, e: 70, c: '--t1', label: 'E5'},
    {lane: 2, s: 47, e: 58, c: '--t2', label: 'A1'}, {lane: 2, s: 58, e: 72, c: '--t2', label: 'H4'},
    {lane: 3, s: 47, e: 62, c: '--t3', label: 'B7'}, {lane: 3, s: 62, e: 69, c: '--t3', label: 'I9'},
    {lane: 4, s: 47, e: 60, c: '--t4', label: 'G8'}, {lane: 4, s: 60, e: 73, c: '--t4', label: 'D2'},
    {lane: 0, s: 74, e: 80, kind: 'main', label: 'очереди'},
    {lane: 0, s: 80, e: 88, kind: 'main', label: 'игроки, стрелы'},
    {lane: 0, s: 88, e: 92, kind: 'main', label: 'блоки'},
    {lane: 0, s: 92, e: 97, kind: 'wait', label: ''},
    {lane: 1, s: 92, e: 96, c: '--t1', label: 'трекер'}, {lane: 2, s: 92, e: 97, c: '--t2', label: 'трекер'},
    {lane: 3, s: 92, e: 95, c: '--t3', label: 'трекер'}, {lane: 4, s: 92, e: 96, c: '--t4', label: 'трекер'},
    {lane: 0, s: 97, e: 100, kind: 'main', label: ''},
  ],
  steps: [
    {s: 0, e: 10}, {s: 10, e: 16}, {s: 16, e: 42}, {s: 42, e: 47}, {s: 47, e: 74}, {s: 74, e: 80}, {s: 80, e: 92}, {s: 92, e: 100},
  ],
};

const SAFE = {
  lanes: ['Главный', 'Поток 1', 'Поток 2', 'Поток 3', 'Поток 4'],
  segs: [
    {lane: 0, s: 0, e: 45, kind: 'wait', label: 'ждет барьера'},
    {lane: 0, s: 45, e: 60, kind: 'main', label: 'грузит чанк'},
    {lane: 0, s: 60, e: 100, kind: 'wait', label: 'ждет барьера'},
    {lane: 1, s: 0, e: 40, c: '--t1', label: 'A3'}, {lane: 1, s: 40, e: 60, kind: 'idle', label: 'стоит'}, {lane: 1, s: 60, e: 82, c: '--t1', label: 'D7'},
    {lane: 2, s: 0, e: 30, c: '--t2', label: 'E5'}, {lane: 2, s: 30, e: 60, kind: 'wait', label: 'ждет чанк'}, {lane: 2, s: 60, e: 76, c: '--t2', label: 'E5'},
    {lane: 3, s: 0, e: 45, c: '--t3', label: 'H2'}, {lane: 3, s: 45, e: 60, kind: 'idle', label: 'стоит'}, {lane: 3, s: 60, e: 88, c: '--t3', label: 'B8'},
    {lane: 4, s: 0, e: 36, c: '--t4', label: 'H8'}, {lane: 4, s: 36, e: 60, kind: 'idle', label: 'стоит'}, {lane: 4, s: 60, e: 79, c: '--t4', label: 'G5'},
  ],
  steps: [
    {s: 0, e: 29, text: 'Идет фаза областей: четыре потока тикают свои области, главный поток ждет барьера и в мир ничего не пишет.'},
    {s: 29, e: 33, text: 'Потоку 2 в области E5 понадобился чанк, которого нет в памяти: моб дошел до края прогруженного. Поток встает, и новые области больше никому не раздаются.'},
    {s: 33, e: 45, text: 'Остальные доделывают свои области и тоже встают. Новых не берут — теперь мир не трогает ни один поток областей.'},
    {s: 45, e: 60, text: 'Все стоят. Главный поток грузит чанк обычным ванильным путем — так же, как в однопоточной игре. Гонок нет: больше никто не работает.'},
    {s: 60, e: 100, text: 'Поток 2 продолжает свою область с того же места, раздача областей возобновляется. Фаза доходит до барьера как обычно.'},
  ],
};

function initTick() {
  const root = $('[data-tick-lanes]');
  if (!root) return;
  const lis = $$('[data-tick-steps] li'), cap = $('[data-tick-caption]'), no = $('[data-tick-no]'), play = $('[data-tick-play]');
  const sl = new StepLanes(root, TICK, {
    onStep: i => {
      lis.forEach((l, j) => l.classList.toggle('on', i === j));
      cap.textContent = lis[i].textContent;
      no.textContent = `${i + 1} / ${lis.length}`;
    },
    onPlay: v => { play.textContent = v ? 'Пауза' : 'Проиграть'; },
  });
  lis.forEach((l, i) => {
    l.tabIndex = 0;
    l.addEventListener('click', () => { sl.setPlaying(false); sl.go(i); });
    l.addEventListener('keydown', e => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); sl.setPlaying(false); sl.go(i); } });
  });
  play.addEventListener('click', () => sl.togglePlay());
  $('[data-tick-next]').addEventListener('click', () => { sl.setPlaying(false); sl.go(sl.i + 1); });
  $('[data-tick-prev]').addEventListener('click', () => { sl.setPlaying(false); sl.go(sl.i - 1); });
}

function initSafe() {
  const root = $('[data-safe-lanes]');
  if (!root) return;
  const cap = $('[data-safe-caption]'), no = $('[data-safe-no]');
  const next = $('[data-safe-next]'), prev = $('[data-safe-prev]');
  const sl = new StepLanes(root, SAFE, {
    onStep: (i, st) => {
      cap.textContent = st.text;
      no.textContent = `${i + 1} / ${SAFE.steps.length}`;
      prev.disabled = i === 0;
      next.textContent = i === SAFE.steps.length - 1 ? 'Сначала' : 'Дальше';
    },
  });
  next.addEventListener('click', () => sl.go(sl.i === SAFE.steps.length - 1 ? 0 : sl.i + 1));
  prev.addEventListener('click', () => sl.go(sl.i - 1));
}

/* ---------- 5. Сравнение ---------- */
const CMP_PLAYERS = [[176, 58], [186, 64], [181, 70], [192, 56], [170, 66], [40, 30], [318, 26], [58, 94], [302, 96]];
function rnd(seed) { let s = seed; return () => (s = (s * 1103515245 + 12345) % 2147483648) / 2147483648; }
function cmpMap(k) {
  const G = 20, cols = 18, rows = 6;
  let s = '';
  const cell = (x, y, extra = '') => `<rect class="${extra ? 'cc' : 'c'}" x="${x * G}" y="${y * G}" width="${G}" height="${G}" ${extra}/>`;
  const fill = c => `fill="var(${c})" fill-opacity=".55"`;
  for (let y = 0; y < rows; y++) for (let x = 0; x < cols; x++) {
    if (k === 'vanilla') s += cell(x, y, 'fill="var(--main)" fill-opacity=".35"');
    else s += cell(x, y);
  }
  if (k === 'async') {
    const r = rnd(7);
    for (let i = 0; i < 70; i++) {
      const [px, py] = CMP_PLAYERS[i % CMP_PLAYERS.length];
      const x = clamp(px + (r() - .5) * 60, 4, 356), y = clamp(py + (r() - .5) * 40, 4, 116);
      s += `<circle cx="${x.toFixed(1)}" cy="${y.toFixed(1)}" r="2.6" fill="var(${THREAD_C[i % 4]})"/>`;
    }
  }
  if (k === 'folia') {
    s += `<rect x="128" y="18" width="110" height="88" rx="30" fill="var(--t1)" fill-opacity=".45"/>`;
    s += `<rect x="8" y="4" width="70" height="58" rx="24" fill="var(--t2)" fill-opacity=".45"/>`;
    s += `<rect x="276" y="4" width="76" height="52" rx="22" fill="var(--t3)" fill-opacity=".45"/>`;
    s += `<rect x="24" y="66" width="72" height="50" rx="22" fill="var(--t4)" fill-opacity=".45"/>`;
    s += `<rect x="264" y="66" width="80" height="50" rx="22" fill="var(--t2)" fill-opacity=".3"/>`;
  }
  if (k === 'fabrolia') {
    // ячейки 2×2 клетки рисунка = одна ячейка сетки
    const isl = [[[6, 1], [7, 1], [8, 1], [9, 1], [6, 2], [7, 2], [8, 2], [9, 2], [6, 3], [7, 3], [8, 3], [9, 3], [5, 2], [10, 2]], '--t1'],
      i2 = [[[1, 0], [2, 0], [1, 1], [2, 1]], '--t2'], i3 = [[[15, 0], [16, 0], [15, 1], [16, 1]], '--t3'], i4 = [[[2, 4], [3, 4], [2, 5], [3, 5]], '--t4'], i5 = [[[14, 4], [15, 4], [14, 5], [15, 5]], '--t2'];
    for (const [cells, c] of [isl, i2, i3, i4, i5]) for (const [x, y] of cells) s += cell(x, y, fill(c));
  }
  if (k === 'rozb') {
    const A = 40; // область = 2×2 клетки рисунка
    const run = [[4, 1, 0], [0, 0, 1], [7, 0, 2], [1, 2, 3]];
    for (const [ax, ay, th] of run) {
      s += `<rect x="${ax * A + 3}" y="${ay * A + 3}" width="${A - 6}" height="${A - 6}" rx="5" fill="var(${THREAD_C[th]})" fill-opacity=".8"/>`;
      s += `<rect x="${(ax - 1) * A + 2}" y="${(ay - 1) * A + 2}" width="${3 * A - 4}" height="${3 * A - 4}" rx="7" fill="none" stroke="var(${THREAD_C[th]})" stroke-width="2.5"/>`;
    }
    for (const [ax, ay] of [[4, 2], [3, 1], [5, 1]]) s += `<rect x="${ax * A + 4}" y="${ay * A + 4}" width="${A - 8}" height="${A - 8}" rx="4" fill="none" stroke="var(--color-wait)" stroke-width="2" stroke-dasharray="4 3"/>`;
    for (let x = 0; x <= 9; x++) s += `<line x1="${x * A}" y1="0" x2="${x * A}" y2="120" stroke="var(--color-muted)" stroke-opacity=".35" stroke-width="1"/>`;
    for (let y = 0; y <= 3; y++) s += `<line x1="0" y1="${y * A}" x2="360" y2="${y * A}" stroke="var(--color-muted)" stroke-opacity=".35" stroke-width="1"/>`;
  }
  for (const [x, y] of CMP_PLAYERS) s += `<circle class="p" cx="${x}" cy="${y}" r="4.5"/>`;
  return s;
}
const CMP_LANES = {
  vanilla: {lanes: ['Главный'], segs: [
    {lane: 0, s: 0, e: 20, kind: 'main', label: 'чанки, спавн'}, {lane: 0, s: 20, e: 55, kind: 'main', label: 'сущности'},
    {lane: 0, s: 55, e: 72, kind: 'main', label: 'блоки'}, {lane: 0, s: 72, e: 86, kind: 'main', label: 'трекер'}, {lane: 0, s: 86, e: 100, kind: 'main', label: 'сеть'}]},
  async: {lanes: ['Главный', 'Пул', 'Пул', 'Пул'], segs: [
    {lane: 0, s: 0, e: 16, kind: 'main', label: 'чанки'}, {lane: 0, s: 16, e: 38, kind: 'wait', label: 'ждет пул'}, {lane: 0, s: 38, e: 70, kind: 'main', label: 'блоки, трекер, сеть'},
    {lane: 1, s: 16, e: 36, c: '--t1', label: 'сущности'}, {lane: 2, s: 16, e: 23, c: '--t2', label: ''}, {lane: 2, s: 23, e: 28, kind: 'wait', label: 'замок'}, {lane: 2, s: 28, e: 38, c: '--t2', label: 'сущности'},
    {lane: 3, s: 16, e: 34, c: '--t3', label: 'сущности'}]},
  folia: {lanes: ['Глобальный', 'Регион 1', 'Регион 2', 'Регион 3'], segs: [
    {lane: 0, s: 0, e: 5, kind: 'main', label: ''}, {lane: 0, s: 50, e: 55, kind: 'main', label: ''},
    {lane: 1, s: 0, e: 30, c: '--t1', label: 'свой тик'}, {lane: 1, s: 50, e: 80, c: '--t1', label: 'свой тик'},
    {lane: 2, s: 0, e: 14, c: '--t2', label: 'тик'}, {lane: 2, s: 50, e: 64, c: '--t2', label: 'тик'},
    {lane: 3, s: 0, e: 62, c: '--t3', label: 'отстает, свой темп'}, {lane: 3, s: 62, e: 100, c: '--t3', label: 'следующий'}]},
  fabrolia: {lanes: ['Главный', 'Остров 1', 'Остров 2', 'Остров 3'], segs: [
    {lane: 0, s: 0, e: 100, kind: 'main', label: 'вход, команды, сеть — не ждет'},
    {lane: 1, s: 0, e: 70, c: '--t1', label: 'толпа одним потоком'},
    {lane: 2, s: 0, e: 16, c: '--t2', label: 'тик'}, {lane: 2, s: 50, e: 66, c: '--t2', label: 'тик'},
    {lane: 3, s: 0, e: 12, c: '--t3', label: ''}, {lane: 3, s: 50, e: 62, c: '--t3', label: ''}]},
  rozb: {lanes: ['Главный', 'Поток 1', 'Поток 2', 'Поток 3', 'Поток 4'], barriers: [40], segs: [
    {lane: 0, s: 0, e: 10, kind: 'main', label: 'раскладка'}, {lane: 0, s: 10, e: 40, kind: 'wait', label: 'ждет'}, {lane: 0, s: 40, e: 64, kind: 'main', label: 'барьер, игроки, сеть'},
    {lane: 1, s: 10, e: 30, c: '--t1', label: 'E2'}, {lane: 1, s: 30, e: 38, c: '--t1', label: 'E3'},
    {lane: 2, s: 10, e: 22, c: '--t2', label: 'A1'}, {lane: 2, s: 22, e: 39, c: '--t2', label: 'C2'},
    {lane: 3, s: 10, e: 24, c: '--t3', label: 'H1'}, {lane: 3, s: 24, e: 36, c: '--t3', label: 'G3'},
    {lane: 4, s: 10, e: 25, c: '--t4', label: 'B3'}, {lane: 4, s: 25, e: 37, c: '--t4', label: 'I3'}]},
};
function staticLanes(root, d) {
  root.replaceChildren();
  const wrap = el('div', 'lanes-overlay');
  d.lanes.forEach((name, li) => {
    const lane = el('div', 'lane'), tr = el('div', 'track');
    lane.append(el('span', 'lane-name', name), tr);
    for (const s of d.segs.filter(x => x.lane === li)) {
      const b = el('div', 'seg-b ' + (s.kind || ''), s.label || '');
      if (s.c) b.style.setProperty('--c', `var(${s.c})`);
      b.style.left = s.s + '%'; b.style.width = `calc(${s.e - s.s}% - 1px)`;
      tr.append(b);
    }
    for (const x of d.barriers || []) { const bl = el('div', 'barrier-line'); bl.style.left = x + '%'; tr.append(bl); }
    wrap.append(lane);
  });
  root.append(wrap);
  fit(root);
}
function initCompare() {
  const tl = $('[data-cmp-tabs]');
  if (!tl) return;
  for (const svg of $$('[data-cmp-map]')) svg.innerHTML = cmpMap(svg.dataset.cmpMap);
  for (const r of $$('[data-cmp-lanes]')) { r.setAttribute('aria-hidden', 'true'); staticLanes(r, CMP_LANES[r.dataset.cmpLanes]); }
  const tabs = $$('[role=tab]', tl), panels = $$('#fig-cmp [role=tabpanel]');
  const sel = (t, focus) => {
    tabs.forEach(x => { const on = x === t; x.setAttribute('aria-selected', on); x.tabIndex = on ? 0 : -1; });
    panels.forEach(p => { p.hidden = p.dataset.k !== t.dataset.k; p.tabIndex = p.hidden ? -1 : 0; });
    if (focus) t.focus();
    const p = panels.find(x => !x.hidden); if (p) fit(p);
  };
  tabs.forEach((t, i) => {
    t.addEventListener('click', () => sel(t, false));
    t.addEventListener('keydown', e => {
      let j = null;
      if (e.key === 'ArrowRight') j = (i + 1) % tabs.length; else if (e.key === 'ArrowLeft') j = (i - 1 + tabs.length) % tabs.length;
      else if (e.key === 'Home') j = 0; else if (e.key === 'End') j = tabs.length - 1;
      if (j != null) { e.preventDefault(); sel(tabs[j], true); }
    });
  });
  panels.forEach(p => { p.tabIndex = p.hidden ? -1 : 0; });
}

/* ---------- 6. Этапы ---------- */
function initStages() {
  const f = $('[data-stage-filter]');
  if (!f) return;
  const items = $$('[data-stages] .stage');
  radioGroup(f, b => { const k = b.dataset.f; items.forEach(li => { li.hidden = k !== 'all' && li.dataset.s !== k; }); });
}

function init() {
  initSecond(); initProfile(); initMaps(); initPair(); initTick(); initSafe(); initCompare(); initStages();
}
if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init); else init();
})();
