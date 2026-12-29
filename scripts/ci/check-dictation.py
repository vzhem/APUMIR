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
    BUTTON = MAIN / "ui/components/DictationButton.kt"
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

    def test_the_button_opens_from_the_third_rank(self):
        # Владелец 2026-12-24: «Сделай чтобы эта функция работала с третьего
        # ранга диктовка текста голосом».
        button = read(self.BUTTON)
        self.assertIn("FeatureRankPolicy.isAllowed(", button)
        self.assertIn("RankCapability.DICTATION", button)
        self.assertIn("ReferralRankStore.qualifiedDirectCount(appContext)", button)
        policy = read(MAIN / "data/rank/FeatureRankPolicy.kt")
        self.assertIn("DICTATION(3)", policy)
        summary = read(MAIN / "data/rank/RankFeatureSummary.kt")
        self.assertIn('RankCapability.DICTATION -> "Диктовка текста голосом"', summary)

    def test_the_button_is_shared_and_types_into_the_input(self):
        # Распознанное дописывается в поле, а не живёт отдельно.
        button = read(self.BUTTON)
        self.assertIn("prefix = value.trimEnd()", button)
        self.assertIn("onValueChange(joined)", button)
        # Уход с экрана останавливает микрофон.
        self.assertIn("onDispose { VoiceDictation.stop() }", button)
        bar = read(self.INPUT_BAR)
        self.assertIn("DictationButton(", bar)
        # Задача 53 (2026-12-29): диктовка есть и в Избранном (своём чате) —
        # гард !isSelfChat вокруг кнопки диктовки убран намеренно (тот же
        # гард вокруг медиа-кнопки из задачи 55 — другое, не диктовка).
        self.assertNotIn(
            "if (!isSelfChat) {\n                com.vladimir.messenger.ui.components.DictationButton(",
            bar,
        )

    def test_dictation_works_in_groups_and_channels_too(self):
        # Владелец 2026-12-24: «Также сделай эту функцию для групп и каналов».
        field = read(MAIN / "ui/components/ApuBubbleField.kt")
        self.assertIn("dictation: Boolean = false", field)
        self.assertIn("trailingIcon = if (dictation)", field)
        group = read(MAIN / "ui/screens/groups/GroupChatScreen.kt")
        self.assertIn("dictation = true", group)
        channel = read(MAIN / "ui/screens/channels/ChannelScreen.kt")
        self.assertIn("dictation = true", channel)

    def test_dictation_and_voice_recording_do_not_fight_for_the_microphone(self):
        bar = read(self.INPUT_BAR)
        # Кнопка диктовки молчит, пока идёт запись голосового, и наоборот.
        self.assertIn("!voice.recording && !voice.processing", bar)
        self.assertIn("dictationState == ", bar)
        self.assertIn("VoiceDictation.State.Idle", bar)

    def test_failures_explain_themselves(self):
        button = read(self.BUTTON)
        self.assertIn("dictation_model_needed", button)
        self.assertIn("dictation_mic_error", button)
        self.assertIn("dictation_error", button)
        ru = read(ROOT / "android-app/app/src/main/res/values/strings.xml")
        en = read(ROOT / "android-app/app/src/main/res/values-en/strings.xml")
        for name in ("dictation_start", "dictation_stop", "dictation_model_needed",
                     "dictation_mic_error", "dictation_error"):
            self.assertIn('name="' + name + '"', ru)
            self.assertIn('name="' + name + '"', en)

    def test_chat_search_has_one_label_and_a_clear_field(self):
        # Владелец 2026-12-24 (скриншот группы): «"поиск в чате" пишется
        # дважды и поле какое-то не выделенное».
        search = read(MAIN / "ui/components/ChatSearchField.kt")
        # Подпись одна — только внутри поля, второго текста над полем нет.
        self.assertEqual(1, search.count("R.string.chat_search_in_chat"))
        # Поле выделено: светлый пузырь с золотой кромкой.
        self.assertIn(".apuBubbleSurface(", search)
        self.assertIn(".apuPremiumThread(", search)
        # Все три чата ищут через одно поле, без старого ApuFormTextField.
        for path in ("ui/screens/groups/GroupChatScreen.kt",
                     "ui/screens/channels/ChannelScreen.kt",
                     "ui/screens/chat/ChatDetailScreen.kt"):
            screen = read(MAIN / path)
            self.assertIn("ChatSearchField(", screen)
            self.assertNotIn("chat_search_in_chat", screen)

    def test_contract_is_wired_into_release_build(self):
        workflow = read(ROOT / ".github/workflows/build-release.yml")
        self.assertIn("python3 scripts/ci/check-dictation.py", workflow)


if __name__ == "__main__":
    unittest.main(verbosity=2)
