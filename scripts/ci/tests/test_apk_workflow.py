"""Exercise Build APK's routing and release metadata without signing or publishing."""

import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
from zipfile import ZipFile


WORKFLOWS = Path(__file__).resolve().parents[3] / ".github/workflows"
WORKFLOW = (WORKFLOWS / "apk.yml").read_text(encoding="utf-8")
SHA = "0123456789abcdef0123456789abcdef01234567"
MOCK_GH = """
gh() {
  case "$1 $2" in
    'pr list') ;;
    'pr view') printf '%s\\t%s\\t%s\\n' "${PR_SHA:-$VERIFIED_SHA}" "$VERIFIED_BRANCH" "${CROSS_REPO:-false}" ;;
    'api repos/example/bookwave/branches/feature%2Freader') printf '%s\\n' "$BRANCH_SHA" ;;
    *) return 1 ;;
  esac
}
"""
MOCK_PUBLISH_GH = """
sleep() { :; }
gh() {
  case "$1 $2" in
    "api repos/$GITHUB_REPOSITORY/git/ref/tags/$TAG") printf '%s\\n' "$SOURCE_SHA" ;;
    "api repos/$GITHUB_REPOSITORY/releases/tags/$TAG")
      if [ "${3:-}" = "--silent" ] && [ "$EXISTING_RELEASE" = false ]; then return 1; fi
      cat release.json
      ;;
    'release create') printf '%s\\n' "$@" > release-arguments.txt ;;
    *) return 1 ;;
  esac
}
"""


def input_default(name):
    return re.search(rf"^      {name}:\n(?:^        .*?\n)*?^        default: (\S+)", WORKFLOW, re.M)[1]


def step_script(name):
    lines = WORKFLOW.splitlines()
    start = lines.index(f"      - name: {name}")
    run = lines.index("        run: |", start)
    script = []
    for line in lines[run + 1:]:
        if line and not line.startswith("          "):
            break
        script.append(line[10:])
    return "\n".join(script)


def resolve_apk(**env):
    with tempfile.TemporaryDirectory() as work:
        output = Path(work) / "output"
        result = subprocess.run(
            ["bash", "-c", MOCK_GH + step_script("Resolve and validate source")],
            env={
                **os.environ,
                "EVENT_NAME": "workflow_dispatch",
                "GITHUB_SHA": SHA,
                "GITHUB_REF_NAME": "main",
                "GITHUB_REF_TYPE": "branch",
                "GITHUB_REPOSITORY": "example/bookwave",
                "GITHUB_OUTPUT": output.as_posix(),
                "MANUAL_SOURCE_BRANCH": "",
                "EXPECTED_SOURCE_SHA": "",
                "MANUAL_VARIANT": input_default("variant"),
                "MANUAL_DELIVERY": input_default("delivery"),
                "MANUAL_BUILD_LOOPBOUND_TEST": input_default("build_loopbound_test"),
                **env,
            },
            text=True,
            capture_output=True,
        )
        settings = dict(line.split("=", 1) for line in output.read_text().splitlines()) if output.exists() else {}
        return result, settings


def publish_apk(variant, *, change_release=None, existing=False):
    tag = f"bookwave-{variant}-2347"
    apk = f"{tag}.apk"
    content = b"signed APK fixture"
    release = {
        "tag_name": tag,
        "draft": False,
        "prerelease": variant == "debug",
        "assets": [{
            "name": apk,
            "browser_download_url": f"https://github.com/example/bookwave/releases/download/{tag}/{apk}",
            "state": "uploaded",
            "size": len(content),
            "digest": f"sha256:{hashlib.sha256(content).hexdigest()}",
        }],
    }
    if change_release is not None:
        change_release(release)
    with tempfile.TemporaryDirectory() as work:
        path = Path(work)
        (path / apk).write_bytes(content)
        (path / "release.json").write_text(json.dumps(release), encoding="utf-8")
        result = subprocess.run(
            ["bash", "-c", MOCK_PUBLISH_GH + step_script("Publish update")],
            cwd=work,
            env={
                **os.environ,
                "TAG": tag,
                "VARIANT": variant,
                "SOURCE_SHA": SHA,
                "GITHUB_REPOSITORY": "example/bookwave",
                "GITHUB_SERVER_URL": "https://github.com",
                "GITHUB_STEP_SUMMARY": "summary.md",
                "EXISTING_RELEASE": "true" if existing else "false",
            },
            text=True,
            capture_output=True,
        )
        arguments = path / "release-arguments.txt"
        return result, arguments.read_text().splitlines() if arguments.exists() else []


