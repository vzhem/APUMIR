#!/usr/bin/env python3
"""Контракты отчёта «Логи»: приватность, разделы, сводка и окно в стиле APU.

Это не скриншот-тест и не компилятор: проверяются ИМЕНА, тексты и вызовы в
исходниках. Зачем отдельная проверка: отчёт уезжает владельцу в чат, поэтому
нельзя молча потерять обещание приватности, раздел «сводка» или кнопку
копирования. Ровно те ошибки уже случались в проекте (см. журнал: сборки
v11.74.171 падали на необъявленных именах) — здесь ловится класс «вызов
исчез из кода», а не «скриншот стал другим».
"""
import importlib.util
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / "android-app/app/src/main/java/com/vladimir/messenger"
DIAG = MAIN / "data/diagnostics"
TESTS = ROOT / "android-app/app/src/test/java/com/vladimir/messenger"
SCREEN = MAIN / "ui/screens/settings/SettingsScreen.kt"
VIEW_MODEL = MAIN / "ui/screens/settings/SettingsViewModel.kt"
DIAG_UI = MAIN / "ui/components/ApuDiagnosticsUi.kt"

# Файлы-хуки: без них отчёт снова станет «голословным» (журнал будет пуст).
HOOK_FILES = (
    "data/file/FileTransferSender.kt",
    "data/file/FileTransferReceiver.kt",
    "data/file/FileTransferRouter.kt",
    "data/file/OutgoingFilePreparationService.kt",
    "service/CoreServerService.kt",
    "service/NetworkMonitor.kt",
    "MessengerApplication.kt",
)

# Что нельзя передавать в диагностику: имена файлов, содержимое, ключи, адреса.
FORBIDDEN_IN_EVENTS = (
    "displayName",
    "fileName",
    "fileSha256",
    "plaintext",
    "ciphertext",
    "nodeId",
    "peerNodeId",
    "publicKey",
)


def source(path: Path) -> str:
    return path.read_text()


def strip_comments(text: str) -> str:
    text = re.sub(r"/\*.*?\*/", " ", text, flags=re.S)
    return re.sub(r"//[^\n]*", " ", text)


def call_spans(text: str, name: str) -> list:
    """Аргументы всех вызовов `name(...)` с учётом вложенных скобок и строк."""
    spans = []
    for match in re.finditer(re.escape(name) + r"\s*\(", text):
        index = match.end()
        depth = 1
        start = index
        in_string = False
        escaped = False
        while index < len(text) and depth > 0:
            char = text[index]
            if in_string:
                if escaped:
                    escaped = False
                elif char == "\\":
                    escaped = True
                elif char == '"':
                    in_string = False
            elif char == '"':
                in_string = True
            elif char == "(":
                depth += 1
            elif char == ")":
                depth -= 1
            index += 1
        spans.append(text[start:index - 1])
    return spans


