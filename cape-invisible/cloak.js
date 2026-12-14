// Moteur de la cape d'invisibilité, en JavaScript pur (navigateur ou Node).
// Portage simplifié de https://github.com/ElFamosoBandito/cape-invisible
// (licence MIT, © 2026 Invisibility Cloak Contributors).
//
// Pipeline :
//   1. Fond : médiane pixel par pixel sur N images de la scène vide
//   2. Détection : clé HSV « douce » + rapports de canaux (préréglages ou pipette)
//   3. Masque : hystérésis, suivi de la zone touchée, ouverture/fermeture, flou
//   4. Composition : mélange alpha avec le fond et suppression du débordement de couleur
//
// Les images sont des tableaux RGBA (Uint8ClampedArray), comme ImageData.
// Teinte au format OpenCV : H dans [0, 179], S et V dans [0, 255].

export const PRESETS = {
  Rouge: { hue: 0, hueTolerance: 10, satMin: 120, valMin: 50, axis: 0 },
  Vert: { hue: 60, hueTolerance: 18, satMin: 95, valMin: 50, axis: 1 },
  Bleu: { hue: 112, hueTolerance: 16, satMin: 110, valMin: 50, axis: 2 },
};
export const PRESET_ORDER = ["Rouge", "Vert", "Bleu"];

export function createConfig(preset = "Rouge") {
  const p = PRESETS[preset];
  return {
    preset,
    usePipette: false,
    hue: p.hue,
    axis: p.axis,
    ratios: null, // [r, g, b] : rapport max autorisé à l'axe clé
    chromaFloor: 0,
    hueTolerance: p.hueTolerance,
    satMin: p.satMin,
    valMin: p.valMin,
    cleanup: 1,
    expansion: 1,
    feather: 2,
  };
}

export function applyPreset(config, preset) {
  const fresh = createConfig(preset);
  fresh.cleanup = config.cleanup;
  fresh.feather = config.feather;
  fresh.expansion = config.expansion;
  Object.assign(config, fresh);
  return config;
}

const clamp = (v, lo, hi) => (v < lo ? lo : v > hi ? hi : v);

function ramp(value, low, high) {
  const t = clamp((value - low) / (high - low), 0, 1);
  return t * t * (3 - 2 * t);
}

/** Conversion RGB -> HSV identique à OpenCV (H 0..179, S/V 0..255). */
export function rgbToHsv(r, g, b) {
  const v = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  const d = v - min;
  const s = v === 0 ? 0 : Math.round((255 * d) / v);
  if (d === 0) return [0, s, v];
  let h;
  if (v === r) h = (60 * (g - b)) / d;
  else if (v === g) h = 120 + (60 * (b - r)) / d;
  else h = 240 + (60 * (r - g)) / d;
  if (h < 0) h += 360;
  return [Math.round(h / 2) % 180, s, v];
}

// ---------------------------------------------------------------- 1. Fond

/** Accumule des images puis calcule la médiane pixel par pixel. */
export class BackgroundCapture {
  constructor(numFrames = 30) {
    this.numFrames = Math.max(1, numFrames);
    this.frames = [];
    this.background = null;
  }

  reset() {
    this.frames = [];
  }

  /** Ajoute une image ; renvoie true quand le fond est prêt. */
  add(rgba) {
    this.frames.push(new Uint8Array(rgba));
    if (this.frames.length < this.numFrames) return false;
    this.background = medianFrames(this.frames);
    this.frames = [];
    return true;
  }

  get progress() {
    return this.frames.length / this.numFrames;
  }
}

export function medianFrames(frames) {
  const n = frames.length;
  const len = frames[0].length;
  const out = new Uint8ClampedArray(len);
  const values = new Uint8Array(n);
  const mid = n >> 1;
  for (let i = 0; i < len; i++) {
    if ((i & 3) === 3) {
      out[i] = 255;
      continue;
    }
    for (let k = 0; k < n; k++) values[k] = frames[k][i];
    values.sort();
    out[i] = n % 2 ? values[mid] : (values[mid - 1] + values[mid] + 1) >> 1;
  }
  return out;
}

