// Хореография → android-app/.../assets/pet_cat/animations.json.
// Запуск из корня репозитория: node tools/pet_cat/bake-animations.mjs
import { writeFileSync } from "node:fs";

const OUT = "android-app/app/src/main/assets/pet_cat/animations.json";
const FPS = 20;
const { PI, sin, cos, abs, max, min } = Math;

// ---------- помощники ----------
const clamp = (v) => max(0, min(1, v));
const smooth = (v) => { const t = clamp(v); return t * t * (3 - 2 * t); };
/** 0→1 на отрезке [a,b] с плавностью. */
const ramp = (t, a, b) => smooth((t - a) / (b - a));
/** Окно: плавно включается в a и выключается в b. */
const win = (t, a, b, e = 0.2) => ramp(t, a, a + e) * (1 - ramp(t, b - e, b));
/** Ключевые кадры [[t,v],...] */
const kf = (t, keys) => {
  if (t <= keys[0][0]) return keys[0][1];
  for (let i = 1; i < keys.length; i++) {
    const [t1, v1] = keys[i], [t0, v0] = keys[i - 1];
    if (t <= t1) return v0 + (v1 - v0) * smooth((t - t0) / (t1 - t0));
  }
  return keys[keys.length - 1][1];
};
const wave = (t, period, phase = 0) => sin((t / period + phase) * PI * 2);
const blinkAt = (t, ...times) => (times.some((b) => t >= b && t < b + 0.14) ? 1 : 0);

// Поза покоя передних лап (опущены вдоль тела).
const REST = { armL: -38, armR: -38, foreL: -12, foreR: -12 };
/** Смешать с позой покоя: w=1 — жест, w=0 — покой. */
const gesture = (w, g) => Object.fromEntries(Object.entries(REST).map(([k, v]) => [k, v + ((g[k] ?? v) - v) * w]));

const clips = {};
function clip(id, view, title, group, duration, fn, extra = {}) {
  const n = Math.round(duration * FPS);
  const frames = Array.from({ length: n + 1 }, (_, i) => fn(i / FPS));
  const keys = new Set(frames.flatMap((f) => Object.keys(f)));
  const tracks = {};
  for (const k of keys) {
    const def = k === "sx" || k === "sy" || k === "s" ? 1 : 0;
    const values = frames.map((f) => Math.round((f[k] ?? def) * 100) / 100);
    if (values.some((v) => v !== def)) tracks[k] = values;
  }
  clips[id] = { view, title, group, duration, loop: false, ...extra, tracks };
}

// ---------- спокойные действия ----------
clip("idle", "front", "Стоит и дышит", "life", 6, (t) => ({
  ...REST,
  sy: 1 + 0.008 * wave(t, 3),
  headRot: 2.2 * wave(t, 6),
  headY: 1.5 * wave(t, 3, 0.2),
  tail: 9 * wave(t, 2),
  eyes: blinkAt(t, 1.6, 4.4, 4.7),
}), { loop: true });

clip("wave", "front", "Машет лапой", "life", 3.4, (t) => {
  const w = win(t, 0.1, 3.3, 0.45);
  return {
    ...gesture(w, { armR: 58 + 6 * wave(t, 0.5), foreR: 62 + 32 * wave(t, 0.5) }),
    headRot: -8 * w,
    torso: -2.5 * w,
    tail: 14 * wave(t, 0.9),
    eyes: t > 1.2 && t < 2.5 ? 2 : 0,
    mouth: win(t, 0.5, 1.2, 0.15),
  };
});

