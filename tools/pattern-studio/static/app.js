import { CreatePatternCanvas } from "/static/vendor/PatternDrawing.js";

const DIRS = ["NORTH_EAST", "EAST", "SOUTH_EAST", "SOUTH_WEST", "WEST", "NORTH_WEST"];
const DELTAS = [
  [1, -1],
  [1, 0],
  [0, 1],
  [-1, 1],
  [-1, 0],
  [0, -1],
];
const ANGLES = "wedsaq";
const ANGLE_IDX = { w: 0, e: 1, d: 2, s: 3, a: 4, q: 5 };
const DIR_IDX = Object.fromEntries(DIRS.map((d, i) => [d, i]));

const state = {
  profiles: [],
  repos: [],
  patterns: [],
  nearbyRepos: null,
  constTouched: false,
  undoStack: [],
  lastSignatureKey: "",
  ghostPattern: null,
  previewData: null,
  currentCheck: null,
  // Mode: 'create' or 'edit'
  mode: "create",
  editingTarget: null, // { projectId, id, fullId, constName }
  pendingRepoProfile: null,
};

const els = {
  navTabs: document.querySelectorAll(".nav-tab"),
  tabLibCount: document.getElementById("tabLibCount"),
  tabRepoCount: document.getElementById("tabRepoCount"),
  viewEditor: document.getElementById("viewEditor"),
  viewLibrary: document.getElementById("viewLibrary"),
  viewRepos: document.getElementById("viewRepos"),
  scanStats: document.getElementById("scanStats"),
  btnRescan: document.getElementById("btnRescan"),

  // Editor left
  btnClear: document.getElementById("btnClear"),
  btnUndo: document.getElementById("btnUndo"),
  btnRotate: document.getElementById("btnRotate"),
  randSegments: document.getElementById("randSegments"),
  btnRandom: document.getElementById("btnRandom"),
  chkZappy: document.getElementById("chkZappy"),
  canvasWrap: document.getElementById("canvasWrap"),
  patternCanvas: document.getElementById("PatternCanvas"),
  overlayCanvas: document.getElementById("OverlayCanvas"),
  selDir: document.getElementById("selDir"),
  inpSig: document.getElementById("inpSig"),
  btnCopySig: document.getElementById("btnCopySig"),
  conflictBadge: document.getElementById("conflictBadge"),
  conflictBody: document.getElementById("conflictBody"),

  // Editor right
  modeBanner: document.getElementById("modeBanner"),
  modeTitle: document.getElementById("modeTitle"),
  modeSubtitle: document.getElementById("modeSubtitle"),
  btnCancelEdit: document.getElementById("btnCancelEdit"),
  selProject: document.getElementById("selProject"),
  profileSummary: document.getElementById("profileSummary"),
  inpId: document.getElementById("inpId"),
  unlockIdWrap: document.getElementById("unlockIdWrap"),
  chkUnlockId: document.getElementById("chkUnlockId"),
  constWrap: document.getElementById("constWrap"),
  inpConst: document.getElementById("inpConst"),
  inpOpExpr: document.getElementById("inpOpExpr"),
  inpOpImport: document.getElementById("inpOpImport"),
  chkGreat: document.getElementById("chkGreat"),
  tagsHint: document.getElementById("tagsHint"),
  inpPageTpl: document.getElementById("inpPageTpl"),
  langFields: document.getElementById("langFields"),
  chkAllowConflicts: document.getElementById("chkAllowConflicts"),
  readyHint: document.getElementById("readyHint"),
  btnPreview: document.getElementById("btnPreview"),
  btnApply: document.getElementById("btnApply"),
  statusBox: document.getElementById("statusBox"),
  diffCount: document.getElementById("diffCount"),
  diffContainer: document.getElementById("diffContainer"),

  // Library view
  libFilterRepo: document.getElementById("libFilterRepo"),
  libSearch: document.getElementById("libSearch"),
  libOnlyGreat: document.getElementById("libOnlyGreat"),
  libStats: document.getElementById("libStats"),
  libGrid: document.getElementById("libGrid"),

  // Repos view
  btnPickFolder: document.getElementById("btnPickFolder"),
  inpRepoPath: document.getElementById("inpRepoPath"),
  btnAddRepo: document.getElementById("btnAddRepo"),
  repoProbeResult: document.getElementById("repoProbeResult"),
  nearbyWrap: document.getElementById("nearbyWrap"),
  nearbyList: document.getElementById("nearbyList"),
  repoCardList: document.getElementById("repoCardList"),
};

// ---------------- Hex geometry (matching Hex Casting 0.11.4 & hexmath.py) ----------------
function axialToVirtual(q, r) {
  return { x: q + (r >> 1), y: r };
}

function virtualToAxial(pt) {
  return { q: pt.x - (pt.y >> 1), r: pt.y };
}

function pointsFrom(startDir, sig) {
  let d = DIR_IDX[startDir] ?? 1;
  let q = DELTAS[d][0];
  let r = DELTAS[d][1];
  const out = [{ q: 0, r: 0 }, { q, r }];
  for (const ch of sig) {
    const a = ANGLE_IDX[ch];
    if (a === undefined) return null;
    d = (d + a) % 6;
    q += DELTAS[d][0];
    r += DELTAS[d][1];
    out.push({ q, r });
  }
  return out;
}

function hasDuplicateEdges(pts) {
  const seen = new Set();
  for (let i = 0; i < pts.length - 1; i++) {
    const a = pts[i];
    const b = pts[i + 1];
    const forward = a.q < b.q || (a.q === b.q && a.r <= b.r);
    const key = forward ? `${a.q},${a.r}-${b.q},${b.r}` : `${b.q},${b.r}-${a.q},${a.r}`;
    if (seen.has(key)) return true;
    seen.add(key);
  }
  return false;
}

function rotateCw(q, r, steps) {
  const s = ((steps % 6) + 6) % 6;
  for (let i = 0; i < s; i++) {
    const nq = -r;
    const nr = q + r;
    q = nq;
    r = nr;
  }
  return [q, r];
}

