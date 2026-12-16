const TIMEZONES = ['Asia/Kuala_Lumpur','Asia/Singapore','UTC','America/New_York','Europe/London','Asia/Tokyo','Australia/Sydney'];
const state = { presets: [], activePresetId: null, fleetName: '', windowStartUtc: '2026-12-16T00:00:00Z', horizonHours: 24, overlapWindowMin: 5, jobs: [], analysis: null, history: [], activeTab: 'collisions', severityFilter: 'all', exportFormat: 'spring', reducedMotion: window.matchMedia('(prefers-reduced-motion: reduce)').matches };
const els = {
  storageIndicator: document.getElementById('storageIndicator'), motionToggle: document.getElementById('motionToggle'),
  verdictCode: document.getElementById('verdictCode'), peakWindowMeta: document.getElementById('peakWindowMeta'),
  mastheadSparkline: document.getElementById('mastheadSparkline'), metricPeak: document.getElementById('metricPeak'),
  metricExact: document.getElementById('metricExact'), metricNear: document.getElementById('metricNear'),
  metricRuns: document.getElementById('metricRuns'), presetList: document.getElementById('presetList'),
  presetSummary: document.getElementById('presetSummary'), horizonControl: document.getElementById('horizonControl'),
  overlapControl: document.getElementById('overlapControl'), analyzeBtn: document.getElementById('analyzeBtn'),
  staggerBtn: document.getElementById('staggerBtn'), tabButtons: Array.from(document.querySelectorAll('.tab-btn')),
  tabInk: document.getElementById('tabInk'), tabCountFindings: document.getElementById('tabCountFindings'),
  tabCountJobs: document.getElementById('tabCountJobs'), tabCountHistory: document.getElementById('tabCountHistory'),
  peakSummaryLine: document.getElementById('peakSummaryLine'), severityFilter: document.getElementById('severityFilter'),
  hourlyHeatmap: document.getElementById('hourlyHeatmap'), heatmapNote: document.getElementById('heatmapNote'),
  findingsStream: document.getElementById('findingsStream'), editorList: document.getElementById('editorList'),
  addJobBtn: document.getElementById('addJobBtn'), exportFormatControl: document.getElementById('exportFormatControl'),
  copyExportBtn: document.getElementById('copyExportBtn'), exportCode: document.getElementById('exportCode'),
  historyStream: document.getElementById('historyStream'), refreshHistoryBtn: document.getElementById('refreshHistoryBtn'),
  toast: document.getElementById('toast')
};
function showToast(msg) { els.toast.textContent = msg; els.toast.classList.add('is-visible'); clearTimeout(showToast._t); showToast._t = setTimeout(() => els.toast.classList.remove('is-visible'), 2400); }
function escapeHtml(str) { return String(str ?? '').replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;'); }
function formatInlineCode(str) { return escapeHtml(str).replace(/`([^`]+)`/g, '<code>$1</code>'); }
function scrambleText(el, target) {
  if (state.reducedMotion) { el.textContent = target; return; }
  const chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_'; let frame = 0; const total = 12;
  clearInterval(el._scrambleTimer);
  el._scrambleTimer = setInterval(() => {
    frame++; const resolved = Math.floor((frame / total) * target.length); let out = '';
    for (let i = 0; i < target.length; i++) out += i < resolved ? target[i] : chars[Math.floor(Math.random() * chars.length)];
    el.textContent = out;
    if (frame >= total) { clearInterval(el._scrambleTimer); el.textContent = target; }
  }, 22);
}
function positionTabInk() {
  const activeBtn = els.tabButtons.find((b) => b.dataset.tab === state.activeTab);
  if (!activeBtn) return;
  els.tabInk.style.width = `${activeBtn.offsetWidth}px`;
  els.tabInk.style.transform = `translateX(${activeBtn.offsetLeft}px)`;
}
function setActiveTab(tabName) {
  state.activeTab = tabName;
  for (const btn of els.tabButtons) { const isAct = btn.dataset.tab === tabName; btn.classList.toggle('is-active', isAct); btn.setAttribute('aria-selected', String(isAct)); }
  for (const panel of document.querySelectorAll('.tab-panel')) { const match = panel.id === `panel-${tabName}`; panel.hidden = !match; panel.classList.toggle('is-active', match); }
  positionTabInk();
}
function renderPresets() {
  els.presetList.innerHTML = state.presets.map((p) => `<button type="button" class="preset-item${p.id === state.activePresetId ? ' is-active' : ''}" role="option" aria-selected="${p.id === state.activePresetId}" data-preset-id="${escapeHtml(p.id)}"><span class="preset-title">${escapeHtml(p.label)}</span><span class="preset-sub">${p.jobs.length} jobs · ${p.horizonHours}h window</span></button>`).join('');
  const cur = state.presets.find((p) => p.id === state.activePresetId);
  els.presetSummary.textContent = cur ? cur.summary : '';
  els.presetList.querySelectorAll('.preset-item').forEach((btn) => btn.addEventListener('click', () => selectPreset(btn.dataset.presetId)));
}
function syncSegmented(container, value) { container.querySelectorAll('.seg-opt').forEach((btn) => btn.classList.toggle('is-active', String(btn.dataset.value) === String(value))); }
async function selectPreset(presetId) {
  const preset = state.presets.find((p) => p.id === presetId); if (!preset) return;
  state.activePresetId = preset.id; state.fleetName = preset.label; state.windowStartUtc = preset.windowStartUtc;
  state.horizonHours = preset.horizonHours; state.overlapWindowMin = preset.overlapWindowMin;
  state.jobs = preset.jobs.map((j) => ({ ...j }));
  renderPresets(); syncSegmented(els.horizonControl, state.horizonHours); syncSegmented(els.overlapControl, state.overlapWindowMin);
  renderEditor(); await runAnalysis(true);
}
async function runAnalysis(save = true) {
  els.analyzeBtn.disabled = true;
  try {
    const res = await fetch('/api/analyze', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ presetId: state.activePresetId || 'custom', fleetName: state.fleetName || 'Custom Fleet', windowStartUtc: state.windowStartUtc, horizonHours: state.horizonHours, overlapWindowMin: state.overlapWindowMin, jobs: state.jobs, save }) });
    const data = await res.json(); if (!res.ok) throw new Error(data.error || 'Analysis failed');
    state.analysis = data; renderAnalysis(); if (save) await loadHistory();
  } catch (err) { showToast(err.message); } finally { els.analyzeBtn.disabled = false; }
}
async function runAutoStagger() {
  els.staggerBtn.disabled = true;
  try {
    const res = await fetch('/api/stagger', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ fleetName: state.fleetName || 'Custom Fleet', windowStartUtc: state.windowStartUtc, horizonHours: state.horizonHours, overlapWindowMin: state.overlapWindowMin, jobs: state.jobs }) });
    const data = await res.json(); if (!res.ok) throw new Error(data.error || 'Stagger failed');
    if (Array.isArray(data.jobs)) { state.jobs = data.jobs.map((j) => ({ ...j })); renderEditor(); }
    state.analysis = data; renderAnalysis(); showToast('Applied prime-minute stagger offsets across fleet');
  } catch (err) { showToast(err.message); } finally { els.staggerBtn.disabled = false; }
}
function renderAnalysis() {
  const a = state.analysis; if (!a) return;
  els.verdictCode.dataset.tone = a.verdict === 'STORM_DETECTED' ? 'storm' : (a.verdict === 'STAGGER_RECOMMENDED' ? 'caution' : 'clear');
  scrambleText(els.verdictCode, a.verdict);
  els.peakWindowMeta.textContent = a.counts.peakConcurrency > 0 ? `Peak ${a.peakMomentLabel}` : 'No active runs';
  els.metricPeak.textContent = String(a.counts.peakConcurrency); els.metricExact.textContent = String(a.counts.exactCollisions);
  els.metricNear.textContent = String(a.counts.nearMisses); els.metricRuns.textContent = String(a.counts.totalRuns);
  els.tabCountFindings.textContent = String(a.findings.length); els.tabCountJobs.textContent = String(state.jobs.length);
  const peaks = a.hourlyPeakConcurrency || []; const maxPeak = Math.max(1, ...peaks);
  els.mastheadSparkline.innerHTML = peaks.map((val, hr) => `<span class="spark-bar ${val >= 3 ? 'is-storm' : (val === 2 ? 'is-caution' : (val === 1 ? 'is-active' : ''))}" style="height:${val === 0 ? 8 : Math.max(18, Math.round((val / maxPeak) * 100))}%" title="${String(hr).padStart(2,'0')}:00 UTC · Peak ${val}"></span>`).join('');
  els.peakSummaryLine.textContent = a.counts.peakConcurrency >= 2 ? `Peak concurrency of ${a.counts.peakConcurrency} at ${a.peakMomentLabel} (${(a.peakJobs || []).join(', ')}).` : `All ${a.counts.totalRuns} scheduled runs stay isolated with zero overlapping windows.`;
  const runs = a.hourlyRuns || [];
  els.hourlyHeatmap.innerHTML = peaks.map((val, hr) => `<button type="button" class="heat-cell ${val >= 3 ? 'lvl-3' : (val === 2 ? 'lvl-2' : (val === 1 ? 'lvl-1' : ''))}" data-hr="${hr}" data-peak="${val}" data-runs="${runs[hr] || 0}"><span class="heat-hr">${String(hr).padStart(2,'0')}</span><span class="heat-val">${val}</span></button>`).join('');
  els.hourlyHeatmap.querySelectorAll('.heat-cell').forEach((cell) => cell.addEventListener('mouseenter', () => { els.heatmapNote.textContent = `${String(cell.dataset.hr).padStart(2,'0')}:00 UTC · Peak ${cell.dataset.peak} concurrent · ${cell.dataset.runs} total fires`; }));
  renderFindings(); renderExport();
}
function renderFindings() {
  const a = state.analysis; if (!a) return;
  const list = state.severityFilter === 'all' ? a.findings : a.findings.filter((f) => f.severity === state.severityFilter);
  if (list.length === 0) { els.findingsStream.innerHTML = `<div class="empty-state"><h3>Clear schedule window</h3><p>No colliding cron triggers match this filter across the ${a.horizonHours}-hour horizon.</p></div>`; return; }
  els.findingsStream.innerHTML = list.map((f) => `<article class="finding-row" data-severity="${escapeHtml(f.severity)}"><div class="finding-top"><span class="finding-time">${escapeHtml(f.timestampLabel)}${f.occurrences > 1 ? ` · repeats ${f.occurrences}x` : ''}</span><span class="finding-severity">${f.severity === 'storm' ? 'STORM' : (f.severity === 'collision' ? 'EXACT COLLISION' : 'NEAR MISS')} · Load ${f.combinedWeight}</span></div><div class="finding-jobs">${escapeHtml(f.jobs.join(' + '))}</div><div class="finding-columns"><div><span class="finding-col-label">Resource impact</span><p class="finding-col-text">${formatInlineCode(f.impact)}</p></div><div><span class="finding-col-label">Suggested stagger</span><p class="finding-col-text">${formatInlineCode(f.remediation)}</p></div></div></article>`).join('');
}
function renderEditor() {
  els.tabCountJobs.textContent = String(state.jobs.length);
  els.editorList.innerHTML = state.jobs.map((job, idx) => {
    const tzOptions = TIMEZONES.includes(job.timezone) ? TIMEZONES : [job.timezone, ...TIMEZONES];
    return `<div class="editor-row" data-idx="${idx}"><input type="text" data-field="name" value="${escapeHtml(job.name)}"><input type="text" class="mono-input" data-field="cron" value="${escapeHtml(job.cron)}"><select data-field="timezone">${tzOptions.map((tz) => `<option value="${escapeHtml(tz)}"${tz === job.timezone ? ' selected' : ''}>${escapeHtml(tz)}</option>`).join('')}</select><input type="number" min="1" max="120" data-field="durationMin" value="${job.durationMin}"><input type="number" min="1" max="10" data-field="weight" value="${job.weight}"><button type="button" class="editor-remove" data-remove="${idx}">Remove</button></div>`;
  }).join('');
  els.editorList.querySelectorAll('.editor-row').forEach((row) => {
    const idx = Number(row.dataset.idx);
    row.querySelectorAll('input, select').forEach((input) => input.addEventListener('change', () => { const field = input.dataset.field; state.jobs[idx][field] = (field === 'durationMin' || field === 'weight') ? Math.max(1, Number(input.value) || 1) : input.value; }));
    row.querySelector('.editor-remove').addEventListener('click', () => { state.jobs.splice(idx, 1); renderEditor(); });
  });
}
function renderExport() { if (!state.analysis) return; els.exportCode.textContent = state.exportFormat === 'spring' ? state.analysis.springExport : state.analysis.k8sExport; }
async function loadHistory() {
  try {
    const data = await fetch('/api/history').then((r) => r.json());
    state.history = data.audits || []; els.tabCountHistory.textContent = String(state.history.length);
    if (state.history.length === 0) { els.historyStream.innerHTML = `<div class="empty-state"><h3>No audits recorded yet</h3><p>Run a fleet analysis to persist your first schedule audit.</p></div>`; return; }
    els.historyStream.innerHTML = state.history.map((row) => `<div class="history-row"><span class="history-name">${escapeHtml(row.fleet_name)}</span><span class="history-verdict" data-verdict="${escapeHtml(row.verdict)}">${escapeHtml(row.verdict)}</span><span class="history-stats">Peak ${row.peak_concurrency} · ${row.exact_collisions} exact · ${row.total_runs} runs</span><span class="history-time">${escapeHtml(String(row.created_at || '').slice(0,19).replace('T',' '))}</span></div>`).join('');
  } catch {}
}
function initLatticeCanvas() {
  const canvas = document.getElementById('latticeCanvas'); const ctx = canvas.getContext('2d'); let mouse = { x: -999, y: -999 }; let rafId = null;
  function resize() { canvas.width = window.innerWidth; canvas.height = window.innerHeight; }
  function draw() {
    ctx.clearRect(0, 0, canvas.width, canvas.height); if (state.reducedMotion) return;
    for (let x = 22; x < canvas.width; x += 44) for (let y = 22; y < canvas.height; y += 44) {
      const dist = Math.hypot(x - mouse.x, y - mouse.y); const near = dist < 130 ? (1 - dist / 130) : 0;
      ctx.fillStyle = near > 0.05 ? `rgba(35, 70, 255, ${(0.14 + near * 0.42).toFixed(2)})` : 'rgba(148, 163, 184, 0.28)';
      ctx.beginPath(); ctx.arc(x, y, 1.1 + near * 1.6, 0, Math.PI * 2); ctx.fill();
    }
    rafId = requestAnimationFrame(draw);
  }
  window.addEventListener('resize', resize);
  window.addEventListener('pointermove', (e) => { mouse.x = e.clientX; mouse.y = e.clientY; }, { passive: true });
  resize(); if (!state.reducedMotion) draw();
  els.motionToggle.textContent = state.reducedMotion ? 'Motion: Reduced' : 'Motion: On';
  els.motionToggle.setAttribute('aria-pressed', String(state.reducedMotion));
  els.motionToggle.addEventListener('click', () => {
    state.reducedMotion = !state.reducedMotion;
    els.motionToggle.textContent = state.reducedMotion ? 'Motion: Reduced' : 'Motion: On';
    els.motionToggle.setAttribute('aria-pressed', String(state.reducedMotion));
    if (state.reducedMotion) { cancelAnimationFrame(rafId); ctx.clearRect(0, 0, canvas.width, canvas.height); } else draw();
  });
}
function wireEvents() {
  els.tabButtons.forEach((btn) => btn.addEventListener('click', () => setActiveTab(btn.dataset.tab)));
  window.addEventListener('resize', positionTabInk);
  els.horizonControl.querySelectorAll('.seg-opt').forEach((btn) => btn.addEventListener('click', () => { state.horizonHours = Number(btn.dataset.value); syncSegmented(els.horizonControl, state.horizonHours); runAnalysis(false); }));
  els.overlapControl.querySelectorAll('.seg-opt').forEach((btn) => btn.addEventListener('click', () => { state.overlapWindowMin = Number(btn.dataset.value); syncSegmented(els.overlapControl, state.overlapWindowMin); runAnalysis(false); }));
  els.severityFilter.querySelectorAll('.seg-opt').forEach((btn) => btn.addEventListener('click', () => { state.severityFilter = btn.dataset.filter; els.severityFilter.querySelectorAll('.seg-opt').forEach((b) => b.classList.toggle('is-active', b === btn)); renderFindings(); }));
  els.exportFormatControl.querySelectorAll('.seg-opt').forEach((btn) => btn.addEventListener('click', () => { state.exportFormat = btn.dataset.format; els.exportFormatControl.querySelectorAll('.seg-opt').forEach((b) => b.classList.toggle('is-active', b === btn)); renderExport(); }));
  els.analyzeBtn.addEventListener('click', () => runAnalysis(true));
  els.staggerBtn.addEventListener('click', () => runAutoStagger());
  els.refreshHistoryBtn.addEventListener('click', () => loadHistory());
  els.addJobBtn.addEventListener('click', () => { state.jobs.push({ id: `custom-${Date.now()}`, name: 'New Batch Job', cron: '0 0 * * *', timezone: 'Asia/Kuala_Lumpur', durationMin: 8, weight: 3, resourcePool: 'postgres-primary', enabled: true }); renderEditor(); });
  els.copyExportBtn.addEventListener('click', async () => { try { await navigator.clipboard.writeText(els.exportCode.textContent || ''); showToast('Copied staggered schedule to clipboard'); } catch { showToast('Copy failed in this browser context'); } });
  window.addEventListener('keydown', (e) => { if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') { e.preventDefault(); runAnalysis(true); } });
}
async function bootstrap() {
  initLatticeCanvas(); wireEvents(); positionTabInk();
  try {
    const [healthRes, presetsRes] = await Promise.all([fetch('/api/health').then((r) => r.json()), fetch('/api/presets').then((r) => r.json())]);
    els.storageIndicator.textContent = `Java 17 · ${healthRes.storageMode === 'postgres' ? 'PostgreSQL connected' : 'Memory fallback'}`;
    state.presets = presetsRes.presets || [];
    if (state.presets.length > 0) await selectPreset(state.presets[0].id);
  } catch { els.storageIndicator.textContent = 'API unreachable'; showToast('Failed to load initial presets'); }
}
bootstrap();