clip("knock", "front", "Стучится в экран", "life", 5.6, (t) => {
  const near = win(t, 0, 5.6, 0.9);
  const pawIn = win(t, 1.0, 4.6, 0.3);
  const hits = [1.5, 1.85, 3.1, 3.45, 3.8];
  let punch = 0, ripple = 0;
  for (const h of hits) {
    punch += kf(t - h, [[-0.14, 0], [0, 1], [0.16, 0]]);
    if (t >= h && t < h + 0.32) ripple = (t - h) / 0.32;
  }
  return {
    ...REST,
    s: 1 + 0.48 * near,
    y: 270 * near,
    x: -45 * near,
    headRot: 9 * win(t, 2.2, 3.0, 0.3) - 5 * win(t, 4.3, 5.3, 0.3),
    headY: -8 * punch,
    armR: -38 + 30 * pawIn,
    armRY: 0,
    pawOn: clamp(pawIn * 1.6),
    pawX: 575,
    pawY: 560 + 340 * (1 - pawIn) - 16 * punch,
    pawS: 0.66 + 0.16 * punch,
    pawRot: -8 + 3 * punch,
    ripple,
    tail: 12 * wave(t, 1.4),
    eyes: blinkAt(t, 2.4, 4.9),
    mouth: win(t, 2.35, 2.85, 0.12),
  };
}, { knocks: [1.5, 1.85, 3.1, 3.45, 3.8] });

clip("groom", "front", "Умывается", "life", 5, (t) => {
  const w = win(t, 0.2, 4.8, 0.6);
  const lick = wave(t, 0.55);
  return {
    ...gesture(w, { armL: -132, foreL: -118 + 12 * lick }),
    headRot: -12 * w + 4 * lick * w,
    headY: (20 + 5 * lick) * w,
    headX: -6 * w,
    eyes: w > 0.6 ? 1 : 0,
    mouth: w > 0.6 ? 0.5 * max(0, lick) : 0,
    tail: 7 * wave(t, 2.5),
  };
});

clip("happy", "front", "Радуется (погладили)", "life", 2.4, (t) => {
  const w = win(t, 0, 2.4, 0.3);
  return {
    ...gesture(w, { armL: -22, armR: -22, foreL: 95, foreR: 95 }),
    headRot: 11 * wave(t, 1.2) * w,
    headY: -5 * w,
    torso: 3 * wave(t, 1.2) * w,
    y: -14 * abs(wave(t, 1.2)) * w,
    tail: 22 * wave(t, 0.6),
    eyes: w > 0.5 ? 2 : 0,
    hearts: w > 0.1 ? clamp(t / 2.3) : 0,
  };
});

clip("peek", "front", "Выглядывает из-за края", "life", 4.6, (t) => {
  const w = win(t, 0.7, 3.8, 0.4);
  return {
    ...gesture(w, { armL: 58 + 8 * wave(t, 0.5), foreL: 55 + 35 * wave(t, 0.5) }),
    x: kf(t, [[0, 560], [0.9, 270], [3.6, 270], [4.6, 560]]),
    rootRot: -24,
    headRot: 8 * w,
    eyes: t > 2 && t < 3 ? 2 : 0,
    tail: 12 * wave(t, 1),
  };
});

// ---------- прыжки и шалости ----------
clip("jump", "front", "Прыжок", "play", 2.4, (t) => {
  const air = win(t, 0.5, 1.45, 0.25);
  const y = kf(t, [[0, 0], [0.45, 12], [0.95, -68], [1.4, 0], [1.6, 8], [2, 0]]);
  return {
    ...gesture(air, { armL: 72, armR: 72, foreL: 25, foreR: 25 }),
    y,
    sy: kf(t, [[0, 1], [0.45, 0.86], [0.7, 1.08], [1.0, 1], [1.4, 1.03], [1.55, 0.86], [1.9, 1]]),
    sx: kf(t, [[0, 1], [0.45, 1.08], [0.7, 0.95], [1.0, 1], [1.55, 1.09], [1.9, 1]]),
    legL: 20 * air, legR: -20 * air, legLY: -26 * air, legRY: -26 * air,
    tail: -30 * air + 8 * wave(t, 1),
    eyes: air > 0.5 ? 2 : 0,
    mouth: air,
  };
});

clip("spin", "front", "Пируэт", "play", 2.6, (t) => {
  const w = win(t, 0.2, 2.4, 0.3);
  const turn = ramp(t, 0.4, 2.0) * PI * 4;
  return {
    ...gesture(w, { armL: 12, armR: 12, foreL: 30, foreR: 30 }),
    sx: cos(turn),
    y: -26 * w,
    tail: 35 * w,
    eyes: t > 1.9 && t < 2.4 ? 2 : 0,
  };
});