function canonicalShapeOf(startDir, sig) {
  const pts = pointsFrom(startDir, sig);
  if (!pts || pts.length < 2) return "";
  const edges = [];
  for (let i = 0; i < pts.length - 1; i++) {
    edges.push([
      [pts[i].q, pts[i].r],
      [pts[i + 1].q, pts[i + 1].r],
    ]);
  }
  let best = null;
  for (let k = 0; k < 6; k++) {
    const rot = edges.map(([a, b]) => [
      rotateCw(a[0], a[1], k),
      rotateCw(b[0], b[1], k),
    ]);
    let minQ = Infinity;
    let minR = Infinity;
    for (const [a, b] of rot) {
      if (a[0] < minQ) minQ = a[0];
      if (b[0] < minQ) minQ = b[0];
      if (a[1] < minR) minR = a[1];
      if (b[1] < minR) minR = b[1];
    }
    const norm = rot.map(([a, b]) => {
      const pa = [a[0] - minQ, a[1] - minR];
      const pb = [b[0] - minQ, b[1] - minR];
      const keep = pa[0] < pb[0] || (pa[0] === pb[0] && pa[1] <= pb[1]);
      return keep ? [pa, pb] : [pb, pa];
    });
    norm.sort((e1, e2) => {
      return (
        e1[0][0] - e2[0][0] ||
        e1[0][1] - e2[0][1] ||
        e1[1][0] - e2[1][0] ||
        e1[1][1] - e2[1][1]
      );
    });
    const key = norm.map(([a, b]) => `${a[0]},${a[1]}-${b[0]},${b[1]}`).join(";");
    if (best === null || key < best) best = key;
  }
  return best || "";
}

function strokeOrderToDirSig(strokeOrder) {
  if (!strokeOrder || strokeOrder.length < 2) return null;
  const axial = strokeOrder.map(virtualToAxial);
  const segDirs = [];
  for (let i = 0; i < axial.length - 1; i++) {
    const dq = axial[i + 1].q - axial[i].q;
    const dr = axial[i + 1].r - axial[i].r;
    const idx = DELTAS.findIndex(([x, y]) => x === dq && y === dr);
    if (idx === -1) return null;
    segDirs.push(idx);
  }
  const startDir = DIRS[segDirs[0]];
  let sig = "";
  for (let i = 1; i < segDirs.length; i++) {
    sig += ANGLES[(segDirs[i] - segDirs[i - 1] + 6) % 6];
  }
  return { startDir, sig };
}

function makeConstName(id) {
  const cleaned = id.trim().replace(/[^A-Za-z0-9]+/g, "_").replace(/^_+|_+$/g, "").toUpperCase();
  if (!cleaned) return "";
  return /^[0-9]/.test(cleaned) ? "OP_" + cleaned : cleaned;
}

// Fast vector SVG thumbnail for pattern library cards
function renderMiniPatternSvg(startDir, sig, isGreat) {
  const pts = pointsFrom(startDir, sig);
  if (!pts || pts.length < 2) return `<svg class="pat-svg" viewBox="0 0 60 60"></svg>`;
  const xy = pts.map((p) => ({
    x: p.q + p.r * 0.5,
    y: p.r * 0.8660254,
  }));
  let minX = Infinity, maxX = -Infinity, minY = Infinity, maxY = -Infinity;
  for (const p of xy) {
    if (p.x < minX) minX = p.x;
    if (p.x > maxX) maxX = p.x;
    if (p.y < minY) minY = p.y;
    if (p.y > maxY) maxY = p.y;
  }
  const span = Math.max(maxX - minX, maxY - minY, 1);
  const pad = 11;
  const scale = (68 - pad * 2) / span;
  const cx = (minX + maxX) / 2;
  const cy = (minY + maxY) / 2;
  const mapped = xy.map((p) => ({
    x: +(34 + (p.x - cx) * scale).toFixed(1),
    y: +(34 + (p.y - cy) * scale).toFixed(1),
  }));
  const poly = mapped.map((p) => `${p.x},${p.y}`).join(" ");
  const strokeCol = isGreat ? "#c084fc" : "#64c8ff";
  const dots = mapped
    .map((p, idx) =>
      idx === 0
        ? `<circle cx="${p.x}" cy="${p.y}" r="2.8" fill="#7fffe6" />`
        : `<circle cx="${p.x}" cy="${p.y}" r="1.4" fill="#fecbe6" opacity="0.85" />`
    )
    .join("");
  return `<svg class="pat-svg" viewBox="0 0 68 68"><polyline fill="none" stroke="${strokeCol}" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round" points="${poly}"/>${dots}</svg>`;
}

// ---------------- PatternDrawing integration ----------------
const drawInst = CreatePatternCanvas(els.patternCanvas, {
  Grid: { Spacing: 62 },
  Point: { Color: "#7fffe6", MinColor: "#54b8b4", Size: 6 },
  Line: { TailColor: "#64c8ff", HeadColor: "#fecbe6", Width: 5, StrokeWidth: 2, UseGradient: true },
  Mouse: { Range: 2.6, FadeRate: 0.55 },
  Mode: {
    FreePainting: false,
    ShowNearMouse: true,
    FadeWithDistance: true,
    AllowOverlap: false,
    EnableZappy: false,
    ZappyVariance: 2.2,
    DragToDraw: true,
    PreventConnectToExisting: false,
    DebugMode: false,
  },
});

function centerVirtualCanvas() {
  const rect = els.canvasWrap.getBoundingClientRect();
  if (rect.width < 10 || rect.height < 10) return;
  const w = Math.max(200, Math.round(rect.width));
  const h = Math.max(200, Math.round(rect.height));
  els.patternCanvas.width = w;
  els.patternCanvas.height = h;
  els.overlayCanvas.width = w;
  els.overlayCanvas.height = h;
  drawInst.Function.SetCanvasWidthAndHeight(w, h);
  if (drawInst.Modifiable.VirtualCanvas.X === 0 && drawInst.Modifiable.VirtualCanvas.Y === 0) {
    drawInst.Modifiable.VirtualCanvas.X = Math.round(w / 2);
    drawInst.Modifiable.VirtualCanvas.Y = Math.round(h / 2);
  }
  drawInst.Function.Rendering();
  renderOverlay();
}

new ResizeObserver(() => centerVirtualCanvas()).observe(els.canvasWrap);

function setCanvasPatternFromDirSig(startDir, sig, pushUndo = false) {
  const axial = pointsFrom(startDir, sig);
  if (!axial) return false;

  if (pushUndo && drawInst.Modifiable.VirtualCanvas.Patterns.length > 0) {
    state.undoStack.push(
      JSON.parse(JSON.stringify(drawInst.Modifiable.VirtualCanvas.Patterns[0].StrokeOrder))
    );
  }

  const vpts = axial.map((p) => axialToVirtual(p.q, p.r));
  let minX = Infinity, maxX = -Infinity, minY = Infinity, maxY = -Infinity;
  for (const p of vpts) {
    if (p.x < minX) minX = p.x;
    if (p.x > maxX) maxX = p.x;
    if (p.y < minY) minY = p.y;
    if (p.y > maxY) maxY = p.y;
  }
  const shiftX = -Math.round((minX + maxX) / 2);
  const evenShiftY = (-Math.round((minY + maxY) / 2)) & ~1;
  const centered = vpts.map((p) => ({ x: p.x + shiftX, y: p.y + evenShiftY }));

  drawInst.Modifiable.VirtualCanvas.Patterns = [
    {
      StrokeOrder: centered,
      StartingPointX: centered[0].x,
      StartingPointY: centered[0].y,
    },
  ];
  drawInst.Modifiable.VirtualCanvas.X = Math.round((els.patternCanvas.width || 460) / 2);
  drawInst.Modifiable.VirtualCanvas.Y = Math.round((els.patternCanvas.height || 360) / 2);
  drawInst.Function.Rendering();
  state.lastSignatureKey = `${startDir}:${sig}`;
  renderOverlay();
  return true;
}

