"""Exercise Build APK's source step before any signing or publishing jobs."""

import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest


WORKFLOW = (Path(__file__).resolve().parents[3] / ".github/workflows/apk.yml").read_text(encoding="utf-8")
SHA = "0123456789abcdef0123456789abcdef01234567"
MOCK_GH = """
gh() {
  case "$1 $2" in
    'pr list') ;;
    'pr view') printf '%s\\t%s\\tfalse\\n' "$VERIFIED_SHA" "$VERIFIED_BRANCH" ;;
    *) return 1 ;;
  esac
}
"""


def input_default(name):
    return re.search(rf"^      {name}:\n(?:^        .*?\n)*?^        default: (\S+)", WORKFLOW, re.M)[1]


def resolve_apk(**env):
    lines = WORKFLOW.splitlines()
    start = lines.index("      - name: Resolve and validate source")
    run = lines.index("        run: |", start)
    script = []
    for line in lines[run + 1:]:
        if line and not line.startswith("          "):
            break
        script.append(line[10:])
    with tempfile.TemporaryDirectory() as work:
        output = Path(work) / "output"
        result = subprocess.run(
            ["bash", "-c", MOCK_GH + "\n".join(script)],
            env={
                **os.environ,
                "EVENT_NAME": "workflow_dispatch",
                "GITHUB_SHA": SHA,
                "GITHUB_REF_NAME": "main",
                "GITHUB_REF_TYPE": "branch",
                "GITHUB_REPOSITORY": "example/bookwave",
                "GITHUB_OUTPUT": output.as_posix(),
                "MANUAL_VARIANT": input_default("variant"),
                "MANUAL_RUN_CHECKS": input_default("run_checks"),
                "MANUAL_PUBLISH_UPDATE": input_default("publish_update"),
                "MANUAL_INCLUDE_LOOPBOUND": input_default("include_loopbound"),
                **env,
            },
            text=True,
            capture_output=True,
        )
        settings = dict(line.split("=", 1) for line in output.read_text().splitlines()) if output.exists() else {}
        return result, settings


class ApkWorkflowTest(unittest.TestCase):
    def test_default_manual_build_publishes_after_verification_without_loopbound(self):
        for variant in ("debug", "release"):
            with self.subTest(variant=variant):
                result, settings = resolve_apk(MANUAL_VARIANT=variant)
                self.assertEqual(0, result.returncode, result.stderr or result.stdout)
                self.assertEqual("true", settings["publish_update"])
                self.assertEqual("true", settings["run_checks"])
                self.assertEqual("false", settings["include_loopbound"])
                self.assertEqual(variant, settings["variant"])

    def test_unset_manual_flags_have_the_same_policy(self):
        result, settings = resolve_apk(MANUAL_PUBLISH_UPDATE="", MANUAL_INCLUDE_LOOPBOUND="")
        self.assertEqual(0, result.returncode, result.stderr or result.stdout)
        self.assertEqual("true", settings["publish_update"])
        self.assertEqual("false", settings["include_loopbound"])

    def test_loopbound_can_only_be_built_as_an_artifact(self):
        result, _ = resolve_apk(MANUAL_PUBLISH_UPDATE="true", MANUAL_INCLUDE_LOOPBOUND="true")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("private Loopbound bundle", result.stdout)

        result, settings = resolve_apk(MANUAL_PUBLISH_UPDATE="false", MANUAL_INCLUDE_LOOPBOUND="true")
        self.assertEqual(0, result.returncode, result.stderr or result.stdout)
        self.assertEqual("false", settings["publish_update"])
        self.assertEqual("true", settings["include_loopbound"])

    def test_stable_public_updates_require_main(self):
        result, _ = resolve_apk(MANUAL_VARIANT="release", GITHUB_REF_NAME="feature")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("must be built from main", result.stdout)

    def test_verified_pr_handoff_stays_artifact_only(self):
        result, settings = resolve_apk(
            EVENT_NAME="repository_dispatch", VERIFIED_SHA=SHA, VERIFIED_BRANCH="feature", VERIFIED_PR="19"
        )
        self.assertEqual(0, result.returncode, result.stderr or result.stdout)
        self.assertEqual("false", settings["publish_update"])
        self.assertEqual("true", settings["include_loopbound"])

    def test_debug_stable_and_artifact_builds_use_distinct_concurrency_groups(self):
        group = next(line for line in WORKFLOW.splitlines() if line.strip().startswith("group:"))
        self.assertIn("inputs.variant", group)
        self.assertIn("inputs.publish_update", group)


if __name__ == "__main__":
    unittest.main()
