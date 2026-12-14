import {
  BackgroundCapture,
  ColorDetector,
  PRESETS,
  PRESET_ORDER,
  applyPreset,
  createConfig,
  processFrame,
} from "./cloak.js";

const COUNTDOWN_MS = 3000;
const BACKGROUND_FRAMES = 30;
const MODES = ["Cape", "Masque", "Comparaison", "Original"];
const SWATCHES = { Rouge: "#e0322f", Vert: "#2fbf4a", Bleu: "#2f6fe0" };

const $ = (id) => document.getElementById(id);
const video = $("camera");
const view = $("view");
const viewCtx = view.getContext("2d");
const work = document.createElement("canvas");
const workCtx = work.getContext("2d", { willReadFrequently: true });

const state = {
  stream: null,
  facing: "user",
  width: 0,
  height: 0,
  quality: Number(localStorage.getItem("quality") || 480),
  config: createConfig(localStorage.getItem("preset") || "Rouge"),
  detector: new ColorDetector(),
  background: new BackgroundCapture(BACKGROUND_FRAMES),
  phase: "idle", // idle | countdown | capturing | ready
  countdownStart: 0,
  mode: 0,
  output: null,
  recorder: null,
  wakeLock: null,
  showStats: false,
  fps: { last: performance.now(), frames: 0 },
};
for (const key of ["cleanup", "expansion", "feather"]) {
  const saved = localStorage.getItem(key);
  if (saved !== null) state.config[key] = Number(saved);
}

// ------------------------------------------------------------ Caméra

async function openCamera() {
  stopCamera();
  const stream = await navigator.mediaDevices.getUserMedia({
    audio: false,
    video: {
      facingMode: state.facing,
      width: { ideal: 1280 },
      height: { ideal: 720 },
      frameRate: { ideal: 30 },
    },
  });
  state.stream = stream;
  video.srcObject = stream;
  await video.play();
  resize();
}

function stopCamera() {
  if (state.stream) state.stream.getTracks().forEach((t) => t.stop());
  state.stream = null;
}

/** Taille de traitement : le plus grand côté vaut `quality`, proportions conservées. */
function resize() {
  const vw = video.videoWidth || 640;
  const vh = video.videoHeight || 480;
  const scale = state.quality / Math.max(vw, vh);
  state.width = Math.round(vw * scale);
  state.height = Math.round(vh * scale);
  work.width = view.width = state.width;
  work.height = view.height = state.height;
  state.output = new Uint8ClampedArray(state.width * state.height * 4);
  state.detector.resetTracking();
  startBackgroundCapture();
}

function grabFrame() {
  workCtx.save();
  if (state.facing === "user") {
    // Effet miroir pour la caméra frontale, comme dans l'original.
    workCtx.translate(state.width, 0);
    workCtx.scale(-1, 1);
  }
  workCtx.drawImage(video, 0, 0, state.width, state.height);
  workCtx.restore();
  return workCtx.getImageData(0, 0, state.width, state.height);
}

// ------------------------------------------------------------ Fond

function startBackgroundCapture() {
  state.background.reset();
  state.phase = "countdown";
  state.countdownStart = performance.now();
}

function updatePrompt() {
  const prompt = $("prompt");
  if (state.phase === "countdown") {
    const remaining = COUNTDOWN_MS - (performance.now() - state.countdownStart);
    if (remaining <= 0) {
      state.phase = "capturing";
    } else {
      prompt.hidden = false;
      $("promptText").textContent = `Sors du champ avec le tissu… ${Math.ceil(remaining / 1000)}`;
      $("promptBar").style.width = `${100 * (1 - remaining / COUNTDOWN_MS)}%`;
      return;
    }
  }
  if (state.phase === "capturing") {
    prompt.hidden = false;
    $("promptText").textContent = `Capture du fond : ${state.background.frames.length}/${BACKGROUND_FRAMES}`;
    $("promptBar").style.width = `${100 * state.background.progress}%`;
    return;
  }
  prompt.hidden = true;
}

// ------------------------------------------------------------ Boucle

function render() {
  if (video.readyState < 2 || !state.width) return;
  const frame = grabFrame();
  updatePrompt();

  if (state.phase === "capturing") {
    if (state.background.add(frame.data)) {
      state.phase = "ready";
      setStatus();
      toast("Fond capturé ! Reviens avec le tissu et touche-le pour calibrer.");
    }
  }
  if (state.phase !== "ready") {
    viewCtx.putImageData(frame, 0, 0);
    return;
  }

  const mode = MODES[state.mode];
  if (mode === "Original") {
    viewCtx.putImageData(frame, 0, 0);
  } else {
    const { output, alpha } = processFrame(
      state.detector, frame.data, state.background.background,
      state.width, state.height, state.config, state.output,
    );
    if (mode === "Masque") {
      for (let i = 0, p = 0; i < alpha.length; i++, p += 4) {
        const v = alpha[i] * 255;
        output[p] = output[p + 1] = output[p + 2] = v;
      }
    } else if (mode === "Comparaison") {
      const half = state.width >> 1;
      for (let y = 0; y < state.height; y++) {
        const row = y * state.width * 4;
        output.set(frame.data.subarray(row, row + half * 4), row);
        const mid = row + half * 4;
        output[mid] = output[mid + 1] = output[mid + 2] = 255;
      }
    }
    viewCtx.putImageData(new ImageData(output, state.width, state.height), 0, 0);
  }
  countFps();
}