function renderOverlay() {
  const ctx = els.overlayCanvas.getContext("2d");
  ctx.clearRect(0, 0, els.overlayCanvas.width, els.overlayCanvas.height);

  const pats = drawInst.Modifiable.VirtualCanvas.Patterns;
  if (pats.length > 0 && pats[0].StrokeOrder.length >= 2) {
    const p0 = drawInst.Function.VirtualToReal(pats[0].StrokeOrder[0]);
    const p1 = drawInst.Function.VirtualToReal(pats[0].StrokeOrder[1]);
    ctx.save();
    ctx.beginPath();
    ctx.arc(p0.x, p0.y, 8, 0, Math.PI * 2);
    ctx.strokeStyle = "#7fffe6";
    ctx.lineWidth = 2;
    ctx.stroke();

    const mx = (p0.x + p1.x) / 2;
    const my = (p0.y + p1.y) / 2;
    const ang = Math.atan2(p1.y - p0.y, p1.x - p0.x);
    ctx.translate(mx, my);
    ctx.rotate(ang);
    ctx.beginPath();
    ctx.moveTo(6, 0);
    ctx.lineTo(-4, -4);
    ctx.lineTo(-4, 4);
    ctx.closePath();
    ctx.fillStyle = "#7fffe6";
    ctx.fill();
    ctx.restore();
  }

  if (state.ghostPattern) {
    const axial = pointsFrom(state.ghostPattern.startDir, state.ghostPattern.signature);
    if (axial && axial.length >= 2) {
      const vpts = axial.map((p) => axialToVirtual(p.q, p.r));
      let minX = Infinity, maxX = -Infinity, minY = Infinity, maxY = -Infinity;
      for (const p of vpts) {
        if (p.x < minX) minX = p.x;
        if (p.x > maxX) maxX = p.x;
        if (p.y < minY) minY = p.y;
        if (p.y > maxY) maxY = p.y;
      }
      const shiftX = -Math.round((minX + maxX) / 2);
      const shiftY = (-Math.round((minY + maxY) / 2)) & ~1;
      const realPts = vpts.map((p) =>
        drawInst.Function.VirtualToReal({ x: p.x + shiftX, y: p.y + shiftY })
      );
      const col = state.ghostPattern.severity === "error" ? "rgba(239, 68, 68, 0.88)" : "rgba(245, 158, 11, 0.88)";
      ctx.save();
      ctx.setLineDash([6, 4]);
      ctx.strokeStyle = col;
      ctx.lineWidth = 3;
      ctx.beginPath();
      ctx.moveTo(realPts[0].x, realPts[0].y);
      for (let i = 1; i < realPts.length; i++) {
        ctx.lineTo(realPts[i].x, realPts[i].y);
      }
      ctx.stroke();
      ctx.setLineDash([]);
      ctx.fillStyle = col;
      ctx.beginPath();
      ctx.arc(realPts[0].x, realPts[0].y, 5, 0, Math.PI * 2);
      ctx.fill();
      ctx.restore();
    }
  }
}

let pendingPrevStroke = null;
els.patternCanvas.addEventListener("mousedown", () => {
  const pats = drawInst.Modifiable.VirtualCanvas.Patterns;
  if (drawInst.ReadOnly.State.DrawingStatus && pats.length > 0) {
    pendingPrevStroke = JSON.parse(JSON.stringify(pats[0].StrokeOrder));
    drawInst.Modifiable.VirtualCanvas.Patterns = [];
    drawInst.Function.Rendering();
  } else {
    pendingPrevStroke = null;
  }
});

function syncFromCanvas() {
  const pats = drawInst.Modifiable.VirtualCanvas.Patterns;
  if (pats.length > 1) {
    state.undoStack.push(JSON.parse(JSON.stringify(pats[0].StrokeOrder)));
    drawInst.Modifiable.VirtualCanvas.Patterns = [pats[pats.length - 1]];
    drawInst.Function.Rendering();
  }
  const active = drawInst.Modifiable.VirtualCanvas.Patterns[0];
  if (!active || active.StrokeOrder.length < 2) {
    renderOverlay();
    return;
  }
  const parsed = strokeOrderToDirSig(active.StrokeOrder);
  if (!parsed) return;
  const key = `${parsed.startDir}:${parsed.sig}`;
  if (key !== state.lastSignatureKey) {
    state.lastSignatureKey = key;
    els.selDir.value = parsed.startDir;
    els.inpSig.value = parsed.sig;
    invalidatePreview();
    runCheckLocal();
  }
  renderOverlay();
}

function finishStrokeSync() {
  const pats = drawInst.Modifiable.VirtualCanvas.Patterns;
  if (pats.length === 0 && pendingPrevStroke) {
    drawInst.Modifiable.VirtualCanvas.Patterns = [
      {
        StrokeOrder: pendingPrevStroke,
        StartingPointX: pendingPrevStroke[0].x,
        StartingPointY: pendingPrevStroke[0].y,
      },
    ];
    pendingPrevStroke = null;
    drawInst.Function.Rendering();
    renderOverlay();
    return;
  }
  if (pats.length > 0 && pendingPrevStroke) {
    state.undoStack.push(pendingPrevStroke);
    pendingPrevStroke = null;
  }
  syncFromCanvas();
}

els.patternCanvas.addEventListener("mouseup", () => setTimeout(finishStrokeSync, 20));
els.patternCanvas.addEventListener("touchend", () => setTimeout(finishStrokeSync, 20));
els.patternCanvas.addEventListener("wheel", () => setTimeout(renderOverlay, 0), { passive: true });

