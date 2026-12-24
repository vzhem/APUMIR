#!/usr/bin/env python3
"""Контракт диктовки текста для VIP.

Владелец 2026-12-24: «Нужно добавить функцию для ВИП пользователей чтобы они
могли как в телеграм говорить в микрофон и текст набирался бы сам в сообщение».

Диктовка целиком на телефоне: тот же Vosk, что расшифровывает голосовые
(`VoiceTranscriber`), живой PCM-поток с микрофона (`AudioRecord`) и потоковый
распознаватель — частичные результаты обновляют поле ввода прямо во время
речи. Кнопка живёт в панели ввода личного чата и видна только VIP.

Запуск: python3 scripts/ci/check-dictation.py
Код возврата: 0 — в порядке, 1 — нарушение.
"""
import re
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / "android-app/app/src/main/java/com/vladimir/messenger"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


class DictationContractTest(unittest.TestCase):
    DICTATION = MAIN / "data/voice/VoiceDictation.kt"
    INPUT_BAR = MAIN / "ui/screens/chat/ChatInputBar.kt"
    TRANSCRIBER = MAIN / "data/voice/VoiceTranscriber.kt"

    def test_dictation_reuses_the_on_device_engine(self):
        source = read(self.DICTATION)
        # Тот же движок и та же модель, что у расшифровки голосовых.
        self.assertIn("VoiceTranscriber.loadModel(appContext)", source)
        self.assertIn("Recognizer(model, SAMPLE_RATE.toFloat())", source)
        # Звук — живой PCM-поток с микрофона, ничего не пишется наружу.
        self.assertIn("AudioFormat.ENCODING_PCM_16BIT", source)
        self.assertIn("MediaRecorder.AudioSource.MIC", source)
        # Частичные результаты — «текст набирается сам».
        self.assertIn("recognizer.partialResult", source)
        self.assertIn("recognizer.acceptWaveForm", source)
        self.assertIn("recognizer.finalResult", source)
        # Потолок диктовки есть: две минуты, микрофон не течёт вечно.
        self.assertIn("MAX_MS = 2 * 60 * 1000L", source)

    def test_the_button_is_for_vip_only_and_types_into_the_input(self):
        bar = read(self.INPUT_BAR)
        self.assertIn("if (isVip && !isSelfChat) {", bar)
        self.assertIn("PeerRankStore.isVipRank(", bar)
        self.assertIn("ReferralRankStore.qualifiedDirectCount(appContext)", bar)
        # Распознанное дописывается в поле, а не живёт отдельно.
        self.assertIn("inputState.edit { replace(0, length, joined) }", bar)
        self.assertIn("dictationPrefix = inputState.text.toString().trimEnd()", bar)
        # Уход из чата останавливает микрофон.
        self.assertIn("onDispose { VoiceDictation.stop() }", bar)

    def test_dictation_and_voice_recording_do_not_fight_for_the_microphone(self):
        bar = read(self.INPUT_BAR)
        # Кнопка диктовки молчит, пока идёт запись голосового, и наоборот.
        self.assertIn("!voice.recording && !voice.processing", bar)
        self.assertIn("dictationState == VoiceDictation.State.Idle", bar)

    def test_failures_explain_themselves(self):
        bar = read(self.INPUT_BAR)
        self.assertIn("dictation_model_needed", bar)
        self.assertIn("dictation_mic_error", bar)
        self.assertIn("dictation_error", bar)
        ru = read(ROOT / "android-app/app/src/main/res/values/strings.xml")
        en = read(ROOT / "android-app/app/src/main/res/values-en/strings.xml")
        for name in ("dictation_start", "dictation_stop", "dictation_model_needed",
                     "dictation_mic_error", "dictation_error"):
            self.assertIn('name="' + name + '"', ru)
            self.assertIn('name="' + name + '"', en)

    def test_contract_is_wired_into_release_build(self):
        workflow = read(ROOT / ".github/workflows/build-release.yml")
        self.assertIn("python3 scripts/ci/check-dictation.py", workflow)


if __name__ == "__main__":
    unittest.main(verbosity=2)
