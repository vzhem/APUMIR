#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Заголовки прямо на обоях обязаны следовать теме (обратная сторона пузырных чернил).

Задача 70 (владелец, тёмная тема): на экране «Поддержать разработчика»
заголовки секций («Зачем нужны…», «Способы перевода») не читались — чёрный
текст на тёмных обоях. Причина: `SectionTitle` не задавал цвет, а прозрачный
Scaffold подставляет чёрный LocalContentColor. Пузырные чернила
(HintBubbleTextColor и т.п.) здесь тоже не подходят: они всегда тёмные,
потому что посчитаны под светлый пузырь.

Задача 72 (тот же владелец, возвращение): аудит задачи 70 смотрел только
помощников *SectionTitle* и пропустил остальные «голые» тексты на обоях —
вкладки «Медиа»/«Файлы» страницы группы («Медиа пока нет», название файла
в списке) тоже были чёрными на тёмной теме. Поэтому контракт расширен:
в файлах экранов на обоях (ChatWallpaper) и в телах, которые живут на
обоях страницы группы (EXTRA_SCOPE), любой Text без явного color= обязан
лежать внутри контейнера, который сам даёт чернила (карточка/пузырь/
диалог/кнопка/чип — см. SAFE_*), иначе на тёмной теме он невидим.

Помощники, чьи тексты получают чернила от места вызова (все вызовы
проверены руками), перечислены в ALLOWED_FUNCS с причиной; добавлять
туда новые — только после проверки всех мест вызова.

Запуск: `python3 scripts/ci/check-wallpaper-titles.py`; код возврата 0 — контракт цел.
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
UI = ROOT / "android-app/app/src/main/java/com/vladimir/messenger/ui"

SECTION_TITLE = re.compile(r"fun\s+\w*SectionTitle\w*\s*\(")

# Контейнеры, которые сами задают LocalContentColor своим детям.
SAFE_CONTAINERS = {
    "ApuBubble", "ApuBubbleCard", "ApuHeaderBubble", "ApuHeaderIconBubble",
    "HintBubble", "ApuSettingsCard", "SettingsCard", "Card", "Surface",
    "AlertDialog", "ApuSettingsDialog", "ApuPremiumDialog", "Dialog",
    "ModalBottomSheet", "DropdownMenu", "DropdownMenuItem",
    "Button", "TextButton", "OutlinedButton", "FilledTonalButton",
    "ElevatedButton", "ApuPremiumContentButton", "ApuDiagnosticsActionButton",
    "ApuPremiumButton", "TopAppBar", "CenterAlignedTopAppBar", "SmallTopAppBar",
    "FilterChip", "AssistChip", "SuggestionChip", "InputChip", "Chip",
    "NavigationBar", "NavigationRail", "Tab", "TabRow", "ListItem",
    "ApuBubbleField", "ApuFormTextField", "TextField", "OutlinedTextField",
    "ApuSearchField",
}
# Scaffold намеренно НЕ здесь: прозрачный Scaffold на обоях даёт чёрный цвет.

# Файлы без своего ChatWallpaper(), но чьё тело живёт на обоях
# (вкладки страницы группы, экран настроек на фоне профиля).
EXTRA_SCOPE = {
    "MediaLibraryScreen.kt",      # вкладки «Медиа»/«Файлы» страницы группы
    "SettingsScreen.kt",          # фон профиля + SettingsCard-обёртка
    "GroupAdminTabs.kt",          # вкладки страницы группы
    "GroupAdminMembersTab.kt",
    "GroupStatisticsTab.kt",
}

# Помощники, которым чернила даёт место вызова (проверено по всем вызовам).
ALLOWED_FUNCS = {
    ("RankBenefitsScreen.kt", "IconTitleRow"): "все вызовы внутри ApuSettingsCard",
    ("AddContactScreen.kt", "ApuAddContactSectionHeader"): "вызов внутри ApuBubble",
    ("GroupStatisticsTab.kt", "StatisticsRankRow"): "вызовы внутри ApuBubble",
    ("GroupStatisticsTab.kt", "StatisticsSummary"): "вызовы внутри ApuBubble",
    ("InputPanelDialog.kt", "SectionPill"): "эмодзи-иконка раздела, цвет не нужен",
    ("InputPanelDialog.kt", "SubPillRow"): "эмодзи-иконка подраздела, цвет не нужен",
}

TEXT_CALL = re.compile(r"\bText\s*\(")
FUN_DECL = re.compile(r"\bfun\s+([A-Za-z_][A-Za-z0-9_]*)")
COLOR_ARG = re.compile(r"(?<![A-Za-z0-9_.])color\s*=")


def function_head(text: str, start: int, limit: int = 900) -> str:
    """Тело функции грубо: от сигнатуры до следующей функции или лимита."""
    tail = text[start:start + limit]
    nxt = re.search(r"\n(?:private |internal |public )?(?:suspend )?fun\s", tail[10:])
    return tail[:nxt.start() + 10] if nxt else tail


