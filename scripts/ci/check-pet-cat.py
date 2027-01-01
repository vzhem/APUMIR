#!/usr/bin/env python3
"""Живой рыжий кот-питомец (скелетная анимация) — контракт внедрения.

Зачем. Набор питомца (веб-студия + Kotlin/Compose + спрайты + хореография)
пришёл готовым архивом и внедрён в приложение. Проверка держит то, без чего
кот молча перестанет быть живым или снова разойдётся с хореографией:

  1) ресурсы на месте: 22 части скелета, rig.json и animations.json;
     размер каждой части в rig.json совпадает с её webp (иначе суставы
     рисуются мимо);
  2) рыжий кот — единственный, кто идёт через новый скелет: остальные
     питомцы (Солнышко, Дракончик) работают по-прежнему через PetShowcase и
     PetCameoSticker;
  3) старый цикл появлений для кота не запускается, оверлей не держит два
     поведения сразу;
  4) каждый клип из хореографии, который может назвать код (танцы, действия
     на экране питомца), существует в animations.json; кадр рисуется не чаще
     30/с (CatBehavior.frameDelayMs), спящий — реже;
  5) иконка питомца — webp-кадр того же скелета; старого мультяшного png нет
     (два ресурса с одним именем ломают сборку);
  6) подписи живут в общих strings.xml в обоих языках (AGENTS.md п. 13);
  7) экономный режим и системное «убрать анимации» уважаются: на экране
     питомца кот стоит, если saving, а в оверлее enabled уже учитывает saving.

Запуск: python3 scripts/ci/check-pet-cat.py
"""
import json
import re
import struct
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SRC = ROOT / "android-app/app/src/main/java/com/vladimir/messenger"
MAIN = ROOT / "android-app/app/src/main"
ASSETS = MAIN / "assets/pet_cat"
RES = MAIN / "res"
PET_UI = SRC / "ui/components/pet"
CAT_DATA = SRC / "data/pet/cat"
TEST = ROOT / "android-app/app/src/test/java/com/vladimir/messenger/data/pet/cat/CatMotionTest.kt"
OVERLAY = SRC / "ui/components/PetCompanionOverlay.kt"
SCREEN = SRC / "ui/screens/settings/PetScreen.kt"
ICON_WEBP = RES / "drawable-nodpi/pet_option_ginger_cat.webp"
ICON_PNG = RES / "drawable-nodpi/pet_option_ginger_cat.png"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def webp_size(path: Path):
    """Ширина и высота webp из заголовка (VP8 / VP8L / VP8X)."""
    data = path.read_bytes()
    assert data[:4] == b"RIFF" and data[8:12] == b"WEBP", f"{path.name}: не webp"
    chunk = data[12:16]
    if chunk == b"VP8 ":
        w, h = struct.unpack("<HH", data[26:30])
        return w & 0x3FFF, h & 0x3FFF
    if chunk == b"VP8L":
        bits = int.from_bytes(data[21:25], "little")
        return (bits & 0x3FFF) + 1, ((bits >> 14) & 0x3FFF) + 1
    if chunk == b"VP8X":
        return int.from_bytes(data[24:27], "little") + 1, int.from_bytes(data[27:30], "little") + 1
    raise AssertionError(f"{path.name}: неизвестный тип webp-чанка {chunk!r}")


def string_names(path: Path):
    return re.findall(r'<string\s+name="([A-Za-z0-9_]+)"', read(path))


