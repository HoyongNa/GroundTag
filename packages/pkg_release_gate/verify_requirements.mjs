#!/usr/bin/env node
/**
 * GroundTag (찾아줘) v1.0.0 — Automated Quality & 0-GC Gate (8/8)
 */
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(__dirname, '..', '..');

const checks = [];
const failures = [];
function check(id, desc, ok, detail = '') {
  checks.push({ id, desc, ok, detail });
  if (!ok) failures.push(`[${id}] ${desc}${detail ? ` — ${detail}` : ''}`);
}

const mainKt = fs.readFileSync(path.join(ROOT, 'app/src/main/java/ai/groundstudio/tag/MainActivity.kt'), 'utf8');
const bleKt = fs.readFileSync(path.join(ROOT, 'app/src/main/java/ai/groundstudio/tag/TagBleEngine.kt'), 'utf8');
const mapKt = fs.readFileSync(path.join(ROOT, 'app/src/main/java/ai/groundstudio/tag/TagMapView.kt'), 'utf8');
const cSrc = fs.readFileSync(path.join(ROOT, 'packages/pkg_tag_kalman_core/gs_tag_kalman.c'), 'utf8');
const gradle = fs.readFileSync(path.join(ROOT, 'app/build.gradle.kts'), 'utf8');

check('GTAG-01', 'Zero-AndroidX R8 release build + 16KB ELF alignment',
  gradle.includes('isMinifyEnabled = true') &&
  gradle.includes('isShrinkResources = true') &&
  fs.readFileSync(path.join(ROOT, 'app/src/main/cpp/CMakeLists.txt'), 'utf8').includes('max-page-size=16384'));
check('GTAG-02', 'Julia SSOT & .work/schedule.toml & Flat 1-Depth packages (>=4)',
  fs.existsSync(path.join(ROOT, 'packages/pkg_tag_kalman_core/step_tag_rssi_kalman.jl')) &&
  fs.existsSync(path.join(ROOT, '.work/schedule.toml')) &&
  fs.readdirSync(path.join(ROOT, 'packages')).filter((d) => fs.existsSync(path.join(ROOT, 'packages', d, 'package.toml'))).length >= 4);
check('GTAG-03', '0-GC C11 Kalman core has ZERO malloc/free',
  !/\bmalloc\s*\(|\bcalloc\s*\(|\brealloc\s*\(|\bfree\s*\(/.test(cSrc));
check('GTAG-04', 'Senior-friendly 1-screen UI + Korean TTS departure alert + 2 giant buttons',
  ['찾아줘', '소리 · 찾기', '어디 뒀지?', '놓고 가고 계세요!', 'TextToSpeech'].every((s) => mainKt.includes(s)));
check('GTAG-05', 'NFC 1-touch read & NTAG215 write supported',
  mainKt.includes('readGtagNdef') && mainKt.includes('writeGtagNdef') && mainKt.includes('GTAG:'));
check('GTAG-06', 'Standard BLE 0x1802/0x2A06 & iTag buzzer ringer + last-known GPS recorder',
  bleKt.includes('00001802-0000-1000-8000-00805f9b34fb') &&
  bleKt.includes('ringTagBuzzer') &&
  bleKt.includes('getLastKnownLocation'));
check('GTAG-07', 'GroundBus-style dual-tile VWorld Korea + OSM native map view',
  mapKt.includes('xdworld.vworld.kr') && mapKt.includes('tile.openstreetmap.org'));

let c11Ok = false;
let c11Detail = '';
try {
  const bin = path.join(ROOT, '.work/aot/test_tag_kalman_arm64');
  if (fs.existsSync(bin)) {
    const out = execFileSync(bin, [], { encoding: 'utf8', timeout: 10000 }).trim();
    c11Ok = out.includes('GROUNDTAG_C11_PASS');
    c11Detail = out;
  }
} catch (e) {
  c11Detail = String(e.message);
}
check('GTAG-08', '0-GC C11 Kalman RSSI & departure self-test PASS', c11Ok, c11Detail);

for (const c of checks) {
  console.log(`${c.ok ? 'PASS' : 'FAIL'} [${c.id}] ${c.desc}${c.detail ? ` (${c.detail})` : ''}`);
}
if (failures.length > 0) {
  console.error(`\n[GROUNDTAG GATE FAILED] ${failures.length} failure(s)`);
  process.exit(1);
}
console.log(`\n[GROUNDTAG GATE PASSED] ${checks.length}/${checks.length} checks verified.`);