// ---------------------------------------------------------------- 2. Détection

/** Tables de correspondance recalculées seulement quand les réglages changent. */
function buildLuts(config) {
  const hueScore = new Float32Array(180);
  const tol = clamp(config.hueTolerance, 1, 89);
  const center = ((config.hue % 180) + 180) % 180;
  for (let h = 0; h < 180; h++) {
    let d = Math.abs(h - center);
    d = Math.min(d, 180 - d);
    hueScore[h] = 1 - ramp(d, Math.max(0, tol - 2), tol + 2);
  }
  const satScore = new Float32Array(256);
  const valScore = new Float32Array(256);
  const sMin = clamp(config.satMin, 0, 255);
  const vMin = clamp(config.valMin, 0, 255);
  for (let i = 0; i < 256; i++) {
    satScore[i] = ramp(i, Math.max(-1, sMin - 15), Math.min(256, sMin + 5));
    valScore[i] = ramp(i, Math.max(-1, vMin - 10), Math.min(256, vMin + 5));
  }
  const limits = [0, 1, 2].map((c) =>
    config.ratios ? config.ratios[c] : config.axis === 0 ? 0.5 : 0.6,
  );
  const chroma = new Float32Array(256).fill(1);
  if (config.usePipette && config.chromaFloor > 0) {
    for (let i = 0; i < 256; i++) chroma[i] = ramp(i, config.chromaFloor, config.chromaFloor + 10);
  }
  return { hueScore, satScore, valScore, limits, chroma };
}

function lutKey(c) {
  return [c.hue, c.hueTolerance, c.satMin, c.valMin, c.axis, c.usePipette, c.chromaFloor, c.ratios && c.ratios.join()].join("|");
}

/**
 * Détecteur de tissu coloré. `detect` renvoie une confiance continue [0, 1]
 * par pixel, restreinte à la zone touchée quand la pipette est utilisée.
 */
export class ColorDetector {
  constructor() {
    this._lutKey = null;
    this._luts = null;
    this.selectedPoint = null; // {x, y} après un appui sur le tissu
    this.previousRegion = null; // Uint8Array de la zone suivie
  }

  resetTracking() {
    this.selectedPoint = null;
    this.previousRegion = null;
  }

  confidence(rgba, width, height, config, out = new Float32Array(width * height)) {
    const key = lutKey(config);
    if (key !== this._lutKey) {
      this._luts = buildLuts(config);
      this._lutKey = key;
    }
    const { hueScore, satScore, valScore, limits, chroma } = this._luts;
    const axis = config.axis;
    const o1 = (axis + 1) % 3;
    const o2 = (axis + 2) % 3;
    const l1 = limits[o1];
    const l2 = limits[o2];
    const px = [0, 0, 0];
    for (let i = 0, p = 0, n = width * height; i < n; i++, p += 4) {
      px[0] = rgba[p];
      px[1] = rgba[p + 1];
      px[2] = rgba[p + 2];
      const k = px[axis];
      const a = px[o1];
      const b = px[o2];
      // Rejet rapide : la couleur clé doit dominer.
      if (k <= a || k <= b || k < 8) {
        out[i] = 0;
        continue;
      }
      const [h, s, v] = rgbToHsv(px[0], px[1], px[2]);
      let c = hueScore[h] * satScore[s] * valScore[v];
      if (c === 0) {
        out[i] = 0;
        continue;
      }
      // Les rapports au canal clé ne dépendent pas de l'exposition :
      // une peau rouge contient bien plus de vert qu'un tissu rouge saturé.
      c *= 1 - ramp(a / k, l1, l1 + 0.06);
      c *= 1 - ramp(b / k, l2, l2 + 0.06);
      c *= chroma[k - Math.max(a, b)];
      out[i] = c;
    }
    return out;
  }