// ---------------- 0ms client-side conflict check ----------------
function runCheckLocal() {
  const startDir = els.selDir.value;
  const sig = els.inpSig.value.trim().toLowerCase();
  const hasDrawn = drawInst.Modifiable.VirtualCanvas.Patterns.length > 0;

  if (!sig && !hasDrawn) {
    els.conflictBadge.className = "badge badge-ok";
    els.conflictBadge.textContent = "待绘制";
    els.conflictBody.innerHTML = `<p class="muted">在上方画板画一笔，马上告诉你有没有和已有附属撞图案。</p>`;
    state.currentCheck = null;
    updateReadyHint();
    return;
  }

  if (!/^[qweasd]*$/.test(sig)) {
    els.conflictBadge.className = "badge badge-err";
    els.conflictBadge.textContent = "字符无效";
    els.conflictBody.innerHTML = `<div class="conflict-item error">签名只能包含 q w e a s d</div>`;
    state.currentCheck = { valid: false, errors: ["签名格式无效"], warnings: [], conflicts: [] };
    updateReadyHint();
    return;
  }

  const pts = pointsFrom(startDir, sig);
  const errors = [];
  const warnings = [];
  const conflicts = [];

  if (!pts || hasDuplicateEdges(pts)) {
    errors.push("存在重复走过的边（游戏内法杖无法绘制同一条边两次）");
  }
  if (sig.includes("s")) {
    errors.push("包含 180° 折返 's'，游戏内无法直接绘制");
  }

  const targetShape = canonicalShapeOf(startDir, sig);
  const isGreat = els.chkGreat.checked;
  const ex = state.mode === "edit" ? state.editingTarget : null;

  for (const rec of state.patterns) {
    if (ex && rec.fullId === ex.fullId && rec.projectId === ex.projectId) {
      continue;
    }
    if (rec.signature === sig) {
      const c = {
        ...rec,
        kind: "exact",
        severity: "error",
        reason: `签名完全冲突：${rec.displayName ? rec.displayName + " " : ""}(${rec.fullId})`,
      };
      conflicts.push(c);
      errors.push(c.reason);
    } else if (rec.canonicalShape && rec.canonicalShape === targetShape) {
      const sev = isGreat ? "error" : "warning";
      const reason = isGreat
        ? `形状冲突（卓越法术禁止同形）：${rec.displayName ? rec.displayName + " " : ""}(${rec.fullId})`
        : `同形异笔顺（普通法术可用）：${rec.displayName ? rec.displayName + " " : ""}(${rec.fullId})`;
      const c = { ...rec, kind: "shape", severity: sev, reason };
      conflicts.push(c);
      if (sev === "error") errors.push(reason);
      else warnings.push(reason);
    }
  }

  const res = {
    valid: errors.length === 0,
    startDir,
    signature: sig,
    errors,
    warnings,
    conflicts,
  };
  state.currentCheck = res;
  renderConflicts(res);
  updateReadyHint();
}

function renderConflicts(res) {
  const errs = res.errors || [];
  const warns = res.warnings || [];
  const list = res.conflicts || [];

  if (errs.length > 0) {
    els.conflictBadge.className = "badge badge-err";
    els.conflictBadge.textContent = `${errs.length} 项冲突`;
  } else if (warns.length > 0) {
    els.conflictBadge.className = "badge badge-warn";
    els.conflictBadge.textContent = `${warns.length} 项同形`;
  } else {
    els.conflictBadge.className = "badge badge-ok";
    els.conflictBadge.textContent = "✓ 可用";
  }

  els.conflictBody.innerHTML = "";
  for (const e of errs) {
    if (!list.some((c) => c.reason === e)) {
      const div = document.createElement("div");
      div.className = "conflict-item error";
      div.textContent = e;
      els.conflictBody.appendChild(div);
    }
  }
  if (list.length === 0 && errs.length === 0) {
    els.conflictBody.innerHTML = `<p class="muted">✓ 与本地 ${state.patterns.length} 个已注册图案无冲突。</p>`;
    return;
  }

  for (const c of list) {
    const div = document.createElement("div");
    const isActive =
      state.ghostPattern &&
      state.ghostPattern.fullId === c.fullId &&
      state.ghostPattern.signature === c.signature;
    div.className = `conflict-item ${c.severity} ${isActive ? "active" : ""}`;
    div.innerHTML = `
      <div>${escapeHtml(c.reason)}</div>
      <div class="meta">HexDir.${c.startDir} · "${c.signature}" · ${escapeHtml(c.projectName)} (${escapeHtml(c.source)}) · 点此叠图对比</div>
    `;
    div.addEventListener("click", () => {
      state.ghostPattern = isActive ? null : c;
      renderConflicts(res);
      renderOverlay();
    });
    els.conflictBody.appendChild(div);
  }
}

// ---------------- API & state management ----------------
async function api(url, method = "GET", body = null) {
  const opts = { method, headers: {} };
  if (body !== null) {
    opts.headers["Content-Type"] = "application/json";
    opts.body = JSON.stringify(body);
  }
  const resp = await fetch(url, opts);
  const data = await resp.json();
  if (!resp.ok) {
    throw new Error(data.error || `HTTP ${resp.status}`);
  }
  return data;
}

function applySnapshot(snap) {
  state.repos = snap.repos || [];
  state.profiles = snap.profiles || [];
  state.patterns = snap.patterns || [];
  els.tabLibCount.textContent = String(state.patterns.length);
  els.tabRepoCount.textContent = String(state.profiles.length);
  els.scanStats.textContent = `${state.profiles.length} 仓库 · ${state.patterns.length} 图案`;
  renderProjectSelect();
  renderLibraryFilterOptions();
  renderLibraryGrid();
  renderRepoCardList();
  runCheckLocal();
}

async function loadBootstrap() {
  const snap = await api("/api/bootstrap");
  applySnapshot(snap);
}

function showStatus(msg, isError = false) {
  els.statusBox.textContent = msg;
  els.statusBox.className = `status-box ${isError ? "err" : "ok"}`;
}

function hideStatus() {
  els.statusBox.className = "status-box hidden";
}

function invalidatePreview() {
  state.previewData = null;
  els.btnApply.disabled = true;
  updateReadyHint();
}

function updateReadyHint() {
  const prof = getSelectedProfile();
  const hasGraphic = drawInst.Modifiable.VirtualCanvas.Patterns.length > 0 || els.inpSig.value.trim().length > 0;
  const idOk = els.inpId.value.trim().length > 0;
  const opOk = els.inpOpExpr.value.trim().length > 0;
  const hasBlockingErr = state.currentCheck && !state.currentCheck.valid && !els.chkAllowConflicts.checked;

  const missing = [];
  if (!prof || !prof.actions_file) missing.push("先选有效仓库");
  if (!hasGraphic) missing.push("先画一个图案");
  if (!idOk) missing.push("填写动作 ID");
  if (!opOk) missing.push("填写 Op 类");
  if (hasBlockingErr) missing.push("处理红色冲突");

  if (missing.length > 0) {
    els.readyHint.textContent = "还差：" + missing.join("、");
    els.readyHint.className = "ready-hint";
    els.btnPreview.disabled = !prof || !prof.actions_file;
  } else if (state.previewData) {
    els.readyHint.textContent = "✓ 已预览差异，可直接确认写入";
    els.readyHint.className = "ready-hint ok";
    els.btnPreview.disabled = false;
  } else {
    els.readyHint.textContent = "✓ 信息已齐，点右侧预览改动";
    els.readyHint.className = "ready-hint ok";
    els.btnPreview.disabled = false;
  }
}

