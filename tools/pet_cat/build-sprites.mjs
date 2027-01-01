// Нарезка фотореалистичных кадров (design/pet-cat/*.png, хромакей) на части скелета.
// Запуск из корня репозитория: node tools/pet_cat/build-sprites.mjs
// → android-app/app/src/main/assets/pet_cat/
import { createCanvas, loadImage } from "@napi-rs/canvas";
import { mkdirSync, writeFileSync } from "node:fs";

const OUT = "android-app/app/src/main/assets/pet_cat";
const S = 1568; // система координат полигонов
const K = 0.5; // масштаб готовых спрайтов
mkdirSync(OUT, { recursive: true });

async function keyed(name) {
  const img = await loadImage(`design/pet-cat/${name}.png`);
  const c = createCanvas(S, S);
  const g = c.getContext("2d");
  g.drawImage(img, 0, 0, S, S);
  const d = g.getImageData(0, 0, S, S);
  const p = d.data;
  for (let i = 0; i < p.length; i += 4) {
    const other = Math.max(p[i], p[i + 2]);
    const spill = p[i + 1] - other;
    if (spill > 0) {
      const a = Math.max(0, Math.min(1, 1 - (spill - 12) / 100));
      p[i + 3] = a < 0.06 ? 0 : Math.round(a * 255);
      p[i + 1] = other; // убираем зелёный ореол
    }
    // жёлто-зелёная кайма рыжей шерсти: зелёный не выше среднего R и B
    const avg = (p[i] + p[i + 2]) / 2;
    if (p[i] > p[i + 2] && p[i + 1] > avg * 1.06) p[i + 1] = Math.round(avg * 1.06);
  }
  g.putImageData(d, 0, 0);
  return c;
}

/** Вырезать часть по полигону с мягким краем; пивот задаётся в тех же координатах. */
function cut(src, { poly, feather = 7, pivot, also }) {
  const mask = createCanvas(S, S);
  const m = mask.getContext("2d");
  m.filter = `blur(${feather}px)`;
  m.beginPath();
  poly.forEach(([x, y], i) => (i ? m.lineTo(x, y) : m.moveTo(x, y)));
  m.closePath();
  m.fillStyle = "#000";
  m.fill();
  const c = createCanvas(S, S);
  const g = c.getContext("2d");
  g.drawImage(src, 0, 0);
  g.globalCompositeOperation = "destination-in";
  g.drawImage(mask, 0, 0);
  if (also) return cut(c, { poly: also, feather, pivot });
  return { canvas: c, pivot };
}

function trim({ canvas, pivot }) {
  const data = canvas.getContext("2d").getImageData(0, 0, S, S).data;
  let x0 = S, y0 = S, x1 = 0, y1 = 0;
  for (let y = 0; y < S; y++)
    for (let x = 0; x < S; x++)
      if (data[(y * S + x) * 4 + 3] > 10) {
        if (x < x0) x0 = x;
        if (x > x1) x1 = x;
        if (y < y0) y0 = y;
        if (y > y1) y1 = y;
      }
  const w = x1 - x0 + 1, h = y1 - y0 + 1;
  const out = createCanvas(Math.ceil(w * K), Math.ceil(h * K));
  out.getContext("2d").drawImage(canvas, x0, y0, w, h, 0, 0, out.width, out.height);
  const px = pivot ?? [(x0 + x1) / 2, (y0 + y1) / 2];
  return { canvas: out, x: x0 * K, y: y0 * K, w: out.width, h: out.height, px: px[0] * K, py: px[1] * K };
}

const parts = {};
async function save(id, part) {
  const t = trim(part);
  writeFileSync(`${OUT}/${id}.webp`, await t.canvas.encode("webp", 86));
  const { canvas, ...meta } = t;
  parts[id] = meta;
}

const rect = (x0, y0, x1, y1) => [[x0, y0], [x1, y0], [x1, y1], [x0, y1]];
const mirror = (poly, axis) => poly.map(([x, y]) => [2 * axis - x, y]);