// ---------- танцы по мотивам трендов (стилизация, без музыки) ----------
clip("toctoc", "front", "Toc Toc", "dance", 10, (t) => {
  const hop = abs(wave(t, 1.0));
  const knockW = win(t, 1.0, 2.7, 0.25);
  const wide = win(t, 2.6, 3.7, 0.25);
  const skip = win(t, 3.6, 8.3, 0.3);
  const end = ramp(t, 8.3, 8.7) * (1 - ramp(t, 9.6, 10));
  const oneLeg = clamp(1 - ramp(t, 3.5, 3.8) + end) * (1 - ramp(t, 9.5, 10));
  const tap = max(0, wave(t, 0.34));
  const base = gesture(max(wide, end), { armL: 22, armR: 22, foreL: 8, foreR: 8 });
  return {
    ...base,
    armR: base.armR + (52 - base.armR) * knockW,
    foreR: base.foreR + (112 - 34 * tap - base.foreR) * knockW,
    headRot: -6 * knockW,
    y: -30 * hop * (1 - end) - 10 * end,
    x: kf(t, [[3.6, 0], [4.8, 150], [6.6, -150], [8.2, 0]]),
    legL: 34 * oneLeg + 28 * max(0, wave(t, 1)) * skip,
    legLY: -52 * oneLeg - 24 * max(0, wave(t, 1)) * skip,
    legR: -28 * max(0, -wave(t, 1)) * skip,
    legRY: -24 * max(0, -wave(t, 1)) * skip,
    rootRot: 6 * skip * (wave(t, 2) > 0 ? 1 : -1) * abs(wave(t, 2)),
    tail: 16 * wave(t, 1),
    eyes: blinkAt(t, 4.2, 9.1), // главное в тренде — серьёзная морда
  };
}, { knocks: [1.28, 1.62, 1.96, 2.3] });

clip("michico", "front", "Mi Chico", "dance", 10, (t) => {
  const beat = abs(wave(t, 1));
  const frame = win(t, 0.2, 2.4, 0.3);
  const roll = win(t, 2.3, 4.3, 0.3);
  const hips = win(t, 4.2, 6.2, 0.3);
  const head = win(t, 6.1, 8.4, 0.3);
  const wide = win(t, 8.3, 10, 0.35);
  const mix = (k, rest) => rest
    + frame * ({ armL: 60, armR: 60, foreL: 108, foreR: 108 }[k] - rest)
    + roll * (({ armL: -34 + 12 * wave(t, 0.5), armR: -34 - 12 * wave(t, 0.5), foreL: 120 + 55 * wave(t, 0.5, 0.25), foreR: 120 - 55 * wave(t, 0.5, 0.25) }[k]) - rest)
    + hips * ({ armL: -30, armR: 25, foreL: 120, foreR: 40 }[k] - rest)
    + head * ({ armL: 98, armR: 98, foreL: 58, foreR: 58 }[k] - rest)
    + wide * ({ armL: 38, armR: 38, foreL: 5, foreR: 5 }[k] - rest);
  return {
    armL: mix("armL", REST.armL), armR: mix("armR", REST.armR),
    foreL: mix("foreL", REST.foreL), foreR: mix("foreR", REST.foreR),
    s: 1 + 0.18 * win(t, 0, 1.4, 0.5),
    y: 40 * win(t, 0, 1.4, 0.5) - 16 * beat * (head + roll),
    torso: 7 * wave(t, 1) * (hips + 0.4 * head),
    x: 38 * wave(t, 2) * hips + 45 * wave(t, 2) * head,
    headRot: 7 * wave(t, 2) * (frame + roll) - 6 * wave(t, 1) * hips,
    legL: 10 * max(0, wave(t, 2)) * hips, legR: -10 * max(0, -wave(t, 2)) * hips,
    tail: 20 * wave(t, 1),
    eyes: head > 0.5 ? 2 : blinkAt(t, 1.2, 3.4),
    mouth: wide,
  };
});