// ---------------- Navigation tabs ----------------
function switchView(viewName) {
  els.navTabs.forEach((b) => b.classList.toggle("active", b.dataset.view === viewName));
  els.viewEditor.classList.toggle("active", viewName === "editor");
  els.viewLibrary.classList.toggle("active", viewName === "library");
  els.viewRepos.classList.toggle("active", viewName === "repos");
  if (viewName === "editor") {
    requestAnimationFrame(centerVirtualCanvas);
  } else if (viewName === "repos" && state.nearbyRepos === null) {
    refreshNearbyRepos();
  }
}

els.navTabs.forEach((btn) => {
  btn.addEventListener("click", () => switchView(btn.dataset.view));
});

// ---------------- Editor Form & Mode ----------------
function getSelectedProfile() {
  return state.profiles.find((p) => p.id === els.selProject.value) || null;
}

function renderProjectSelect() {
  const prev = els.selProject.value;
  els.selProject.innerHTML = "";
  for (const p of state.profiles) {
    const opt = document.createElement("option");
    opt.value = p.id;
    const tag = p.actions_style
      ? `${p.modid || p.id} · ${p.actions_style}`
      : `${p.name} (无注册文件)`;
    opt.textContent = `${p.name} [${tag}]`;
    els.selProject.appendChild(opt);
  }
  if (prev && state.profiles.some((p) => p.id === prev)) {
    els.selProject.value = prev;
  } else {
    const writable = state.profiles.find((p) => p.actions_file);
    if (writable) els.selProject.value = writable.id;
  }
  onProjectChange(false);
}

function onProjectChange(resetTemplate = true) {
  invalidatePreview();
  hideStatus();
  const prof = getSelectedProfile();
  if (!prof) {
    els.profileSummary.textContent = "";
    els.langFields.innerHTML = "";
    updateReadyHint();
    return;
  }

  els.profileSummary.textContent = prof.actions_file || "未检测到注册文件";
  els.constWrap.style.display = prof.actions_style === "kt-make" ? "" : "none";
  els.tagsHint.textContent = prof.tags_reason || "";
  if (resetTemplate || !els.inpPageTpl.value) {
    els.inpPageTpl.value = prof.page_key_template || "";
  }

  const prevValues = collectLangValues();
  els.langFields.innerHTML = "";
  const langEntries = Object.entries(prof.langs || {});
  if (langEntries.length === 0) {
    els.langFields.innerHTML = `<div class="muted">未找到语言文件目录</div>`;
    updateReadyHint();
    return;
  }
  const langLabel = { zh_cn: "简体中文 (zh_cn)", en_us: "英文 (en_us)", lzh: "文言文 (lzh)" };
  for (const [code, relPath] of langEntries) {
    const card = document.createElement("div");
    card.className = "lang-card";
    card.dataset.lang = code;
    const cur = prevValues[code] || { name: "", page: "", pageKey: "" };
    card.dataset.pageKey = cur.pageKey || "";
    card.innerHTML = `
      <div class="lang-card-title">
        <span>${escapeHtml(langLabel[code] || code)}</span>
        <span class="muted">${escapeHtml(relPath)}</span>
      </div>
      <span class="muted">图案名</span>
      <input type="text" class="lang-name" placeholder="例如 构装之纯化：..." />
      <span class="muted">手册说明</span>
      <textarea class="lang-page" placeholder="选填；留空则不改写手册页"></textarea>
    `;
    card.querySelector(".lang-name").value = cur.name;
    card.querySelector(".lang-page").value = cur.page;
    card.querySelectorAll("input, textarea").forEach((el) => {
      el.addEventListener("input", invalidatePreview);
    });
    els.langFields.appendChild(card);
  }
  updateReadyHint();
}

function collectLangValues() {
  const out = {};
  for (const card of els.langFields.querySelectorAll(".lang-card")) {
    const code = card.dataset.lang;
    out[code] = {
      name: card.querySelector(".lang-name").value,
      page: card.querySelector(".lang-page").value,
      pageKey: card.dataset.pageKey || "",
    };
  }
  return out;
}

function enterCreateMode() {
  state.mode = "create";
  state.editingTarget = null;
  state.constTouched = false;
  els.modeBanner.className = "mode-banner mode-create";
  els.modeTitle.textContent = "新建图案模式";
  els.modeSubtitle.textContent = "画好图形 → 填下面 3 步 → 预览确认即可写入";
  els.btnCancelEdit.classList.add("hidden");
  els.selProject.disabled = false;
  onProjectChange(true);
  els.inpId.readOnly = false;
  els.unlockIdWrap.classList.add("hidden");
  els.chkUnlockId.checked = false;
  els.inpId.value = "";
  els.inpConst.value = "";
  els.inpOpExpr.value = "";
  els.inpOpImport.value = "";
  els.chkGreat.checked = false;
  for (const card of els.langFields.querySelectorAll(".lang-card")) {
    card.dataset.pageKey = "";
    card.querySelector(".lang-name").value = "";
    card.querySelector(".lang-page").value = "";
  }
  els.diffContainer.innerHTML = `<p class="muted">点击“预览改动”查看精准差异；在您点击“确认写入文件”前，不会修改任何磁盘文件。</p>`;
  els.diffCount.textContent = "";
  hideStatus();
  invalidatePreview();
  runCheckLocal();
}

function enterEditMode(pat) {
  state.mode = "edit";
  state.editingTarget = {
    projectId: pat.projectId,
    id: pat.id,
    fullId: pat.fullId,
    constName: pat.constName || "",
  };
  state.ghostPattern = null;

  els.selProject.value = pat.projectId;
  onProjectChange(true);

  els.modeBanner.className = "mode-banner mode-edit";
  els.modeTitle.textContent = `正在修改已有图案：${pat.fullId}`;
  els.modeSubtitle.textContent = `${pat.source} · 默认锁定 ID 防误改；改完点右下角预览确认即可`;
  els.btnCancelEdit.classList.remove("hidden");

  els.selProject.disabled = true;
  els.unlockIdWrap.classList.remove("hidden");
  els.chkUnlockId.checked = false;
  els.inpId.readOnly = true;

  els.inpId.value = pat.id;
  els.inpConst.value = pat.constName || makeConstName(pat.id);
  state.constTouched = true;
  els.inpOpExpr.value = pat.opExpr || "";
  els.inpOpImport.value = "";
  els.chkGreat.checked = Boolean(pat.isGreatSpell);

  els.selDir.value = pat.startDir;
  els.inpSig.value = pat.signature;
  setCanvasPatternFromDirSig(pat.startDir, pat.signature, false);

  const patLangs = pat.langs || {};
  for (const card of els.langFields.querySelectorAll(".lang-card")) {
    const code = card.dataset.lang;
    const entry = patLangs[code] || { name: "", page: "", pageKey: "" };
    card.dataset.pageKey = entry.pageKey || "";
    card.querySelector(".lang-name").value = entry.name || "";
    card.querySelector(".lang-page").value = entry.page || "";
  }

  els.diffContainer.innerHTML = `<p class="muted">修改左侧图形或右侧字段后，点击“预览改动”检查差异。</p>`;
  els.diffCount.textContent = "";
  hideStatus();
  invalidatePreview();
  switchView("editor");
  runCheckLocal();
}