function countFps() {
  const fps = state.fps;
  fps.frames++;
  const now = performance.now();
  if (now - fps.last >= 1000) {
    $("fps").textContent = state.showStats ? `${Math.round((fps.frames * 1000) / (now - fps.last))} FPS` : "";
    fps.frames = 0;
    fps.last = now;
  }
}

function loop() {
  try {
    render();
  } catch (err) {
    console.error(err);
  }
  if (video.requestVideoFrameCallback) video.requestVideoFrameCallback(loop);
  else requestAnimationFrame(loop);
}

// ------------------------------------------------------------ Interface

let toastTimer;
function toast(text) {
  const el = $("toast");
  el.textContent = text;
  el.classList.add("show");
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.remove("show"), 2600);
}

function setStatus() {
  const c = state.config;
  $("status").textContent = state.phase !== "ready" ? "Capture du fond"
    : c.usePipette ? "Couleur calibrée" : `Préréglage ${c.preset}`;
  $("presetLabel").textContent = c.usePipette ? "Pipette" : c.preset;
  document.querySelector(".swatch").style.background = c.usePipette
    ? `hsl(${c.hue * 2}deg 80% 50%)` : SWATCHES[c.preset];
  $("modeLabel").textContent = MODES[state.mode];
  syncSliders();
}

const SLIDERS = ["hueTolerance", "satMin", "valMin", "cleanup", "expansion", "feather"];
function syncSliders() {
  for (const key of SLIDERS) {
    $(key).value = state.config[key];
    $(`o-${key}`).textContent = state.config[key];
  }
}

/** Convertit un appui à l'écran en pixel de l'image (canvas en object-fit: contain). */
function canvasPoint(event) {
  const rect = view.getBoundingClientRect();
  const scale = Math.min(rect.width / state.width, rect.height / state.height);
  const offX = (rect.width - state.width * scale) / 2;
  const offY = (rect.height - state.height * scale) / 2;
  const x = Math.round((event.clientX - rect.left - offX) / scale);
  const y = Math.round((event.clientY - rect.top - offY) / scale);
  if (x < 0 || y < 0 || x >= state.width || y >= state.height) return null;
  return { x, y };
}

view.addEventListener("pointerdown", (event) => {
  if (state.phase !== "ready" || !$("settings").hidden) return;
  const point = canvasPoint(event);
  if (!point) return;
  const frame = grabFrame();
  state.detector.calibrate(frame.data, state.width, state.height, point.x, point.y, state.config);
  setStatus();
  toast("Couleur calibrée sur le tissu touché.");
});

$("presetBtn").addEventListener("click", () => {
  const c = state.config;
  const next = c.usePipette ? c.preset
    : PRESET_ORDER[(PRESET_ORDER.indexOf(c.preset) + 1) % PRESET_ORDER.length];
  applyPreset(c, next);
  state.detector.resetTracking();
  localStorage.setItem("preset", next);
  setStatus();
  toast(`Couleur : ${next}`);
});

$("modeBtn").addEventListener("click", () => {
  state.mode = (state.mode + 1) % MODES.length;
  setStatus();
});

$("bgBtn").addEventListener("click", () => {
  startBackgroundCapture();
  setStatus();
});

$("flipBtn").addEventListener("click", async () => {
  if (state.recorder) return toast("Arrête l'enregistrement d'abord.");
  state.facing = state.facing === "user" ? "environment" : "user";
  try {
    await openCamera();
  } catch {
    state.facing = state.facing === "user" ? "environment" : "user";
    await openCamera();
    toast("Pas d'autre caméra disponible.");
  }
});

$("settingsBtn").addEventListener("click", () => {
  syncSliders();
  $("settings").hidden = false;
  $("controls").hidden = true;
});
$("closeSettings").addEventListener("click", () => {
  $("settings").hidden = true;
  $("controls").hidden = false;
});

for (const key of SLIDERS) {
  $(key).addEventListener("input", (e) => {
    state.config[key] = Number(e.target.value);
    $(`o-${key}`).textContent = e.target.value;
    if (["cleanup", "expansion", "feather"].includes(key)) localStorage.setItem(key, e.target.value);
  });
}
$("quality").value = String(state.quality);
$("quality").addEventListener("change", (e) => {
  state.quality = Number(e.target.value);
  localStorage.setItem("quality", e.target.value);
  resize();
  setStatus();
});
$("stats").addEventListener("change", (e) => {
  state.showStats = e.target.checked;
  if (!state.showStats) $("fps").textContent = "";
});

