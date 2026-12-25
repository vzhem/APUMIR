#!/usr/bin/env python3
"""Контракт измерений нагрузки: у фоновой работы есть ИМЯ, а не только пул.

Зачем отдельный контракт. Отчёт `apu-diag/6` от 2026-11-24 (1 ч 26 мин, CUBOT
KINGKONG X) показал `background_cpu_percent=107.9` и четыре потока
`WM.task-1..4` по 1.2–1.35 млн мс — вместе ≈85 минут CPU. `WM.task-N` — это пул
потоков WorkManager, а не задача: по такому отчёту нельзя назвать виновника, а
значит нельзя выбрать правку. Ровно поэтому правка «сделать виновника
называемым» рассыпается молча: достаточно убрать обёртку завода задач или
перестать передавать разбивку в отчёт, и в отчёте снова останутся `WM.task-N`.

Что проверяется:

  1) завод задач обёрнут (`MeasuredWorkerFactory`) в `MessengerApplication`, и
     измерение начинается с меткой имени задачи (`WorkLoadLabels.shortName`);
  2) разбивка по именам попадает в отчёт «расход энергии по узлам»
     (`PowerActivityReport` + вызов `detailSnapshot(WORKER)`);
  3) обёртка передаёт внутренней задаче тот же `WorkerParameters` (в нём
     живут адреса обновления прогресса и foreground) и возвращает её future: и
     прогресс, и остановка работают как без обёртки;
  4) у `message_received` размечены подшаги (`msg_open`, `msg_canseal`,
     `msg_bind`): 519 мс на кадр по отчёту от 2026-11-24 14:59 без разметки
     нельзя разложить;
  5) задача пробуждения не ставит сама себя (иначе число запусков удваивается
     на каждом круге — так и появились ≈85 минут в `WM.task-*`);
  6) отметка «переписка идёт» не пишет настройки на каждое открытое сообщение;
  7) у правил есть JVM-тесты.

Запуск:
    python3 scripts/ci/check-worker-instrumentation.py
Код возврата: 0 — в порядке, 1 — нарушение.
"""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
JAVA = ROOT / "android-app/app/src/main/java/com/vladimir/messenger"
TESTS = ROOT / "android-app/app/src/test/java/com/vladimir/messenger"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