clip("tecktonik", "front", "Tecktonik", "dance", 7, (t) => {
  const w = win(t, 0, 7, 0.4);
  const a = wave(t, 0.86), b = wave(t, 0.43);
  return {
    ...gesture(w, { armL: 20 + 55 * a, armR: 20 - 55 * a, foreL: 60 + 90 * b, foreR: 60 - 90 * b }),
    headRot: 8 * a * w,
    torso: -6 * a * w,
    y: -14 * abs(b) * w,
    x: 20 * a * w,
    legL: 16 * max(0, a) * w, legR: -16 * max(0, -a) * w,
    legLY: -18 * max(0, a) * w, legRY: -18 * max(0, -a) * w,
    tail: 24 * a,
    eyes: blinkAt(t, 3.4),
  };
});

clip("nohands", "front", "No Hands", "dance", 8, (t) => {
  const w = win(t, 0, 8, 0.35);
  const step = wave(t, 0.48);
  const pose = Math.floor(t / 0.96) % 4;
  const hit = [
    { armL: 20, armR: -40, foreL: 100, foreR: 10 },
    { armL: -40, armR: 20, foreL: 10, foreR: 100 },
    { armL: 55, armR: 55, foreL: 70, foreR: 70 },
    { armL: -20, armR: -20, foreL: 125, foreR: 125 },
  ][pose];
  return {
    ...gesture(w, hit),
    y: -18 * abs(step) * w,
    sy: 1 - 0.04 * abs(wave(t, 0.96)) * w,
    legL: 18 * max(0, step) * w, legR: -18 * max(0, -step) * w,
    legLY: -30 * max(0, step) * w, legRY: -30 * max(0, -step) * w,
    torso: 6 * wave(t, 0.96) * w,
    headRot: -7 * wave(t, 0.96) * w,
    tail: 25 * step,
    eyes: pose === 3 ? 2 : 0,
  };
});

clip("jingle", "front", "Jingle Bell Rock", "dance", 8, (t) => {
  const w = win(t, 0, 8, 0.35);
  const a = wave(t, 1.0);
  return {
    ...gesture(w, { armL: 5 + 40 * max(0, a), armR: 5 + 40 * max(0, -a), foreL: 70 + 25 * wave(t, 0.5), foreR: 70 - 25 * wave(t, 0.5) }),
    torso: 9 * a * w,
    headRot: -9 * a * w,
    x: 55 * wave(t, 4) * w,
    y: -24 * abs(wave(t, 1.0)) * w,
    legL: 12 * max(0, a) * w, legR: -12 * max(0, -a) * w,
    legLY: -20 * max(0, a) * w, legRY: -20 * max(0, -a) * w,
    tail: -22 * a,
    eyes: t % 4 > 2.6 ? 2 : 0,
    mouth: w * (t % 2 > 1.5 ? 1 : 0),
  };
});

clip("shoulders", "front", "Dame Hombro (плечики)", "dance", 7, (t) => {
  const w = win(t, 0, 7, 0.35);
  const a = wave(t, 1.0);
  return {
    ...gesture(w, { armL: -30, armR: -30, foreL: 45, foreR: 45 }),
    armLY: -20 * max(0, a) * w, armRY: -20 * max(0, -a) * w,
    torso: 6.5 * a * w,
    headRot: -8 * w + 4 * a * w,
    headX: 7 * a * w,
    y: -8 * abs(a) * w,
    tail: 18 * a,
    eyes: t > 2 && t < 5 ? 2 : 0, // нахальная полуулыбка
  };
});

