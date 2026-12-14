import { test } from "node:test";
import assert from "node:assert/strict";
import {
  rgbToHsv,
  medianFrames,
  BackgroundCapture,
  ColorDetector,
  createConfig,
  applyPreset,
  refineMask,
  composite,
  processFrame,
} from "../cloak.js";

const W = 40;
const H = 30;

function solid(color) {
  const img = new Uint8ClampedArray(W * H * 4);
  for (let p = 0; p < img.length; p += 4) img.set([...color, 255], p);
  return img;
}

function paintRect(img, x0, y0, x1, y1, color) {
  for (let y = y0; y < y1; y++) for (let x = x0; x < x1; x++) img.set(color, (y * W + x) * 4);
}

const pixel = (img, x, y) => Array.from(img.slice((y * W + x) * 4, (y * W + x) * 4 + 3));

test("rgbToHsv suit la convention OpenCV", () => {
  assert.deepEqual(rgbToHsv(255, 0, 0), [0, 255, 255]);
  assert.deepEqual(rgbToHsv(0, 255, 0), [60, 255, 255]);
  assert.deepEqual(rgbToHsv(0, 0, 255), [120, 255, 255]);
  assert.deepEqual(rgbToHsv(128, 128, 128), [0, 0, 128]);
});

test("le fond est la médiane, ce qui ignore une image parasite", () => {
  const frames = [solid([10, 20, 30]), solid([10, 20, 30]), solid([250, 250, 250])];
  const bg = medianFrames(frames);
  assert.deepEqual(pixel(bg, 5, 5), [10, 20, 30]);
  assert.equal(bg[3], 255);
});

test("BackgroundCapture signale quand le fond est prêt", () => {
  const cap = new BackgroundCapture(3);
  assert.equal(cap.add(solid([1, 2, 3])), false);
  assert.equal(cap.add(solid([1, 2, 3])), false);
  assert.equal(cap.add(solid([1, 2, 3])), true);
  assert.deepEqual(pixel(cap.background, 0, 0), [1, 2, 3]);
});

test("le préréglage rouge détecte un tissu rouge mais pas une peau", () => {
  const img = solid([200, 200, 200]);
  paintRect(img, 5, 5, 20, 20, [210, 20, 25]); // tissu rouge
  paintRect(img, 25, 5, 35, 20, [220, 150, 120]); // peau
  const { mask } = new ColorDetector().detect(img, W, H, createConfig("Rouge"));
  assert.equal(mask[10 * W + 10], 1);
  assert.equal(mask[10 * W + 30], 0);
  assert.equal(mask[25 * W + 5], 0);
});

test("préréglages vert et bleu", () => {
  const img = solid([120, 120, 120]);
  paintRect(img, 2, 2, 15, 15, [20, 200, 40]);
  paintRect(img, 20, 2, 35, 15, [20, 40, 210]);
  const det = new ColorDetector();
  const green = det.detect(img, W, H, createConfig("Vert")).mask;
  assert.equal(green[8 * W + 8], 1);
  assert.equal(green[8 * W + 28], 0);
  const blue = det.detect(img, W, H, applyPreset(createConfig(), "Bleu")).mask;
  assert.equal(blue[8 * W + 28], 1);
  assert.equal(blue[8 * W + 8], 0);
});

test("la pipette ne garde que la zone touchée puis la suit", () => {
  const img = solid([200, 200, 200]);
  paintRect(img, 2, 2, 14, 14, [30, 30, 200]); // tissu touché
  paintRect(img, 26, 2, 38, 14, [30, 30, 200]); // autre objet de même couleur
  const det = new ColorDetector();
  const config = createConfig("Rouge");
  det.calibrate(img, W, H, 8, 8, config);
  assert.equal(config.axis, 2);
  let { mask } = det.detect(img, W, H, config);
  assert.equal(mask[8 * W + 8], 1);
  assert.equal(mask[8 * W + 32], 0);

  // Le tissu se déplace un peu : il reste suivi.
  const moved = solid([200, 200, 200]);
  paintRect(moved, 6, 10, 18, 22, [30, 30, 200]);
  paintRect(moved, 26, 2, 38, 14, [30, 30, 200]);
  ({ mask } = det.detect(moved, W, H, config));
  assert.equal(mask[15 * W + 12], 1);
  assert.equal(mask[8 * W + 32], 0);
});

test("refineMask supprime un point isolé et adoucit les bords", () => {
  const mask = new Uint8Array(W * H);
  for (let y = 5; y < 25; y++) for (let x = 5; x < 25; x++) mask[y * W + x] = 1;
  mask[2 * W + 35] = 1; // bruit
  const alpha = refineMask(mask, W, H, 1, 2);
  assert.ok(alpha[15 * W + 15] > 0.99);
  assert.ok(alpha[2 * W + 35] < 0.01);
  const edge = alpha[15 * W + 5];
  assert.ok(edge > 0.1 && edge < 0.9, `bord doux attendu, obtenu ${edge}`);
});

test("composite remplace le tissu par le fond", () => {
  const frame = solid([200, 10, 10]);
  const bg = solid([0, 100, 0]);
  const alpha = new Float32Array(W * H);
  alpha[0] = 1;
  alpha[1] = 0.5;
  const out = composite(frame, bg, alpha, 0);
  assert.deepEqual(pixel(out, 0, 0), [0, 100, 0]);
  assert.deepEqual(pixel(out, 2, 0), [200, 10, 10]);
  // Bord : le rouge est d'abord ramené au niveau des autres canaux.
  assert.deepEqual(pixel(out, 1, 0), [5, 55, 5]);
});

test("pipeline complet : la cape devient invisible", () => {
  const bg = solid([60, 120, 180]);
  const frame = solid([60, 120, 180]);
  paintRect(frame, 8, 6, 30, 24, [220, 15, 20]);
  const { output } = processFrame(new ColorDetector(), frame, bg, W, H, createConfig("Rouge"));
  assert.deepEqual(pixel(output, 18, 15), [60, 120, 180]);
  assert.deepEqual(pixel(output, 2, 2), [60, 120, 180]);
});