class ApkWorkflowTest(unittest.TestCase):
    def test_default_manual_build_publishes_and_queues_a_separate_loopbound_test(self):
        for variant in ("debug", "release"):
            with self.subTest(variant=variant):
                result, settings = resolve_apk(MANUAL_VARIANT=variant)
                self.assertEqual(0, result.returncode, result.stderr or result.stdout)
                self.assertEqual("true", settings["publish_update"])
                self.assertEqual("false", settings["include_loopbound"])
                self.assertEqual("true", settings["queue_loopbound_test"])
                self.assertEqual(variant, settings["variant"])

    def test_manual_update_can_turn_off_the_additional_test_build(self):
        result, settings = resolve_apk(MANUAL_BUILD_LOOPBOUND_TEST="false")
        self.assertEqual(0, result.returncode, result.stderr or result.stdout)
        self.assertEqual("true", settings["publish_update"])
        self.assertEqual("false", settings["queue_loopbound_test"])

    def test_blank_delivery_defaults_to_public_update(self):
        result, settings = resolve_apk(MANUAL_DELIVERY="")
        self.assertEqual(0, result.returncode, result.stderr or result.stdout)
        self.assertEqual("true", settings["publish_update"])
        self.assertEqual("false", settings["include_loopbound"])

    def test_loopbound_can_only_be_built_as_an_artifact(self):
        result, settings = resolve_apk(MANUAL_DELIVERY="loopbound-test")
        self.assertEqual(0, result.returncode, result.stderr or result.stdout)
        self.assertEqual("false", settings["publish_update"])
        self.assertEqual("true", settings["include_loopbound"])
        self.assertEqual("false", settings["queue_loopbound_test"])

    def test_automated_test_build_rejects_a_branch_that_moved(self):
        result, settings = resolve_apk(
            MANUAL_DELIVERY="loopbound-test", MANUAL_SOURCE_BRANCH="feature/reader",
            BRANCH_SHA="a" * 40, EXPECTED_SOURCE_SHA=SHA,
        )
        self.assertNotEqual(0, result.returncode)
        self.assertIn("BookWave source moved after the handoff", result.stdout)
        self.assertEqual({}, settings)

    def test_companion_test_builds_an_artifact_with_the_debug_host(self):
        result, settings = resolve_apk(MANUAL_DELIVERY="companion-test")
        self.assertEqual(0, result.returncode, result.stderr or result.stdout)
        self.assertEqual("true", settings["build_companion"])
        self.assertEqual("false", settings["publish_update"])
        self.assertEqual("true", settings["include_loopbound"])
        self.assertEqual("false", settings["queue_loopbound_test"])

    def test_companion_test_rejects_a_release_host(self):
        result, settings = resolve_apk(MANUAL_DELIVERY="companion-test", MANUAL_VARIANT="release")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("use a debug BookWave host", result.stdout)
        self.assertEqual({}, settings)

    def test_companion_test_can_build_without_the_optional_web_bundle(self):
        result, settings = resolve_apk(MANUAL_DELIVERY="companion-test", MANUAL_BUILD_LOOPBOUND_TEST="false")
        self.assertEqual(0, result.returncode, result.stderr or result.stdout)
        self.assertEqual("true", settings["build_companion"])
        self.assertEqual("false", settings["include_loopbound"])
        self.assertEqual("false", settings["publish_update"])

    def test_stable_public_updates_require_main(self):
        result, _ = resolve_apk(MANUAL_VARIANT="release", MANUAL_SOURCE_BRANCH="feature")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("must be built from main", result.stdout)

    def test_main_workflow_can_publish_a_debug_update_from_an_older_branch(self):
        branch_sha = "a" * 40
        result, settings = resolve_apk(MANUAL_SOURCE_BRANCH="feature/reader", BRANCH_SHA=branch_sha)
        self.assertEqual(0, result.returncode, result.stderr or result.stdout)
        self.assertEqual("feature/reader", settings["branch"])
        self.assertEqual(branch_sha, settings["sha"])
        self.assertEqual("true", settings["publish_update"])

    def test_public_workflow_runs_only_from_main(self):
        for ref, ref_type in (("feature", "branch"), ("main", "tag")):
            with self.subTest(ref=ref, ref_type=ref_type):
                result, settings = resolve_apk(GITHUB_REF_NAME=ref, GITHUB_REF_TYPE=ref_type)
                self.assertNotEqual(0, result.returncode)
                self.assertEqual({}, settings)

    def test_verified_pr_handoff_publishes_debug_only(self):
        result, settings = resolve_apk(
            EVENT_NAME="repository_dispatch", DISPATCH_EVENT="publish_verified_debug_update",
            VERIFIED_SHA=SHA, VERIFIED_BRANCH="feature", VERIFIED_PR="19", MANUAL_VARIANT="release",
        )
        self.assertEqual(0, result.returncode, result.stderr or result.stdout)
        self.assertEqual("debug", settings["variant"])
        self.assertEqual("true", settings["publish_update"])
        self.assertEqual("false", settings["include_loopbound"])
        self.assertEqual("true", settings["queue_loopbound_test"])
        self.assertEqual(SHA, settings["sha"])

    def test_legacy_artifact_handoff_cannot_publish(self):
        result, settings = resolve_apk(
            EVENT_NAME="repository_dispatch", DISPATCH_EVENT="build_verified_apk",
            VERIFIED_SHA=SHA, VERIFIED_BRANCH="feature", VERIFIED_PR="19",
        )
        self.assertEqual(0, result.returncode, result.stderr or result.stdout)
        self.assertEqual("false", settings["publish_update"])
        self.assertEqual("true", settings["include_loopbound"])
        self.assertEqual("false", settings["queue_loopbound_test"])

    def test_separate_test_dispatch_preserves_both_refs_and_links_the_run(self):
        url = "https://github.com/example/bookwave/actions/runs/42"
        mock = f"gh() {{ cat > request.json; printf '%s\\n' '{url}'; }}\n"
        with tempfile.TemporaryDirectory() as work:
            path = Path(work)
            result = subprocess.run(
                ["bash", "-c", mock + step_script("Dispatch Loopbound test build")],
                cwd=work,
                env={
                    **os.environ,
                    "GITHUB_REPOSITORY": "example/bookwave",
                    "GITHUB_STEP_SUMMARY": "summary.md",
                    "SOURCE_BRANCH": "feature/reader",
                    "SOURCE_SHA": SHA,
                    "VARIANT": "debug",
                    "LOOPBOUND_REF": "act1-earned-magic",
                },
                text=True,
                capture_output=True,
            )
            self.assertEqual(0, result.returncode, result.stderr or result.stdout)
            request = json.loads((path / "request.json").read_text())
            self.assertEqual("main", request["ref"])
            self.assertTrue(request["return_run_details"])
            self.assertEqual({
                "source_branch": "feature/reader",
                "expected_source_sha": SHA,
                "variant": "debug",
                "delivery": "loopbound-test",
                "build_loopbound_test": False,
                "loopbound_ref": "act1-earned-magic",
            }, request["inputs"])
            self.assertIn(url, (path / "summary.md").read_text())

    def test_verified_fork_or_stale_source_cannot_publish(self):
        for invalid in ({"CROSS_REPO": "true"}, {"PR_SHA": "0" * 40}):
            with self.subTest(invalid=invalid):
                result, settings = resolve_apk(
                    EVENT_NAME="repository_dispatch", DISPATCH_EVENT="publish_verified_debug_update",
                    VERIFIED_SHA=SHA, VERIFIED_BRANCH="feature", VERIFIED_PR="19", **invalid,
                )
                self.assertNotEqual(0, result.returncode)
                self.assertEqual({}, settings)

    def test_pr_ci_dispatches_the_update_event_and_builds_run_independently(self):
        ci = (WORKFLOWS / "pull-request.yml").read_text(encoding="utf-8")
        self.assertIn("--arg event_type publish_verified_debug_update", ci)
        self.assertNotIn("\nconcurrency:", WORKFLOW)

    def test_published_debug_is_a_prerelease_and_release_is_stable(self):
        for variant in ("debug", "release"):
            with self.subTest(variant=variant):
                result, args = publish_apk(variant)
                self.assertEqual(0, result.returncode, result.stderr or result.stdout)
                self.assertIn(f"bookwave-{variant}-2347.apk", args)
                self.assertEqual(variant == "debug", "--prerelease" in args)
                self.assertEqual(variant == "debug", "--latest=false" in args)

    def test_existing_matching_update_survives_a_retry(self):
        result, args = publish_apk("debug", existing=True)
        self.assertEqual(0, result.returncode, result.stderr or result.stdout)
        self.assertEqual([], args)

    def test_public_staging_rejects_an_apk_with_the_loopbound_bundle(self):
        with tempfile.TemporaryDirectory() as work:
            path = Path(work)
            with ZipFile(path / "app.apk", "w") as apk:
                apk.writestr("assets/loopbound/BOOKWAVE_LOOPBOUND_VERSION", SHA)
            result = subprocess.run(
                ["bash", "-c", step_script("Stage the verified in-app update")],
                cwd=work,
                env={**os.environ, "APK": "app.apk", "VARIANT": "debug", "CODE": "2347", "GITHUB_OUTPUT": "output"},
                text=True,
                capture_output=True,
            )
            self.assertNotEqual(0, result.returncode)
            self.assertIn("cannot contain the Loopbound test bundle", result.stdout)
            self.assertFalse((path / "update").exists())

    def test_ineligible_release_fails_publication_verification(self):
        for change in (
            lambda release: release.update(draft=True),
            lambda release: release.update(prerelease=False),
            lambda release: release["assets"][0].update(digest=None),
            lambda release: release["assets"][0].update(name="different.apk"),
        ):
            result, _ = publish_apk("debug", change_release=change)
            self.assertNotEqual(0, result.returncode)
            self.assertIn("does not expose the verified APK", result.stdout)


if __name__ == "__main__":
    unittest.main()