class WorkerInstrumentationContract(unittest.TestCase):
    def setUp(self):
        self.app = read(JAVA / "MessengerApplication.kt")
        self.factory = read(JAVA / "data/diagnostics/MeasuredWorkerFactory.kt")
        self.labels = read(JAVA / "data/diagnostics/WorkLoadLabels.kt")
        self.power = read(JAVA / "data/diagnostics/PowerActivityReport.kt")
        self.diagnostics = read(JAVA / "data/diagnostics/TransferDiagnostics.kt")
        self.worker = read(JAVA / "worker/PushWakeWorker.kt")
        self.desync = read(JAVA / "data/security/KeyDesyncNotice.kt")
        self.service = read(JAVA / "service/CoreServerService.kt")

    # 1) имя задачи ----------------------------------------------------------
    def test_worker_factory_is_wrapped(self):
        self.assertIn("MeasuredWorkerFactory(workerFactory)", self.app)
        # Обёртка ставит измерение ПО ИМЕНИ задачи, а не безымянным пулом.
        self.assertIn("DiagnosticOperation.WORKER", self.factory)
        self.assertIn("WorkLoadLabels.shortName(workerClassName)", self.factory)
        self.assertIn("fun shortName(workerClassName: String): String", self.labels)

    # 2) имя попадает в отчёт -------------------------------------------------
    def test_report_shows_worker_names(self):
        self.assertIn("workerDetails: List<OperationDetailHealth>", self.power)
        self.assertIn("WorkLoadLabels.reportLine(workerDetails)", self.power)
        self.assertIn("фоновые задачи по именам", self.power)
        self.assertIn(
            "detailSnapshot(DiagnosticOperation.WORKER",
            self.diagnostics,
        )
        self.assertIn("фоновые_задачи", self.power)

    # 3) прогресс и foreground задачи не теряются -----------------------------
    def test_wrapper_passes_the_same_worker_parameters(self):
        # `setProgressAsync`/`setForegroundAsync` берут адрес обновления из
        # WorkerParameters (mWorkerParams.getProgressUpdater()/
        # getForegroundUpdater()), а обёртка передаёт внутренней задаче ТОТ ЖЕ
        # объект параметров. Если обёртка когда-нибудь создаст свой, прогресс и
        # foreground у задач молча сломаются.
        self.assertIn("return MeasuredWorker(worker, workerParameters,", self.factory)
        self.assertIn(
            ") : ListenableWorker(inner.applicationContext, params) {",
            self.factory,
        )
        # Остановку WorkManager делает отменой future внутренней задачи, поэтому
        # обёртка обязана возвращать именно его, а не своё будущее.
        self.assertIn("return future", self.factory)
        self.assertIn("inner.startWork()", self.factory)

    # 4) подшаги обработчика события -----------------------------------------
    def test_message_received_carries_stage_names(self):
        for stage in ('ingressStage("msg_open")', 'ingressStage("msg_canseal")', 'ingressStage("msg_bind")'):
            self.assertIn(stage, self.service, stage)
        self.assertIn("inline fun <T> ingressStage(", read(JAVA / "data/diagnostics/IngressStageTiming.kt"))
        # Общий таймер события обязан остаться: подшаги — дополнение, не замена.
        self.assertIn('RuntimeDiagnostics.measure(DiagnosticOperation.CORE_EVENTS, event.eventType)', self.service)

    # 5) задача пробуждения не порождает себя ---------------------------------
    def test_wake_worker_does_not_chain_itself(self):
        for outcome in ("RETRY", "UNAVAILABLE"):
            self.assertRegex(self.worker, rf"PushWakeEngine\.Outcome\.{outcome} -> \{{[^}}]*Result\.retry\(\)")
        # Своего самоповтора у задачи быть не должно: строка `enqueue(app)`
        # ставит НЕЗАВИСИМЫЙ запрос этой же задачи, и оба конца цепочки снова
        # приходят в ветку повтора — число запусков удваивается на каждом круге.
        self.assertNotIn(
            "\n                    enqueue(app)\n",
            self.worker,
            "Ветка повтора снова ставит независимый запрос: каждый круг удваивает "
            "число запусков (отчёт 2026-11-24: ≈85 минут CPU в WM.task-1..4). "
            "Повтор — только Result.retry(), а сигнал провайдера ставит "
            "PushWakeWorkManager.enqueue.",
        )

    # 5а) пробуждение не плодит собственные запросы ----------------------------
    def test_wake_requests_live_in_one_named_chain(self):
        """У пробуждения одна цепочка запросов, а не по новому на каждый сигнал.

        Отчёт владельца 2026-12-25 (10:49, CUBOT KINGKONG 9, v11.74.625): 22
        метки `MAILBOX_STARTED`/`MAILBOX_RETRY` за три минуты, два
        `MAILBOX_STARTED` с разницей 3 мс (две задачи разом), 11 проходов
        пробуждения и 31,4 с за шесть минут. Пауза не росла, хотя стоит
        `BackoffPolicy.EXPONENTIAL, 15 с`: каждый сигнал ставил НОВЫЙ
        независимый запрос, и отсчёт начинался заново. Внутри процесса запросы
        склеивал `PushWakeScheduleGate`, но WorkManager хранит их поверх
        перезапуска процесса.
        """
        policy = read(JAVA / "data/push/PushWakeDrainPolicy.kt")
        self.assertIn('const val UNIQUE_NAME = "apu_push_wake_drain_v1"', policy)
        # Именно APPEND_OR_REPLACE: KEEP выбросил бы сигнал, пришедший пока
        # прежняя задача ещё возвращается, то есть потерял бы прибытие.
        self.assertIn('const val CHAIN_POLICY_NAME = "APPEND_OR_REPLACE"', policy)
        self.assertIn("fun startsFreshBackoff(chainAlreadyExists: Boolean): Boolean = !chainAlreadyExists", policy)
        manager = read(JAVA / "data/push/PushWakeWorkManager.kt")
        self.assertIn("manager.enqueueUniqueWork(", manager)
        self.assertIn("ExistingWorkPolicy.APPEND_OR_REPLACE", manager)
        self.assertIn("PushWakeDrainPolicy.UNIQUE_NAME", manager)
        # Прежний путь — безымянный независимый запрос — обязан исчезнуть.
        self.assertNotIn("{ manager.enqueue(it).result }", manager)
        worker = read(JAVA / "worker/PushWakeWorker.kt")
        self.assertIn("internal const val WORK_NAME = PushWakeDrainPolicy.UNIQUE_NAME", worker)
        tests = read(TESTS / "data/push/PushWakeDrainPolicyTest.kt")
        for name in (
            "theChainHasExactlyOneName",
            "anExistingChainNeverStartsItsBackoffAgain",
            "theFirstSignalStillStartsImmediately",
            "theChainAppendsInsteadOfDroppingALateSignal",
        ):
            self.assertIn(f"fun {name}()", tests)

    # 6) отметка «переписка идёт» не пишется на каждое сообщение --------------
    def test_desync_marker_is_not_rewritten_on_every_message(self):
        self.assertIn("OPEN_WRITE_MIN_INTERVAL_MS", self.desync)
        self.assertIn("nowMs - state.lastOpenAt <= OPEN_WRITE_MIN_INTERVAL_MS", self.desync)

    # 7) правила проверяются без телефона -------------------------------------
    def test_rules_have_jvm_tests(self):
        self.assertTrue((TESTS / "data/diagnostics/WorkLoadLabelsTest.kt").is_file())
        policy_test = read(TESTS / "data/avatavideo/AvatarGossipPolicyTest.kt")
        self.assertIn("deltaSince", policy_test)
        self.assertIn("reportWindowMinutes", policy_test)

    def test_every_production_worker_is_hilt_managed(self):
        workers = {
            "worker/AutoBackupWorker.kt": "AutoBackupWorker",
            "worker/DeferredRevealWorker.kt": "DeferredRevealWorker",
            "worker/GroupInfoResyncWorker.kt": "GroupInfoResyncWorker",
            "worker/IncomingNotificationRecoveryWorker.kt": "IncomingNotificationRecoveryWorker",
            "worker/MaintenanceWorker.kt": "MaintenanceWorker",
            "worker/OfficialUpdateMonitorWorker.kt": "OfficialUpdateMonitorWorker",
            "worker/ProxyCollectorWorker.kt": "ProxyCollectorWorker",
            "data/backup/ProfileSyncNet.kt": "ProfileSyncWorker",
            "worker/PushTokenWorker.kt": "PushTokenWorker",
            "worker/PushWakeRecoveryWorker.kt": "PushWakeRecoveryWorker",
            "worker/PushWakeWorker.kt": "PushWakeWorker",
            "worker/RelayWakeWorker.kt": "RelayWakeWorker",
            "worker/ScheduledSendWorker.kt": "ScheduledSendWorker",
            "worker/ServiceWatchdogWorker.kt": "ServiceWatchdogWorker",
            "data/support/SupportWays.kt": "SupportReminderWorker",
            "worker/UpdateCheckWorker.kt": "UpdateCheckWorker",
        }
        for relative, class_name in workers.items():
            source = read(JAVA / relative)
            self.assertIn("import androidx.hilt.work.HiltWorker", source, class_name)
            declaration = source.split(f"class {class_name} ", 1)[0].rsplit("@HiltWorker", 1)
            self.assertEqual(2, len(declaration), f"{class_name} must use HiltWorkerFactory")


if __name__ == "__main__":
    unittest.main(verbosity=2)