def clean(src: str) -> str:
    """Стирает комментарии и содержимое строк, сохраняя позиции и переводы строк."""
    out = list(src)
    i, n = 0, len(src)
    while i < n:
        if src.startswith("//", i):
            j = src.find("\n", i)
            j = n if j < 0 else j
            for k in range(i, j):
                out[k] = " "
            i = j
            continue
        if src.startswith("/*", i):
            j = src.find("*/", i + 2)
            j = n if j < 0 else j + 2
            for k in range(i, j):
                if out[k] != "\n":
                    out[k] = " "
            i = j
            continue
        if src.startswith('"""', i):
            j = src.find('"""', i + 3)
            j = n if j < 0 else j + 3
            for k in range(i, j):
                if out[k] != "\n":
                    out[k] = " "
            i = j
            continue
        if src[i] in "\"'":
            quote = src[i]
            j = i + 1
            while j < n and src[j] != quote:
                if src[j] == "\\":
                    j += 1
                j += 1
            for k in range(i, min(j + 1, n)):
                if out[k] != "\n":
                    out[k] = " "
            i = j + 1
            continue
        i += 1
    return "".join(out)


def matching(src: str, open_idx: int, opener: str, closer: str) -> int:
    depth = 0
    for j in range(open_idx, len(src)):
        if src[j] == opener:
            depth += 1
        elif src[j] == closer:
            depth -= 1
            if depth == 0:
                return j
    return len(src) - 1


def word_before(src: str, idx: int) -> str:
    """Идентификатор (возможно с точками), заканчивающийся прямо перед idx."""
    i = idx - 1
    while i >= 0 and src[i] in " \t\n\r":
        i -= 1
    end = i + 1
    while i >= 0 and (src[i].isalnum() or src[i] in "_."):
        i -= 1
    return src[i + 1:end].split(".")[-1] if end > i + 1 else ""


def call_before_brace(src: str, brace_idx: int) -> str:
    """Имя вызова, чья лямбда открывается этой скобкой: `Foo(...) {` или `Foo {`."""
    i = brace_idx - 1
    while i >= 0 and src[i] in " \t\n\r":
        i -= 1
    if i < 0:
        return ""
    if src[i] == ")":
        depth = 0
        j = i
        while j >= 0:
            if src[j] == ")":
                depth += 1
            elif src[j] == "(":
                depth -= 1
                if depth == 0:
                    break
            j -= 1
        return word_before(src, j) if j >= 0 else ""
    return word_before(src, brace_idx)


def function_ranges(src: str):
    """(имя, начало тела, конец тела) для каждой функции файла."""
    ranges = []
    starts = [m.start() for m in FUN_DECL.finditer(src)]
    for m in FUN_DECL.finditer(src):
        name = m.group(1)
        # первая скобка на глубине 0 параграфа параметров
        j = m.end()
        depth = 0
        body_open = -1
        while j < len(src):
            c = src[j]
            if c == "(":
                depth += 1
            elif c == ")":
                depth -= 1
            elif depth == 0 and c == "{":
                body_open = j
                break
            elif depth == 0 and c == "=":
                break
            j += 1
        if body_open >= 0:
            ranges.append((name, body_open, matching(src, body_open, "{", "}")))
        else:
            nxt = min([s for s in starts if s > m.start()] or [len(src)])
            ranges.append((name, m.start(), nxt))
    return ranges


def naked_texts(path: Path):
    """Text(...) без color= вне безопасных контейнеров в файле."""
    src = clean(path.read_text(errors="ignore"))
    ranges = function_ranges(src)
    hits = []
    brace_stack = []
    paren_stack = []
    i, n = 0, len(src)
    while i < n:
        m = TEXT_CALL.match(src, i)
        if m:
            open_paren = src.index("(", m.start(), m.end() + 2)
            close_paren = matching(src, open_paren, "(", ")")
            args = src[open_paren:close_paren + 1]
            if not COLOR_ARG.search(args):
                safe = any(s in SAFE_CONTAINERS for s in brace_stack) or \
                    any(s in SAFE_CONTAINERS for s in paren_stack)
                if not safe:
                    enclosing = [name for name, a, b in ranges if a < m.start() < b]
                    innermost = enclosing[-1] if enclosing else ""
                    key = (path.name, innermost)
                    if key not in ALLOWED_FUNCS:
                        line = src.count("\n", 0, m.start()) + 1
                        hits.append(f"{path.relative_to(UI)}:{line}")
            # скобку самого Text( кладём в стек вручную, иначе его ')'
            # снимет внешнюю скобку диалога/карточки и стек разойдётся
            paren_stack.append("Text")
            i = m.end()
            continue
        c = src[i]
        if c == "{":
            brace_stack.append(call_before_brace(src, i))
        elif c == "}":
            if brace_stack:
                brace_stack.pop()
        elif c == "(":
            paren_stack.append(word_before(src, i))
        elif c == ")":
            if paren_stack:
                paren_stack.pop()
        i += 1
    return hits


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

    def test_no_naked_text_on_wallpaper(self):
        offenders = []
        for path in sorted(UI.rglob("*.kt")):
            text = path.read_text(errors="ignore")
            if "ChatWallpaper()" not in text and path.name not in EXTRA_SCOPE:
                continue
            offenders.extend(naked_texts(path))
        self.assertEqual(
            offenders, [],
            "Text без цвета темы прямо на обоях (вне карточек/диалогов/кнопок) "
            "невидимы на тёмной теме; места: " + ", ".join(offenders),
        )


if __name__ == "__main__":
    unittest.main(verbosity=2)
