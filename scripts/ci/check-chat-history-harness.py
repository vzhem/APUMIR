#!/usr/bin/env python3
"""Список файлов в check-chat-history.sh не должен отставать от кода.

Зачем. `scripts/ci/check-chat-history.sh` компилирует ВЫБОРКУ файлов приложения
на чистом JVM, без Android SDK. Список поддерживается руками, поэтому любое
новое обращение (например, `GroupWire` начал звать `GroupSos`, а тот —
`SosMessage`) превращает гейт в «unresolved reference» на каждом PR,
затрагивающем `rust-core/**` или `scripts/ci/**`. На это ушло три прогона CI:
в логах видно только хвост вывода, а причина — забытая строка в списке.

Проверка читает сам скрипт, собирает из него набор компилируемых файлов и
ищет в них ссылки на классы/объекты проекта, которых в наборе нет.

Запуск: python3 scripts/ci/check-chat-history-harness.py
"""
import re
import runpy
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts/ci/check-chat-history.sh"
MAIN = ROOT / "android-app/app/src/main/java"


def expand(token, values, depth=0):
    """Раскрыть $VAR в токене: список компиляции состоит из "$VAR/file.kt"."""
    if depth > 8:
        return token
    expanded = re.sub(r"\$([A-Z_0-9]+)", lambda m: values.get(m.group(1), m.group(0)), token)
    if expanded == token:
        return expanded
    return expand(expanded, values, depth + 1)


def compiled_files():
    """Файлы, которые реально уходят в kotlinc (плюс сгенерированные заглушки)."""
    text = SCRIPT.read_text()
    values = {
        match.group(1): match.group(3).replace('"', "")
        for match in re.finditer(r"^([A-Z_0-9]+)=(\"?)(.*?)\2$", text, re.M)
    }
    # ROOT и BASE заданы в скрипте через command substitution, поэтому берём их
    # значения по смыслу, а не из текста.
    values.update({"ROOT": ".", "BASE": "android-app/app/src"})
    files = set()
    for match in re.finditer(r'"([^"]*\.kt)"', text):
        resolved = expand(match.group(1), values)
        if "$" in resolved:
            continue
        path = Path(resolved)
        if not path.is_absolute():
            files.add(str(path))
    return {ROOT / path for path in files if (ROOT / path).exists()}


def kotlinc_files():
    """Файлы из самой команды kotlinc, а не из определений переменных.

    `compiled_files()` видит и строки вида `X=".../File.kt"`, поэтому файл,
    объявленный переменной, но забытый в командной строке, для него выглядит
    присутствующим. Здесь берём только аргументы компилятору.
    """
    lines = SCRIPT.read_text().splitlines()
    files = set()
    for index, line in enumerate(lines):
        if "K2JVMCompiler" not in line:
            continue
        block = [line]
        cursor = index
        while lines[cursor].rstrip().endswith("\\") and cursor + 1 < len(lines):
            cursor += 1
            block.append(lines[cursor])
        values = {
            m.group(1): m.group(3).replace('"', "")
            for m in re.finditer(r"^([A-Z_0-9]+)=(\"?)(.*?)\2$", SCRIPT.read_text(), re.M)
        }
        # ROOT и BASE заданы через command substitution — берём значения по смыслу.
        values.update({"ROOT": ".", "BASE": "android-app/app/src"})
        for match in re.finditer(r'"([^"]*)"', "\n".join(block)):
            resolved = expand(match.group(1), values)
            if "$" in resolved or not resolved.endswith(".kt"):
                continue
            path = Path(resolved)
            if not path.is_absolute():
                candidate = ROOT / path
                if candidate.exists():
                    files.add(candidate)
    return files


