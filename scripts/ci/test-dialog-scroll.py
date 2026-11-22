#!/usr/bin/env python3
"""Проверки сторожа `check-dialog-scroll.py` на искусственных файлах.

Сторож существует потому, что одна и та же ошибка («прокрутка внутри
прокрутки») уже трижды доходила до телефона. Сам сторож без проверки — это
ещё один шанс пропустить её четвёртый раз, поэтому оба правила проверяются
на маленьких файлах: плохой обязан быть красным, хороший — зелёным.

Запуск:
    python3 scripts/ci/test-dialog-scroll.py
Код возврата: 0 — сторож работает как заявлено, 1 — расхождение.
"""
from __future__ import annotations

import importlib.util
import sys
import tempfile
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent


def load_checker():
    spec = importlib.util.spec_from_file_location("dialog_scroll", HERE / "check-dialog-scroll.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


CHECKER = load_checker()

BAD_IN_DIALOG = """
@Composable fun Dialog() {
    ApuSettingsDialog(text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            Text("x")
        }
    })
}
"""

GOOD_IN_DIALOG = """
@Composable fun Dialog() {
    ApuSettingsDialog(text = {
        Column(Modifier.fillMaxWidth()) {
            Column(Modifier.heightIn(max = 120.dp).verticalScroll(rememberScrollState())) { Text("x") }
        }
    })
}
"""

NESTED_LIST = """
@Composable fun Screen() {
    LazyColumn {
        item {
            LazyColumn { item { Text("x") } }
        }
    }
}
"""

NESTED_LIST_BOUNDED = """
@Composable fun Screen() {
    LazyColumn {
        item {
            LazyColumn(Modifier.heightIn(max = 240.dp)) { item { Text("x") } }
        }
    }
}
"""

MENTION_IN_COMMENT = """
// Внутри ApuSettingsDialog нельзя навешивать verticalScroll на тело.
@Composable fun Dialog() {
    ApuSettingsDialog(text = { Column { Text("x") } })
}
"""


class DialogScrollGuardTests(unittest.TestCase):
    def check(self, source: str):
        directory = Path(tempfile.mkdtemp(dir=CHECKER.ROOT))
        path = directory / "Sample.kt"
        path.write_text(source, encoding="utf-8")
        try:
            # Относительный путь нужен потому, что сообщения печатают путь от корня.
            return CHECKER.find_violations(path) + CHECKER.nested_scroll_problems(path)
        finally:
            path.unlink()
            directory.rmdir()

    def test_nested_scroll_in_scrolling_dialog_is_reported(self):
        self.assertTrue(self.check(BAD_IN_DIALOG), "вложенная прокрутка в диалоге не найдена")

    def test_bounded_scroll_in_dialog_is_allowed(self):
        self.assertEqual([], self.check(GOOD_IN_DIALOG))

    def test_nested_list_without_height_is_reported(self):
        problems = self.check(NESTED_LIST)
        self.assertEqual(1, len(problems), problems)
        self.assertIn("LazyColumn", problems[0])

    def test_nested_list_with_finite_height_is_allowed(self):
        # Регрессия: высота в аргументах внешнего вызова тоже конечна.
        self.assertEqual([], self.check(NESTED_LIST_BOUNDED))

    def test_comment_mention_is_not_a_violation(self):
        self.assertEqual([], self.check(MENTION_IN_COMMENT))


if __name__ == "__main__":
    sys.exit(0 if unittest.main(verbosity=2, exit=False).result.wasSuccessful() else 1)