  /** Confiance + masque binaire du tissu (Uint8Array 0/1). */
  detect(rgba, width, height, config) {
    const conf = this.confidence(rgba, width, height, config);
    const { labels, count, areas, seeds } = labelComponents(conf, width, height, 0.05, 0.95);
    const keep = new Uint8Array(count + 1);
    for (let l = 1; l <= count; l++) keep[l] = seeds[l] >= 3 && areas[l] >= 9 ? 1 : 0;

    if (config.usePipette && this.selectedPoint) {
      const selected = new Uint8Array(count + 1);
      if (!this.previousRegion) {
        const { x, y } = this.selectedPoint;
        const l = labels[clamp(y, 0, height - 1) * width + clamp(x, 0, width - 1)];
        if (l && keep[l]) selected[l] = 1;
      } else {
        // Suivi : on garde les zones qui recoupent la zone précédente élargie.
        const radius = Math.max(8, Math.round(Math.min(width, height) * 0.04));
        const near = dilate(this.previousRegion, width, height, radius);
        const overlap = new Uint32Array(count + 1);
        let prevArea = 0;
        for (let i = 0; i < near.length; i++) {
          if (near[i] && labels[i]) overlap[labels[i]]++;
          prevArea += this.previousRegion[i];
        }
        let any = false;
        for (let l = 1; l <= count; l++) {
          if (keep[l] && overlap[l] >= Math.max(3, prevArea * 0.001)) {
            selected[l] = 1;
            any = true;
          }
        }
        if (!any) {
          // Le tissu a bougé loin : on reprend la plus grande zone plausible.
          let best = 0;
          for (let l = 1; l <= count; l++) {
            if (keep[l] && areas[l] >= prevArea * 0.25 && (!best || areas[l] > areas[best])) best = l;
          }
          if (best) selected[best] = 1;
        }
      }
      keep.set(selected);
    }

    const mask = new Uint8Array(width * height);
    let area = 0;
    for (let i = 0; i < mask.length; i++) {
      if (keep[labels[i]]) {
        mask[i] = 1;
        area++;
      }
    }
    if (config.usePipette && this.selectedPoint && area) this.previousRegion = mask;
    return { confidence: conf, mask };
  }

  /** Calibre la couleur à partir d'un appui en (x, y) sur le tissu. */
  calibrate(rgba, width, height, x, y, config) {
    const radius = 4;
    const hues = [];
    const sats = [];
    const vals = [];
    const colors = [[], [], []];
    for (let yy = Math.max(0, y - radius); yy <= Math.min(height - 1, y + radius); yy++) {
      for (let xx = Math.max(0, x - radius); xx <= Math.min(width - 1, x + radius); xx++) {
        const p = (yy * width + xx) * 4;
        const [h, s, v] = rgbToHsv(rgba[p], rgba[p + 1], rgba[p + 2]);
        hues.push(h);
        sats.push(s);
        vals.push(v);
        for (let c = 0; c < 3; c++) colors[c].push(rgba[p + c]);
      }
    }
    // Moyenne circulaire de la teinte (le rouge est de part et d'autre de 0).
    let sx = 0;
    let sy = 0;
    for (const h of hues) {
      const a = (h * 2 * Math.PI) / 180;
      sx += Math.cos(a);
      sy += Math.sin(a);
    }
    let angle = Math.atan2(sy, sx);
    if (angle < 0) angle += 2 * Math.PI;
    const hue = Math.round((angle * 180) / (2 * Math.PI)) % 180;
    const dists = hues.map((h) => {
      const d = Math.abs(h - hue);
      return Math.min(d, 180 - d);
    });
    const median = colors.map(medianOf);
    const axis = median.indexOf(Math.max(...median));

    config.usePipette = true;
    config.hue = hue;
    config.axis = axis;
    config.hueTolerance = Math.round(clamp(percentile(dists, 90) + 4, 6, 20));
    config.satMin = Math.round(clamp(medianOf(sats) * 0.55, 60, 140));
    config.valMin = Math.round(clamp(medianOf(vals) * 0.1, 10, 25));
    config.ratios = median.map((m, c) => (c === axis ? 1 : clamp(m / Math.max(median[axis], 1) + 0.1, 0.35, 0.7)));
    const others = [0, 1, 2].filter((c) => c !== axis);
    const excess = median[axis] - Math.max(median[others[0]], median[others[1]]);
    config.chromaFloor = Math.max(5, excess * 0.4);

    this.selectedPoint = { x, y };
    this.previousRegion = null;
    return config;
  }
}