class DiagnosticsContractsTest(unittest.TestCase):
    def test_tombstone_age_and_space_breakdown_remain_read_only(self):
        inspector = source(DIAG / "RelayStorageInspector.kt")
        model = source(DIAG / "RelayStorageDiagnostics.kt")
        for marker in ("PRAGMA auto_vacuum", "tombstonesOlderThan7d", "removed_at_ms", "oldestTombstoneMs", "newestTombstoneMs"):
            self.assertIn(marker, inspector)
        self.assertIn("non_freelist_page_bytes", model)
        self.assertIn("не разрешение удалить", model)
        self.assertNotIn("prune_tombstones", inspector)
        self.assertNotIn("execSQL", inspector)

    def test_report_keeps_the_privacy_promise(self):
        report = source(DIAG / "DiagnosticsReport.kt")
        self.assertIn('const val SCHEMA = "apu-diag/6"', report)
        for part in (
            "Приватность", "текст переписки", "имена файлов", "ключи", "contact ID", "UUID сообщений",
        ):
            with self.subTest(part=part):
                self.assertIn(part, report)
        # Скрытие contact/message IDs и адресов живёт в чистом DiagnosticsPrivacy.
        for marker in (
            '"[contact]"', '"[id]"', '"[ip]"', '"[ipv6]"', '"[transfer]"',
            "privatePathRegex", "privatePathFieldRegex", "fun redact",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, report)
        collector = source(DIAG / "TransferDiagnostics.kt")
        self.assertIn("DiagnosticsPrivacy.redact", collector)

    def test_wake_path_is_visible_in_the_report_and_wired(self):
        """Сигнал обязан быть видно: разбудили на месте или ушли в задачу.

        Ровно этот класс ошибки стоил трёх выпусков: путь существовал в коде, но
        в отчёте его не было, поэтому «ничего не пришло» одинаково выглядело и
        при отсутствии сигнала, и при сигнале без пробуждения.
        """
        report = source(DIAG / "PushDiagnosticsReport.kt")
        for marker in ("разбудили_на_месте=", "inProcessWakeAtMs", "workerWakeAtMs"):
            with self.subTest(marker=marker):
                self.assertIn(marker, report)
        service = source(MAIN / "push/ApuFirebaseMessagingService.kt")
        # Живой процесс подталкивается на месте, и только без ядра ставится задача.
        nudge = service.find("PushCoreWake.nudge(")
        worker = service.find("RelayWakeWorker.enqueueOnce(")
        self.assertTrue(nudge >= 0, "сигнал больше не будит живой процесс")
        self.assertTrue(worker > nudge, "фоновая задача обязана быть запасным путём, а не первым")
        self.assertIn("noteInProcessWake()", service)
        self.assertIn("noteWorkerWake()", service)
        wake = source(MAIN / "data/push/PushCoreWake.kt")
        for marker in ("RustBridge.isRunning()", "triggerGossipDiscovery()", "onForegroundRecovery()"):
            with self.subTest(marker=marker):
                self.assertIn(marker, wake)
        self.assertNotIn("isForeground()", wake, "видимость не определяет, работает ли ядро")
        self.assertNotIn("startForegroundService", wake, "пробуждение не поднимает службу само")
        self.assertIn("message.priority == RemoteMessage.PRIORITY_HIGH", service)
        self.assertIn("PushSignalPolicy.Decision.LookInMailbox", service)
        relay = source(MAIN / "worker/RelayWakeWorker.kt")
        self.assertIn("highPrioritySignal && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S", relay)
        self.assertIn("OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST", relay)
        self.assertIn("ExistingWorkPolicy.KEEP", relay)
        self.assertIn("highPrioritySignal && !RustBridge.isRunningCached()", service)
        self.assertIn("DeliveryAssurance.isEnabled(context)", service)
        self.assertIn("DeliveryAssurance.startService(context)", service)
        self.assertIn("if (requestedReceiveService) return@launch", service)

    def test_survival_after_kill_is_visible_in_the_report(self):
        """Выживание после убийства/перезагрузки обязано быть видно в отчёте.

        Без долговечных счётчиков «приложение убили и оно не поднялось»
        неотличимо от «всё работало»: трекер умирает вместе с процессом,
        поэтому загрузка телефона, обновление APK, плановая остановка и
        мёртвые провалы живут в устойчивом журнале OperationalDiagnostics.
        """
        diag = source(DIAG / "OperationalDiagnostics.kt")
        for marker in ("noteBootReceived", "noteSurvivalCheck", "мёртвые_провалы",
                       "загрузок_телефона", "survivalStarts", "deadGapCount"):
            with self.subTest(marker=marker):
                self.assertIn(marker, diag)
        receiver = source(MAIN / "service/EmergencyKeepAlive.kt")
        self.assertIn("noteBootReceived(replaced = false)", receiver)
        self.assertIn("noteBootReceived(replaced = true)", receiver)
        self.assertIn("notePlannedStop", receiver)
        app = source(MAIN / "MessengerApplication.kt")
        self.assertIn("noteSurvivalCheck(", app)
        assurance = source(MAIN / "service/DeliveryAssurance.kt")
        self.assertIn("fun plannedStopMs", assurance)
        self.assertIn("fun notePlannedStop", assurance)

    def test_a_failed_registration_names_the_step_that_stopped(self):
        """«фаза=failed» обязана сопровождаться причиной, иначе отчёт бесполезен.

        Отчёт 2026-11-16 с телефона: гейт открыт, служба отвечает, а
        `маршрутов=0` и `фаза=failed`. Подсказка под фазой перечисляла сеть,
        отказ службы и неготовый ключ обмена одновременно — то есть не
        отвечала ни на один вопрос, и разбор каждым новым отчётом начинался
        заново. Причина должна быть отдельной строкой с фиксированным именем.
        """
        reasons = source(DIAG / "PushRegisterReason.kt")
        report = source(DIAG / "PushDiagnosticsReport.kt")
        store = source(MAIN / "data/push/PushDiagnostics.kt")
        runner = source(MAIN / "data/push/PushRegistrationRunner.kt")
        registrar = source(MAIN / "data/push/PushTokenRegistrar.kt")
        for name in (
            "PEER_NOT_READY", "TARGETS_UNREADABLE", "NO_PINNED_PEERS",
            "REQUEST_INVALID", "SERVER_STALE",
            "SERVER_THROTTLED", "SERVER_UNAVAILABLE", "STORAGE_UNAVAILABLE",
            "TOKEN_UNAVAILABLE", "JOURNAL_UNAVAILABLE", "REGISTERED",
        ):
            with self.subTest(reason=name):
                self.assertIn(name, reasons)
        # Строка в отчёте и хранение причины: без записи вPreferences причина
        # не доживёт до следующего открытия «Логов».
        self.assertIn("причина=${push.registrationReason.name.lowercase()}", report)
        self.assertIn("val registrationReason: PushRegisterReason", report)
        self.assertIn("fun noteRegistrationReason", store)
        self.assertIn("regReason", store)
        # И её действительно пишут на каждом шаге регистрации, а не только на
        # удаче: причина отказа важнее причины успеха.
        self.assertIn("private val recordReason: (PushRegisterReason) -> Unit", runner)
        self.assertIn("private val recordReason: (PushRegisterReason) -> Unit", registrar)
        self.assertIn("reason(PushRegisterReason.PEER_NOT_READY)", runner)
        self.assertIn("reason(PushRegisterReason.TARGETS_UNREADABLE)", registrar)
        self.assertIn("reasonSink", registrar)
        # Отчёт читает ПОСЛЕДНЮЮ записанную причину: значение в Preferences
        # перезаписывается. Поэтому на отказе нельзя писать грубую догадку
        # поверх уже названного шага — иначе отчёт снова показывает три
        # болезни сразу. Ровно это и случилось на телефоне: токен получен,
        # журнал записан, операция для пары не прошла, раннер назвал шаг, а
        # регистратор вернулся досрочно и затёр причину «причина не записана».
        self.assertIn("lastReason != PushRegisterReason.NONE", registrar)
        self.assertNotIn("reason(if (noTargets) PushRegisterReason.NO_PINNED_PEERS else lastReason)", registrar)
        # Отказ журнала токена некому назвать, кроме координатора: до перебора
        # пар дело не доходит, и без этой строки причина остаётся от прошлого
        # прохода — то есть от другой ошибки.
        self.assertIn("JOURNAL_UNAVAILABLE", source(MAIN / "data/push/PushRuntimeCoordinator.kt"))
        # Причина не заменяет фазу: фаза говорит «что вышло», причина — «где встали».
        self.assertIn('appendLine("фаза=${push.phase.name.lowercase()} (локальный статус, не проверка доставки push)")', report)

    def test_file_pump_time_names_waiting_separately_from_work(self):
        """`файлы` 69 889 411 мс — сумма с ожиданием очереди, а не 19 часов передачи.

        Отчёт `сервер7` (2026-11-22). Число честное, но читалось как «одна
        передача шла 19 часов». Причина: `measure { pumpOutgoing() }` мерил и
        ожидание общего мьютекса, а вызовов насоса много. Ожидание теперь
        отдельная операция `FILE_PUMP_WAIT`, и отчёт печатает работу.
        """
        health = source(DIAG / "RuntimeHealth.kt")
        runtime = source(DIAG / "RuntimeDiagnostics.kt")
        router = source(MAIN / "data/file/FileTransferRouter.kt")
        wait = source(MAIN / "data/file/FilePumpWait.kt")
        self.assertIn("FILE_PUMP_WAIT", health)
        self.assertIn("fun noteWait(operation: DiagnosticOperation, ms: Long)", runtime)
        self.assertIn("durationMs: Long? = null", health)
        # Ожидание пишется только когда оно заметно и только из одного места.
        self.assertIn("FilePumpWait.around { outgoingTransferMutex.lock() }", router)
        self.assertIn("const val NOTICE_MS = 100L", wait)
        self.assertIn("файлы: сумма=", health)
        self.assertIn("ожидание_очереди=", health)

    def test_every_presence_constant_the_code_names_is_declared(self):
        """Ссылка на необъявленную константу должна падать здесь, а не на компиляции.

        Ровно эта ошибка уже была: `PRESENCE_UNKNOWN_CONTACT` упоминался в
        `PresenceContactResolver.kt` и в разделе `[присутствие]`, а объявления
        `const val` не получилось — и `:app:compileReleaseKotlin` упал на двух
        файлах сразу. Регулярка учитывает и перенос имени на следующую строку:
        `PresenceReportStrings\n    .PRESENCE_…` — именно так он и написан.
        """
        strings = DIAG / "PresenceReportStrings.kt"
        body = strings.read_text(encoding="utf-8")
        declared = set()
        for line in body.splitlines():
            m = re.match(
                r"\s*(?:@\w+\s+)*(?:(?:internal|private|public|const)\s+)*"
                r"(?:val|var|fun)\s+([A-Za-z_]\w*)",
                line,
            )
            if m:
                declared.add(m.group(1))
        # Константы presence и общий список ключей обязаны существовать.
        self.assertIn("PRESENCE_UNKNOWN_CONTACT", declared)
        self.assertIn("counterKeys", declared)
        self.assertIn("appendPresenceLine", declared)
        missing = []
        for path in sorted(MAIN.rglob("*.kt")):
            if path == strings:
                continue
            text = strip_comments(path.read_text(encoding="utf-8"))
            for m in re.finditer(r"PresenceReportStrings(?:\s*\.\s*|\.)([A-Z][A-Z0-9_]*)", text):
                name = m.group(1)
                if name not in declared:
                    missing.append("%s: PresenceReportStrings.%s" % (path.relative_to(ROOT), name))
        self.assertEqual(missing, [], "references to constants PresenceReportStrings does not declare")

    def test_a_direct_delivery_ends_the_relay_obligation(self):
        """Доставленное прямо не должно предлагаться соседям «на всякий случай».

        Владелец 2026-11-15: «если сообщение сразу доходит, оно не должно
        больше никому слаться для резервных копий — задача выполнена». Оба
        конца этой цепочки закреплены здесь: ядро снимает удержание в момент
        успешной прямой отправки, и приложение подтверждает доставку, когда
        ряд ушёл в SENT.
        """
        core = ROOT / "rust-core/src/engine/core.rs"
        body = core.read_text(encoding="utf-8")
        start = body.index("let direct_send_ok = {")
        end = body.index("// M3(d): no direct address", start)
        success = body[start:end]
        # Успех прямой отправки завершает обязательство, а не начинает его.
        self.assertIn("self.release_delivered(&message_id);", success)
        # Никакого «пользовательский повтор при успешной отправке всё равно
        # оставляет резерв»: именно так доставленная строка уезжала соседям.
        # Комментарии снимаем — в них это имя упомянуто как история ошибки.
        code = strip_comments(success)
        self.assertNotIn("direct_send_ok && !refresh_retention", code)
        self.assertNotIn("refresh_retention", code)
        # Один и тот же выход для прямого успеха и для квитанции приложения:
        # два разных вызова — это два разных поведения.
        self.assertIn("pub fn confirm_message_delivered(&self, message_id: &str) -> bool {", body)
        self.assertIn("self.release_delivered(message_id)", body)
        self.assertEqual(body.count("fn release_delivered("), 1)
        chat = (MAIN / "data/repository/ChatRepository.kt").read_text(encoding="utf-8")
        self.assertIn("confirmDirectDelivery(messageId)", chat)
        helper = MAIN / "data/repository/DirectDeliveryConfirmation.kt"
        self.assertTrue(helper.exists(), "the confirmation call must live beside its reasoning")
        self.assertIn("RustBridge.confirmMessageDelivered(messageId)", helper.read_text(encoding="utf-8"))

    def test_a_service_receipt_releases_the_hold_it_proves(self):
        """Квитанция служебного кадра обязана снимать удержание резервной копии.

        Владелец 2026-11-15, отчёт с телефона на 517: «ACK без локальной строки
        =1004» при живых «MQTT: delivery ACK received for eph1-[id]». Причина:
        снятие удержания звалось только тогда, когда находилась и обновлялась
        своя строка в базе, а у служебного кадра (`eph1-…`, см.
        `EphemeralControl.transportId`) строки в переписке не бывает. Доставленный
        кадр продолжал жить резервной копией и пере-предлагаться соседям и
        брокеру до истечения срока.

        Признак транспортного ID и снятие удержания по нему закреплены здесь:
        без них отчёт с телефона снова покажет копящийся резерв «своих».
        """
        control = source(MAIN / "data/security/EphemeralControl.kt")
        self.assertIn("fun isTransportId(id: String): Boolean", control)
        # Один источник правды для префикса: сборка ID и его распознавание не
        # имеют права разойтись.
        self.assertIn('private const val TRANSPORT_PREFIX = "eph1-"', control)
        self.assertIn("TRANSPORT_PREFIX + UUID.nameUUIDFromBytes(", strip_comments(control))
        routing = source(MAIN / "service/ScopedDeliveryRouting.kt")
        body = routing.split("internal suspend fun routeOutgoingDeliveryAck(", 1)[1]
        self.assertIn(
            "com.vladimir.messenger.data.security.EphemeralControl.isTransportId(messageId)",
            body,
        )
        # Sender-less legacy MQTT ACKs are unauthenticated: they must neither
        # commit a row nor release service-frame custody. Authenticated ACKs can
        # release only after a scoped row update, or for a verified service frame.
        legacy = body[body.index("if (senderId == null) {"):body.index("val result = applyPeerScopedDeliveryAck(")]
        self.assertIn("return false", legacy)
        self.assertNotIn("release(", legacy)
        scoped = body[body.index("val result = applyPeerScopedDeliveryAck("):]
        self.assertIn("if (result == ScopedDeliveryAck.UPDATED || result == ScopedDeliveryAck.ALREADY_COMMITTED)", scoped)
        self.assertIn("release(messageId)", scoped)
        self.assertIn("} else if (serviceFrame) {", scoped)
        # Only a successfully scoped ACK may be forwarded to the mirror.
        self.assertIn("if (result != ScopedDeliveryAck.REJECTED)", scoped)

    def test_every_diagnostics_helper_the_code_calls_actually_exists(self):
        """Вызов несуществующей функции должен падать здесь, а не на компиляции.

        Ровно эта ошибка сломала 516: `PresenceReportStrings.appendPresenceLine`
        позвали с лишним аргументом, а `PeerRankBroadcaster` — с несуществующей
        `noteRankRefusal`, и красным стал каждый прогон тестов, хотя сами тесты
        были целы. Регулярка учитывает и перенос вызова на следующую строку:
        `TransferDiagnostics\n    .noteRankRefusal(...)` — именно так он и
        написан в PeerRankBroadcaster, и именно поэтому прежние проверки его не
        видели.
        """
        diag = DIAG / "TransferDiagnostics.kt"
        declared = set()
        for line in source(diag).splitlines():
            m = re.match(
                r"\s*(?:@\w+\s+)*(?:(?:internal|private|public|suspend|inline|override|operator|external)\s+)*"
                r"(?:fun|val|var|const val|object|class|data class|enum class)\s+([A-Za-z_]\w*)",
                line,
            )
            if m:
                declared.add(m.group(1))
        self.assertIn("noteRankRefusal", declared)
        self.assertIn("count", declared)
        missing = []
        for path in sorted(MAIN.rglob("*.kt")):
            if path == diag:
                continue
            text = path.read_text(encoding="utf-8")
            for m in re.finditer(r"TransferDiagnostics(\s*\.\s*[A-Za-z_]\w*)", text):
                name = re.search(r"\.\s*([A-Za-z_]\w*)$", m.group(1)).group(1)
                # Имя файла в комментариях и строках — не вызов.
                if name == "kt":
                    continue
                if name not in declared:
                    missing.append("%s: TransferDiagnostics.%s" % (path.relative_to(ROOT), name))
        self.assertEqual(missing, [], "calls to helpers TransferDiagnostics does not declare")

    def test_report_has_every_section_the_owner_reads(self):
        # Строка сводки «Брокер» переехала в отдельный файл (потолок god-файла),
        # поэтому контракт заголовков смотрит и на него.
        report = (source(DIAG / "DiagnosticsReport.kt") + source(DIAG / "UpdateDiagnosticsReport.kt")
                  + source(DIAG / "CoreDiagnosticStage.kt") + source(DIAG / "PushDiagnosticsReport.kt")
                  + source(DIAG / "PresenceReportStrings.kt") + source(DIAG / "BrokerSummaryLine.kt")
                  + source(DIAG / "EnvironmentReport.kt"))
        for section in (
            "[сводка]",
            "[push]",
            "[окружение]",
            "[сеть]",
            "[обновления]",
            "[ядро]",
            "[mqtt]",
            "[помощники]",
            "[сообщения]",
            "[передачи]",
            "[сессия]",
            "[присутствие]",
            "[журнал]",
            "[лог процесса]",
        ):
            with self.subTest(section=section):
                self.assertIn(section, report)
        # Сводка отвечает на вопросы, за которыми открывают «Логи».
        # Присутствие — часть отчёта: раздел счётчиков наблюдателя живёт в
        # PresenceReportStrings.kt и строится только из полей, которые ядро
        # передаёт; пустых значений в нём не появляется.
        presence = source(DIAG / "PresenceReportStrings.kt")
        for marker in (
            "\"[присутствие]\"",
            "fun appendPresenceLine(facts: DiagnosticsFacts)",
            "val counterKeys",
            "PRESENCE_OBSERVED = \"presence_observed\"",
            "PRESENCE_DISCARDED_STALE = \"presence_discarded_stale\"",
            "PRESENCE_LOST = \"presence_lost\"",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, presence)
        # Вызов и объявление сходятся по арности: в 516 сюда передали лишний
        # второй аргумент (context) и сборка упала на несуществующей перегрузке.
        core = source(DIAG / "DiagnosticsReport.kt")
        self.assertIn("fun appendPresenceLine(facts: DiagnosticsFacts): String", presence)
        self.assertIn("PresenceReportStrings.appendPresenceLine(facts)", core)
        self.assertNotIn("appendPresenceLine(facts,", core)
        self.assertNotIn("appendPresenceLine(facts, null", core)
        # Раздел счётчиков присутствия действительно встроен в отчёт.
        self.assertIn("appendPresence(facts)", core)
        # Ни одного поля, которого нет в DiagnosticsFacts: иначе раздел снова
        # сломает сборку (ровно так она и ломалась в 516).
        for phantom in ("lastPeerDiscoveredAtMs", "presenceDiscardedCount", "beaconLeftCount"):
            with self.subTest(phantom=phantom):
                self.assertNotIn(phantom, presence)

        for title in ("Сеть", "Брокер", "Ядро", "Сообщения", "Передачи", "Прямой канал", "Батарея"):
            with self.subTest(title=title):
                self.assertIn('"%s"' % title, report)

    def test_online_helper_route_diagnostics_are_connected_and_scoped(self):
        report = source(DIAG / "DiagnosticsReport.kt")
        collector = source(DIAG / "TransferDiagnostics.kt")
        core = (ROOT / "rust-core/src/engine/core.rs").read_text()
        assistance = (ROOT / "rust-core/src/network/peer_assistance.rs").read_text()
        race = (ROOT / "rust-core/src/network/helper_delivery.rs").read_text()
        self.assertIn('const val SCHEMA = "apu-diag/6"', report)
        self.assertIn("HelperRouteDiagnosticsParser.parse(all)", collector)
        self.assertIn('"ONLINE_HELPER"', collector)
        for marker in (
            "event=attempt_started",
            "event=candidates selected=",
            "event=leg_started slot=",
            "event=leg_write slot=",
            "event=reserve_started trigger=",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, core)
        for marker in (
            "event=signed_decline_received slot=",
            "event=recipient_receipt_issued",
            "event=receipt_verified return_leg=",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, assistance)
        self.assertIn("hedged_delivery_observed", race)
        self.assertIn("ReserveTrigger::PrimaryFailed", race)
        self.assertIn("ReserveTrigger::HedgeDelayElapsed", race)
        self.assertIn("file chunks не включены", report)
        # Diagnostic messages must contain only event enums, slot/count values and elapsed time.
        for forbidden in ("recipient={}", "peer={}", "packet_id={}", "payload={}", "bytes={}"):
            with self.subTest(forbidden=forbidden):
                self.assertNotIn(forbidden, core[core.index("fn send_with_helper("):core.index("pub fn receive_message(")])

    def test_dialog_keeps_house_style_and_actions(self):
        screen = source(SCREEN)
        self.assertIn("ApuSettingsDialog(", screen)
        self.assertNotRegex(screen, r"\bAlertDialog\(")
        for marker in (
            "TransferDiagnostics.collect(",
            "onStage = { stage -> transferLogsStage = stage },",
            "onPartial = { partial -> transferLogsSnapshot = partial },",
            # Владелец 2026-10-07: «нет логов списка вообще» — журнал виден
            # отдельным списком, а не только внутри текста отчёта.
            "ApuDiagnosticsEventList(events = logsSnapshot?.events.orEmpty())",
            "ApuDiagnosticsStatusCard(lines = logsSnapshot?.statusLines.orEmpty())",
            "ApuDiagnosticsReportCard(",
            "AppShare.shareText(settingsContext, reportText,",
            "mqttClipboard.setText(",
            "transferLogsRefresh++",
            # Владелец 2026-10-07 (вторая итерация): «как то всё по пенсионерски
            # и по деревенски… цвета яркие и чёткие, объём кнопок выразителен,
            # блеск премиальный». Шапка — тёмный баннер со статусом, приватность —
            # стеклянная полоса со щитом, кнопки — наши объёмные, не TextButton.
            "ApuDiagnosticsHero(",
            "ApuDiagnosticsPrivacyStrip(",
            "ApuDiagnosticsActionButton(",
            "DiagnosticsActionStyle.PRIMARY",
            "compact = true,",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, screen)
        # Внутри окна «Логи» — только наши объёмные кнопки (TextButton остаётся
        # у соседних диалогов экрана, это не наша зона).
        logs_block = screen[screen.index("ApuDiagnosticsHero("):screen.index("muteScope?.let { scope ->")]
        self.assertNotIn("TextButton(", logs_block)
        for label in ("action_send", "action_copy", "action_refresh", "action_close"):
            with self.subTest(label=label):
                self.assertIn("label = stringResource(R.string.%s)" % label, logs_block)
        # Все четыре действия должны уместиться на узком экране телефона.
        # Если вернуть их в отдельные confirm/dismiss-слоты, общая строка
        # AlertDialog сжимает основную кнопку «Отправить» до невидимого края.
        actions_start = logs_block.index("confirmButton = {")
        actions_end = logs_block.index("\n        )\n    }", actions_start)
        actions = logs_block[actions_start:actions_end]
        self.assertNotIn("dismissButton = {", actions)
        self.assertEqual(actions.count("ApuDiagnosticsActionButton("), 4)
        self.assertEqual(actions.count("modifier = Modifier.weight(1f)"), 4)
        self.assertEqual(actions.count("horizontalArrangement = Arrangement.spacedBy(8.dp)"), 2)
        self.assertEqual(actions.count("compact = true,"), 4)
        dialog_start = screen.rindex("if (showTransferLogsDialog) {")
        dialog_end = screen.index("muteScope?.let { scope ->", dialog_start)
        dialog_block = screen[dialog_start:dialog_end]
        text_block = dialog_block[dialog_block.index("text = {"):dialog_block.index("confirmButton = {")]
        self.assertNotIn(".verticalScroll(", text_block)
        self.assertNotIn("heightIn(max = 460.dp)", text_block)
        self.assertNotIn("caption = ", text_block)
        self.assertIn("stringResource(R.string.diag_state_title)", source(DIAG_UI))
        ui = source(DIAG_UI)
        self.assertIn("ApuSettingsCard(", ui)
        self.assertIn("ApuBubbleMutedColor", ui)
        self.assertIn("SelectionContainer", ui)

    def test_logs_window_is_never_a_dead_end(self):
        """Владелец 2026-10-07: «кнопки в новом не работают и нет логов списка вообще. Всё на паузе.»

        Три причины пустого окна закрыты контрактом:
          1) сбор нельзя оставить вечно «в паузе» — он в try/catch/finally и
             делится на быструю часть (она приходит сразу) и журнал процесса;
          2) чтение журнала процесса ограничено строками и временем, а процесс
             убивается в любом случае (раньше читался весь буфер телефона);
          3) у кнопок нет права молчать: нажатие всегда даёт видимый ответ, а
             ошибка сбора видна в окне, а не только в системном журнале.
        """
        screen = source(SCREEN)
        diag = source(DIAG / "TransferDiagnostics.kt")
        ui = source(DIAG_UI)
        for marker in (
            # 1) окно и этапы
            "catch (failure: Throwable)",
            "} finally {",
            "transferLogsLoading = false",
            "transferLogsStage = TransferDiagnostics.STAGE_DEVICE",
            "onStage = { stage -> transferLogsStage = stage }",
            "onPartial = { partial -> transferLogsSnapshot = partial }",
            # 3) кнопки отвечают всегда
            "apuDiagnosticsNothingYet(settingsContext, transferLogsStage)",
            # 4) долгий сбор объясняется словами, а не молчанием
            "transferLogsSlow = true",
            "сбор идёт дольше обычного",
        ):
            with self.subTest(marker=marker, where="SettingsScreen"):
                self.assertIn(marker, screen)
        self.assertNotIn(
            "enabled = reportText.isNotBlank()",
            screen,
            "кнопки «Отправить»/«Скопировать» не должны быть мёртвыми при пустом отчёте",
        )
        for marker in (
            # 2) журнал процесса читается ограниченно и не держит окно
            "LOGCAT_LINE_LIMIT",
            "LOGCAT_BUDGET_MS",
            '"*:V",',
            "reader.join(budgetMs)",
            "process.destroy()",
            "LogcatScan.EMPTY",
            # 1) двухзаходный сбор
            "onPartial?.invoke(",
            "snapshotOf(",
            "STAGE_LOGCAT",
            # журнал списком
            "val events: List<DiagnosticsJournalEntry> = emptyList(),",
        ):
            with self.subTest(marker=marker, where="TransferDiagnostics"):
                self.assertIn(marker, diag)
        self.assertIn('"-t", LOGCAT_LINE_LIMIT.toString()', diag)
        for marker in (
            "fun ApuDiagnosticsEventList(",
            "DiagnosticsReport.clock(event.atMs)",
            "diagnosticsLevelLabel(event.level)",
        ):
            with self.subTest(marker=marker, where="ApuDiagnosticsUi"):
                self.assertIn(marker, ui)

    def test_premium_polish_is_static_until_interaction(self):
        """Логи остаются премиальными, но не анимируют весь экран без нужды.

        Свет и глубина — в кэшируемом глянце, градиентной эмблеме и тени.
        Единственное движение — короткий отклик на нажатие, а не бесконечные
        переливы, которые отвлекают и тратят батарею.
        """
        ui = source(DIAG_UI)
        for marker in (
            "Brush.sweepGradient(",
            "animationSpec = tween(durationMillis = if (com.vladimir.messenger.ui.motion.animationPreferences().transitions) 100 else 0)",
            "animateFloatAsState(",
            "collectIsPressedAsState()",
            "drawWithCache",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, ui)
        for marker in ("rememberInfiniteTransition(", "infiniteRepeatable(", "fun rememberSweep(", "rotationZ = spin"):
            with self.subTest(marker=marker):
                self.assertNotIn(marker, ui)
        gloss_start = ui.index("private fun Modifier.diagnosticsGloss(")
        gloss_end = ui.index("private fun Modifier.diagnosticsLift(", gloss_start)
        gloss_block = ui[gloss_start:gloss_end]
        self.assertIn("drawWithCache", gloss_block)
        self.assertIn("onDrawWithContent", gloss_block)

    def test_lost_items_do_not_live_forever(self):
        """Владелец 2026-10-07: временные копии файлов — сутки, независимо от размера.

        Проверяются ИМЕНА и числа в исходниках: срок задаётся в одном месте,
        иначе «потеряшка» снова заживёт по старому правилу в другом файле.
        """
        retention = source(MAIN / "data/file/FileTransferRetention.kt")
        for marker in (
            "object FileTransferRetention",
            "const val HEAVY_MAX_BYTES: Long = 2L * 1024 * 1024",
            "const val HEAVY_TTL_MS: Long = 24L * 60L * 60L * 1000L",
            "const val LIGHT_TTL_MS: Long = 24L * 60L * 60L * 1000L",
            "fun isHeavyCategory(mediaType: String)",
            "fun ttlMs(mediaType: String, totalBytes: Long)",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, retention)
        self.assertNotIn("import android", retention)

        # Черта «тяжёлого» одна на две задачи: раздача в режиме абонента и срок
        # хранения. Если значения разъедутся, это должно падать здесь.
        server_mode = source(MAIN / "data/swarm/ServerMode.kt")
        heavy = re.search(r"HEAVY_MAX_BYTES: Long = ([0-9L* ]+)", retention)
        light = re.search(r"LIGHT_SERVE_MAX_BYTES: Long = ([0-9L* ]+)", server_mode)
        self.assertIsNotNone(heavy, "в FileTransferRetention нет HEAVY_MAX_BYTES")
        self.assertIsNotNone(light, "в ServerMode нет LIGHT_SERVE_MAX_BYTES")
        self.assertEqual(heavy.group(1).strip(), light.group(1).strip())

        # Срок берётся из правила: отправка (личная и групповая), хранение чужого
        # файла и карточка в зеркале.
        for path, marker in (
            ("data/file/OutgoingFilePreparationService.kt", "FileTransferRetention.ttlMs(inspected.mediaType, inspected.sizeBytes)"),
            ("data/file/FileTransferReceiver.kt", "FileTransferRetention.ttlMs(manifest.mediaType, manifest.fileSize.toLong())"),
            ("data/file/MirrorFileMetaApplier.kt", "FileTransferRetention.ttlMs(mime, size)"),
        ):
            with self.subTest(path=path):
                self.assertIn(marker, source(MAIN / path))

        self.assertIn("mirrorFileMetaApplier.apply(meta, notify)", source(MAIN / "data/file/FileTransferRouter.kt"))

        # Уборка: просроченные незавершённые строки уходят вместе с кусками,
        # копии на диске без живой строки — тоже.
        router = source(MAIN / "data/file/FileTransferRouter.kt")
        for marker in (
            "suspend fun purgeExpiredTransfers(",
            "transferDao.getExpiredIncomplete(nowMs, EXPIRED_PURGE_BATCH)",
            "chunkStore.transferIds()",
            "purgeExpiredTransfers(now)",
            "TRANSFER_EXPIRED_ROWS",
            "TRANSFER_EXPIRED_COPIES",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, router)
        dao = source(MAIN / "data/local/dao/FileTransferDao.kt")
        self.assertIn("suspend fun getExpiredIncomplete(nowMs: Long, limit: Int)", dao)
        store = source(MAIN / "data/file/FileTransferChunkStore.kt")
        self.assertIn("fun transferIds(): List<String>", store)
        group_store = source(MAIN / "data/group/GroupFileStore.kt")
        self.assertIn("fun entries(): List<Entry>", group_store)
        swarm = source(MAIN / "data/group/GroupFileSwarm.kt")
        self.assertIn("sweepCopies(now)", swarm)

        # Правило и результат уборки видны владельцу в отчёте «Логи».
        report = source(DIAG / "DiagnosticsReport.kt")
        self.assertTrue(
            "appendLine(FileTransferRetention.describe())" in report,
            "в разделе [передачи] нет строки о сроках хранения",
        )
        self.assertTrue(
            '"убрано просроченного=${expiredRows} "' in report
            and '"(копий на диске освобождено=${expiredCopies})"' in report,
            "в отчёте нет числа убранного просроченного (потеряшек)",
        )
        self.assertTrue(
            'const val TRANSFER_EXPIRED_ROWS = "transfer_expired_rows"' in report,
            "нет счётчика убранных строк",
        )

        # Тест правила зарегистрирован в прогоне JVM-тестов на runner.
        script = source(ROOT / "scripts/ci/check-chat-history.sh")
        for marker in ("FileTransferRetention.kt", "FileTransferRetentionTest.kt",
                       "com.vladimir.messenger.data.file.FileTransferRetentionTest"):
            with self.subTest(marker=marker):
                self.assertIn(marker, script)
        tests = source(ROOT / "android-app/app/src/test/java/com/vladimir/messenger/data/file/FileTransferRetentionTest.kt")
        for marker in (
            "fun heavyIsPhotoVideoOrBigFile()",
            "fun allFileTransfersLiveOneDay()",
            "fun logsSayTheRuleAndTheSweep()",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, tests)

    def test_premium_palette_keeps_contrast(self):
        """Яркий премиальный вид обязан остаться ЧИТАЕМЫМ.

        Владелец 2026-10-07: «чтобы и цвета были яркие и чёткие… и блеск
        передавался премиальный». Яркость живёт в заливках, градиентах и
        бликах; текстом идут тёмные чернила. Здесь считается контраст по
        WCAG 2.1 — тот же метод, что у палитры чата, и порог 4.5 для текста.

        Проверяются все пары «текст на фоне», которые человек реально увидит:
        чернила на золотой кнопке (на худшем стопе градиента), светлый текст
        консоли на тёмной подложке, подписи уровней на карточке настроек.
        """
        spec = importlib.util.spec_from_file_location("chat_style", ROOT / "scripts/ci/check-chat-style.py")
        checks = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(checks)

        def rgb(hex_value):
            value = int(hex_value, 16)
            return tuple((value >> shift & 255) / 255 for shift in (16, 8, 0))

        ui = source(DIAG_UI)

        def palette(name):
            match = re.search(r"\b" + name + r"\s*(?::\s*Color)?\s*=\s*Color\(0xFF([0-9A-Fa-f]{6})\)", ui)
            self.assertIsNotNone(match, "в ApuDiagnosticsUi.kt нет цвета " + name)
            return rgb(match.group(1))

        def contrast(first, second):
            dark, light = sorted((checks.luminance(first), checks.luminance(second)))
            return (light + 0.05) / (dark + 0.05)

        # 1) Золотая кнопка: чернила DiagOnGold на ВСЕХ стопах градиента.
        on_gold = palette("DiagOnGold")
        for stop in ("DiagGoldLight", "DiagGold", "DiagGoldDeep"):
            with self.subTest(button_stop=stop):
                self.assertGreaterEqual(contrast(on_gold, palette(stop)), 4.5)

        danger_ink = rgb("7C231F")
        for danger_stop in ("FFFDDBDA", "FFEAB5BD"):
            with self.subTest(danger_button_stop=danger_stop):
                self.assertGreaterEqual(contrast(danger_ink, rgb(danger_stop)), 4.5)

        # Modern secondary actions: dark ink on calm neutral surfaces.
        for background in ("FFFFFF", "F7F7FB"):
            self.assertGreaterEqual(contrast(rgb("2B2748"), rgb(background)), 4.5)
        self.assertIn("ApuBubbleMutedColor: Color = HintBubbleMutedColor", checks.source("components/ApuBubble.kt"))
        quiet_ink = checks.color(checks.source("components/HintBubble.kt"), "HintBubbleMutedColor")
        self.assertGreaterEqual(contrast(quiet_ink, rgb("F1F1F8")), 4.5)

        # 2) Тёмная консоль: светлый текст и яркие краски ошибок на её подложке.
        surface = palette("DiagConsoleSurface")
        for ink in ("DiagConsoleText", "DiagConsoleTitle", "DiagConsoleWarn", "DiagConsoleBad"):
            with self.subTest(console_ink=ink):
                self.assertGreaterEqual(contrast(palette(ink), surface), 4.5)

        # 3) Подписи уровней на светлой карточке настроек (там же яйцо-карточка).
        card = checks.blend(
            checks.color(checks.source("components/ApuBubble.kt"), "ApuBubbleSurfaceColor"),
            (1, 1, 1),
            0.92,
        )
        for ink in ("0xFF0F7A52", "0xFF845808", "0xFFA64E12", "0xFFB23B32"):
            with self.subTest(level_ink=ink):
                self.assertGreaterEqual(contrast(rgb(ink[2:]), card), 4.5)

        # 4) Чернила уровня в коде — те же самые: текстом идёт тёмный набор,
        #    яркий остаётся заливкам. Иначе «ярче» снова станет «бледнее».
        for ink in ("Color(0xFF0F7A52)", "Color(0xFF845808)", "Color(0xFFA64E12)"):
            with self.subTest(ink_in_code=ink):
                self.assertIn(ink, ui)
        self.assertIn("DiagnosticsLevel.BAD -> ApuSettingsDangerColor", ui)

        # 5) Объём и блеск на месте: тень (диагностика), блик, отклик на нажатие.
        for marker in ("fun Modifier.diagnosticsGloss(", "fun Modifier.diagnosticsLift(",
                       "shadow(elevation", "drawWithCache", "scaleX = scale"):
            with self.subTest(marker=marker):
                self.assertIn(marker, ui)

    def test_action_labels_are_centred_without_icon_bias(self):
        ui = source(DIAG_UI)
        button = ui[ui.index("fun ApuDiagnosticsActionButton("):ui.index("private fun Modifier.clickableDiag(")]
        for marker in (
            "contentAlignment = Alignment.Center",
            "textAlign = TextAlign.Center",
            "Modifier.padding(horizontal = labelGutter)",
            "Modifier.align(Alignment.CenterStart).size(20.dp)",
            "progress || (icon != null && !compact)",
            "heightIn(min = 52.dp)",
            "RoundedCornerShape(16.dp)",
            ".clickableDiag(interaction, enabled, onClick)",
        ):
            self.assertIn(marker, button)
        self.assertNotIn("Column(", button)  # no icon stacked above an off-centre label
        self.assertNotIn(".diagnosticsGloss(", button)
        self.assertNotIn(".apuShineSweep(", button)
        self.assertNotIn(".height(52.dp)", button)  # large fonts must be allowed to grow
        screen = source(SCREEN)
        actions = screen[screen.index("// На узком экране четыре кнопки"):screen.index("muteScope?.let { scope ->")]
        self.assertEqual(actions.count(".height(IntrinsicSize.Min)"), 2)
        self.assertEqual(actions.count("Modifier.weight(1f).fillMaxHeight()"), 4)

    def test_logs_window_keeps_the_house_style(self):
        """Окно «Логи»: яркий премиальный вид на house-подложке."""
        ui = source(DIAG_UI)
        for marker in (
            "ApuDiagnosticsHero(",
            "ApuDiagnosticsVerdictPill(",
            "ApuDiagnosticsEmblem(",
            "ApuDiagnosticsGlassChip(",
            "ApuDiagnosticsLegend",
            "ApuDiagnosticsDivider",
            "ApuDiagnosticsLevelWell(",
            "ApuDiagnosticsTrafficLights(",
            "ApuDiagnosticsActionButton(",
            # Отклик на нажатие — своё сжатие, без «ряби» Material.
            "collectIsPressedAsState()",
            "animateFloatAsState(",
            "indication = null",
            "diagnosticsGloss(",
            "diagnosticsLift(",
            "stringResource(R.string.diag_verdict_ok)",
            "stringResource(R.string.diag_verdict_warn)",
            "stringResource(R.string.diag_verdict_bad)",
            "stringResource(R.string.diag_lvl_ok)",
            "stringResource(R.string.diag_lvl_info)",
            "stringResource(R.string.diag_lvl_warn)",
            "stringResource(R.string.diag_lvl_bad)",
            "stringResource(R.string.diag_full_report)",
            "fun diagnosticsReportAnnotated(",
            "withStyle(",
            "ApuSettingsCard(",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, ui)
        # Краски берутся у house style, а не выдумываются на месте.
        self.assertIn("diagnosticsLevelColor(level)", ui)
        self.assertIn("Color(0xFF2B2748)", ui)
        self.assertIn("ApuSettingsDangerColor", ui)
        # Яркое — в заливках, читаемое — в тексте: оба набора обязаны жить рядом.
        self.assertIn("fun diagnosticsLevelInkColor(", ui)
        self.assertIn("fun diagnosticsLevelColor(", ui)
        # Раскраска не меняет ни одного символа: текст остаётся исходным,
        # поэтому копия разойдётся с экраном только по недосмотру — не сейчас.
        self.assertIn("if (style == null) append(line) else withStyle(style) { append(line) }", ui)
        # Правило подсветки — чистая функция в слое отчёта (её гоняют JVM-тесты),
        # а не набор шаблонов внутри композабла.
        report = source(DIAG / "DiagnosticsReport.kt")
        for marker in (
            "enum class DiagnosticsLineTone",
            "fun diagnosticsLineTone(",
            "toneSectionRegex",
            "toneBadJournalRegex",
            "toneWarnJournalRegex",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, report)
        tests = source(ROOT / "android-app/app/src/test/java/com/vladimir/messenger/data/diagnostics/DiagnosticsReportTest.kt")
        for marker in (
            "reportHighlightMarksSectionsFailuresAndWarnings",
            "reportHighlightKeepsEveryCharacterOfTheShownText",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, tests)

    def test_log_lines_lose_payloads_and_keep_the_clock(self):
        """Ошибки первого отчёта владельца (2026-10-06) не должны вернуться."""
        report = source(DIAG / "DiagnosticsReport.kt")
        for marker in (
            "hidePayloadBodies",
            "collapseRepeatedLogLines",
            "payload=[скрыто]",
            "ipv6CompressedRegex",
            "ipv6FullRegex",
            "uuidRegex",
            "countLogcatSeverities",
            "clipLogcatLine",
            "TransferErrorText",
            # Шапку logcat из счётчика строк убираем: иначе он читается как «#-# #:#:#.#».
            "threadtimePrefixRegex",
            "pluralLines",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, report)
        collector = source(DIAG / "TransferDiagnostics.kt")
        for marker in (
            "DiagnosticsPrivacy.hidePayloadBodies(",
            "DiagnosticsPrivacy.prioritizeLogcatErrors(",
            "queueOwnEvictions = evictionScan.count",
            "private fun isRelevantProcessLog(line: String)",
            # 2026-12-28: проверка уровня переехала в чистый помощник
            # logcatErrorPasses (любой тег нашего PID, кроме файловых);
            # прежний белый список safeErrorTag прятал ошибки остальных тегов.
            "DiagnosticsPrivacy.logcatErrorPasses(line, fileLogTags)",
            "UpdateDiagnosticsStore.snapshot(context)",
            "queueRecipients = queueStat(all, \"получателей=\")",
            "stunFailedCycles = all.count",
            "stunSuccessfulBindings = all.count",
            "severities = DiagnosticsPrivacy.countLogcatSeverities(all)",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, collector)
        tests = source(
            ROOT / "android-app/app/src/test/java/com/vladimir/messenger/data/diagnostics/DiagnosticsReportTest.kt"
        )
        for test in (
            "logTimestampsSurviveRedaction",
            "mqttPayloadBodiesNeverReachTheReport",
            "repeatedLogLinesCollapseInsteadOfFillingTheReport",
            "freshBrokerErrorShowsUpInTheSummary",
            "seedingIsSharingNotWorkInProgress",
            "failureCodesExplainTheFailureCount",
            # 2026-10-07: «мои сообщения доходят, а от него нет» — направление
            # переписки и причины потери входящих должны быть в отчёте.
            "summarySpotsOutgoingWithoutIncoming",
            "cubotReportShowsLocalCryptoAndRealSwarmWithoutDiagnosingPeerFromFailedOpens",
            "messageSectionShowsDirectionsAndReasons",
            "quietSessionIsNotAWarning",
            "healthyExchangeReadsAsOk",
            "relayQueueOverflowIsExplainedNotJustCounted",
            "peerKeyChangeExplainsSilentChat",
            "offlineQueueIsNotMistakenForSilence",
            "queueIsSplitBetweenOwnAndForeign",
            "ownQueueEvictionsAreReportedAsCumulativeRamCachePressure",
            "ownQueueEvictionCounterResetsAtTheNewestCoreStartAndUsesLegacySamples",
            "seedingWaitsForAReceiverAndHistoricalStunFailureIsExplained",
            "messageUuidsAreRedactedFromJournalAndLogcat",
            "logcatCountsWarningsAndErrorsAndKeepsHeartbeatTail",
            "logcatErrorPriorityKeepsEAndFLinesWithinTheReportLimit",
            "absolutePathsAndNamedFileFieldsAreRedacted",
            "updatePolicyFallsBackOnlyWhenTheDirectCheckDidNotConfirmCurrentVersion",
            "updateSectionExplainsCheckSourceAndNotificationWithoutUrls",
            "foreignQueueAloneIsNotAWarning",
            "refusedSendIsNamedInTheSummary",
        ):
            with self.subTest(test=test):
                self.assertIn(test, tests)

    def test_transfer_failures_are_explained_by_codes(self):
        dao = source(MAIN / "data/local/dao/FileTransferDao.kt")
        self.assertIn("transferErrorCounts", dao)
        self.assertIn("lastFailureAtMs", dao)
        report = source(DIAG / "DiagnosticsReport.kt")
        self.assertIn("ошибок=${sums.failed} (за всё время работы приложения)", report)
        self.assertIn('appendLine("раздаётся=${sums.seeding}")', report)
        self.assertIn("TransferErrorText.explain(failure.code)", report)

    def test_private_payload_fails_closed_and_auto_seed_has_a_durable_retry_budget(self):
        bridge = source(MAIN / "data/RustBridge.kt")
        policy = source(MAIN / "data/security/OutgoingPayloadPolicy.kt")
        seeder = source(MAIN / "data/update/ApkSeeder.kt")
        self.assertIn("val payload = sealOutgoing(recipientId, text) ?: return false", bridge)
        self.assertIn("val sealed = sealOutgoing(recipientId, payload) ?: return false", bridge)
        self.assertIn("OutgoingPayloadPolicy.prepare(recipientId, text)", bridge)
        self.assertNotIn("MessageSealer.seal(context, recipientId, text) ?: text", bridge)
        self.assertIn("return result.takeIf { SealedWire.decode(it) != null }", policy)
        self.assertIn("FileTransferWire.decodeHelloBinding(text)", policy)
        self.assertIn("selfSeedMutex.withLock", seeder)
        self.assertIn("SelfSeedRetryPolicy.mayAttempt(", seeder)
        self.assertIn("IdentitySigningKeyStore.mode(appContext) == IdentitySigningKeyStore.Mode.READY", seeder)
        self.assertIn("FileExchangeKeyStore.mode(appContext) == FileExchangeKeyStore.Mode.READY", seeder)
        self.assertIn(".putLong(SELF_SEED_RETRY_AT, now).commit()", seeder)
        script = source(ROOT / "scripts/ci/check-chat-history.sh")
        for test in ("OutgoingPayloadPolicyTest.kt", "SelfSeedRetryPolicyTest.kt"):
            self.assertIn(test, script)

    def test_messages_report_both_directions_and_reasons(self):
        """Жалоба «от него не приходит» должна разбираться по отчёту, а не на слух."""
        # Строка про несовпавший ключ переехала в отдельный файл рядом
        # (правило god-файлов), поэтому контракт смотрит на оба файла.
        # Строки очереди ядра живут в `OwnQueueExplanation.kt`: `DiagnosticsReport.kt`
        # упёрся в потолок размера (правило god-файлов), поэтому контракт смотрит
        # на оба файла — иначе он проверял бы только отсутствие строки.
        report = (source(DIAG / "DiagnosticsReport.kt") + source(DIAG / "KeyMismatchReport.kt")
                  + source(DIAG / "OwnQueueExplanation.kt"))
        for marker in (
            "const val MSG_IN = ",
            "const val MSG_OUT = ",
            "const val MSG_ACK = ",
            "const val MSG_IN_NOT_OPENED = ",
            "const val MSG_IN_LOCAL_CRYPTO_UNAVAILABLE = ",
            "const val MSG_IN_NOT_OPENED_STALE = ",
            "signed_direct_swarm_peers=",
            "external_transport_allowed_now=",
            "signing_seed_keystore=",
            "installed_signing_identity=",
            "signing_install_before_core=",
            "file_exchange_install_before_core=",
            "signing_routing_matches_core=",
            "file_exchange_keystore=",
            "const val MSG_IN_BAD_SENDER = ",
            "const val MSG_PEER_KEY_CHANGED = ",
            "const val MSG_SEND_FAILED = ",
            "const val MSG_QUEUED_OFFLINE = ",
            "private fun messageLine(",
            "private fun StringBuilder.appendMessages(",
            "входящих показано=",
            "не вскрылось (попытки; адресат/причина не подтверждены)=",
            "из них при неготовой локальной identity при старте=",
            "не вскрылось рядом с успешным открытием (возможны копии в пути)=",
            "ядро передало сигналов=",
            "пересылка: отброшено из-за полной очереди=",
            "очередь ядра: своё ждёт получателя=",
            "очередь ядра: чужая пересылка=",
            "очередь ядра: получателей=",
            "вытеснений своих из RAM-кэша=",
            "STUN в выборке:",
            "уровни в ограниченной выборке logcat:",
            "лимит на получателя был исчерпан",
            "смена ключа у собеседника (раз)=",
            "отложено (ожидает связь/ключи; сколько раз отправка осталась в очереди)=",
            "не ушло (узел отказал или нет сети)=",
            "личность собеседника вне приложения перед обновлением QR",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, report)
        # «Входящих нет, а свои уходят и подтверждаются» — предупреждение, а не
        # строка «всё хорошо»: ровно это владелец и увидел на телефоне.
        self.assertIn("входящих нет, а отправлено", report)
        collector = source(DIAG / "TransferDiagnostics.kt")
        for marker in (
            "fun noteMessageIncoming(",
            "fun noteMessageOutgoing(",
            "fun noteDeliveryAck(",
            "fun noteSealedNotOpened(",
            "DiagnosticKeyProbe.read(context, KEY_MODE_BUDGET_MS)",
            "RustBridge.liveSwarmPeerIds()",
            "RustBridge.externalTransportAllowed()",
            "fun noteCryptoBootstrap(",
            "fun noteBadSender(",
            "fun notePeerKeyChanged(",
            "fun noteMessageSendFailed(",
            "fun noteMessageQueuedOffline(",
            "lastIncomingAtMs",
            "private fun scanLogcat(",
            "coreMessageSignals = all.count",
            "relayQueueFull = all.count",
            "Relay-очередь получателя переполнена",
            "MessageReceived EMITTED",
            "Relay-очередь: своих=",
            "private fun queueStat(",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, collector)
        # Хуки обязаны стоять там, где сообщение входит и выходит: счётчик без
        # вызова — это «голословный» отчёт, за который уже был разбор.
        service = source(MAIN / "service/CoreServerService.kt")
        for marker in (
            "TransferDiagnostics.noteMessageIncoming()",
            # Недавно успешное открытие и локальная готовность снижают ложные
            # предупреждения; ни то, ни другое не доказывает рассинхрон ключа.
            "noteSealedNotOpened(",
            "senderKeyKnown = known,",
            "staleKeyCopy = leftover,",
            "localIdentityUnavailable = !localCryptoReadyAtStartup,",
            "matchesCoreRouting = nodeId != null && legacyRoutingId == nodeId",
            "TransferDiagnostics.noteCryptoBootstrap(signingInstall, fileExchangeInstall, matchesCoreRouting)",
            "isWorkingRecently(applicationContext, senderId)",
            "TransferDiagnostics.noteBadSender()",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, service)
        receiver = source(MAIN / "data/file/FileTransferReceiver.kt")
        for marker in (
            "HelloResult.REJECTED_KEY_CHANGED",
            "TransferDiagnostics",
            "notePeerKeyChanged(",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, receiver)
        chat = source(MAIN / "data/repository/ChatRepository.kt")
        for marker in (
            ".noteMessageOutgoing()",
            "TransferDiagnostics.noteDeliveryAck()",
            "noteMessageQueuedOffline()",
            "noteMessageSendFailed(e.javaClass.simpleName)",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, chat)

    def test_core_queue_separates_own_from_foreign(self):
        """Своя переписка не может быть отказана или вытеснена чужой пересылкой."""
        queue = source(ROOT / "rust-core/src/network/relay_queue.rs")
        for marker in (
            "MAX_OWN_PER_RECIPIENT",
            "MAX_OWN_TOTAL",
            "pub fn enqueue_own(",
            "fn evict_oldest_own_for(",
            "fn evict_oldest_own(",
            "pub fn own_count(",
            "pub fn foreign_count(",
            "pub struct RelayQueueStats",
            "own_capacity_evictions: AtomicUsize",
            "self.own_capacity_evictions.fetch_add(1, Ordering::Relaxed)",
            "pub fn stats(",
        ):
            with self.subTest(marker=marker):
                # Короткое сообщение: упавший assertIn печатает весь файл, а
                # этот текст уходит в комментарий к PR (2026-10-06).
                self.assertTrue(marker in queue, f"нет маркера {marker} в relay_queue.rs")
        # Лимиты получателя/очереди считают ТОЛЬКО чужое.
        for marker in (
            "fn enqueue_foreign(",
            "self.foreign_for_locked(&entries, &msg.recipient)",
            "self.foreign_count_locked(&entries) >= self.max_total",
            # Своё идёт первым и в выдаче получателю, и в gossip-раунде.
            "b.own",
        ):
            with self.subTest(marker=marker):
                self.assertTrue(marker in queue, f"нет маркера {marker} в relay_queue.rs")
        core = source(ROOT / "rust-core/src/engine/core.rs")
        for marker in (
            "enqueue_own_returning_coalesced(prepared.message)",
            "q.enqueue_own_returning_coalesced(next_hop_message)",
            "let is_own_origin = next_hop_message.origin_sender == node_id;",
            "queue.enqueue_own_returning_coalesced(record)",
            "Always emit a startup snapshot",
            "own_capacity_evictions={})",
            # Сигналы отдельно от переписки: в журнале и в отчёте видно, чем
            # занят резерв «своих» (владелец 2026-10-07).
            "Relay-очередь: своих={}",
            "stats.total > 0 || stats.own_capacity_evictions > 0",
            "вытеснено-своих={}",
            "MAX_TOTAL + MAX_OWN_TOTAL",
            # Подтверждённый Android ACK всё ещё освобождает свой резерв.
            "super::mesh_cleanup::confirmed_local(",
        ):
            with self.subTest(marker=marker):
                self.assertTrue(marker in core, f"нет маркера {marker} в core.rs")
        # Sender-less legacy MQTT ACKs are now rejected because the broker
        # event does not authenticate its publisher. Only the signed/scoped
        # receipt path may commit delivery state or release custody.
        ack = core[core.index("if is_unauthenticated_legacy_mqtt_ack(&evt.payload)"):
                   core.index('} else if evt.payload.starts_with("relay|")')]
        self.assertIn("unauthenticated legacy delivery ACK ignored", ack)
        self.assertNotIn("CoreEvent::MessageDelivered", ack)
        self.assertNotIn("remove_delivered_own", ack)
        self.assertNotIn("remove_encrypted", ack)
        cleanup = source(ROOT / "rust-core/src/engine/mesh_cleanup.rs")
        self.assertIn("q.remove_delivered_own(message_id)", cleanup)
        self.assertIn("remove_encrypted_own(", cleanup)
        store = source(ROOT / "rust-core/src/storage/relay_store.rs")
        self.assertIn("record.origin_sender != local_node", store)
        coordinator = source(MAIN / "service/DeliveryReceiptCoordinator.kt")
        self.assertLess(coordinator.index("val changed = update(messageId)"),
                        coordinator.index("if (alreadyCommitted) release(messageId)"))
        service = source(MAIN / "service/CoreServerService.kt")
        self.assertIn("routeOutgoingDeliveryAck(messageId", service)
        routing = source(MAIN / "service/ScopedDeliveryRouting.kt")
        # Sender-less legacy MQTT is rejected before any Room write or custody release.
        legacy = routing[routing.index("if (senderId == null) {"):routing.index("val result = applyPeerScopedDeliveryAck(")]
        self.assertIn("return false", legacy)
        self.assertNotIn("applyOutgoingDeliveryAck(", legacy)
        self.assertNotIn("release(messageId)", legacy)
        # Ветка с заявленным отправителем: сверка строки с получателем идёт
        # РАНЬШЕ снятия удержания — иначе чужой узел снимал бы нашу резервную
        # копию, назвавшись получателем.
        scoped = routing[routing.index("val result = applyPeerScopedDeliveryAck("):]
        self.assertLess(scoped.index("applyPeerScopedDeliveryAck("), scoped.index("release(messageId)"))
        self.assertLess(scoped.index("release(messageId)"), scoped.index("forward?.invoke()"))
        self.assertIn("result == ScopedDeliveryAck.UPDATED || result == ScopedDeliveryAck.ALREADY_COMMITTED", routing)
        self.assertIn("if (result != ScopedDeliveryAck.REJECTED)", routing)  # MISSING may exist on the partner
        scoped = source(MAIN / "data/receipt/ScopedDeliveryAck.kt")
        for marker in ("database.withTransaction", "!row.isFromMe", 'row.channel == "GROUP"',
                       "?: return@withTransaction ScopedDeliveryAck.MISSING",
                       "database.groupDao().getGroupById(row.chatId)", "OutboxRecipient.forMessage(row, chat.contactId) != senderId"):
            self.assertIn(marker, scoped)
        ffi = source(ROOT / "rust-core/src/lib.rs")
        ffi_event = ffi[ffi.index("fn event_to_ffi("):ffi.index("// Error type", ffi.index("fn event_to_ffi("))]
        self.assertIn("sender_id: None", ffi_event)
        delivered = ffi_event[ffi_event.index("CoreEvent::MessageDelivered { message_id }"):ffi_event.index("CoreEvent::Error")]
        self.assertNotIn("sender_id", delivered)  # None, not an empty string, reaches Kotlin
        events = source(ROOT / "rust-core/src/engine/events.rs")
        self.assertIn("fn delivery_ack_ffi_preserves_absent_sender()", events)
        self.assertIn("markMessageDelivered(ackedId, senderId) { mirror?.publishEnvelope", service)
        self.assertIn("private suspend fun markMessageDelivered(messageId: String, senderId: String? = null", service)
        self.assertIn("markMessageDelivered(messageId, event.senderId)", service)
        deferred = source(MAIN / "data/schedule/DeferredDelivery.kt")
        self.assertIn("DeferredDeliveryPolicy.matchesTransportAckPeer(peer, senderId)", deferred)
        self.assertIn('DeferredWire.transportId(letter.id, peer, "normal$index") else letter.id', deferred)
        groups = source(MAIN / "di/GroupsModule.kt")
        self.assertIn("RustBridge.sendMessage(groupFanoutId(groupId, recipientId, envelope)", groups)
        self.assertLess(routing.index("noteTransport(messageId, senderId)"), routing.index("applyPeerScopedDeliveryAck("))
        repository = source(MAIN / "data/repository/ChatRepository.kt")
        incoming = repository[repository.index("suspend fun applyMirrorIncoming("):repository.index("suspend fun applyMirrorSent(")]
        sent = repository[repository.index("suspend fun applyMirrorSent("):repository.index("suspend fun scheduledRecipient(")]
        self.assertIn("applyPeerScopedDeliveryAck(database, it, row.senderId", incoming)
        self.assertIn("isServicePacket(row.content)) return", sent)
        self.assertNotIn("markOutgoingMessageDelivered", sent)  # an outgoing ACK is not a receipt
        self.assertIn("applyPeerScopedDeliveryAck(database, it, senderId", repository)
        # Уборка UUID-квитанций вынесена в ChatJunkCleanup (god-файл режется
        # по швам); поведение обязано сохраниться, место жительства — нет.
        cleanup = source(MAIN / "data/repository/ChatJunkCleanup.kt")
        self.assertIn("messageDao.deliveryAckJunkRows(pattern)", cleanup)
        self.assertIn("ChatJunkCleanup.deliveryAckJunk(messageDao, chatDao)", repository)
        self.assertIn("RustBridge::confirmMessageDelivered", service)
        self.assertIn("acknowledgeStoredIncomingText(messageId", service)
        self.assertIn("sealed && MessageSealer.openedByExpectedSender(rawText, senderId)", service)
        self_filter = service[service.index("if (myNodeId.isNotBlank() && senderId == myNodeId)"):
                              service.index("// ШИФРОВАНИЕ: конверт вскрывается ДО любых разборщиков")]
        self.assertIn("canAcknowledgeSelfEcho(sealed, preopened)", self_filter)
        self.assertIn("(!sealed || opened != null)", coordinator)
        self.assertIn("!DeliveryAckWire.isPacket(opened)", coordinator)  # no ACK-of-ACK
        self.assertLess(coordinator.index("if (!storedIncomingText("), coordinator.index("if (!openedByExpectedSender())"))
        self.assertLess(coordinator.index("if (!openedByExpectedSender())"), coordinator.index("sendAck(true)"))
        # Neither a merely recognized group packet nor a CF duplicate proves
        # a durable personal message/sender match for mesh cleanup. CF must
        # open before deduplication: an unopenable copy cannot receive an ACK
        # based solely on another row that happens to have the same ID.
        # Якорь — сам вызов, без «if (…»: замер этапов (2026-11-24) оборачивает
        # вызов в `ingressStage("msg_group") { … }`, и проверка не должна
        # ломаться от разметки, смысл которой она не проверяет.
        group_start = service.index('if (ingressStage("msg_group")')
        group = service[group_start:service.index("// Реакции на сообщения:", group_start)]
        self.assertIn("IncomingAckDeduplicator.sendDeliveryAck(messageId, senderId, rawText)", group)
        incoming_ack = source(MAIN / "service/IncomingAckDeduplicator.kt")
        self.assertIn("com.vladimir.messenger.data.RustBridge.sendDeliveryAck(", incoming_ack)
        self.assertIn("if (accepted) recordAcknowledged(senderId, messageId, wireText, roomCommitted)", incoming_ack)
        self.assertNotIn("roomCommitted = true", group)
        cf_start = service.index("is RelayEnvelope.Parsed.Message -> {")
        cf_duplicate = service.index("if (existingMsg != null && cfContent != null) {", cf_start)
        cf_new = service.index("if (cfContent == null) {", cf_duplicate)
        cf = service[cf_duplicate:cf_new]
        self.assertLess(service.index("PushControlIngress.reservedUnlessEpochAvailable(applicationContext, cfContent", cf_start), cf_duplicate)
        self.assertIn("classifyCfDuplicate(existingMsg.isFromMe, existingMsg.senderId, existingMsg.content, senderId", cf)
        self.assertIn("MessageSealer.openedByExpectedSender(parsed.content, senderId)", cf)
        self.assertIn("if (DeliveryAckWire.isPacket(incomingText)) incomingText else storedText", coordinator)
        self.assertIn("CfDuplicateAction.ApplyAck(DeliveryAckWire.messageId(ackText))", coordinator)
        self.assertIn("CfDuplicateAction.Ignore", cf)
        self.assertIn("CfDuplicateAction.AcknowledgeText ->", cf)
        self.assertIn("RustBridge.sendDeliveryAck(messageId, senderId)", cf)
        self.assertNotIn("roomCommitted = true", cf)
        self.assertNotIn("acknowledgeStoredIncomingText", cf)
        bridge = source(MAIN / "data/RustBridge.kt")
        self.assertIn("captured.confirmMessageDelivered(messageId)", bridge)

    def test_service_signals_do_not_take_the_correspondence_reserve(self):
        """Владелец 2026-10-07: «своё ждёт получателя=1000», а внутри — сигналы.

        Сигналы транспорта и пакеты файловой передачи шли тем же путём, что
        переписка, жили в очереди НЕДЕЛЮ и вытесняли настоящие сообщения.
        Теперь у них свой короткий срок и свой маленький запас.
        """
        queue = source(ROOT / "rust-core/src/network/relay_queue.rs")
        for marker in (
            "pub enum RelayPayloadKind",
            "pub fn payload_kind(payload: &[u8]) -> RelayPayloadKind",
            "pub const TRANSIENT_SIGNAL_TTL",
            "pub const FILE_PACKET_TTL",
            "pub const MAX_OWN_TRANSIENT",
            "fn own_transient_count_locked(",
            "fn oldest_own_transient(",
            "pub own_transients: usize",
            "pub fn own_transient_count(",
        ):
            with self.subTest(marker=marker):
                self.assertTrue(marker in queue, f"нет маркера {marker} в relay_queue.rs")
        # Ранг ходит под видом «печатает…», но остаётся перепиской: это признание
        # собеседника, его нельзя терять как сигнал.
        self.assertTrue(
            'b"APUTYP1|APURANK1|"' in queue,
            "ранг обязан оставаться перепиской (APUTYP1|APURANK1|)",
        )
        # Резерв переписки считается БЕЗ служебного.
        self.assertTrue(
            "filter(|e| e.own && !e.kind.is_transient())" in queue,
            "своя переписка считается отдельно от сигналов",
        )
        core = source(ROOT / "rust-core/src/engine/core.rs")
        offline = source(ROOT / "rust-core/src/network/offline_send.rs")
        self.assertTrue(
            "RelayPayloadKind::ServiceSignal => {" in offline,
            "срок сигнала задаётся при подготовке отправки",
        )
        self.assertTrue(
            "ttl_secs, TRANSIENT_SIGNAL_TTL.as_secs()" in offline
            or "TRANSIENT_SIGNAL_TTL.as_secs()" in offline,
            "короткий срок уезжает и в конверт (ttl в секундах)",
        )
        # Дублировать сигналы в durable-хранилище незачем, а накопленные — убираем.
        self.assertTrue(
            "payload_kind.is_transient()" in core,
            "сигналы не пишутся в durable-хранилище",
        )
        self.assertTrue(
            "убрано {} служебных записей" in core,
            "накопленные сигналы убираются при восстановлении",
        )

    def test_sealed_file_fragments_cannot_fill_the_correspondence_reserve(self):
        queue = source(ROOT / "rust-core/src/network/relay_queue.rs")
        offline = source(ROOT / "rust-core/src/network/offline_send.rs")
        core = source(ROOT / "rust-core/src/engine/core.rs")
        router = source(MAIN / "data/file/FileTransferRouter.kt")
        wire = source(MAIN / "data/file/FileTransferWire.kt")
        seeder = source(MAIN / "data/file/GroupFileSeeder.kt")
        report = source(DIAG / "DiagnosticsReport.kt")
        for marker in (
            "pub fn message_kind(message_id: &str, chat_scope: &str, payload: &[u8])",
            'message_id.starts_with("frag-")',
            "rest.as_bytes()[..32].iter().all(u8::is_ascii_hexdigit)",
            "fn sealed_file_fragment_uses_transient_reserve_without_reclassifying_chats()",
        ):
            self.assertIn(marker, queue)
        self.assertIn("message_kind(message_id, chat_scope, payload)", offline)
        self.assertIn("message_kind(\n            &message_id,", core)
        self.assertIn("FileTransferWire.relayFallbackMessageId(recipientId, payload)", router)
        self.assertIn('append("frag-")', wire)
        self.assertIn("apkDirectTransport = apkDirectOnly", router)
        self.assertIn("if (transfer.chatId == ApkUpdate.CHAT_ID) apkDirectTransport else directTransport", seeder)
        self.assertIn("file_broker_fallback_attempts=", report)
        self.assertIn("apk_direct_unreachable=", report)

    def test_mqtt_is_explained_by_one_shared_parser(self):
        view_model = source(VIEW_MODEL)
        self.assertIn("MqttLinkText.humanize(mqttLine)", view_model)
        self.assertNotIn("private fun humanizeMqttLine", view_model)
        self.assertNotIn("private fun mqttHumanError", view_model)
        self.assertTrue((DIAG / "MqttLinkText.kt").exists())

    def test_hooks_write_only_metadata(self):
        for relative in HOOK_FILES:
            path = MAIN / relative
            with self.subTest(file=relative):
                self.assertTrue(path.exists(), f"нет файла-хука {relative}")
                text = strip_comments(source(path))
                self.assertIn("TransferDiagnostics.", text)
                for span in call_spans(text, "TransferDiagnostics.record"):
                    for forbidden in FORBIDDEN_IN_EVENTS:
                        self.assertNotIn(
                            forbidden, span,
                            f"{relative}: в журнал уходит {forbidden} — это запрещено (приватность)",
                        )
                for method in (
                    "TransferDiagnostics.recordSuccess",
                    "TransferDiagnostics.recordWarning",
                    "TransferDiagnostics.recordFailure",
                ):
                    for span in call_spans(text, method):
                        for forbidden in FORBIDDEN_IN_EVENTS:
                            self.assertNotIn(forbidden, span, f"{relative}: {method} с {forbidden}")

    def test_update_check_fallback_and_notification_state_are_reported_safely(self):
        report = source(DIAG / "DiagnosticsReport.kt") + source(DIAG / "UpdateDiagnosticsReport.kt")
        collector = source(DIAG / "TransferDiagnostics.kt")
        store = source(MAIN / "service/UpdateDiagnosticsStore.kt")
        checker = source(MAIN / "service/UpdateChecker.kt")
        notifier = source(MAIN / "service/UpdateNotifier.kt")
        worker = source(MAIN / "worker/UpdateCheckWorker.kt")
        tests = source(ROOT / "android-app/app/src/test/java/com/vladimir/messenger/service/UpdateCheckerTest.kt")

        for field in (
            "last_check_trigger=", "last_check_source=", "last_check_result=",
            "github_http_status=", "relay_http_status=", "last_notification_attempt_result=",
            "notifications_allowed=", "update_channel_enabled=",
        ):
            with self.subTest(field=field):
                self.assertIn(field, report)
        self.assertIn("UpdateDiagnosticsStore.snapshot(context)", collector)
        self.assertIn("UpdateDiagnosticsStore.begin", checker)
        self.assertIn("UpdateDiagnosticsStore.markHttp", checker)
        self.assertIn("shouldTryRelayFallback(trace.githubOutcome)", checker)
        self.assertIn('trigger = "background"', worker)
        self.assertIn("UpdateDiagnosticsStore.recordNotification", notifier)
        self.assertIn("permission_blocked", notifier)
        self.assertIn("channel_blocked", notifier)
        self.assertIn("updateNotificationSkipReason", notifier)
        self.assertIn("normalizeUpdateVersion", notifier)
        self.assertIn("notifyPendingOfficialRelease", notifier)
        main = source(MAIN / "MainActivity.kt")
        self.assertIn("CoreStatus.ready.first { it }", main)
        self.assertIn("recordStartupWait", main)
        self.assertIn("retryUpdateNotificationAfterPermission", main)
        self.assertIn("notifyOfficialRelease(release)", main)
        update_report = source(DIAG / "UpdateDiagnosticsReport.kt")
        for field in ("startup_core_ready=", "startup_wait_ms=", "pending_official_version="):
            with self.subTest(field=field):
                self.assertIn(field, update_report)
        # Only safe tokens/statuses are persisted; release URLs, notes, and body text stay out.
        for forbidden in ("downloadUrl", "releaseNotes", "httpGet(", "RELAY_BASE"):
            with self.subTest(forbidden=forbidden):
                self.assertNotIn(forbidden, store)
        for test in (
            "tries relay fallback when GitHub is unavailable or malformed",
            "maps endpoint failures separately from a confirmed up to date result",
        ):
            with self.subTest(test=test):
                self.assertIn(test, tests)

    def test_external_stun_and_secondary_broker_refusals_keep_their_fallbacks(self):
        ice = source(ROOT / "rust-core/src/network/ice.rs")
        core = source(ROOT / "rust-core/src/engine/core.rs")
        mqtt = source(ROOT / "rust-core/src/network/mqtt_transport.rs")
        fanout = source(ROOT / "rust-core/src/network/mqtt_fanout.rs")
        workflow = source(ROOT / ".github/workflows/build-release.yml")

        for marker in (
            "try_stun_servers(servers, Self::get_external_address)",
            "Err(IceError::AllServersFailed)",
            "fn stun_fallback_uses_next_endpoint_after_a_temporary_refusal",
            "fn all_stun_refusals_return_a_recoverable_error_after_all_attempts",
        ):
            with self.subTest(source="STUN", marker=marker):
                self.assertIn(marker, ice)
        for marker in (
            "StunClient::get_external_address_from_any(DEFAULT_STUN_SERVERS)",
            "STUN: all servers failed",
            # Потолок паузы после полного отказа STUN поднят до 10 минут:
            # отчёт 2026-11-25 13:42 — 19 кругов «all servers failed» за
            # сессию при отказе DNS (docs/DIAG_2026-11-25_kingkong9_1342.md).
            "backoff_secs = std::cmp::min(backoff_secs.saturating_mul(2), 600)",
        ):
            with self.subTest(source="core STUN", marker=marker):
                self.assertIn(marker, core)
        for marker in (
            "MQTT_FAILOVER_TCP_ERRORS",
            "MQTT_FAILOVER_WSS_ERRORS",
            "MQTT_PREFER_WSS.store(true",
            "MQTT FAILOVER REVIEW",
            "state=backoff retry_in=",
        ):
            with self.subTest(source="MQTT", marker=marker):
                self.assertIn(marker, mqtt)
        self.assertIn("fanout_outcome_requires_at_least_one_real_target", fanout)
        self.assertIn("if !outcome.queued_any()", mqtt)
        self.assertIn("MQTT FANOUT DEGRADED", mqtt)
        self.assertIn("mqtt_fanout", workflow)
        self.assertIn('"network::ice::tests::$test"', workflow)
        self.assertIn("for test in stun_fallback_uses_next_endpoint_after_a_temporary_refusal", workflow)
        self.assertIn("all_stun_refusals_return_a_recoverable_error_after_all_attempts; do", workflow)

    def test_relay_storage_audit_is_read_only_bounded_and_after_partial(self):
        inspector = source(DIAG / "RelayStorageInspector.kt")
        for marker in ("OPEN_READONLY", "NO_LOCALIZED_COLLATORS", "CancellationSignal()",
                       "SAMPLE_ROWS_PER_TABLE = 512", "MAX_TOTAL_SAMPLE_ROWS = 2048",
                       "QUERY_BUDGET_MS = 2000L", "timer.shutdownNow()", "length($payloadColumn)"):
            self.assertIn(marker, inspector)
        for forbidden in (".getBlob(", ".readBytes(", ".execSQL(", "openOrCreateDatabase(",
                          "IdentitySigningKeyStore", "FileExchangeKeyStore", "decrypt(", "VACUUM", "wal_checkpoint"):
            self.assertNotIn(forbidden, inspector)
        collector = source(DIAG / "TransferDiagnostics.kt")
        self.assertGreater(collector.index("RelayStorageInspector.collect("), collector.index("onPartial?.invoke("))
        self.assertIn("facts.copy(relayStorage = storage, runtimeHealth = health,", collector)
        report = source(DIAG / "DiagnosticsReport.kt")
        self.assertIn("append(facts.relayStorage.render())", report)
        for lang in ("values", "values-en"):
            xml = source(ROOT / f"android-app/app/src/main/res/{lang}/strings.xml")
            self.assertIn('name="space_relay_note"', xml)
            queue = re.search(r'<string name="space_queue">(.*?)</string>', xml).group(1)
            self.assertNotIn("очередь сообщений", queue)
            self.assertNotIn("message queue", queue)
        script = source(ROOT / "scripts/ci/check-chat-history.sh")
        self.assertIn("RelayStorageDiagnosticsTest", script)

    def test_runtime_health_is_bounded_wired_and_payload_free(self):
        model = source(DIAG / "RuntimeHealth.kt")
        monitor = source(DIAG / "RuntimeDiagnostics.kt")
        probe = source(DIAG / "DiagnosticKeyProbe.kt")
        collector = source(DIAG / "TransferDiagnostics.kt")
        app = source(MAIN / "MessengerApplication.kt")
        report = source(DIAG / "DiagnosticsReport.kt")
        for marker in ("active.size >= 32", "candidate.ticket !== ticket", "pending != null", "if (!active", "exitHistory.take(3)"):
            self.assertIn(marker, model)
        for marker in ("generation.get() != epoch", "main.removeCallbacksAndMessages(probeToken)", "isInteractive", "scheduled?.cancel(false)", "60_000L", "throw cancelled", "throw error", "operations.finish(ticket, outcome)"):
            self.assertIn(marker, monitor)
        for forbidden in (".description", ".traceInputStream", ".processName", ".pid", "getStackTrace", "allStackTraces"):
            self.assertNotIn(forbidden, monitor)
        self.assertGreater(app.index("RuntimeDiagnostics.install(this)"), app.index("DeviceIdentityMarker.discardIfRestored"))
        self.assertIn("RuntimeDiagnostics.memoryTrim(level)", app)
        self.assertIn("append(facts.runtimeHealth.render())", report)
        self.assertIn("RuntimeDiagnostics.snapshot(context.applicationContext)", collector)
        for marker in ("existing != null && !existing.isDone", "newSingleThreadExecutor", "TimeUnit.MILLISECONDS", "TimeoutException", "IdentitySigningKeyStore.mode(app)", "FileExchangeKeyStore.mode(app)"):
            self.assertIn(marker, probe)
        for forbidden in (".cancel(", "ensureKey(", "reset(", "recreate("):
            self.assertNotIn(forbidden, probe)
        self.assertIn("RuntimeHealthTest", source(ROOT / "scripts/ci/check-chat-history.sh"))

    def test_network_capabilities_are_not_confused_with_delivery(self):
        collector = source(DIAG / "TransferDiagnostics.kt")
        report = source(DIAG / "DiagnosticsReport.kt")
        for marker in ("NET_CAPABILITY_VALIDATED", "NET_CAPABILITY_CAPTIVE_PORTAL", "isPrivateDnsActive", "restrictBackgroundStatus", "isBackgroundRestricted"):
            self.assertIn(marker, collector)
        self.assertIn("validated_by_android=", report)
        self.assertIn("не замер скорости", report)

    def test_operational_metrics_and_story_retries_are_wired_and_bounded(self):
        model = source(DIAG / "OperationalHealth.kt")
        journal = source(DIAG / "OperationalDiagnostics.kt")
        sender = source(MAIN / "data/story/DurableStorySender.kt")
        repo = source(MAIN / "data/repository/ChatRepository.kt")
        vm = source(MAIN / "ui/screens/chat/ChatListViewModel.kt")
        service = source(MAIN / "service/CoreServerService.kt")
        for marker in ("messages.size == 256", "peerRoutes.size >= 256", "enum class OperationalCounter", "class WakeHoldTracker"):
            self.assertIn(marker, model)
        for marker in ("phases.size > 64", "source.length() <= 32768", "AtomicFile", "latestWrite.getAndSet(null)"):
            self.assertIn(marker, journal)
        for forbidden in ("messageId", "peerId", "plaintext", "ciphertext", "fileName"):
            self.assertNotIn(forbidden, journal)
        for marker in ("story.createdAtMs", "queue.due(now, ownId)", "queue.contains(entry)", "queue.result(entry", "revoke:", "throw cancelled", "262144"):
            self.assertIn(marker, sender)
        self.assertIn("readBoundedDiagnosticText(input, 262144)", sender)
        self.assertNotIn("if (!target.baseFile.exists())", sender)
        self.assertIn("readBoundedDiagnosticText(input, 32768)", journal)
        for forbidden in ("http://", "https://", "ensureKey(", "reset("):
            self.assertNotIn(forbidden, sender)
        self.assertIn("StoryStore.persistForDelivery()", repo)
        self.assertIn("enqueueStory(story)", vm)
        self.assertIn("viewModel.acknowledgeError(message)", source(MAIN / "ui/screens/chat/ChatListScreen.kt"))
        self.assertIn("enqueueStory(story, revoke = true)", vm)
        self.assertIn("chatRepository.pumpStoryOutbox()", service)
        self.assertIn("OperationalDiagnostics.tracker.ack(messageId)", repo)
        self.assertIn("OperationalDiagnostics.tracker.persisted(messageId)", repo)
        cancel = source(MAIN / "data/schedule/DeferredDelivery.kt")
        self.assertIn("updated != null && newlyAcked", cancel)
        self.assertIn("OperationalCounter.SCHEDULE_CANCEL_ACK", cancel)
        self.assertIn("OperationalCounter.SCHEDULE_CANCEL_COMPLETED", cancel)
        self.assertIn("ScheduledSendStore.cancelDiagnostics()", source(DIAG / "TransferDiagnostics.kt"))
        inspector = source(DIAG / "RelayStorageInspector.kt")
        self.assertIn("WHERE expires_at_ms <= $nowMs", inspector)
        self.assertIn("MIN(expires_at_ms)", inspector)
        for name in ("OperationalHealthTest", "StoryDeliveryQueueTest"):
            self.assertIn(name, source(ROOT / "scripts/ci/check-chat-history.sh"))

    def test_ci_runs_the_pure_kotlin_diagnostics_tests(self):
        script = source(ROOT / "scripts/ci/check-chat-history.sh")
        self.assertIn("DiagnosticsReportTest.kt", script)
        self.assertIn("MqttLinkTextTest.kt", script)
        self.assertIn("UpdateCheckPolicy.kt", script)
        self.assertIn("UpdateCheckerTest.kt", script)
        self.assertIn("com.vladimir.messenger.service.UpdateCheckerTest", script)
        self.assertIn("com.vladimir.messenger.data.diagnostics.DiagnosticsReportTest", script)


    def test_own_queue_number_is_explainable_by_limit_and_age(self):
        """Владелец 2026-10-15: «своё ждёт получателя=1000» само по себе не

        отвечает, стоит очередь или течёт: то же число даёт и застрявшая на
        неделю переписка, и свежий поток, который просто не успевает уйти.
        Ядро теперь печатает рядом предел своего резерва и возраст старейшей
        своей записи, а отчёт показывает оба уточнения — и ничего не выдумывает,
        если старая сборка ядра их ещё не печатает.
        """
        core = source(ROOT / "rust-core/src/engine/core.rs")
        queue = source(ROOT / "rust-core/src/network/relay_queue.rs")
        for marker in (
            "предел-своих={}",
            "старейшее-своё={}",
            "старейшее-своё=нет",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, core)
        for marker in (
            "pub own_limit: usize",
            "pub own_oldest_age_ms: Option<i64>",
            "own_limit: self.max_own_total",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, queue)
        stats = queue[queue.index("pub fn stats"):queue.index("impl Default for RelayQueue")]
        # Возраст считается по СВОЕЙ переписке: служебное не в счёт.
        self.assertIn("e.own && !e.kind.is_transient()", stats)
        self.assertIn("e.own && e.kind.is_transient()", stats)
        self.assertIn("own_oldest_age_ms", stats)

        # Строка очереди вынесена в `OwnQueueExplanation.kt` (потолок god-файла),
        # поэтому проверяем оба файла вместе.
        report = source(DIAG / "DiagnosticsReport.kt") + source(DIAG / "OwnQueueExplanation.kt")
        self.assertNotIn("из них сигналов и пакетов", report)
        self.assertIn("отдельно сигналов и пакетов", report)
        self.assertNotIn('?: "нет (пусто)"', report)
        scan = source(DIAG / "TransferDiagnostics.kt")
        for marker in (
            "relayQueueOwnLimit",
            "relayQueueOwnOldestSecs",
            '"очередь ядра: своё ждёт получателя="',
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, report)
        for marker in (
            'queueStat(all, "предел-своих=")',
            'queueStat(all, "старейшее-своё=")',
            "queueOwnLimit",
            "queueOwnOldestSecs",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, scan)
        # Ноль вместо «нет данных» был бы выдумкой: оба уточнения необязательны.
        self.assertIn("facts.relayQueueOwnLimit?.let", report)
        self.assertIn("facts.relayQueueOwnOldestSecs?.let", report)
        # «старейшее-своё=нет» — это утверждение свежей сводки, а не пропуск
        # поля: разбор обязан вернуть «нет данных» и НЕ подхватывать число из
        # более старой строки (иначе «нет» превратилось бы в возраст очереди,
        # которая давно разошлась).
        self.assertIn("return digits.toLongOrNull()", scan)
        self.assertNotIn("if (digits.isNotEmpty()) return digits.toLongOrNull()", scan)


    def test_mqtt_packet_limit_is_ours_and_not_the_client_default(self):
        """2026-10-15: «emqx режет пакеты больше 10 КБ» оказалось нашим же

        пределом. У rumqttc 0.25.1 `MqttOptions::new` ставит 10 240 байт и на
        вход, и на выход, и НИ ОДНА наша опция его не переопределяла: пакет не
        уходил в сеть вовсе, а ошибка клиента называла это «broker's maximum
        packet size». От этого страдали наши же законные пакеты — кусок истории
        до 16 КиБ после двух base64 даёт на проводе ~30 КБ, поэтому истории и
        «ждали получателя» вечно.

        Почему проверка живёт здесь: это единственный гейт исходников, который
        прогоняется и на PR, и на сборке тега, а видит владелец эту поломку
        ровно как строку в «Логах».
        """
        transport = source(ROOT / "rust-core/src/network/mqtt_transport.rs")
        transport_tests = source(ROOT / "rust-core/src/network/mqtt_transport_tests.rs")
        self.assertIn('#[path = "mqtt_transport_tests.rs"]', transport)
        self.assertIn("pub(crate) const MAX_MQTT_PACKET_BYTES: usize = 64 * 1024;", transport)
        # Предел обязан быть не меньше того, что очередь пересылки обещает
        # принять и хранить: иначе запись лежит и не может быть отдана.
        self.assertIn(
            "MAX_MQTT_PACKET_BYTES >= crate::network::relay_queue::MAX_MESH_RELAY_ENVELOPE_BYTES",
            transport_tests,
        )
        # Ставится в ОБЕИХ постоянных сессиях, и проверяется до сети.
        self.assertEqual(transport.count("set_max_packet_size(MAX_MQTT_PACKET_BYTES, MAX_MQTT_PACKET_BYTES)"), 2)
        self.assertIn("fn publish_fits_our_limit(", transport)
        self.assertEqual(
            transport.count("if !publish_fits_our_limit(operation, topic, payload.len())"),
            3,
            "предел обязан проверяться в одиночной отправке, в веере по брокерам "
            "и в bulk-пути служебного потока",
        )
        # Размер считается по всему пакету, как у rumqttc (Packet::size()).
        self.assertIn("fn publish_packet_size(topic: &str, payload_len: usize) -> usize", transport)
        for test in (
            "fn mqtt_packet_limit_covers_the_relay_queue_promise()",
            "fn largest_story_packet_fits_our_limit_but_not_the_client_default()",
            "fn publish_packet_size_counts_header_topic_and_payload()",
            "fn our_limit_refuses_oversize_publish_before_the_network()",
        ):
            with self.subTest(test=test):
                self.assertIn(test, transport_tests)
        # Остальные сессии (наблюдатель вторичного брокера и разовая отправка
        # квитанции) живут мимо постоянного соединения — предел нужен и им.
        observer = source(ROOT / "rust-core/src/network/mqtt_secondary_observer.rs")
        self.assertIn("crate::network::mqtt_transport::MAX_MQTT_PACKET_BYTES", observer)
        core = source(ROOT / "rust-core/src/engine/core.rs")
        self.assertIn("crate::network::mqtt_transport::MAX_MQTT_PACKET_BYTES", core)

    def test_story_packet_counters_are_explained_where_they_are_printed(self):
        """Владелец 2026-10-15: «истории 323/262/61» читалось как «262 не ушли».

        Эти счётчики считают ПРЯМУЮ ногу (`accepted` — отдано напрямую,
        `deferred` — не отдано напрямую), а сам пакет при этом лежит в очереди
        ядра и уходит брокером или роем. Рядом с числами обязано быть сказано,
        что они значат, — как это уже сделано для `delete_retry`.
        """
        health = source(DIAG / "OperationalHealth.kt")
        self.assertIn("val storyAttempts = counters[OperationalCounter.STORY_PACKET_ATTEMPTS] ?: 0L", health)
        self.assertIn("истории: попыток=$storyAttempts", health)
        self.assertIn("отдано напрямую=", health)
        self.assertIn("не отдано напрямую=", health)
        self.assertIn("ПРЯМАЯ нога", health)
        self.assertIn("остаётся в очереди ядра", health)

    def test_self_seed_boot_order_is_not_reported_as_a_failure(self):
        """Владелец 2026-10-15: предупреждение самосева легло в 16:31:44, а

        готовность ядра — в 16:31:48. Помпа успевала раньше ядра, и порядок
        загрузки показывался как отказ: тратилась часовая квота повторов и
        писалось предупреждение в «Логи». Порядок загрузки обязан оставаться
        тихим (и не тратить квоту), а предупреждение — остаться для настоящих
        отказов, когда ядро уже отчиталось, что ключ есть, но не открывается.
        """
        seeder = source(MAIN / "data/update/ApkSeeder.kt")
        early = seeder.index("IdentityHealth.state.value.reason == IdentityHealth.Reason.UNKNOWN")
        quota = seeder.index("if (!SelfSeedRetryPolicy.mayAttempt(")
        self.assertLess(early, quota, "тихий выход обязан быть ДО расхода квоты")
        self.assertIn("if (!identityReadyForSeeding() &&", seeder)
        self.assertIn("private fun identityReadyForSeeding(): Boolean = runCatching {", seeder)
        # Настоящий отказ по-прежнему виден: предупреждение и запись квоты целы.
        self.assertIn("самосев отложен: локальная подписывающая/файловая identity не готова", seeder)
        self.assertIn("val keysReady = identityReadyForSeeding()", seeder)

    def test_pending_outgoing_count_says_what_it_counts(self):
        """«Ещё не ушло» — это и PENDING, и QUEUED_OFFLINE.

        Строка «недоотправленных сообщений» на экране диагностики считала
        только PENDING, то есть почти ноль при полной очереди ядра (владелец
        2026-10-15: «своё ждёт получателя=1000» против нуля в этой строке).
        Список обязан совпадать с тем, по которому работает досылка.
        """
        dao = source(MAIN / "data/local/dao/MessageDao.kt")
        query = dao.split("SELECT COUNT(*) FROM messages WHERE isFromMe = 1", 1)[1].split(")", 1)[0]
        self.assertIn("'PENDING'", query)
        self.assertIn("'QUEUED_OFFLINE'", query)
        # Тот же список, что у fair-помпы (`getRetryableOutgoingMessages`):
        # иначе «ещё не ушло» на экране и реально досылаемое разойдутся.
        pump = dao.split(
            "@Query(\"SELECT * FROM messages WHERE isFromMe = 1 AND status IN "
            "('PENDING', 'QUEUED_OFFLINE') ORDER BY timestamp ASC, id ASC LIMIT :limit\")",
            1,
        )
        self.assertEqual(len(pump), 2, "помпа досылки обязана брать оба состояния")
        self.assertIn("suspend fun getRetryableOutgoingMessages(limit: Int)", pump[1])

    def test_group_handler_failure_never_turns_into_ack(self):
        router = source(MAIN / "data/group/GroupRouter.kt")
        block = router[router.index("val dedupeKey"):router.index("private val reservations")]
        self.assertIn("repository.handleIncoming(senderId, packet, messageId)", block)
        self.assertIn("throw cancelled", block)
        self.assertIn("throw e", block)
        self.assertLess(block.index("Log.w(TAG, \"group packet handling failed; ACK withheld\", e)"), block.index("throw e"))
        # Разбор не удался — бронь кадра обязана сняться, иначе следующая копия
        # того же кадра не была бы обработана уже никогда.
        self.assertIn("reservations.release(dedupeKey)", block)
        # Бронь берётся ДО разбора, а не после. Отчёт владельца 2026-12-25 14:12
        # (CUBOT KINGKONG X, v11.74.627): `grp_handle=12525 мс (48 раз, макс
        # 4088 мс)` при одном показанном сообщении. Прежний порядок «разобрать,
        # потом запомнить» пропускал вторую копию кадра, пока первая ещё
        # разбиралась, — телефон держит два брокера, и кадр приходит с обоих.
        self.assertIn("if (!reservations.claim(dedupeKey)) return true", block)
        self.assertLess(block.index("if (!reservations.claim(dedupeKey)) return true"), block.index("repository.handleIncoming("))
        dedupe = source(MAIN / "data/group/GroupFrameDedupe.kt")
        # Сообщение опознаётся ТОЛЬКО по своему id: два одинаковых по тексту
        # сообщения — это два разных сообщения, и дойти обязаны оба.
        self.assertIn('val envelopeId = (packet as? GroupWire.Packet.Message)?.messageId.orEmpty()', dedupe)
        self.assertIn('if (packet is GroupWire.Packet.Roster) return "$senderId|roster|${rosterFingerprint(packet)}"', dedupe)
        self.assertIn("fun claim(key: String): Boolean", dedupe)
        self.assertIn("fun release(key: String)", dedupe)
        service = source(MAIN / "service/CoreServerService.kt")
        group_start = service.index('if (ingressStage("msg_group")')
        group = service[group_start:service.index("// Реакции на сообщения:", group_start)]
        self.assertIn("groupRouter.routeIncoming(", group)
        self.assertIn("senderAuthenticated = senderAuthenticated", group)
        self.assertIn("IncomingAckDeduplicator.sendDeliveryAck", group)
        self.assertLess(group.index("groupRouter.routeIncoming("), group.index("IncomingAckDeduplicator.sendDeliveryAck"))

    def test_engine_start_breakdown_reaches_the_report(self):
        """Раскладка запуска ядра не должна отбрасываться отбором строк logcat.

        Владельцу было обещано, что следующий отчёт назовёт причину долгого
        старта движка (`starting_engine:9514`, `9502`, `5556`). Строка
        `ENGINE START BREAKDOWN` писалась в logcat тегом `p2p_core`, но отчёт
        берёт из logcat только строки со словами из `relevantLogWords`, и этого
        слова там не было — то есть обещание молча не выполнялось.
        """
        diagnostics = source(MAIN / "data/diagnostics/TransferDiagnostics.kt")
        self.assertIn('"ENGINE START BREAKDOWN"', diagnostics)
        self.assertIn('knownLogTags = listOf(\n        "p2p_core",', diagnostics.replace("\r\n", "\n"))
        core = source(ROOT / "rust-core/src/engine/core.rs")
        self.assertIn("ENGINE START BREAKDOWN: restore={}ms save_user={}ms network={}ms runtime={}ms total={}ms", core)

    def test_repeated_group_frames_do_not_cost_a_second_handling(self):
        """Один и тот же групповой кадр не разбирается дважды.

        Отчёт владельца 2026-12-25 14:12 (CUBOT KINGKONG X, v11.74.627, сессия
        41 с): `grp_handle=12525 мс (48 раз, макс 4088 мс)` при ОДНОМ показанном
        входящем сообщении, `события_ядра=39639 мс (696 раз)`,
        `background_cpu_percent_one_core=168,2`. Почти вся нагрузка телефона
        уходила на повторную разборку уже разобранных кадров, а защита от
        повторов не срабатывала по двум причинам.
        """
        dedupe = source(MAIN / "data/group/GroupFrameDedupe.kt")
        # 1) ключ бронируется ДО разбора, иначе вторая копия с другого брокера
        #    успевает пройти проверку, пока первая ещё разбирается.
        self.assertIn("if (keys.containsKey(key)) return false", dedupe)
        # 2) состав группы опознаётся по отпечатку содержимого: своего id в
        #    конверте у него нет, а пересланный обратно кадр приходит с новым
        #    транспортным id.
        self.assertIn("fun rosterFingerprint(packet: GroupWire.Packet.Roster): String", dedupe)
        self.assertIn("MessageDigest.getInstance(\"SHA-256\")", dedupe)
        # Сообщения это не затрагивает: опознание только по своему id.
        self.assertIn("if (envelopeId.isNotBlank()) return \"$senderId|$envelopeId\"", dedupe)
        router = source(MAIN / "data/group/GroupRouter.kt")
        self.assertIn("GroupFrameDedupe.key(senderId, packet, messageId)", router)
        self.assertIn("private val reservations = GroupFrameReservations(MAX_HANDLED_KEYS)", router)
        # Разобранный надвое `grp_handle`: следующий отчёт покажет, что именно
        # съедает секунды — запись в базу или пробуждение собеседника.
        self.assertIn('ingressStageSuspend("grp_db")', router)
        self.assertIn('ingressStageSuspend("grp_wake")', router)
        # Пересылка одинакового снимка состава не повторяется.
        repo = source(MAIN / "data/group/GroupRepository.kt")
        self.assertIn("GroupRosterRelayLedger.shouldRelay(", repo)
        tests = source(TESTS / "data/group/GroupFrameDedupeTest.kt")
        for name in (
            "messageIsKnownByItsOwnIdAndNeverByItsText",
            "relayedRosterIsRecognisedEvenWithANewTransportId",
            "claimHappensBeforeHandlingSoTwoBrokersCannotBothParse",
            "failedHandlingReleasesTheClaimSoTheNextCopyIsProcessed",
            "identicalRosterSnapshotIsRelayedOnlyOnce",
        ):
            self.assertIn(f"fun {name}()", tests)

    def test_key_exchange_sweep_survives_process_restart(self):
        """Проход обмена файловыми ключами не повторяется на каждый подъём процесса.

        Отчёт владельца 2026-12-25 16:22 (CUBOT KINGKONG X, v11.74.628, сессия
        37 с): `файлы=10949 мс (4 раз, макс 5427 мс)` — самая большая оставшаяся
        цифра, при десятках `process_start` в журнале фаз. Проход начинался с
        нуля в каждом новом процессе и заново перебирал все чаты, контакты,
        группы и всех их участников, а затем рассылал `File HELLO` каждому, у
        кого ещё нет ключа.
        """
        cadence = source(MAIN / "data/file/FileSweepCadence.kt")
        self.assertIn("fun helloSweepDueFor(storedAtMs: Long, inProcessAtMs: Long, nowMs: Long, intervalMs: Long): Boolean", cadence)
        # Первый запуск по-прежнему ищет сразу — иначе новый контакт ждал бы.
        self.assertIn("if (storedAtMs <= 0L) return true", cadence)
        # А подъём процесса вскоре после прохода — нет.
        self.assertIn("return nowMs - storedAtMs >= intervalMs", cadence)
        router = source(MAIN / "data/file/FileTransferRouter.kt")
        self.assertIn("FileSweepCadence.helloSweepDue(appContext, lastHelloSweepAt, now, HELLO_SWEEP_INTERVAL_MS)", router)
        self.assertIn("FileSweepCadence.noteHelloSweep(appContext, now)", router)
        # Проход виден в отчёте отдельной строкой, а не внутри общей суммы «файлы».
        health = source(MAIN / "data/diagnostics/RuntimeHealth.kt")
        self.assertIn("HELLO_SWEEP,", health)
        power = source(MAIN / "data/diagnostics/PowerActivityReport.kt")
        self.assertIn('DiagnosticOperation.HELLO_SWEEP -> "обмен_ключами_файлов"', power)
        self.assertIn("DiagnosticOperation.HELLO_SWEEP) { sendHelloHandshakes() }", router)
        tests = source(TESTS / "data/file/FileSweepCadenceTest.kt")
        for name in (
            "aFreshInstallStillSweepsImmediately",
            "processRestartRightAfterASweepDoesNotRepeatIt",
            "aRealColdStartAfterTheIntervalStillSweeps",
            "clockGoingBackwardsDoesNotBlockTheSweepForever",
        ):
            self.assertIn(f"fun {name}()", tests)

    def test_online_days_peaks_are_recorded_and_rendered(self):
        """Учёт онлайна: пик за сутки пишется, копится за всё время и виден в логе.

        Владелец 2026-12-24: «В логах надо добавить чтобы фиксировал
        максимальное онлайн подключёных в эти сутки. Не общее количество а
        самая большая цифра в эти сутки. Чтобы с логов можно было статистику
        снять хотя бы за последний месяц хотя можно и чтобы за всё время
        копились данные». Обе половины закреплены здесь: хуки записи стоят
        (иначе копилка вечно пуста), и раздел [онлайн за сутки] строится
        именно из этой копилки (иначе в логе числа не появятся).
        """
        store = source(DIAG / "NetworkOnlineDays.kt")
        for marker in (
            "fun notePresence(online: Long, atMs: Long)",
            "fun noteConnected(connected: Long, atMs: Long)",
            "fun attach(filesDir: File)",
            "fun encode()",
            "fun decodeInto(text: String)",
            "network_online_days_v1",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, store)
        # Сутки не удаляются: копилка за всё время, а не за месяц.
        self.assertNotIn("purge", store)
        self.assertNotIn("days.remove", store)
        self.assertNotIn("days.clear", store)
        # Хуки записи: «в сети» — датчик присутствия, «на связи» — живой опрос ядра.
        presence = source(MAIN / "service/PresenceRecovery.kt")
        self.assertIn("NetworkOnlineDays.notePresence(online.toLong(), now)", presence)
        bridge = source(MAIN / "data/RustBridge.kt")
        self.assertIn("NetworkOnlineDays.noteConnected(", bridge)
        app = source(MAIN / "MessengerApplication.kt")
        self.assertIn("NetworkOnlineDays.attach(this.filesDir)", app)
        # Раздел отчёта строится из копилки и честно называет пик пиком.
        report_strings = source(DIAG / "OnlineDaysReportStrings.kt")
        for marker in (
            '"[онлайн за сутки]"',
            "не общее количество",
            "по дням",
            "за всё время",
            "самая большая цифра за сутки",
        ):
            with self.subTest(marker=marker):
                self.assertIn(marker, report_strings)
        report = source(DIAG / "DiagnosticsReport.kt")
        self.assertIn(
            "OnlineDaysReportStrings.appendOnlineDaysLine(NetworkOnlineDays.snapshot(facts.createdAtMs), facts.createdAtMs)",
            report,
        )


if __name__ == "__main__":
    unittest.main(verbosity=2)
