#!/usr/bin/env python3
"""Своё имя питомцу — с третьего ранга (задача 35).

Владелец 2026-12-24: «Питомцу можно ставить имя если у тебя есть третий ранг
или выше. Доработай это и выпусти предрелиз чтобы можно было проверить».

Контракт держит три обещания:
  1) имя питомцу можно задать, изменить и убрать;
  2) право на имя — с третьего ранга «Круг друзей», и проверяется оно не только
     в экране, но и в хранилище;
  3) имя видно там, где питомец показывается, и хранится только на устройстве.
"""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / "android-app/app/src/main/java/com/vladimir/messenger"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


class PetNameContractTest(unittest.TestCase):
    POLICY = MAIN / "data/pet/PetNamePolicy.kt"
    STORE = MAIN / "data/pet/PetProgressStore.kt"
    CAPABILITY = MAIN / "data/rank/FeatureRankPolicy.kt"
    SUMMARY = MAIN / "data/rank/RankFeatureSummary.kt"
    SCREEN = MAIN / "ui/screens/settings/PetScreen.kt"
    OVERLAY = MAIN / "ui/components/PetCompanionOverlay.kt"
    TEST = ROOT / "android-app/app/src/test/java/com/vladimir/messenger/data/pet/PetNamePolicyTest.kt"

    def test_naming_opens_from_the_third_rank(self):
        policy = read(self.POLICY)
        self.assertIn("RankCapability.PET_NAME", policy)
        capability = read(self.CAPABILITY)
        self.assertIn("PET_NAME(3)", capability)
        summary = read(self.SUMMARY)
        self.assertIn('RankCapability.PET_NAME -> "Своё имя питомцу"', summary)
        # Право проверяется не только на экране: хранилище само откажет.
        store = read(self.STORE)
        self.assertIn("if (!PetNamePolicy.canNamePet(qualified)) return false", store)
        # До третьего ранга вместо кнопки — честное пояснение.
        screen = read(self.SCREEN)
        self.assertIn("R.string.pet_name_rank_hint", screen)

    def test_name_can_be_set_changed_and_removed(self):
        store = read(self.STORE)
        self.assertIn("fun setPetName(context: Context, raw: String): Boolean", store)
        self.assertIn("fun clearPetName(context: Context)", store)
        self.assertIn("val petName: String", store)
        screen = read(self.SCREEN)
        self.assertIn("R.string.pet_name_set", screen)
        self.assertIn("R.string.pet_name_change", screen)
        self.assertIn("R.string.pet_name_clear", screen)
        # Имя чистится и ограничивается по длине в одном месте.
        policy = read(self.POLICY)
        self.assertIn("const val MAX_NAME_CHARS = 24", policy)
        self.assertIn("fun clean(raw: String?): String", policy)
        # Правила закрыты JVM-тестами.
        self.assertTrue(self.TEST.exists())
        tests = read(self.TEST)
        self.assertIn("fun namingOpensFromTheThirdRank()", tests)
        self.assertIn("fun nameIsTrimmedCollapsedAndShortened()", tests)

    def test_name_is_shown_where_the_pet_is_shown(self):
        screen = read(self.SCREEN)
        # Своё имя заменяет стандартное, а стандартное не теряется.
        self.assertIn("progress.petName.ifEmpty { defaultName }", screen)
        self.assertIn("R.string.pet_name_default_is", screen)
        overlay = read(self.OVERLAY)
        self.assertIn("petName: String", overlay)
        self.assertIn("petName = progress.petName", overlay)

    def test_name_dialog_opens_at_once_without_scrolling(self):
        # Владелец 2026-12-24: «Нажимаю на дать имя и окно с полем смены имени
        # появляется если только когда прокручиваешь экран вниз». Причина: окно
        # стояло последней строкой LazyColumn, а ленивый список не создаёт
        # невидимые строки. Окно обязано жить поверх экрана.
        screen = read(self.SCREEN)
        self.assertIn("if (nameDialog) {", screen)
        self.assertNotRegex(
            screen,
            r'item\s*\{\s*if \(nameDialog\)',
            "окно ввода имени снова попало строкой в ленивый список",
        )
        # «Готово» на клавиатуре сохраняет имя, как и кнопка.
        self.assertIn("ImeAction.Done", screen)
        self.assertIn("onDone = { if (PetNamePolicy.isValid(draft)) onSave(draft) }", screen)

    def test_strings_exist_in_both_languages(self):
        ru = read(ROOT / "android-app/app/src/main/res/values/strings.xml")
        en = read(ROOT / "android-app/app/src/main/res/values-en/strings.xml")
        for name in ("pet_name_title", "pet_name_placeholder", "pet_name_hint", "pet_name_set",
                     "pet_name_change", "pet_name_clear", "pet_name_default_is", "pet_name_rank_hint"):
            self.assertIn(f'name="{name}"', ru, name)
            self.assertIn(f'name="{name}"', en, name)

    def test_contract_is_wired_into_release_build(self):
        workflow = read(ROOT / ".github/workflows/build-release.yml")
        self.assertIn("python3 scripts/ci/check-pet-name.py", workflow)


if __name__ == "__main__":
    unittest.main(verbosity=2)