clip("crab", "front", "Крабик", "dance", 7, (t) => {
  const w = win(t, 0, 7, 0.4);
  const s = wave(t, 0.36);
  const pinch = wave(t, 0.5);
  return {
    ...gesture(w, { armL: 14, armR: 14, foreL: 88 + 22 * pinch, foreR: 88 + 22 * pinch }),
    x: kf(t, [[0, 0], [1.7, 170], [5, -170], [7, 0]]),
    sy: 1 - 0.07 * w,
    y: -7 * abs(s) * w,
    legL: (12 + 14 * s) * w, legR: (-12 + 14 * s) * w,
    legLY: -16 * max(0, s) * w, legRY: -16 * max(0, -s) * w,
    headRot: 5 * wave(t, 1.44) * w,
    tail: 12 * s,
  };
});

// ---------- на четырёх лапах ----------
const gait = (t, p, amp = 1) => {
  const leg = (ph) => [20 * wave(t, p, ph) * amp, -26 * max(0, cos((t / p + ph) * PI * 2)) * amp];
  const [hn, hnY] = leg(0), [ff, ffY] = leg(0.08), [hf, hfY] = leg(0.5), [fn, fnY] = leg(0.58);
  return { hn: -hn, hnY, ff: -ff, ffY, hf: -hf, hfY, fn: -fn, fnY };
};

clip("walk", "side", "Гуляет", "life", 1.1, (t) => ({
  ...gait(t, 1.1),
  y: -5 * abs(wave(t, 1.1)),
  headRot: 2.5 * wave(t, 0.55),
  headY: 3 * wave(t, 0.55, 0.25),
  tail: 7 * wave(t, 1.1),
}), { loop: true, travel: 150 });

clip("stretch", "side", "Потягивается", "life", 4, (t) => {
  const w = win(t, 0.2, 3.8, 0.9);
  return {
    rot: 13 * w,
    y: 28 * w,
    fn: -44 * w, ff: -40 * w, hn: -13 * w, hf: -13 * w,
    headRot: -24 * w,
    headY: 8 * w,
    tail: 30 * w + 5 * wave(t, 1),
  };
});

clip("yarn", "side", "Играет с клубком", "play", 8, (t) => {
  // клубок катится: кот бьёт лапой, догоняет и прыгает на него
  const bx = kf(t, [[0, 850], [1.2, 640], [2.2, 640], [2.9, 735], [3.5, 650], [4.2, 650], [5, 760], [5.6, 760], [6.4, 665], [7, 690], [8, 850]]);
  const swipe = (a) => kf(t - a, [[0, 0], [0.22, -62], [0.4, 18], [0.6, 0]]);
  const pounce = win(t, 5.5, 6.6, 0.3);
  const walking = win(t, 2.6, 4, 0.3);
  const g = gait(t, 0.8, walking * 0.6);
  return {
    ...g,
    x: kf(t, [[0, -60], [1.4, 0], [2.6, 0], [3.4, -50], [4.2, -20], [5.4, -90], [6.1, 50], [7, 30], [8, -60]]),
    y: -110 * pounce * sin(clamp((t - 5.5) / 0.8) * PI) + 12 * win(t, 4.8, 5.5, 0.3),
    rot: 6 * win(t, 4.8, 5.5, 0.3) - 9 * pounce,
    fn: g.fn + swipe(1.8) + swipe(4.2) - 45 * pounce,
    ff: g.ff - 40 * pounce,
    hn: g.hn + 24 * pounce,
    hf: g.hf + 24 * pounce,
    headRot: 11 * (win(t, 1, 2.4) + win(t, 3.8, 5.4)) + 4 * wave(t, 1),
    tail: 16 * wave(t, win(t, 4.6, 5.5) > 0.5 ? 0.3 : 1.2),
    ballOn: 1,
    ballX: bx,
    ballRot: bx * 1.15,
  };
});

// ---------- сон ----------
clip("sleep", "sleep", "Спит", "life", 8, (t) => ({
  sy: 1 + 0.026 * wave(t, 4),
  sx: 1 - 0.008 * wave(t, 4),
  zzz: (t % 4) / 4 + 0.001,
}), { loop: true });

writeFileSync(OUT, JSON.stringify({ version: 1, fps: FPS, clips }));
console.log(Object.keys(clips).length, "clips", (JSON.stringify(clips).length / 1024).toFixed(0), "KB");
