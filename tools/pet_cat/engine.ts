// Плеер и отрисовка скелета (веб-эталон набора питомца).
// Kotlin-версия (CatRenderer.kt / CatMotion.kt) повторяет этот код 1:1.
export type View = "front" | "side" | "sleep";
export type Pose = Record<string, number>;
export interface Part { x: number; y: number; w: number; h: number; px: number; py: number }
export interface Rig {
  views: Record<View, { anchorX: number; anchorY: number; height: number }>;
  parts: Record<string, Part>;
}
export interface Clip {
  view: View;
  title: string;
  group: "life" | "play" | "dance";
  duration: number;
  loop: boolean;
  travel?: number;
  knocks?: number[];
  tracks: Record<string, number[]>;
}
export interface Animations { fps: number; clips: Record<string, Clip> }

export const WORLD = 784;

export function sample(clip: Clip, fps: number, time: number): Pose {
  const t = clip.loop ? time % clip.duration : Math.min(time, clip.duration);
  const f = t * fps;
  const pose: Pose = {};
  for (const key in clip.tracks) {
    const v = clip.tracks[key];
    const i = Math.min(Math.floor(f), v.length - 1);
    const j = Math.min(i + 1, v.length - 1);
    // дискретные параметры не интерполируются
    pose[key] = key === "eyes" || key === "hideArmR" ? v[i] : v[i] + (v[j] - v[i]) * (f - i);
  }
  return pose;
}

const DISCRETE = new Set(["eyes", "hideArmR", "zzz", "ripple", "hearts", "pawX", "pawY", "pawS", "pawRot", "ballX", "ballRot"]);

/** Мягкий переход из предыдущей позы (0.25 с). */
export function blend(from: Pose, to: Pose, k: number): Pose {
  if (k >= 1) return to;
  const out: Pose = {};
  for (const key of new Set([...Object.keys(from), ...Object.keys(to)])) {
    const def = key === "sx" || key === "sy" || key === "s" ? 1 : 0;
    const b = to[key] ?? def;
    out[key] = DISCRETE.has(key) ? b : (from[key] ?? def) + (b - (from[key] ?? def)) * k;
  }
  return out;
}

const RAD = Math.PI / 180;
type Ctx = CanvasRenderingContext2D;