els.btnCancelEdit.addEventListener("click", enterCreateMode);
els.chkUnlockId.addEventListener("change", () => {
  els.inpId.readOnly = !els.chkUnlockId.checked;
});

function buildPayload() {
  return {
    mode: state.mode,
    originalId: state.editingTarget ? state.editingTarget.id : "",
    projectId: els.selProject.value,
    id: els.inpId.value.trim(),
    constName: els.inpConst.value.trim(),
    startDir: els.selDir.value,
    signature: els.inpSig.value.trim().toLowerCase(),
    opExpr: els.inpOpExpr.value.trim(),
    opImport: els.inpOpImport.value.trim(),
    isGreatSpell: els.chkGreat.checked,
    allowConflicts: els.chkAllowConflicts.checked,
    pageKeyTemplate: els.inpPageTpl.value,
    langs: collectLangValues(),
  };
}

function renderDiffView(plan) {
  els.diffContainer.innerHTML = "";
  const changes = plan.changes || [];
  const snippets = plan.snippets || [];
  els.diffCount.textContent = `${changes.length} 个文件待修改` + (snippets.length ? ` · ${snippets.length} 个参考片段` : "");

  if (changes.length === 0 && snippets.length === 0) {
    els.diffContainer.innerHTML = `<p class="muted">没有任何文件内容变化。</p>`;
    return;
  }

  for (const ch of changes) {
    const box = document.createElement("div");
    box.className = "diff-file";
    box.innerHTML = `
      <div class="diff-file-head">
        <span>${escapeHtml(ch.relPath)}</span>
        <span class="muted">${escapeHtml(ch.role)}</span>
      </div>
    `;
    const pre = document.createElement("div");
    pre.className = "diff-lines";
    for (const line of ch.diff.split(/\r?\n/)) {
      const row = document.createElement("div");
      row.className = "diff-line";
      if (line.startsWith("+") && !line.startsWith("+++")) row.classList.add("add");
      else if (line.startsWith("-") && !line.startsWith("---")) row.classList.add("del");
      else if (line.startsWith("@@")) row.classList.add("hunk");
      row.textContent = line;
      pre.appendChild(row);
    }
    box.appendChild(pre);
    els.diffContainer.appendChild(box);
  }

  for (const sn of snippets) {
    const card = document.createElement("div");
    card.className = "snippet-card";
    card.innerHTML = `
      <div class="snippet-head">
        <span>${escapeHtml(sn.title)}</span>
        <button type="button" class="btn-copy-snip">复制</button>
      </div>
      <pre></pre>
    `;
    card.querySelector("pre").textContent = sn.code;
    card.querySelector(".btn-copy-snip").addEventListener("click", () => {
      navigator.clipboard.writeText(sn.code);
    });
    els.diffContainer.appendChild(card);
  }
}

// ---------------- Editor events ----------------
els.btnClear.addEventListener("click", () => {
  const pats = drawInst.Modifiable.VirtualCanvas.Patterns;
  if (pats.length > 0) {
    state.undoStack.push(JSON.parse(JSON.stringify(pats[0].StrokeOrder)));
  }
  drawInst.Modifiable.VirtualCanvas.Patterns = [];
  drawInst.Function.Rendering();
  state.ghostPattern = null;
  state.lastSignatureKey = "";
  els.inpSig.value = "";
  invalidatePreview();
  renderOverlay();
  runCheckLocal();
});

els.btnUndo.addEventListener("click", () => {
  if (state.undoStack.length === 0) return;
  const prevStroke = state.undoStack.pop();
  drawInst.Modifiable.VirtualCanvas.Patterns = [
    {
      StrokeOrder: prevStroke,
      StartingPointX: prevStroke[0].x,
      StartingPointY: prevStroke[0].y,
    },
  ];
  drawInst.Function.Rendering();
  state.lastSignatureKey = "";
  syncFromCanvas();
});

els.btnRotate.addEventListener("click", () => {
  const idx = (DIRS.indexOf(els.selDir.value) + 1) % DIRS.length;
  els.selDir.value = DIRS[idx];
  const sig = els.inpSig.value.trim().toLowerCase();
  setCanvasPatternFromDirSig(els.selDir.value, sig, true);
  invalidatePreview();
  runCheckLocal();
});

els.btnRandom.addEventListener("click", async () => {
  hideStatus();
  const segments = Math.max(2, Math.min(24, parseInt(els.randSegments.value || "6", 10)));
  try {
    const res = await api("/api/random", "POST", {
      segments,
      avoidShape: true,
      isGreatSpell: els.chkGreat.checked,
      excludeFullId: state.editingTarget ? state.editingTarget.fullId : null,
      excludeProjectId: state.editingTarget ? state.editingTarget.projectId : null,
    });
    els.selDir.value = res.startDir;
    els.inpSig.value = res.signature;
    state.ghostPattern = null;
    setCanvasPatternFromDirSig(res.startDir, res.signature, true);
    invalidatePreview();
    runCheckLocal();
  } catch (err) {
    showStatus(err.message, true);
  }
});

els.chkZappy.addEventListener("change", () => {
  drawInst.Function.SetConfig({ Mode: { EnableZappy: els.chkZappy.checked } });
  drawInst.Function.Rendering();
});

function onManualSigOrDirInput() {
  const startDir = els.selDir.value;
  const sig = els.inpSig.value.trim().toLowerCase();
  if (/^[qweasd]*$/.test(sig)) {
    setCanvasPatternFromDirSig(startDir, sig, false);
  }
  invalidatePreview();
  runCheckLocal();
}

els.selDir.addEventListener("change", onManualSigOrDirInput);
els.inpSig.addEventListener("input", onManualSigOrDirInput);

