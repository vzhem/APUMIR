#!/usr/bin/env python3
"""Unverified push must not let a public build stop the ordinary receive transport."""
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]


class BackgroundTransportReleaseGate(unittest.TestCase):
    def test_tagged_release_keeps_push_disabled_until_device_verification(self):
        workflow = (ROOT / ".github/workflows/build-release.yml").read_text(encoding="utf-8")
        self.assertIn('echo "ORG_GRADLE_PROJECT_apuPushTested=false"', workflow)
        self.assertIn('echo "ORG_GRADLE_PROJECT_apuPushEndpoint="', workflow)
        self.assertNotIn('echo "ORG_GRADLE_PROJECT_apuPushTested=true"', workflow)
        self.assertNotIn('echo "ORG_GRADLE_PROJECT_apuPushEndpoint=https://', workflow)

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