def declarations():
    """FQN -> файл для верхнеуровневых object/class/interface."""
    found = {}
    for path in MAIN.rglob("*.kt"):
        text = path.read_text(errors="replace")
        package = re.search(r"^package\s+([\w.]+)", text, re.M)
        if not package:
            continue
        for match in re.finditer(
            r"^(?:@\w+\s+)?(?:public |internal |private |abstract |open |sealed |data |enum |annotation )*"
            r"(?:object|class|interface)\s+([A-Za-z_]\w*)",
            text,
            re.M,
        ):
            found.setdefault(package.group(1) + "." + match.group(1), path)
    return found


class HistoryHarnessIsComplete(unittest.TestCase):
    def test_group_authority_wire_is_compiled_and_run(self):
        files = kotlinc_files()
        main = MAIN / "com/vladimir/messenger/data/group"
        test = ROOT / "android-app/app/src/test/java/com/vladimir/messenger/data/group/GroupAuthorityWireTest.kt"
        self.assertIn(main / "GroupAuthorityWire.kt", files)
        self.assertIn(main / "GroupWire.kt", files)
        self.assertIn(test, files)
        self.assertIn("com.vladimir.messenger.data.group.GroupAuthorityWireTest", SCRIPT.read_text())

    def test_engine_start_breakdown_is_compiled_and_run(self):
        files = kotlinc_files()
        self.assertIn(
            MAIN / "com/vladimir/messenger/data/diagnostics/EngineStartBreakdown.kt",
            files,
        )
        self.assertIn(
            ROOT / "android-app/app/src/test/java/com/vladimir/messenger/data/diagnostics/EngineStartBreakdownTest.kt",
            files,
        )
        self.assertIn(
            "com.vladimir.messenger.data.diagnostics.EngineStartBreakdownTest",
            SCRIPT.read_text(),
        )

    def test_every_referenced_project_type_is_compiled(self):
        files = compiled_files()
        self.assertGreater(len(files), 40, "не удалось разобрать список компиляции")
        resolvable = declarations()
        missing = set()
        for path in sorted(files):
            # Комментарии не компилируются: полное имя класса в пояснении
            # («пишутся через com.vladimir.messenger.X.count») не создаёт
            # ссылки и не может дать unresolved reference. Без этой чистки
            # проверка требовала компилировать файлы, упомянутые только в
            # пояснениях, и падала на собственных комментариях.
            text = re.sub(r"/\*.*?\*/", "", path.read_text(errors="replace"), flags=re.S)
            text = re.sub(r"//[^\n]*", "", text)
            for match in re.finditer(r"\bcom\.vladimir\.messenger(?:\.[a-z_]\w*)*\.[A-Z]\w*", text):
                fqn = match.group(0)
                target = resolvable.get(fqn)
                if target is not None and target not in files:
                    missing.add(f"{fqn} ({target.relative_to(ROOT)})")
        self.assertEqual(
            set(),
            missing,
            "в check-chat-history.sh не хватает файлов — иначе kotlinc скажет "
            "'unresolved reference': " + "; ".join(sorted(missing)),
        )

    def test_every_referenced_package_function_is_compiled(self):
        """Не только классы: свободные функции того же пакета тоже должны быть в списке.

        Так падал прогон 44344166842: `DiagnosticsReport` зовёт
        `appendKeyMismatch` из `KeyMismatchReport.kt` (раздел вынесен отдельным
        файлом, когда `DiagnosticsReport.kt` упёрся в потолок god-файла), а
        харнесс искал только классы/объекты — ошибку видел лишь kotlinc.
        """
        files = compiled_files()
        projects = [ROOT / "android-app/app/src/main/java",
                    ROOT / "android-app/app/src/test/java"]
        declarations = {}
        for base in projects:
            for path in base.rglob("*.kt"):
                text = path.read_text(errors="replace")
                package = re.search(r"^package\s+([\w.]+)", text, re.M)
                if not package:
                    continue
                for match in re.finditer(
                    r"^(?:@\w+\s+)?(?:internal |public |private )?(?:suspend )?fun\s+"
                    r"(?:<[^>]+>\s*)?(?:[\w.]+\.)?([A-Za-z_]\w*)\s*\(",
                    text,
                    re.M,
                ):
                    declarations.setdefault((package.group(1), match.group(1)), set()).add(path)
        missing = set()
        for path in sorted(files):
            text = re.sub(r"/\*.*?\*/", "", path.read_text(errors="replace"), flags=re.S)
            text = re.sub(r"//[^\n]*", "", text)
            package = re.search(r"^package\s+([\w.]+)", text, re.M)
            if not package:
                continue
            # Функцию с тем же именем могла объявить и сама вызывающая сторона
            # (private fun diag() в классе): такой вызов к чужому файлу не идёт,
            # и требовать его в списке компиляции нельзя.
            own = set(re.findall(r"\bfun\s+(?:[\w.]+\.)?([A-Za-z_]\w*)\s*\(", text))
            for (pkg, name), owners in declarations.items():
                if pkg != package.group(1) or owners & files or name in own:
                    continue
                if re.search(r"\b" + re.escape(name) + r"\s*\(", text):
                    missing.add(f"{pkg}.{name} ({', '.join(sorted(o.name for o in owners))})")
        self.assertEqual(
            set(),
            missing,
            "в check-chat-history.sh не хватает файлов с функциями того же пакета: "
            + "; ".join(sorted(missing)),
        )

    def test_every_referenced_same_package_object_is_compiled(self):
        """Ссылка `EnvironmentReport.render(...)` тоже должен быть в списке.

        Прогон 50322096775: `DiagnosticsReport` зовёт `EnvironmentReport` —
        объект того же пакета, вынесенный отдельным файлом из-за потолка
        god-файла. Харнесс искал только FQN и свободные функции, поэтому
        kotlinc упал на `unresolved reference 'EnvironmentReport'`.
        """
        files = kotlinc_files()
        self.assertGreater(len(files), 40, "не удалось разобрать команду kotlinc")
        # Прод-файл, который в компиляцию подменяется сгенерированной заглушкой
        # (`TextColorPalette`, `PushWakeInbox`), требовать в списке нельзя: ссылка
        # разрешится заглушкой.
        values = {
            m.group(1): m.group(3).replace('"', "")
            for m in re.finditer(r"^([A-Z_0-9]+)=(\"?)(.*?)\2$", SCRIPT.read_text(), re.M)
        }
        values.update({"ROOT": ".", "BASE": "android-app/app/src", "OUT": "target/chat-history-check"})
        stub_names = set()
        for match in re.finditer(r'"([^"]*\.kt)"', SCRIPT.read_text()):
            resolved = expand(match.group(1), values)
            if "target/" in resolved:
                stub_names.add(Path(resolved).stem)
        by_package = {}
        for base in (MAIN, ROOT / "android-app/app/src/test/java"):
            for path in base.rglob("*.kt"):
                text = path.read_text(errors="replace")
                package = re.search(r"^package\s+([\w.]+)", text, re.M)
                if not package:
                    continue
                for match in re.finditer(
                    r"^(?:@\w+\s+)?(?:public |internal |private |abstract |open |sealed |data |enum |annotation )*"
                    r"(?:object|class|interface)\s+([A-Za-z_]\w*)",
                    text,
                    re.M,
                ):
                    by_package.setdefault(package.group(1), {})[match.group(1)] = path
        missing = set()
        for path in sorted(files):
            text = re.sub(r"/\*.*?\*/", "", path.read_text(errors="replace"), flags=re.S)
            text = re.sub(r"//[^\n]*", "", text)
            # Строковые литералы тоже не компилируются как ссылки: имя объекта
            # в тексте `@Deprecated("… PiggybackTasks.TASK_BUDGET_MS")` — это
            # не ссылка, а сообщение человеку.
            text = re.sub(r'""".*?"""', '""', text, flags=re.S)
            text = re.sub(r'"(?:\\.|[^"\\\n])*"', '""', text)
            package = re.search(r"^package\s+([\w.]+)", text, re.M)
            if not package:
                continue
            declared = by_package.get(package.group(1), {})
            for name, owner in declared.items():
                if owner in files or owner.stem in stub_names:
                    continue
                if re.search(r"\b" + re.escape(name) + r"\s*[.(]", text):
                    missing.add(f"{package.group(1)}.{name} ({owner.relative_to(ROOT)})")
        self.assertEqual(
            set(),
            missing,
            "в check-chat-history.sh не хватает файлов с объектами того же пакета: "
            + "; ".join(sorted(missing)),
        )

    def test_generated_stub_is_not_a_silent_substitute(self):
        """Заглушка палитры генерируется из прод-файла, а не пишется руками."""
        text = SCRIPT.read_text()
        self.assertIn("STUB_DIR", text)
        self.assertIn("TextColorPalette.kt", text)
        palette = (MAIN / "com/vladimir/messenger/data/textcolor/TextColorPalette.kt").read_text()
        names = re.findall(r'Choice\(\s*(DEFAULT_ID|"[^"]*")\s*,', palette)
        self.assertGreaterEqual(len(names), 5, "не разобрать палитру прод-файла")
        self.assertIn("re.findall", text, "заглушка должна читать прод-палитру")

    def test_push_dispatcher_and_drain_are_compiled_and_run(self):
        files = compiled_files()
        main = MAIN / "com/vladimir/messenger/data/push"
        tests = ROOT / "android-app/app/src/test/java/com/vladimir/messenger/data/push"
        for name in ("PushWakeQueue", "PushWakeDrain", "PushWakeIntake", "PushWakeDispatcher",
                     "PushWakeAdmission", "PushEpochProtocol", "PushRegistrationState", "PushWakeRunLoop",
                     "PushWakePeriodicRecovery"):
            self.assertIn(main / (name + ".kt"), files)
        script = SCRIPT.read_text()
        for name in ("PushWakeScheduleGate", "PushWakeAdmission", "PushWakeIntake",
                     "PushWakeDispatcher", "PushWakeDrain", "PushWakeRunLoop", "PushWakePeriodicRecovery"):
            self.assertIn(tests / (name + "Test.kt"), files)
            self.assertIn("com.vladimir.messenger.data.push." + name + "Test", script)
        self.assertIn("generate-push-inbox-model.py", script)
        self.assertIn('"$PUSH_INBOX_MODEL"', script)

    def test_heartbeat_ownership_and_wake_policy_are_compiled_and_run(self):
        files = compiled_files()
        main = MAIN / "com/vladimir/messenger/service"
        tests = ROOT / "android-app/app/src/test/java/com/vladimir/messenger/service"
        script = SCRIPT.read_text()
        for name in ("ProcessHeartbeat", "DeliveryWakePolicy"):
            self.assertIn(main / (name + ".kt"), files)
            self.assertIn(tests / (name + "Test.kt"), files)
            self.assertIn("com.vladimir.messenger.service." + name + "Test", script)

    def test_push_inbox_stub_is_extracted_and_fails_on_unknown_shape(self):
        generator = runpy.run_path(str(ROOT / "scripts/ci/generate-push-inbox-model.py"))["generate"]
        source = (MAIN / "com/vladimir/messenger/data/push/PushWakeInbox.kt").read_text()
        output = generator(source)
        self.assertIn("enum class EnqueueResult", output)
        self.assertIn("class Claim internal constructor(", output)
        self.assertNotIn("SQLiteDatabase", output)  # no pretend storage implementation
        changed = source.replace("QUEUED, RECOVERY_QUEUED, INVALID, UNAVAILABLE",
                                 "QUEUED, RECOVERY_QUEUED, INVALID, UNAVAILABLE, EXTRA")
        self.assertNotEqual(source, changed)
        self.assertIn("UNAVAILABLE, EXTRA", generator(changed))
        with self.assertRaises(ValueError):
            generator(source.replace("    enum class EnqueueResult", "    enum class RenamedResult"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
