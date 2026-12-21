#!/usr/bin/env python3
"""Verify the notification report gate rejects missing, skipped and failed cases."""
import contextlib
import importlib.util
import io
import re
import tempfile
import unittest
from pathlib import Path

spec = importlib.util.spec_from_file_location("notification_results", Path(__file__).with_name("check-android-notification-results.py"))
checker = importlib.util.module_from_spec(spec)
spec.loader.exec_module(checker)


class NotificationResultsTest(unittest.TestCase):
    def run_report(self, cases, status=0, groups=None, strict=False):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            xml = "<testsuite>" + "".join(
                f'<testcase classname="{classname}" name="{name}">{inside}</testcase>'
                for classname, name, inside in cases
            ) + "</testsuite>"
            (root / "result.xml").write_text(xml)
            (root / "gradle.log").write_text("e: example compiler error\n")
            with contextlib.redirect_stdout(io.StringIO()):
                return checker.check(root, root / "gradle.log", status,
                                     checker.EXPECTED if groups is None else groups, strict)

    def all_cases(self):
        return [(classname, name, "") for classname, names in checker.EXPECTED.items() for name in names]

    def test_success_requires_every_case(self):
        self.assertEqual(0, self.run_report(self.all_cases()))

    def test_missing_case_fails(self):
        self.assertEqual(1, self.run_report(self.all_cases()[1:]))
        missing_incoming = [case for case in self.all_cases() if case[0] != checker.INCOMING_CLASS]
        self.assertEqual(1, self.run_report(missing_incoming))
        missing_reply = [case for case in self.all_cases() if case[0] != checker.DIRECT_REPLY_CLASS]
        self.assertEqual(1, self.run_report(missing_reply))
        missing_reply_ffi = [case for case in self.all_cases() if case[0] != checker.DIRECT_REPLY_FFI_CLASS]
        self.assertEqual(1, self.run_report(missing_reply_ffi))
        missing_scoped_ack = [case for case in self.all_cases() if case[0] != checker.SCOPED_ACK_CLASS]
        self.assertEqual(1, self.run_report(missing_scoped_ack))
        missing_outbox = [case for case in self.all_cases() if case[0] != checker.OUTBOX_CLASS]
        self.assertEqual(1, self.run_report(missing_outbox))
        missing_reply_outbox = [case for case in self.all_cases() if case[0] != checker.REPLY_OUTBOX_CLASS]
        self.assertEqual(1, self.run_report(missing_reply_outbox))
        missing_mirror = [case for case in self.all_cases() if case[0] != checker.MIRROR_OUTGOING_CLASS]
        self.assertEqual(1, self.run_report(missing_mirror))
        missing_pending = [case for case in self.all_cases() if case[0] != checker.MIRROR_PENDING_CLASS]
        self.assertEqual(1, self.run_report(missing_pending))
        missing_push = [case for case in self.all_cases() if case[0] != checker.PUSH_CLASS]
        self.assertEqual(1, self.run_report(missing_push))
        missing_registration = [case for case in self.all_cases() if case[0] != checker.REGISTRATION_CLASS]
        self.assertEqual(1, self.run_report(missing_registration))
        missing_integration = [case for case in self.all_cases() if case[0] != checker.PUSH_INTEGRATION_CLASS]
        self.assertEqual(1, self.run_report(missing_integration))
        missing_mailbox_drain = [case for case in self.all_cases() if case[0] != checker.MAILBOX_DRAIN_CLASS]
        self.assertEqual(1, self.run_report(missing_mailbox_drain))
        missing_mailbox_room = [case for case in self.all_cases() if case[0] != checker.MAILBOX_ROOM_CLASS]
        self.assertEqual(1, self.run_report(missing_mailbox_room))
        missing_mailbox_outbox = [case for case in self.all_cases() if case[0] != checker.MAILBOX_OUTBOX_CLASS]
        self.assertEqual(1, self.run_report(missing_mailbox_outbox))
        missing_mailbox_outbox_ffi = [case for case in self.all_cases() if case[0] != checker.MAILBOX_OUTBOX_FFI_CLASS]
        self.assertEqual(1, self.run_report(missing_mailbox_outbox_ffi))
        for classname in (checker.PUSH_INBOX_CLASS, checker.PUSH_PERIODIC_CLASS,
                          checker.PUSH_DRAIN_CLASS, checker.PUSH_RECOVERY_CHECKPOINT_CLASS, checker.PUSH_WORK_CLASS):
            self.assertEqual(1, self.run_report([case for case in self.all_cases() if case[0] != classname]))
        missing_firebase = [case for case in self.all_cases() if case[0] != checker.FIREBASE_CLASS]
        self.assertEqual(1, self.run_report(missing_firebase))
        missing_lifecycle = [case for case in self.all_cases() if case[0] != checker.CORE_LIFECYCLE_CLASS]
        self.assertEqual(1, self.run_report(missing_lifecycle))
        missing_heartbeat = [case for case in self.all_cases() if case[0] != checker.HEARTBEAT_CLASS]
        self.assertEqual(1, self.run_report(missing_heartbeat))

    def test_skipped_and_failed_cases_fail(self):
        for tag in ("skipped", "failure", "error"):
            cases = [(classname, name, f"<{tag}/>") if i == 0 else (classname, name, "")
                     for i, (classname, name, _) in enumerate(self.all_cases())]
            self.assertEqual(1, self.run_report(cases))

    def test_group_admin_cases_match_the_report_gate(self):
        root = Path(__file__).resolve().parents[2] / "android-app/app/src/androidTest/java"
        for classname in (
            "com.vladimir.messenger.data.local.GroupMemberPermissionsInstrumentedTest",
            "com.vladimir.messenger.data.local.GroupInviteAuthorizationInstrumentedTest",
        ):
            source = (root / (classname.replace(".", "/") + ".kt")).read_text(encoding="utf-8")
            methods = re.findall(r"@Test\s+fun\s+([A-Za-z_]\w*)\s*\(", source)
            self.assertEqual(checker.EXPECTED[classname], set(methods))
            for name in methods:
                key = (classname, name)
                self.assertEqual(1, self.run_report([case for case in self.all_cases() if case[:2] != key]))
                self.assertEqual(1, self.run_report([(*case[:2], "<skipped/>") if case[:2] == key else case for case in self.all_cases()]))

    def test_referral_and_score_cases_match_the_report_gate(self):
        root = Path(__file__).resolve().parents[2] / "android-app/app/src/androidTest/java"
        classes = (
            "com.vladimir.messenger.data.referral.ReferralAttributionInstrumentedTest",
            "com.vladimir.messenger.data.heartgame.HeartGameScoreInstrumentedTest",
        )
        for classname in classes:
            source = (root / (classname.replace(".", "/") + ".kt")).read_text(encoding="utf-8")
            methods = re.findall(r"@Test\s+fun\s+([A-Za-z_]\w*)\s*\(", source)
            self.assertEqual(len(methods), len(set(methods)))
            self.assertEqual(checker.EXPECTED[classname], set(methods))
            for name in methods:
                key = (classname, name)
                self.assertEqual(1, self.run_report([case for case in self.all_cases() if case[:2] != key]))
                self.assertEqual(1, self.run_report([(*case[:2], "<skipped/>") if case[:2] == key else case for case in self.all_cases()]))

    def test_push_source_cases_match_the_report_gate(self):
        tests = Path(__file__).resolve().parents[2] / "android-app/app/src/androidTest/java/com/vladimir/messenger/data/push"
        for name, classname in (("FcmTokenJournalInstrumentedTest", checker.FCM_JOURNAL_CLASS),
                                ("PushRegistrationStoreInstrumentedTest", checker.REGISTRATION_CLASS),
                                ("PushWakeIntegrationInstrumentedTest", checker.PUSH_INTEGRATION_CLASS),
                                ("PushMailboxDrainInstrumentedTest", checker.MAILBOX_DRAIN_CLASS),
                                ("PushMailboxRoomStoreInstrumentedTest", checker.MAILBOX_ROOM_CLASS),
                                ("PushMailboxOutboxInstrumentedTest", checker.MAILBOX_OUTBOX_CLASS),
                                ("PushMailboxOutboxRealFfiInstrumentedTest", checker.MAILBOX_OUTBOX_FFI_CLASS),
                                ("PushWakeInboxInstrumentedTest", checker.PUSH_INBOX_CLASS),
                                ("PushWakePeriodicRecoveryInstrumentedTest", checker.PUSH_PERIODIC_CLASS),
                                ("PushWakeWorkManagerInstrumentedTest", checker.PUSH_WORK_CLASS),
                                ("PushWakeDrainInstrumentedTest", checker.PUSH_DRAIN_CLASS),
                                ("PushWakeRecoveryCheckpointInstrumentedTest", checker.PUSH_RECOVERY_CHECKPOINT_CLASS)):
            source = (tests / (name + ".kt")).read_text(encoding="utf-8")
            methods = re.findall(r"@Test\s+fun\s+([A-Za-z_]\w*)\s*\(", source)
            self.assertEqual(len(methods), len(set(methods)))
            self.assertEqual(checker.EXPECTED[classname], set(methods))

    def test_local_notification_cases_are_required_and_cannot_be_skipped(self):
        root = Path(__file__).resolve().parents[2] / 'android-app/app/src/androidTest/java'
        expected_counts = {'BackupNotificationRestoreInstrumentedTest': 4,
                           'IncomingNotificationRecoveryInstrumentedTest': 13,
                           'NotificationManagerRecoveryInstrumentedTest': 4,
                           'NotificationPermissionRecoveryInstrumentedTest': 4,
                           'NotificationRecoveryWorkManagerInstrumentedTest': 4}
        self.assertEqual(5, len(checker.LOCAL_NOTIFICATION_EXPECTED))
        for classname, names in checker.LOCAL_NOTIFICATION_EXPECTED.items():
            self.assertEqual(expected_counts[classname.rsplit('.', 1)[-1]], len(names))
            source = (root / (classname.replace('.', '/') + '.kt')).read_text(encoding='utf-8')
            methods = re.findall(r'@Test\s+fun\s+([A-Za-z_]\w*)\s*\(', source)
            self.assertEqual(len(methods), len(set(methods)))
            self.assertEqual(names, set(methods))
            for name in names:
                key = (classname, name)
                self.assertEqual(1, self.run_report([case for case in self.all_cases() if case[:2] != key]))
                skipped = [(*case[:2], '<skipped/>') if case[:2] == key else case for case in self.all_cases()]
                self.assertEqual(1, self.run_report(skipped))
        self.assertEqual(1, self.run_report(self.all_cases() + self.all_cases()[:1]))

    def test_deletion_ack_routing_cases_are_all_required(self):
        source = (Path(__file__).resolve().parents[2] /
                  "android-app/app/src/androidTest/java/com/vladimir/messenger/data/repository/DeletionOutboxRoutingInstrumentedTest.kt").read_text(encoding="utf-8")
        methods = re.findall(r"@Test\s+fun\s+([A-Za-z_]\w*)\s*\(", source)
        self.assertEqual(3, len(methods))
        self.assertEqual(checker.EXPECTED[checker.DELETION_OUTBOX_ROUTING_CLASS], set(methods))
        for name in methods:
            key = (checker.DELETION_OUTBOX_ROUTING_CLASS, name)
            self.assertEqual(1, self.run_report([case for case in self.all_cases() if case[:2] != key]))
            skipped = [(*case[:2], "<skipped/>") if case[:2] == key else case for case in self.all_cases()]
            self.assertEqual(1, self.run_report(skipped))

    def test_instrumentation_runner_selects_every_required_class(self):
        runner = Path(__file__).with_name("run-android-navigation-tests.sh").read_text(encoding="utf-8")
        selected = re.search(r"-Pandroid\.testInstrumentationRunnerArguments\.class=([^\s]+)", runner)
        self.assertIsNotNone(selected)
        for classname in checker.EXPECTED:
            if classname == checker.PERMISSION_CLASS:
                self.assertIn("permission_class=" + classname, runner)
                for method in checker.EXPECTED[classname]:
                    self.assertIn("run_permission_phase " + method, runner)
            else:
                self.assertIn(classname, selected.group(1).split(","))
        guard = runner.index('if [ "$permission_isolated" -eq 1 ] && run_permission_phase disposableProfileSnapshotsTheOriginalPermission')
        snapshot = runner.index('adb shell run-as com.vladimir.messenger cat "$permission_marker"', guard)
        precondition = runner.index('run_permission_phase permissionIsGrantedBeforeRevocation', snapshot)
        revoke = runner.index('if adb shell pm revoke com.vladimir.messenger android.permission.POST_NOTIFICATIONS', precondition)
        blocked = runner.index('run_permission_phase revokedPermissionLeavesTheCommittedNotificationPending', revoke)
        grant = runner.index('if adb shell pm grant com.vladimir.messenger android.permission.POST_NOTIFICATIONS', blocked)
        posted = runner.index('run_permission_phase grantingPermissionLetsTheReopenedPendingRowPostOnce', grant)
        restore = runner.index('restore_test_permission || notification_status=1', posted)
        self.assertLess(guard, snapshot)
        self.assertLess(snapshot, precondition)
        self.assertLess(precondition, revoke)
        self.assertLess(revoke, blocked)
        self.assertLess(blocked, grant)
        self.assertLess(grant, posted)
        self.assertLess(posted, restore)
        self.assertIn('adb shell am instrument -w -r -e class', runner)
        self.assertIn('check-android-instrumentation-phase.py', runner)
        self.assertIn("trap restore_test_permission EXIT", runner)
        self.assertIn("trap 'restore_test_permission; restore_metrics' EXIT", runner)

    def test_permission_phase_gate_rejects_wrong_skipped_or_missing_tests(self):
        phase_spec = importlib.util.spec_from_file_location('raw_phase', Path(__file__).with_name('check-android-instrumentation-phase.py'))
        phase = importlib.util.module_from_spec(phase_spec)
        phase_spec.loader.exec_module(phase)
        self.assertEqual(checker.PERMISSION_CLASS, phase.CLASS)
        self.assertEqual(checker.EXPECTED[checker.PERMISSION_CLASS], phase.METHODS)
        method = 'disposableProfileSnapshotsTheOriginalPermission'
        groups = {checker.PERMISSION_CLASS: {method}}
        good = (checker.PERMISSION_CLASS, method, '')
        self.assertEqual(0, self.run_report([good], groups=groups, strict=True))
        self.assertEqual(1, self.run_report([], groups=groups, strict=True))
        self.assertEqual(1, self.run_report([good], status=1, groups=groups, strict=True))
        for bad in ('<skipped/>', '<failure/>', '<error/>'):
            self.assertEqual(1, self.run_report([(checker.PERMISSION_CLASS, method, bad)], groups=groups, strict=True))
        self.assertEqual(1, self.run_report([good, good], groups=groups, strict=True))
        self.assertEqual(1, self.run_report([good, (checker.PERMISSION_CLASS, 'anotherPhase', '')], groups=groups, strict=True))
        self.assertEqual(1, self.run_report([good, ('another.Class', 'unselected', '')], groups=groups, strict=True))

    def test_every_mailbox_room_case_is_required(self):
        names = checker.EXPECTED[checker.MAILBOX_ROOM_CLASS]
        self.assertEqual(9, len(names))
        for name in names:
            key = (checker.MAILBOX_ROOM_CLASS, name)
            self.assertEqual(1, self.run_report([case for case in self.all_cases() if case[:2] != key]))
            skipped = [(*case[:2], "<skipped/>") if case[:2] == key else case for case in self.all_cases()]
            self.assertEqual(1, self.run_report(skipped))

    def test_every_periodic_recovery_sqlite_case_is_required(self):
        names = checker.EXPECTED[checker.PUSH_PERIODIC_CLASS]
        self.assertEqual(11, len(names))
        for name in names:
            key = (checker.PUSH_PERIODIC_CLASS, name)
            self.assertEqual(1, self.run_report([case for case in self.all_cases() if case[:2] != key]))
            skipped = [(*case[:2], "<skipped/>") if case[:2] == key else case for case in self.all_cases()]
            self.assertEqual(1, self.run_report(skipped))

    def test_every_recovery_checkpoint_case_is_required(self):
        names = checker.EXPECTED[checker.PUSH_RECOVERY_CHECKPOINT_CLASS]
        self.assertEqual(14, len(names))
        for name in names:
            key = (checker.PUSH_RECOVERY_CHECKPOINT_CLASS, name)
            self.assertEqual(1, self.run_report([case for case in self.all_cases() if case[:2] != key]))
            skipped = [(*case[:2], "<skipped/>") if case[:2] == key else case for case in self.all_cases()]
            self.assertEqual(1, self.run_report(skipped))

    def test_every_push_drain_sqlite_case_is_required(self):
        names = checker.EXPECTED[checker.PUSH_DRAIN_CLASS]
        self.assertEqual(10, len(names))
        for name in names:
            key = (checker.PUSH_DRAIN_CLASS, name)
            self.assertEqual(1, self.run_report([case for case in self.all_cases() if case[:2] != key]))
            skipped = [(*case[:2], "<skipped/>") if case[:2] == key else case for case in self.all_cases()]
            self.assertEqual(1, self.run_report(skipped))

    def test_every_push_workmanager_case_is_required(self):
        names = checker.EXPECTED[checker.PUSH_WORK_CLASS]
        self.assertEqual(6, len(names))
        for name in names:
            key = (checker.PUSH_WORK_CLASS, name)
            self.assertEqual(1, self.run_report([case for case in self.all_cases() if case[:2] != key]))
            skipped = [(*case[:2], "<skipped/>") if case[:2] == key else case for case in self.all_cases()]
            self.assertEqual(1, self.run_report(skipped))

    def test_every_reply_retry_room_case_is_required(self):
        names = checker.EXPECTED[checker.REPLY_OUTBOX_CLASS]
        self.assertEqual(8, len(names))
        for name in names:
            key = (checker.REPLY_OUTBOX_CLASS, name)
            self.assertEqual(1, self.run_report([case for case in self.all_cases() if case[:2] != key]))
            skipped = [(*case[:2], "<skipped/>") if case[:2] == key else case for case in self.all_cases()]
            self.assertEqual(1, self.run_report(skipped))

    def test_gradle_failure_fails_even_with_complete_reports(self):
        self.assertEqual(1, self.run_report(self.all_cases(), status=1))


if __name__ == "__main__":
    unittest.main(verbosity=2)