// ---------- фронт (стоит на задних лапах) ----------
const front = await keyed("front");
const headPoly = [[540, 110], [1030, 110], [1030, 425], [955, 440], [900, 480], [845, 500], [785, 508], [725, 500], [668, 478], [620, 440], [540, 425]];
await save("f_head", cut(front, { poly: headPoly, feather: 6, pivot: [785, 485] }));
await save("f_torso", cut(front, {
  feather: 9,
  pivot: [785, 1120],
  poly: [[690, 478], [785, 492], [880, 478], [945, 490], [985, 560], [1005, 650], [935, 695], [915, 790], [975, 870], [982, 990], [998, 1110], [985, 1180], [900, 1235], [830, 1225], [785, 1215], [740, 1225], [668, 1235], [585, 1180], [578, 1080], [590, 960], [592, 870], [655, 790], [640, 695], [565, 650], [590, 550], [628, 490]],
}));
const armL = [[655, 610], [705, 650], [668, 705], [672, 780], [640, 835], [560, 850], [480, 870], [420, 945], [320, 945], [310, 845], [400, 770], [480, 700], [560, 640], [610, 600]];
// локоть: полуплоскости поперёк лапы, с перехлёстом 40px
const elbow = [500, 800];
const u = [-0.8, 0.6];
const half = (from, to) => {
  const n = [-u[1], u[0]];
  const at = (s, t) => [elbow[0] + u[0] * s + n[0] * t, elbow[1] + u[1] * s + n[1] * t];
  return [at(from, -300), at(to, -300), at(to, 300), at(from, 300)];
};
await save("f_armL", cut(front, { poly: armL, also: half(-400, 30), feather: 7, pivot: [632, 695] }));
await save("f_foreL", cut(front, { poly: armL, also: half(-30, 400), feather: 7, pivot: elbow }));
const armR = [[915, 610], [865, 650], [902, 705], [898, 780], [930, 835], [1005, 848], [1082, 872], [1140, 945], [1250, 945], [1260, 845], [1160, 765], [1080, 690], [1000, 635], [955, 600]];
await save("f_armR", cut(front, { poly: armR, also: mirror(half(-400, 30), 785), feather: 7, pivot: [938, 695] }));
await save("f_foreR", cut(front, { poly: armR, also: mirror(half(-30, 400), 785), feather: 7, pivot: [1070, 800] }));
const legL = [[580, 1060], [765, 1060], [790, 1180], [772, 1260], [730, 1330], [720, 1390], [660, 1450], [505, 1450], [505, 1360], [580, 1300], [568, 1180]];
await save("f_legL", cut(front, { poly: legL, feather: 7, pivot: [672, 1140] }));
await save("f_legR", cut(front, {
  feather: 7,
  pivot: [898, 1140],
  poly: [[805, 1060], [985, 1060], [1000, 1150], [990, 1260], [975, 1320], [1045, 1400], [1035, 1455], [890, 1455], [850, 1390], [848, 1320], [800, 1260], [780, 1180]],
}));
await save("f_tail", cut(front, { poly: [[945, 1110], [1010, 1110], [1150, 1140], [1260, 1030], [1370, 1035], [1370, 1130], [1260, 1260], [1120, 1285], [945, 1250]], feather: 8, pivot: [968, 1180] }));

/** Оверлеи морды: веки берутся из самой шерсти кота, чтобы совпадал цвет. */
function face(draw) {
  const c = createCanvas(S, S);
  draw(c.getContext("2d"));
  return { canvas: c, pivot: [785, 485] };
}
const eyes = [[722, 343], [847, 343]];
const lids = (happy) =>
  face((g) => {
    for (const [x, y] of eyes) {
      const patch = createCanvas(S, S);
      const q = patch.getContext("2d");
      q.filter = "blur(2.5px)";
      q.beginPath();
      q.ellipse(x, y, 29, 24, 0, 0, Math.PI * 2);
      q.fill();
      q.filter = "none";
      q.globalCompositeOperation = "source-in";
      q.drawImage(front, 0, 47); // мех над глазом
      g.drawImage(patch, 0, 0);
      g.strokeStyle = "#6b3a22";
      g.lineCap = "round";
      g.lineWidth = 4.5;
      g.beginPath();
      if (happy) {
        g.moveTo(x - 23, y + 7);
        g.quadraticCurveTo(x, y - 17, x + 23, y + 7);
      } else {
        g.moveTo(x - 24, y);
        g.quadraticCurveTo(x, y + 14, x + 24, y);
      }
      g.stroke();
    }
  });