els.btnCopySig.addEventListener("click", () => {
  const txt = `HexDir.${els.selDir.value}, "${els.inpSig.value.trim().toLowerCase()}"`;
  navigator.clipboard.writeText(txt);
});

els.selProject.addEventListener("change", () => onProjectChange(true));

els.inpId.addEventListener("input", () => {
  if (!state.constTouched) {
    els.inpConst.value = makeConstName(els.inpId.value);
  }
  invalidatePreview();
});

els.inpConst.addEventListener("input", () => {
  state.constTouched = els.inpConst.value.trim().length > 0;
  invalidatePreview();
});

[els.inpOpExpr, els.inpOpImport, els.inpPageTpl, els.chkGreat, els.chkAllowConflicts].forEach((el) => {
  el.addEventListener("input", () => {
    invalidatePreview();
    if (el === els.chkGreat || el === els.chkAllowConflicts) runCheckLocal();
  });
});

els.btnPreview.addEventListener("click", async () => {
  hideStatus();
  try {
    const payload = buildPayload();
    const plan = await api("/api/preview", "POST", payload);
    state.previewData = { plan, payload };
    renderDiffView(plan);
    els.btnApply.disabled = plan.changes.length === 0;
    updateReadyHint();
    if (plan.changes.length === 0 && plan.snippets.length > 0) {
      showStatus("无可自动写入的文件，请复制下方参考片段。", false);
    }
  } catch (err) {
    invalidatePreview();
    showStatus(err.message, true);
  }
});

els.btnApply.addEventListener("click", async () => {
  if (!state.previewData) return;
  hideStatus();
  const expectedHashes = {};
  for (const ch of state.previewData.plan.changes) {
    expectedHashes[ch.relPath] = ch.beforeHash;
  }
  try {
    const res = await api("/api/apply", "POST", {
      ...state.previewData.payload,
      expectedHashes,
    });
    const verb = res.mode === "edit" ? "修改成功" : "写入成功";
    showStatus(`${verb} (${res.fullId})：\n` + res.written.join("\n"), false);
    invalidatePreview();
    if (res.snapshot) {
      applySnapshot(res.snapshot);
    } else {
      await loadBootstrap();
    }
    if (state.mode === "edit") {
      // Refresh editingTarget if ID changed
      const updated = state.patterns.find(
        (p) => p.projectId === els.selProject.value && p.id === els.inpId.value.trim()
      );
      if (updated) {
        state.editingTarget = {
          projectId: updated.projectId,
          id: updated.id,
          fullId: updated.fullId,
          constName: updated.constName || "",
        };
        els.modeTitle.textContent = `正在修改已有图案：${updated.fullId}`;
      }
    }
    runCheckLocal();
  } catch (err) {
    showStatus(err.message, true);
  }
});

els.btnRescan.addEventListener("click", async () => {
  const snap = await api("/api/reload", "POST", {});
  applySnapshot(snap);
  state.nearbyRepos = null;
  if (els.viewRepos.classList.contains("active")) {
    refreshNearbyRepos();
  }
});

// ---------------- Library View ----------------
function renderLibraryFilterOptions() {
  const prev = els.libFilterRepo.value || "__ALL__";
  els.libFilterRepo.innerHTML = `<option value="__ALL__">全部仓库 (${state.patterns.length})</option>`;
  for (const p of state.profiles) {
    const cnt = state.patterns.filter((x) => x.projectId === p.id).length;
    if (!p.actions_file && cnt === 0) continue;
    const opt = document.createElement("option");
    opt.value = p.id;
    opt.textContent = `${p.name} (${cnt})`;
    els.libFilterRepo.appendChild(opt);
  }
  if ([...els.libFilterRepo.options].some((o) => o.value === prev)) {
    els.libFilterRepo.value = prev;
  }
}

function renderLibraryGrid() {
  const repoFilter = els.libFilterRepo.value || "__ALL__";
  const q = els.libSearch.value.trim().toLowerCase();
  const onlyGreat = els.libOnlyGreat.checked;

  const filtered = state.patterns.filter((p) => {
    if (repoFilter !== "__ALL__" && p.projectId !== repoFilter) return false;
    if (onlyGreat && !p.isGreatSpell) return false;
    if (!q) return true;
    const langNames = Object.values(p.langs || {})
      .map((l) => l.name || "")
      .join(" ")
      .toLowerCase();
    return (
      p.fullId.toLowerCase().includes(q) ||
      p.signature.includes(q) ||
      p.startDir.toLowerCase().includes(q) ||
      (p.opExpr || "").toLowerCase().includes(q) ||
      langNames.includes(q)
    );
  });

  els.libStats.textContent = `显示 ${filtered.length} / ${state.patterns.length} 个图案`;
  els.libGrid.innerHTML = "";

  if (filtered.length === 0) {
    els.libGrid.innerHTML = `<div class="panel muted">没有匹配的图案</div>`;
    return;
  }

  const frag = document.createDocumentFragment();
  for (const pat of filtered) {
    const card = document.createElement("div");
    card.className = "pat-card";
    const title = pat.displayName || pat.id;
    const greatBadge = pat.isGreatSpell ? `<span class="badge badge-great">卓越</span>` : "";
    card.innerHTML = `
      <div class="pat-card-top">
        ${renderMiniPatternSvg(pat.startDir, pat.signature, pat.isGreatSpell)}
        <div class="pat-card-info">
          <div class="pat-title" title="${escapeHtml(title)}">${escapeHtml(title)} ${greatBadge}</div>
          <div class="pat-id" title="${escapeHtml(pat.fullId)}">${escapeHtml(pat.fullId)}</div>
          <div class="pat-sig" title="HexDir.${pat.startDir} · ${pat.signature}">${pat.startDir} · "${pat.signature}"</div>
          <div class="pat-sig" title="${escapeHtml(pat.opExpr)}">${escapeHtml(pat.opExpr || "-")}</div>
        </div>
      </div>
      <div class="pat-card-actions">
        <button type="button" class="btn-view-pat">在画板查看</button>
        <button type="button" class="primary btn-edit-pat" ${pat.editable ? "" : "disabled title='非标准写法，暂不支持自动修改'"}>✎ 修改</button>
      </div>
    `;
    card.querySelector(".btn-view-pat").addEventListener("click", () => {
      if (state.mode === "edit") enterCreateMode();
      els.selDir.value = pat.startDir;
      els.inpSig.value = pat.signature;
      setCanvasPatternFromDirSig(pat.startDir, pat.signature, true);
      switchView("editor");
      runCheckLocal();
    });
    card.querySelector(".btn-edit-pat").addEventListener("click", () => {
      enterEditMode(pat);
    });
    frag.appendChild(card);
  }
  els.libGrid.appendChild(frag);
}

