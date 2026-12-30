#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Заголовки прямо на обоях обязаны следовать теме (обратная сторона пузырных чернил).

Задача 70 (владелец, тёмная тема): на экране «Поддержать разработчика»
заголовки секций («Зачем нужны…», «Способы перевода») не читались — чёрный
текст на тёмных обоях. Причина: `SectionTitle` не задавал цвет, а прозрачный
Scaffold подставляет чёрный LocalContentColor. Пузырные чернила
(HintBubbleTextColor и т.п.) здесь тоже не подходят: они всегда тёмные,
потому что посчитаны под светлый пузырь.

Правило этого контракта уже, чем у check-bubble-ink.py: помощник заголовка
(*SectionTitle*) в файле экрана на обоях (ChatWallpaper), который сам рисует
Text, обязан задавать теме color=. Делегирующие однострочники к фирменным
компонентам с собственными цветами (SettingsSectionTitle -> чип) не трогаем:
в их теле нет Text(.

Запуск: `python3 scripts/ci/check-wallpaper-titles.py`; код возврата 0 — контракт цел.
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
UI = ROOT / "android-app/app/src/main/java/com/vladimir/messenger/ui"

SECTION_TITLE = re.compile(r"fun\s+\w*SectionTitle\w*\s*\(")


def function_head(text: str, start: int, limit: int = 900) -> str:
    """Тело функции грубо: от сигнатуры до следующей функции или лимита."""
    tail = text[start:start + limit]
    nxt = re.search(r"\n(?:private |internal |public )?(?:suspend )?fun\s", tail[10:])
    return tail[:nxt.start() + 10] if nxt else tail


class WallpaperTitlesTest(unittest.TestCase):

    def test_wallpaper_section_titles_set_theme_color(self):
        offenders = []
        for path in sorted(UI.rglob("*.kt")):
            text = path.read_text(errors="ignore")
            if "ChatWallpaper()" not in text:
                continue
            for match in SECTION_TITLE.finditer(text):
                head = function_head(text, match.start())
                if "Text(" not in head:
                    continue  # делегирующий однострочник к фирменному компоненту
                after_text = head.split("Text(", 1)[1]
                if "color" not in after_text:
                    line = text[:match.start()].count("\n") + 1
                    offenders.append(f"{path.relative_to(UI)}:{line}")
        self.assertEqual(
            offenders, [],
            "Заголовки на обоях без явного цвета темы (на тёмной теме невидимы): "
            + ", ".join(offenders),
        )


if __name__ == "__main__":
    unittest.main(verbosity=2)