// ------------------------------------------------------------ Photo et vidéo

/** Dans l'APK : la page tourne dans une WebView qui expose ce pont natif. */
const android = window.CapeAndroid;

/** Envoie le fichier à l'app Android par morceaux (galerie + menu de partage). */
async function saveWithAndroid(blob, name) {
  const CHUNK = 3 * 256 * 1024; // multiple de 3 : chaque morceau base64 est autonome
  if (!android.begin(name, blob.type)) throw new Error("begin");
  for (let start = 0; start < blob.size; start += CHUNK) {
    const bytes = new Uint8Array(await blob.slice(start, start + CHUNK).arrayBuffer());
    let binary = "";
    for (let i = 0; i < bytes.length; i += 0x8000) {
      binary += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
    }
    if (!android.append(btoa(binary))) throw new Error("append");
  }
  if (!android.finish(true)) throw new Error("finish");
}

/** Partage le fichier (WhatsApp, Galerie…) ou le télécharge si le partage n'est pas possible. */
async function saveOrShare(blob, name) {
  if (android) {
    try {
      await saveWithAndroid(blob, name);
    } catch {
      toast("Impossible d'enregistrer le fichier.");
    }
    return;
  }
  const file = new File([blob], name, { type: blob.type });
  if (navigator.canShare && navigator.canShare({ files: [file] })) {
    try {
      await navigator.share({ files: [file], title: "Cape invisible" });
      return;
    } catch (err) {
      if (err.name === "AbortError") return;
    }
  }
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = name;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 10000);
  toast("Fichier téléchargé.");
}

const stamp = () => new Date().toISOString().slice(0, 19).replace(/[:T]/g, "-");

$("photoBtn").addEventListener("click", () => {
  view.toBlob((blob) => blob && saveOrShare(blob, `cape-${stamp()}.jpg`), "image/jpeg", 0.92);
});

function pickMimeType() {
  const types = ["video/mp4;codecs=avc1", "video/mp4", "video/webm;codecs=vp9", "video/webm"];
  return types.find((t) => window.MediaRecorder && MediaRecorder.isTypeSupported(t)) || "";
}

$("recBtn").addEventListener("click", async () => {
  if (state.recorder) {
    state.recorder.stop();
    return;
  }
  if (!window.MediaRecorder || !view.captureStream) {
    toast("L'enregistrement vidéo n'est pas pris en charge par ce navigateur.");
    return;
  }
  const stream = view.captureStream(30);
  let mic = null;
  try {
    mic = await navigator.mediaDevices.getUserMedia({ audio: true });
    mic.getAudioTracks().forEach((t) => stream.addTrack(t));
  } catch {
    toast("Enregistrement sans son (micro refusé).");
  }
  const mimeType = pickMimeType();
  const recorder = new MediaRecorder(stream, mimeType ? { mimeType, videoBitsPerSecond: 4_000_000 } : undefined);
  const chunks = [];
  recorder.ondataavailable = (e) => e.data.size && chunks.push(e.data);
  recorder.onstop = () => {
    if (mic) mic.getTracks().forEach((t) => t.stop());
    state.recorder = null;
    $("recBtn").classList.remove("on");
    $("rec").hidden = true;
    const type = recorder.mimeType || mimeType || "video/webm";
    const ext = type.includes("mp4") ? "mp4" : "webm";
    saveOrShare(new Blob(chunks, { type: type.split(";")[0] }), `cape-${stamp()}.${ext}`);
  };
  recorder.start(1000);
  state.recorder = recorder;
  $("recBtn").classList.add("on");
  $("rec").hidden = false;
});

// ------------------------------------------------------------ Démarrage

async function keepAwake() {
  try {
    if ("wakeLock" in navigator && document.visibilityState === "visible") {
      state.wakeLock = await navigator.wakeLock.request("screen");
    }
  } catch {
    /* écran de veille non bloqué : sans conséquence */
  }
}
document.addEventListener("visibilitychange", keepAwake);

$("startBtn").addEventListener("click", async () => {
  $("startError").textContent = "";
  if (!navigator.mediaDevices?.getUserMedia) {
    $("startError").textContent = "Caméra inaccessible : ouvre la page en HTTPS dans Chrome.";
    return;
  }
  try {
    await openCamera();
  } catch (err) {
    $("startError").textContent = err.name === "NotAllowedError"
      ? "Autorise la caméra pour ce site (icône à gauche de l'adresse), puis réessaie."
      : `Caméra inaccessible : ${err.message || err.name}. Ferme les autres apps qui l'utilisent.`;
    return;
  }
  $("start").hidden = true;
  $("topbar").hidden = false;
  $("controls").hidden = false;
  video.addEventListener("resize", resize);
  setStatus();
  keepAwake();
  loop();
});

if (!android && "serviceWorker" in navigator && location.protocol === "https:") {
  navigator.serviceWorker.register("sw.js").catch(() => {});
}

export { state, PRESETS };
