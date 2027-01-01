// Иконка кота для списка питомцев — кадр того же скелета.
// Запуск из корня репозитория: node tools/pet_cat/build-icon.mjs
import { createCanvas, loadImage } from "@napi-rs/canvas";
import { mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { drawCat, sample } from "./engine.ts";

const D = "android-app/app/src/main/assets/pet_cat";
const rig = JSON.parse(readFileSync(`${D}/rig.json`));
const anim = JSON.parse(readFileSync(`${D}/animations.json`));
const images = {};
for (const id in rig.parts) images[id] = await loadImage(`${D}/${id}.webp`);
const c = createCanvas(512, 512);
const g = c.getContext("2d");
g.scale(512 / 700, 512 / 700);
g.translate(-42, -48);
drawCat(g, rig, images, "front", sample(anim.clips.idle, anim.fps, 0));
const out = "android-app/app/src/main/res/drawable-nodpi";
mkdirSync(out, { recursive: true });
writeFileSync(`${out}/pet_option_ginger_cat.webp`, await c.encode("webp", 88));