export function drawCat(
  g: Ctx,
  rig: Rig,
  images: Record<string, CanvasImageSource>,
  view: View,
  p: Pose,
  mirrored = false,
) {
  const v = rig.views[view];
  const n = (k: string, d = 0) => p[k] ?? d;

  const sprite = (id: string) => {
    const part = rig.parts[id];
    g.drawImage(images[id], part.x, part.y, part.w, part.h);
  };
  /** Повернуть вокруг пивота части (плюс сдвиг), выполнить рисование, вернуть матрицу. */
  const joint = (id: string, deg: number, dx: number, dy: number, draw: () => void) => {
    const part = rig.parts[id];
    g.save();
    g.translate(part.px + dx, part.py + dy);
    g.rotate(deg * RAD);
    g.translate(-part.px, -part.py);
    draw();
    g.restore();
  };
  const simple = (id: string, deg = 0, dx = 0, dy = 0) => joint(id, deg, dx, dy, () => sprite(id));

  // тень на полу
  const lift = Math.max(0, -n("y"));
  g.save();
  g.translate(v.anchorX + n("x"), v.anchorY - 4 + Math.max(0, n("y")));
  g.scale(1, 0.13);
  const radius = (view === "front" ? 150 : view === "side" ? 220 : 300) * n("s", 1) * (1 - Math.min(0.5, lift / 300));
  const grad = g.createRadialGradient(0, 0, 0, 0, 0, radius);
  grad.addColorStop(0, "rgba(40,20,5,0.38)");
  grad.addColorStop(1, "rgba(40,20,5,0)");
  g.fillStyle = grad;
  g.fillRect(-radius, -radius, radius * 2, radius * 2);
  g.restore();

  g.save();
  g.translate(v.anchorX + n("x"), v.anchorY + n("y"));
  g.rotate(n("rootRot") * RAD);
  g.scale(n("s", 1) * n("sx", 1) * (mirrored ? -1 : 1), n("s", 1) * n("sy", 1));
  g.translate(-v.anchorX, -v.anchorY);

  if (view === "front") {
    simple("f_tail", n("tail"));
    simple("f_legL", n("legL"), 0, n("legLY"));
    simple("f_legR", n("legR"), 0, n("legRY"));
    joint("f_torso", n("torso"), 0, 0, () => {
      sprite("f_torso");
      joint("f_head", n("headRot"), n("headX"), n("headY"), () => {
        sprite("f_head");
        if (n("eyes") === 1) sprite("f_blink");
        if (n("eyes") === 2) sprite("f_happy");
        if (n("mouth") > 0.05) {
          const m = rig.parts.f_mouth;
          g.save();
          g.translate(m.x, m.y);
          g.scale(1, Math.min(1, n("mouth")));
          g.drawImage(images.f_mouth, 0, 0, m.w, m.h);
          g.restore();
        }
      });
      // левая лапа: плюс = подъём по часовой; правая зеркальна
      joint("f_armL", n("armL"), 0, n("armLY"), () => {
        sprite("f_armL");
        simple("f_foreL", n("foreL"));
      });
      if (!n("hideArmR"))
        joint("f_armR", -n("armR"), 0, n("armRY"), () => {
          sprite("f_armR");
          simple("f_foreR", -n("foreR"));
        });
    });
  } else if (view === "side") {
    joint("s_body", n("rot"), 0, 0, () => {
      simple("s_tail", n("tail"));
      simple("s_hindFar", n("hf"), 0, n("hfY"));
      simple("s_foreFar", n("ff"), 0, n("ffY"));
      simple("s_hindNear", n("hn"), 0, n("hnY"));
      simple("s_foreNear", n("fn"), 0, n("fnY"));
      sprite("s_body");
      simple("s_head", n("headRot"), 0, n("headY"));
    });
  } else {
    sprite("sleep");
  }
  g.restore();

  // ---------- предметы и эффекты ----------
  if (n("ballOn")) {
    const b = rig.parts.ball;
    const size = 150;
    g.save();
    const bx = mirrored ? WORLD - n("ballX") : n("ballX");
    g.translate(bx, v.anchorY - size / 2);
    g.rotate(n("ballRot") * RAD * (mirrored ? -1 : 1));
    g.drawImage(images.ball, -size / 2, -size / 2, size, (size * b.h) / b.w);
    g.restore();
  }
  if (n("pawOn") > 0.01) {
    const part = rig.parts.paw;
    g.save();
    g.globalAlpha = Math.min(1, n("pawOn"));
    g.translate(n("pawX"), n("pawY"));
    g.rotate(n("pawRot") * RAD);
    g.scale(n("pawS", 1), n("pawS", 1));
    g.drawImage(images.paw, part.x - part.px, part.y - part.py, part.w, part.h);
    g.restore();
  }
  if (n("ripple") > 0) {
    const r = n("ripple");
    g.save();
    g.lineWidth = 7 * (1 - r) + 1;
    for (const k of [1, 0.6]) {
      g.strokeStyle = `rgba(255,255,255,${0.9 * (1 - r)})`;
      g.beginPath();
      g.arc(n("pawX"), n("pawY"), (60 + 170 * r) * k, 0, Math.PI * 2);
      g.stroke();
    }
    g.restore();
  }
  if (n("hearts") > 0) {
    const h = n("hearts");
    [[-170, 0, 1], [175, 0.18, 0.75], [130, 0.4, 0.55]].forEach(([dx, delay, s]) => {
      const q = (h - delay) / (1 - delay);
      if (q <= 0 || q >= 1) return;
      g.save();
      g.globalAlpha = Math.sin(q * Math.PI);
      g.translate(v.anchorX + dx, 300 - q * 180);
      g.scale(s, s);
      g.fillStyle = "#ff5c7a";
      g.beginPath();
      g.moveTo(0, 20);
      g.bezierCurveTo(-55, -20, -28, -62, 0, -32);
      g.bezierCurveTo(28, -62, 55, -20, 0, 20);
      g.fill();
      g.restore();
    });
  }
  if (n("zzz") > 0) {
    g.save();
    g.fillStyle = "#9db4ff";
    for (let i = 0; i < 3; i++) {
      const q = (n("zzz") + i / 3) % 1;
      g.globalAlpha = Math.sin(q * Math.PI);
      g.font = `700 ${26 + q * 34}px system-ui, sans-serif`;
      g.fillText("z", (mirrored ? 520 : 250) + Math.sin(q * 6) * 14 - q * 60, 330 - q * 170);
    }
    g.restore();
  }
}