function medianOf(values) {
  const s = [...values].sort((a, b) => a - b);
  const m = s.length >> 1;
  return s.length % 2 ? s[m] : (s[m - 1] + s[m]) / 2;
}

function percentile(values, p) {
  const s = [...values].sort((a, b) => a - b);
  const idx = ((s.length - 1) * p) / 100;
  const lo = Math.floor(idx);
  const hi = Math.ceil(idx);
  return s[lo] + (s[hi] - s[lo]) * (idx - lo);
}

/**
 * Composantes connexes (8-voisinage) des pixels de confiance > low.
 * `seeds[l]` compte les pixels très sûrs (>= high) : une zone sans graine est ignorée.
 */
export function labelComponents(conf, width, height, low, high) {
  const labels = new Int32Array(width * height);
  const stack = new Int32Array(width * height);
  const areas = [0];
  const seeds = [0];
  let count = 0;
  for (let start = 0; start < labels.length; start++) {
    if (labels[start] || conf[start] <= low) continue;
    count++;
    let area = 0;
    let seed = 0;
    let top = 0;
    stack[top++] = start;
    labels[start] = count;
    while (top) {
      const i = stack[--top];
      area++;
      if (conf[i] >= high) seed++;
      const x = i % width;
      const y = (i - x) / width;
      for (let dy = -1; dy <= 1; dy++) {
        const yy = y + dy;
        if (yy < 0 || yy >= height) continue;
        for (let dx = -1; dx <= 1; dx++) {
          const xx = x + dx;
          if (xx < 0 || xx >= width) continue;
          const j = yy * width + xx;
          if (!labels[j] && conf[j] > low) {
            labels[j] = count;
            stack[top++] = j;
          }
        }
      }
    }
    areas.push(area);
    seeds.push(seed);
  }
  return { labels, count, areas, seeds };
}

// ---------------------------------------------------------------- 3. Masque

/** Min ou max sur un carré de rayon r (séparable : lignes puis colonnes). */
function morph(src, width, height, r, isMax) {
  if (r <= 0) return src.slice();
  const tmp = new Uint8Array(src.length);
  const out = new Uint8Array(src.length);
  const pick = isMax ? 1 : 0;
  for (let y = 0; y < height; y++) {
    const row = y * width;
    for (let x = 0; x < width; x++) {
      let v = 1 - pick;
      for (let k = Math.max(0, x - r), e = Math.min(width - 1, x + r); k <= e; k++) {
        if (src[row + k] === pick) {
          v = pick;
          break;
        }
      }
      tmp[row + x] = v;
    }
  }
  for (let x = 0; x < width; x++) {
    for (let y = 0; y < height; y++) {
      let v = 1 - pick;
      for (let k = Math.max(0, y - r), e = Math.min(height - 1, y + r); k <= e; k++) {
        if (tmp[k * width + x] === pick) {
          v = pick;
          break;
        }
      }
      out[y * width + x] = v;
    }
  }
  return out;
}

export const dilate = (m, w, h, r) => morph(m, w, h, r, true);
export const erode = (m, w, h, r) => morph(m, w, h, r, false);