await save("f_blink", lids(false));
await save("f_happy", lids(true));
await save("f_mouth", face((g) => {
  g.fillStyle = "#5a1f22";
  g.beginPath();
  g.moveTo(764, 440);
  g.quadraticCurveTo(785, 434, 806, 440);
  g.quadraticCurveTo(802, 476, 785, 478);
  g.quadraticCurveTo(768, 476, 764, 440);
  g.fill();
  g.fillStyle = "#e4787f";
  g.beginPath();
  g.ellipse(785, 466, 12, 9, 0, 0, Math.PI * 2);
  g.fill();
}));

// ---------- профиль (ходьба) ----------
const side = await keyed("side");
await save("s_head", cut(side, { feather: 8, pivot: [1110, 660], poly: [[1040, 280], [1470, 280], [1470, 760], [1300, 760], [1230, 750], [1140, 720], [1065, 665], [990, 600], [1000, 470]] }));
await save("s_body", cut(side, { feather: 12, pivot: [780, 900], poly: [[330, 660], [480, 610], [780, 590], [960, 600], [1040, 560], [1150, 690], [1265, 745], [1280, 850], [1220, 1000], [1170, 1100], [1040, 1130], [900, 1150], [780, 1090], [620, 1120], [480, 1180], [340, 1130], [275, 990], [280, 800]] }));
await save("s_tail", cut(side, { feather: 8, pivot: [385, 680], poly: [[120, 130], [350, 130], [350, 300], [320, 420], [450, 640], [430, 720], [330, 740], [270, 660], [130, 380]] }));
await save("s_hindNear", cut(side, { feather: 12, pivot: [380, 1040], poly: [[290, 960], [480, 960], [520, 1100], [420, 1210], [390, 1280], [455, 1370], [450, 1425], [295, 1425], [255, 1300], [262, 1080]] }));
await save("s_hindFar", cut(side, { feather: 10, pivot: [540, 1060], poly: [[470, 1010], [640, 1040], [640, 1150], [600, 1215], [640, 1270], [730, 1320], [725, 1385], [590, 1385], [500, 1270], [440, 1190], [465, 1100]] }));
await save("s_foreNear", cut(side, { feather: 12, pivot: [915, 1010], poly: [[820, 930], [1000, 930], [1025, 1080], [992, 1180], [1000, 1340], [1060, 1390], [1050, 1450], [895, 1450], [860, 1340], [825, 1130]] }));
await save("s_foreFar", cut(side, { feather: 10, pivot: [1095, 1030], poly: [[1010, 960], [1190, 960], [1180, 1140], [1175, 1300], [1255, 1370], [1250, 1420], [1100, 1420], [1065, 1350], [1050, 1180], [1010, 1100]] }));

// ---------- сон и предметы ----------
await save("sleep", cut(await keyed("sleep"), { poly: rect(90, 380, 1500, 1220), feather: 1, pivot: [780, 1170] }));
const props = await keyed("props");
await save("ball", cut(props, { poly: rect(60, 480, 660, 1090), feather: 1 }));
await save("paw", cut(props, { poly: rect(990, 470, 1530, 1568), feather: 1, pivot: [1255, 830] }));

writeFileSync(
  `${OUT}/rig.json`,
  JSON.stringify({
    version: 1,
    // Точка опоры (между лапами) и высота кота в мировых пикселях.
    views: {
      front: { anchorX: 392, anchorY: 722, height: 650 },
      side: { anchorX: 390, anchorY: 718, height: 650 },
      sleep: { anchorX: 390, anchorY: 585, height: 400 },
    },
    parts,
  }),
);
console.log(Object.keys(parts).length, "parts");
