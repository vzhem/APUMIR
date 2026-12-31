#!/usr/bin/env python3
"""Контракт экономии движения (аудит анимаций 2026-12-31, задача 87).

Что защищаем. Присланный патч оптимизации анимаций проверен по исходникам и
внедрён; проверки держат его признаки на месте, чтобы они не откатились молча:

  1) видеосообщение-кружок не создаёт ExoPlayer до тапа (только постер), а после
     конца ролика возвращается в 220 dp; долгое нажатие по-прежнему открывает меню;
  2) webm-стикер идёт со скоростью исходного видео (пауза = длительность / кадры),
     кадры лежат в LRU по байтам, извлечений не больше двух, кадр уменьшается
     на стороне декодера (API 27+);
  3) декоративные фазы тикают по общим часам DecorClock (30 Гц), а не на частоте
     экрана; системный выключатель «убрать анимации» учитывается;
  4) экономный режим (батарея, Battery Saver, перегрев) действует только при
     autoSaving=true; настройки выбора не перезаписываются;
  5) прогресс истории, угол спиннера, вспышка отправки и часы AR-фильтра читаются
     на этапах рисования/размещения, а не в композиции; часы фильтра стоят в фоне.

Запуск: python3 scripts/ci/check-motion-energy.py
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
COMPONENTS = ROOT / "android-app/app/src/main/java/com/vladimir/messenger/ui/components"
MOTION = ROOT / "android-app/app/src/main/java/com/vladimir/messenger/ui/motion"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


def code_only(text: str) -> str:
    """Убрать комментарии: проверяем код, а не пояснения к нему."""
    text = re.sub(r"/\*.*?\*/", "", text, flags=re.S)
    return "\n".join(re.sub(r"(^|\s)//.*$", "", line) for line in text.splitlines())


class MotionEnergyContract(unittest.TestCase):
    # ---- 1. видеосообщение: плеер только по тапу -------------------------
    def test_video_note_creates_player_only_after_tap(self):
        note = code_only(read(COMPONENTS / "VideoNoteBubble.kt"))
        entry = note[note.index("fun VideoNoteBubble("):]
        entry = entry[: entry.index("private fun VideoNotePlayOverlay(")]
        self.assertNotIn("ExoPlayer.Builder", entry,
                         "ExoPlayer не должен создаваться до тапа")
        self.assertIn("var armed by remember(", entry)
        self.assertIn("if (armed) {", entry)
        self.assertIn("VideoNotePlayback(", entry)
        self.assertIn("targetValue = if (armed) 300.dp else 220.dp", entry,
                      "кружок возвращается в 220 dp")
        self.assertIn("onClick = { armed = true }", entry)
        self.assertIn("onLongClick = { onLongPress?.invoke() }", entry,
                      "долгое нажатие открывает меню и на постере")
        playback = note[note.index("private fun VideoNotePlayback("):]
        self.assertIn("ExoPlayer.Builder(context).build()", playback)
        self.assertIn("if (playbackState == Player.STATE_ENDED) finished()", playback,
                      "ролик проигрывается один раз и отпускает плеер")
        self.assertIn("onFinished = { armed = false }", entry)
        poster = note[note.index("private val videoNotePosters"):note.index("fun VideoNoteBubble(")]
        self.assertIn("LruCache<String, Bitmap>(8 * 1024)", poster,
                      "постеры в LRU по КиБ: без открытых декодеров")
        self.assertNotIn("var expanded by remember", note)

    # ---- 2. webm-стикер: скорость исходника и LRU ------------------------
    def test_webm_stickers_play_at_source_speed_and_cache_by_bytes(self):
        sticker = code_only(read(COMPONENTS / "StickerAnimated.kt"))
        timing = code_only(read(COMPONENTS / "StickerTiming.kt"))
        self.assertIn("internal fun stickerFrameCount(durationMs: Long): Int", timing)
        self.assertIn(
            "(durationMs / frameCount.coerceAtLeast(1)).coerceAtLeast(STICKER_FRAME_DELAY_MS)",
            timing,
            "пауза = длительность / кадры — иначе стикер ускорен",
        )
        self.assertIn("StickerClip(frames, stickerFrameDelayMs(durationMs, frames.size))", sticker)
        self.assertIn("LruCache<String, StickerClip>", sticker)
        self.assertIn("it.allocationByteCount", sticker)
        self.assertIn("Semaphore(2)", sticker)
        self.assertIn("getScaledFrameAtTime(", sticker)
        self.assertIn("Build.VERSION.SDK_INT >= 27", sticker)
        self.assertIn("DecorClock.delayToNextTick(SystemClock.uptimeMillis(), shown.frameDelayMs)",
                      sticker)
        self.assertIn("override fun DrawScope.onDraw()", sticker,
                      "смена кадра рисует слой, без рекомпозиции")
        self.assertNotIn("STICKER_FRAME_DELAY_MS = 90L", sticker)

    # ---- 3. декорации: общие часы 30 Гц ----------------------------------
    def test_decorations_tick_on_one_shared_grid(self):
        decor = code_only(read(MOTION / "DecorClock.kt"))
        self.assertIn("const val FRAME_MS = 33L", decor)
        self.assertIn("fun phase(nowMs: Long, durationMs: Int): Float", decor)
        self.assertIn("fun delayToNextTick(nowMs: Long, interval: Long = FRAME_MS): Long", decor)
        motion = code_only(read(MOTION / "AnimationSettings.kt"))
        phase = motion[motion.index("internal fun decorativePhaseState("):]
        self.assertIn("DecorClock.phase(SystemClock.uptimeMillis(), durationMs)", phase)
        self.assertIn("delay(DecorClock.delayToNextTick(SystemClock.uptimeMillis()))", phase)
        self.assertIn("coroutineContext[MotionDurationScale]?.scaleFactor == 0f", phase,
                      "системное «убрать анимации» учитывается")
        self.assertIn("phase.floatValue = rest", phase)
        self.assertNotIn("rememberInfiniteTransition", phase,
                         "у декораций больше нет своей бесконечной анимации")

    # ---- 4. экономный режим: только по согласию --------------------------
    def test_automatic_saving_is_opt_in_and_covers_battery_saver_and_heat(self):
        motion = code_only(read(MOTION / "AnimationSettings.kt"))
        prefs = code_only(read(MOTION / "AnimationPreferences.kt"))
        self.assertIn(
            "autoSaving && (powerSave || thermalHot ||\n"
            "            (batteryPercent != null && batteryPercent >= 0 && batteryPercent < batteryThreshold))",
            prefs,
            "без autoSaving системные сигналы ничего не меняют",
        )
        self.assertIn("fun effective(batteryPercent: Int?, powerSave: Boolean = false, thermalHot: Boolean = false)", prefs)
        self.assertIn("ACTION_POWER_SAVE_MODE_CHANGED", motion)
        self.assertIn("PowerManager.THERMAL_STATUS_SEVERE", motion)
        self.assertIn("Build.VERSION.SDK_INT >= 29 && power != null", motion)
        self.assertIn("val saving = savingMutable.asStateFlow()", motion)
        self.assertIn("effectiveMutable.value = mutable.value.effective(batteryPercent, powerSave, thermalHot)", motion)
        card = code_only(read(ROOT / "android-app/app/src/main/java/com/vladimir/messenger/ui/screens/settings/AnimationSettingsCard.kt"))
        self.assertIn("val saving by AnimationSettings.saving.collectAsStateWithLifecycle()", card)
        self.assertIn("if (saving) {", card)
        for name in ("PetCompanionOverlay.kt", "PetCharacterArtwork.kt"):
            pet = code_only(read(COMPONENTS / name))
            self.assertIn("val saving by AnimationSettings.saving.collectAsState()", pet, name)
            self.assertIn("saving", pet, name)
        self.assertIn("!saving", code_only(read(COMPONENTS / "PetCompanionOverlay.kt")),
                      "оверлей питомца молчит в экономном режиме")

    # ---- 5. чтение на этапах рисования, а не в композиции ----------------
    def test_frame_values_are_read_while_drawing_or_placing(self):
        stories = code_only(read(COMPONENTS / "Stories.kt"))
        bar = stories[stories.index("Box(Modifier.fillMaxSize().drawBehind {"):]
        bar = bar[: bar.index("Row(Modifier.fillMaxWidth().padding(top = 8.dp)")]
        self.assertIn("drawBehind {", bar)
        self.assertIn("val fraction = if (i < index) 1f else if (i == index) progress else 0f", bar)
        self.assertIn("layoutDirection == LayoutDirection.Rtl", bar)
        self.assertNotIn("fillMaxWidth(fraction)", stories)

        spinner = code_only(read(COMPONENTS / "ApuPremiumParts.kt"))
        spinner = spinner[spinner.index("fun ApuPremiumSpinner("):]
        self.assertIn("val angleState: State<Float> =", spinner)
        self.assertIn("val angle = angleState.value", spinner)
        self.assertIn("Canvas(modifier = modifier) {", spinner)

        glow = code_only(read(COMPONENTS / "ChatSendGlow.kt"))
        self.assertIn("derivedStateOf { glow.value > 0f }", glow)
        self.assertIn("drawBehind {", glow)
        self.assertIn("val alpha = glow.value", glow)

        face = code_only(read(COMPONENTS / "StoryFaceOverlay.kt"))
        clock = face[face.index("private fun rememberFaceClockMs()"):]
        self.assertIn("repeatOnLifecycle(Lifecycle.State.RESUMED)", clock,
                      "часы AR-фильтра стоят в фоне")
        self.assertIn("delay(DecorClock.delayToNextTick(SystemClock.uptimeMillis()))", clock)
        self.assertNotIn("withFrameMillis", face)

        pet = code_only(read(COMPONENTS / "PetCharacterArtwork.kt"))
        self.assertIn("motion: () -> Float = { 0f }", pet)
        self.assertIn("offset { IntOffset(translation.value.roundToPx(), 0) }", pet)
        self.assertIn("val step = if (walking) motion() else 0f", pet)
        overlay = code_only(read(COMPONENTS / "PetCompanionOverlay.kt"))
        self.assertIn("x: State<Dp>", overlay)
        self.assertIn(".offset { IntOffset(x.value.roundToPx(), y.value.roundToPx()) }", overlay)


if __name__ == "__main__":
    unittest.main(verbosity=2)