function gaussianKernel(radius) {
  // Même sigma qu'OpenCV pour une taille 2r+1 et sigma = 0.
  const sigma = 0.3 * (radius - 1) + 0.8;
  const k = new Float32Array(2 * radius + 1);
  let sum = 0;
  for (let i = -radius; i <= radius; i++) {
    k[i + radius] = Math.exp(-(i * i) / (2 * sigma * sigma));
    sum += k[i + radius];
  }
  for (let i = 0; i < k.length; i++) k[i] /= sum;
  return k;
}

export function gaussianBlur(src, width, height, radius) {
  if (radius <= 0) return Float32Array.from(src);
  const k = gaussianKernel(radius);
  const tmp = new Float32Array(src.length);
  const out = new Float32Array(src.length);
  for (let y = 0; y < height; y++) {
    const row = y * width;
    for (let x = 0; x < width; x++) {
      let s = 0;
      for (let i = -radius; i <= radius; i++) s += src[row + clamp(x + i, 0, width - 1)] * k[i + radius];
      tmp[row + x] = s;
    }
  }
  for (let y = 0; y < height; y++) {
    for (let x = 0; x < width; x++) {
      let s = 0;
      for (let i = -radius; i <= radius; i++) s += tmp[clamp(y + i, 0, height - 1) * width + x] * k[i + radius];
      out[y * width + x] = s > 1 ? 1 : s;
    }
  }
  return out;
}

/**
 * Nettoie le masque (ouverture puis fermeture), l'élargit de `expansion`
 * pixels pour avaler les pixels de bord mélangés, puis adoucit ses bords.
 */
export function refineMask(mask, width, height, cleanup, feather, expansion = 0) {
  let core = mask;
  if (cleanup > 0) {
    core = dilate(erode(core, width, height, cleanup), width, height, cleanup); // ouverture
    core = erode(dilate(core, width, height, cleanup), width, height, cleanup); // fermeture
  }
  if (expansion > 0) core = dilate(core, width, height, expansion);
  return gaussianBlur(core, width, height, feather);
}

// ---------------------------------------------------------------- 4. Composition

/**
 * Mélange l'image et le fond selon alpha (1 = tissu, remplacé par le fond).
 * Dans la bordure, le canal de la couleur clé est ramené au niveau des deux
 * autres pour éviter un liseré coloré autour de la cape.
 */
export function composite(frame, background, alpha, axis, out = new Uint8ClampedArray(frame.length)) {
  const o1 = (axis + 1) % 3;
  const o2 = (axis + 2) % 3;
  for (let i = 0, p = 0; i < alpha.length; i++, p += 4) {
    const a = alpha[i];
    if (a <= 0.001) {
      out[p] = frame[p];
      out[p + 1] = frame[p + 1];
      out[p + 2] = frame[p + 2];
    } else if (a >= 0.999) {
      out[p] = background[p];
      out[p + 1] = background[p + 1];
      out[p + 2] = background[p + 2];
    } else {
      let r = frame[p];
      let g = frame[p + 1];
      let b = frame[p + 2];
      const px = [r, g, b];
      const cap = Math.max(px[o1], px[o2]);
      if (px[axis] > cap) px[axis] = cap;
      r = px[0];
      g = px[1];
      b = px[2];
      out[p] = r + (background[p] - r) * a;
      out[p + 1] = g + (background[p + 1] - g) * a;
      out[p + 2] = b + (background[p + 2] - b) * a;
    }
    out[p + 3] = 255;
  }
  return out;
}

/** Pipeline complet pour une image : renvoie { output, alpha, mask }. */
export function processFrame(detector, rgba, background, width, height, config, out) {
  const { mask } = detector.detect(rgba, width, height, config);
  const alpha = refineMask(mask, width, height, config.cleanup, config.feather, config.expansion);
  const output = composite(rgba, background, alpha, config.axis, out);
  return { output, alpha, mask };
}