class PetCatSkeleton(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rig = json.loads(read(ASSETS / "rig.json"))
        cls.anim = json.loads(read(ASSETS / "animations.json"))

    def test_parts_and_data_match_the_rig(self):
        parts = self.rig["parts"]
        self.assertGreaterEqual(len(parts), 22, "части скелета пропали из rig.json")
        for pid, part in parts.items():
            webp = ASSETS / f"{pid}.webp"
            self.assertTrue(webp.is_file(), f"нет спрайта {pid}.webp")
            w, h = webp_size(webp)
            self.assertLessEqual(abs(w - round(part["w"])), 1, f"{pid}: ширина webp не совпала с rig.json")
            self.assertLessEqual(abs(h - round(part["h"])), 1, f"{pid}: высота webp не совпала с rig.json")
        self.assertEqual(set(self.rig["views"]), {"front", "side", "sleep"})

    def test_choreography_has_every_clip_the_code_can_name(self):
        clips = set(self.anim["clips"])
        for name in ("idle", "wave", "knock", "jump", "yarn", "groom", "stretch", "spin",
                     "walk", "sleep", "happy", "peek"):
            self.assertIn(name, clips, f"в animations.json нет клипа {name}")
        motion = read(CAT_DATA / "CatMotion.kt")
        dances = re.search(r"val DANCES = listOf\((.*?)\)", motion, re.S)
        self.assertIsNotNone(dances, "CatBehavior.DANCES пропал")
        for dance in re.findall(r'"([a-z]+)"', dances.group(1)):
            self.assertIn(dance, clips, f"танец {dance} не описан в animations.json")
        showcase = read(PET_UI / "CatShowcase.kt")
        for cid in re.findall(r'"([a-z]+)" to R\.string\.pet_cat_', showcase):
            self.assertIn(cid, clips, f"кнопка {cid} на экране питомца зовёт несуществующий клип")
        self.assertGreaterEqual(self.anim["fps"], 12)
        self.assertLessEqual(self.anim["fps"], 30, "кадры чаще 30/с на телефоне не нужны")

    def test_frame_pacing_keeps_sleep_calm(self):
        motion = read(CAT_DATA / "CatMotion.kt")
        self.assertIn('"sleep" -> 100L', motion, "сон должен рисоваться реже движения")
        self.assertIn("else -> 33L", motion, "движение не должно идти чаще ~30 кадр/с")
        self.assertIn("const val IDLE_BEFORE_VISIT_MS = 25_000L", motion)

    def test_generated_data_is_regenerated_by_a_script_in_the_repo(self):
        bake = ROOT / "tools/pet_cat/bake-animations.mjs"
        sprites = ROOT / "tools/pet_cat/build-sprites.mjs"
        icon = ROOT / "tools/pet_cat/build-icon.mjs"
        for tool in (bake, sprites, icon):
            self.assertTrue(tool.is_file(), f"нет генератора {tool.name}")
        self.assertIn('"android-app/app/src/main/assets/pet_cat/animations.json"', read(bake))
        self.assertIn('const OUT = "android-app/app/src/main/assets/pet_cat"', read(sprites))
        self.assertIn('const out = "android-app/app/src/main/res/drawable-nodpi"', read(icon))
        for name in ("front", "side", "sleep", "props"):
            art = ROOT / "design/pet-cat" / f"{name}.png"
            self.assertTrue(art.is_file(), f"нет исходника design/pet-cat/{name}.png")

    def test_kotlin_sources_and_test_exist(self):
        for name in ("CatAssets.kt", "CatRenderer.kt", "CatSprite.kt", "CatRoamingPet.kt", "CatShowcase.kt"):
            self.assertTrue((PET_UI / name).is_file(), f"нет {name}")
        self.assertTrue((CAT_DATA / "CatMotion.kt").is_file())
        self.assertTrue(TEST.is_file(), "JVM-тест кота пропал")
        test = read(TEST)
        for name in ("samplingInterpolatesButEyesStayDiscrete", "blendMovesSmoothlyAndScaleDefaultsToOne",
                     "behaviourNeverRepeatsAndUsesDances", "calmClipsDrawLessOften"):
            self.assertIn(f"fun {name}()", test, f"тест {name} пропал")


class PetCatWiring(unittest.TestCase):
    def test_roaming_cat_replaces_the_old_cameo_only_for_the_ginger_cat(self):
        overlay = read(OVERLAY)
        self.assertIn("import com.vladimir.messenger.ui.components.pet.CatRoamingPet", overlay)
        self.assertIn("val isCat = progress.selectedPet == PetProgressStore.PET_GINGER_CAT", overlay)
        self.assertIn("CatRoamingPet(enabled = enabled, petName = progress.petName, lastTouchAt = { lastTouchAt })",
                      overlay, "живой кот не подключён к оверлею или потерял имя/таймер касаний")
        self.assertIn("if (!isCat && enabled && pose != PetPose.HIDDEN) {", overlay,
                      "старая картинка кота снова показывается вместе со скелетом")
        # Старый цикл появлений не должен крутиться для кота.
        self.assertIn("if (!enabled || progress.selectedPet == PetProgressStore.PET_GINGER_CAT) {", overlay)
        # Пет-оверлей по-прежнему молчит в экономном режиме (check-motion-energy).
        self.assertIn("!saving", overlay)

    def test_pet_screen_shows_the_live_cat_only_for_the_ginger_cat(self):
        screen = read(SCREEN)
        self.assertIn("import com.vladimir.messenger.ui.components.pet.CatShowcase", screen)
        self.assertIn("if (selected.id == PetProgressStore.PET_GINGER_CAT) {", screen)
        self.assertIn("CatShowcase(", screen)
        self.assertIn("contentDescription = selectedName", screen)
        self.assertIn("active = progress.enabled && progress.animationEnabled", screen)
        # Остальные питомцы не потеряли свой показ: старая ветка на месте.
        self.assertIn("import com.vladimir.messenger.ui.components.PetShowcase", screen)
        self.assertIn("PetShowcase(\n                                    imageRes = selected.image,", screen)

    def test_live_cat_respects_energy_saving_and_system_animations(self):
        showcase = read(PET_UI / "CatShowcase.kt")
        self.assertIn("remember(context) { AnimationSettings.init(context) }", showcase)
        self.assertIn("val saving by AnimationSettings.saving.collectAsState()", showcase)
        self.assertIn("val animate = active && !saving && !systemAnimationsOff()", showcase,
                      "кот на экране питомца снова игнорирует экономный режим")
        sprite = read(PET_UI / "CatSprite.kt")
        self.assertIn("repeatOnLifecycle(Lifecycle.State.RESUMED)", sprite, "кадры должны стоять в фоне")
        self.assertIn("ANIMATOR_DURATION_SCALE", sprite, "системное «убрать анимации» не учитывается")
        roaming = read(PET_UI / "CatRoamingPet.kt")
        self.assertIn("if (!enabled || systemAnimationsOff()) return", roaming)
        self.assertIn("owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED)", roaming)
        # Пока кота нет на экране, спрайты не читаются из assets.
        self.assertIn("if (!visitRequested) return", roaming)
        self.assertIn("val assets = rememberCatAssets() ?: return", roaming)

    def test_drawing_does_not_recompose_the_screen(self):
        sprite = read(PET_UI / "CatSprite.kt")
        self.assertIn("mutableLongStateOf", sprite, "кадр должен идти через счётчик, а не через состояние композиции")
        self.assertIn("player.frame.longValue = now", sprite)
        self.assertIn("Canvas(modifier)", sprite)
        self.assertLessEqual(sprite.count("player.clipId = "), 0, "клип меняется только через play()")
        self.assertIn("fun play(id: String)", sprite)
        self.assertIn("@Synchronized", read(PET_UI / "CatAssets.kt"), "загрузка спрайтов должна быть потокобезопасной")


class PetCatResources(unittest.TestCase):
    def test_icon_is_the_skeleton_cat_and_the_old_png_is_gone(self):
        self.assertTrue(ICON_WEBP.is_file(), "иконка-кадр кота пропала")
        w, h = webp_size(ICON_WEBP)
        self.assertEqual((w, h), (512, 512), "иконка кота должна быть квадратной 512×512")
        self.assertFalse(ICON_PNG.exists(), "старый мультяшный png вернулся: дубликат ресурса сломает сборку")

    def test_captions_exist_in_both_languages(self):
        ru = string_names(RES / "values/strings.xml")
        en = string_names(RES / "values-en/strings.xml")
        for name in ("pet_cat_stroke", "pet_cat_wave", "pet_cat_knock", "pet_cat_jump", "pet_cat_yarn",
                     "pet_cat_groom", "pet_cat_stretch", "pet_cat_spin", "pet_cat_walk", "pet_cat_sleep",
                     "pet_cat_dances", "pet_cat_toctoc", "pet_cat_michico", "pet_cat_tecktonik",
                     "pet_cat_nohands", "pet_cat_jingle", "pet_cat_shoulders", "pet_cat_crab"):
            self.assertIn(name, ru, f"values/strings.xml: нет {name}")
            self.assertIn(name, en, f"values-en/strings.xml: нет {name}")
        # Подписи не лежат отдельным файлом: AGENTS.md п. 13 требует общий strings.xml.
        self.assertFalse((RES / "values/strings_pet_cat.xml").exists())
        self.assertFalse((RES / "values-en/strings_pet_cat.xml").exists())

    def test_contract_is_wired_into_release_build_and_core_check(self):
        workflow = read(ROOT / ".github/workflows/build-release.yml")
        self.assertIn("python3 scripts/ci/check-pet-cat.py", workflow)
        core = read(ROOT / "scripts/ci/ci-core-check.sh")
        self.assertIn("python3 scripts/ci/check-pet-cat.py", core)


if __name__ == "__main__":
    unittest.main(verbosity=2)