els.libFilterRepo.addEventListener("change", renderLibraryGrid);
els.libSearch.addEventListener("input", renderLibraryGrid);
els.libOnlyGreat.addEventListener("change", renderLibraryGrid);

// ---------------- Repos View ----------------
let probeTimer = null;
function scheduleProbeRepo(pathStr) {
  clearTimeout(probeTimer);
  const val = pathStr.trim();
  if (!val) {
    state.pendingRepoProfile = null;
    els.btnAddRepo.disabled = true;
    els.repoProbeResult.className = "probe-result muted";
    els.repoProbeResult.textContent = "选好文件夹后会自动检查 modid、注册风格与语言文件。";
    return;
  }
  probeTimer = setTimeout(async () => {
    try {
      const resp = await api("/api/inspect-repo", "POST", { path: val });
      showProbeResult(resp.profile);
    } catch (err) {
      state.pendingRepoProfile = null;
      els.btnAddRepo.disabled = true;
      els.repoProbeResult.className = "probe-result err";
      els.repoProbeResult.textContent = err.message;
    }
  }, 150);
}

function showProbeResult(prof) {
  state.pendingRepoProfile = prof;
  if (!prof.exists) {
    els.btnAddRepo.disabled = true;
    els.repoProbeResult.className = "probe-result err";
    els.repoProbeResult.textContent = `✕ 目录不存在：${prof.root}`;
    return;
  }
  els.btnAddRepo.disabled = false;
  if (prof.actions_file) {
    els.repoProbeResult.className = "probe-result ok";
    els.repoProbeResult.textContent =
      `✓ 已识别：modid=${prof.modid || "-"} · 注册风格=${prof.actions_style} · 语言=${prof.lang_format || "无"} (${Object.keys(prof.langs || {}).join(", ") || "-"})`;
  } else {
    els.repoProbeResult.className = "probe-result";
    els.repoProbeResult.textContent =
      `⚠ 目录存在 (modid=${prof.modid || "-"})，但未找到 Actions 注册文件，加入后仅作只读参考。`;
  }
}

els.inpRepoPath.addEventListener("input", () => scheduleProbeRepo(els.inpRepoPath.value));

els.btnPickFolder.addEventListener("click", async () => {
  els.btnPickFolder.disabled = true;
  els.btnPickFolder.textContent = "正在打开系统文件夹选择框...";
  try {
    const res = await api("/api/pick-folder", "POST", {
      initialDir: els.inpRepoPath.value.trim() || (state.repos[0] ? "" : ""),
    });
    if (!res.cancelled && res.path) {
      els.inpRepoPath.value = res.path;
      showProbeResult(res.profile);
    }
  } catch (err) {
    els.repoProbeResult.className = "probe-result err";
    els.repoProbeResult.textContent = `打开失败：${err.message}`;
  } finally {
    els.btnPickFolder.disabled = false;
    els.btnPickFolder.textContent = "📂 浏览选择文件夹...";
  }
});

els.btnAddRepo.addEventListener("click", async () => {
  const pathVal = els.inpRepoPath.value.trim();
  if (!pathVal) return;
  try {
    const snap = await api("/api/add-repo", "POST", { path: pathVal });
    els.inpRepoPath.value = "";
    els.btnAddRepo.disabled = true;
    els.repoProbeResult.className = "probe-result ok";
    els.repoProbeResult.textContent = `✓ 已加入并写入 .env`;
    applySnapshot(snap);
    refreshNearbyRepos();
  } catch (err) {
    els.repoProbeResult.className = "probe-result err";
    els.repoProbeResult.textContent = `加入失败：${err.message}`;
  }
});

async function refreshNearbyRepos() {
  try {
    const res = await api("/api/discover-repos");
    const cands = res.candidates || [];
    state.nearbyRepos = cands;
    if (cands.length === 0) {
      els.nearbyWrap.classList.add("hidden");
      return;
    }
    els.nearbyWrap.classList.remove("hidden");
    els.nearbyList.innerHTML = "";
    for (const c of cands) {
      const card = document.createElement("div");
      card.className = "repo-card";
      card.innerHTML = `
        <div class="repo-card-main">
          <div class="repo-card-title">
            <span>${escapeHtml(c.name)}</span>
            <span class="badge badge-ok">${escapeHtml(c.modid || "-")} · ${escapeHtml(c.actions_style || "-")}</span>
          </div>
          <div class="repo-card-path">${escapeHtml(c.root)}</div>
        </div>
        <button type="button" class="apply">＋ 一键加入</button>
      `;
      card.querySelector("button").addEventListener("click", async () => {
        const snap = await api("/api/add-repo", "POST", { path: c.root });
        applySnapshot(snap);
        refreshNearbyRepos();
      });
      els.nearbyList.appendChild(card);
    }
  } catch {
    els.nearbyWrap.classList.add("hidden");
  }
}

function renderRepoCardList() {
  els.repoCardList.innerHTML = "";
  if (state.profiles.length === 0) {
    els.repoCardList.innerHTML = `<div class="muted">还没有配置任何仓库，请在上方浏览添加。</div>`;
    return;
  }
  for (const p of state.profiles) {
    const cnt = state.patterns.filter((x) => x.projectId === p.id).length;
    const statusBadge = !p.exists
      ? `<span class="badge badge-err">目录不存在</span>`
      : p.actions_style
      ? `<span class="badge badge-ok">${escapeHtml(p.modid || p.id)} · ${escapeHtml(p.actions_style)} · ${cnt} 图案</span>`
      : `<span class="badge badge-warn">无注册文件</span>`;
    const card = document.createElement("div");
    card.className = "repo-card";
    card.innerHTML = `
      <div class="repo-card-main">
        <div class="repo-card-title">
          <span>${escapeHtml(p.name)}</span>
          ${statusBadge}
        </div>
        <div class="repo-card-path">${escapeHtml(p.root)}</div>
        <div class="muted">${p.lang_format ? `语言：${p.lang_format} (${Object.keys(p.langs || {}).join(", ")})` : "无语言目录"} · Tags：${escapeHtml(p.tags_reason || "-")}</div>
      </div>
      <button type="button" class="danger-btn">移除</button>
    `;
    card.querySelector("button").addEventListener("click", async () => {
      const snap = await api("/api/remove-repo", "POST", { path: p.root });
      if (state.mode === "edit" && state.editingTarget && state.editingTarget.projectId === p.id) {
        enterCreateMode();
      }
      applySnapshot(snap);
      refreshNearbyRepos();
    });
    els.repoCardList.appendChild(card);
  }
}

function escapeHtml(str) {
  return String(str)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");
}

// Boot
centerVirtualCanvas();
loadBootstrap().catch((err) => showStatus(`初始化失败：${err.message}`, true));
