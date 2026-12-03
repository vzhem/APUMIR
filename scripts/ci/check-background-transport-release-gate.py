#!/usr/bin/env python3
"""Experimental push must not let an unverified route stop ordinary receive."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


class BackgroundTransportReleaseGate(unittest.TestCase):
    def test_build_enables_push_without_disabling_transport(self):
        workflow = (ROOT / ".github/workflows/build-release.yml").read_text(encoding="utf-8")
        self.assertIn('echo "ORG_GRADLE_PROJECT_apuPushTested=true"', workflow)
        self.assertIn('echo "ORG_GRADLE_PROJECT_apuPushEndpoint=https://apu-push.apuchat.workers.dev"', workflow)
        policy = (ROOT / "android-app/app/src/main/java/com/vladimir/messenger/service/ClientBackgroundTransportPolicy.kt").read_text(encoding="utf-8")
        self.assertIn("VERIFIED_PUSH_REPLACES_TRANSPORT = false", policy)
        self.assertIn("if (!VERIFIED_PUSH_REPLACES_TRANSPORT) return false", policy)

    def test_client_requires_ready_push_before_stopping_core(self):
        policy = (ROOT / "android-app/app/src/main/java/com/vladimir/messenger/service/ClientBackgroundTransportPolicy.kt").read_text(encoding="utf-8")
        self.assertIn("pushReceiveAvailable && !serverMode && !appForeground && !callActive", policy)
        availability = policy.split("internal object ClientPushReceiveAvailability", 1)[1]
        for requirement in ("PushServiceLocator.enabled(context)",
                           "PushServiceLocator.endpoint(context) != null",
                           "PushServiceLocator.receiving(context)",
                           "snapshot.tokenRecorded",
                           "PushPhase.REGISTERED"):
            self.assertIn(requirement, availability)


if __name__ == "__main__":
    unittest.main(verbosity=2)
