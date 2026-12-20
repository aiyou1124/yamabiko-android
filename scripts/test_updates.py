import os
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from check_upstream import check_notices
import resolve_upstream as resolver


TAG = "v300.04"
SHA = "a" * 40
ANDROID = "b" * 40
RELEASE = {"tag_name": TAG, "draft": False, "prerelease": False}
COMMIT = {"object": {"type": "commit", "sha": SHA}}
MARKER = f"<!-- yamabiko {TAG} {SHA} {ANDROID} -->"


class ResolveTests(unittest.TestCase):
    @patch.object(resolver, "github")
    def test_latest_peels_annotated_tag(self, api):
        obj = {"object": {"type": "tag", "sha": "d" * 40}}
        api.side_effect = [RELEASE, obj, COMMIT]
        self.assertEqual(resolver.resolve("latest"), (TAG, SHA))
        self.assertEqual(api.call_args_list[0].args[1], "releases/latest")
        self.assertEqual(api.call_args_list[2].args[1], "git/tags/" + "d" * 40)

    @patch.object(resolver, "github")
    def test_pinned_lightweight_tag(self, api):
        api.side_effect = [RELEASE, COMMIT]
        self.assertEqual(resolver.resolve(TAG), (TAG, SHA))
        self.assertEqual(api.call_args_list[0].args[1], f"releases/tags/{TAG}")

    @patch.object(resolver, "github")
    def test_rejects_invalid_refs(self, api):
        for ref in ["main", "v300.04/../main", "v300.04\npublish=true", SHA]:
            with self.assertRaises(ValueError):
                resolver.resolve(ref)
        api.assert_not_called()
        for field in ("draft", "prerelease"):
            api.return_value = dict(RELEASE, **{field: True})
            with self.assertRaises(ValueError):
                resolver.resolve(TAG)
        api.side_effect = [RELEASE, {"object": {"type": "tree", "sha": SHA}}]
        with self.assertRaises(ValueError):
            resolver.resolve(TAG)


@patch.dict(os.environ, GITHUB_REPOSITORY="owner/app", GITHUB_SHA=ANDROID,
            GITHUB_RUN_NUMBER="10", GITHUB_EVENT_NAME="schedule",
            HAS_SIGNING_KEY="true", PUBLISH="true")
@patch.object(resolver, "github")
class PlanTests(unittest.TestCase):
    def setUp(self):
        self.enterContext(patch("builtins.print"))

    def test_new_build(self, api):
        api.return_value = []
        plan = resolver.plan(TAG, SHA)
        self.assertEqual(plan["code"], "100010")
        self.assertEqual(plan["marker"], MARKER)
        self.assertEqual(plan["publish"], "true")
        self.assertEqual(plan["skip"], "false")

    def test_published_build_skipped_across_pages(self, api):
        other = dict(RELEASE, body="other")
        api.side_effect = [[other] * 100, [dict(RELEASE, body="details\n" + MARKER)]]
        plan = resolver.plan(TAG, SHA)
        self.assertEqual(plan["skip"], "true")
        self.assertEqual(plan["publish"], "false")

    def test_old_run_cannot_regress_code(self, api):
        api.return_value = [dict(RELEASE, body="", tag_name=f"android-{TAG}-100011")]
        with self.assertRaises(ValueError):
            resolver.plan(TAG, SHA)

    def test_missing_signing_key(self, api):
        os.environ["HAS_SIGNING_KEY"] = "false"
        api.side_effect = [[], {"artifacts": []}]
        plan = resolver.plan(TAG, SHA)
        self.assertEqual(plan["publish"], "false")
        self.assertEqual(plan["skip"], "false")
        api.side_effect = [[], {"artifacts": [{"name": plan["artifact"], "expired": False}]}]
        self.assertEqual(resolver.plan(TAG, SHA)["skip"], "true")

    def test_ci_does_not_publish(self, api):
        os.environ.update(PUBLISH="false", GITHUB_EVENT_NAME="pull_request")
        self.assertEqual(resolver.plan(TAG, SHA)["publish"], "false")
        api.assert_not_called()


class NoticesTests(unittest.TestCase):
    def test_missing_or_modified_notice_stops_build(self):
        with TemporaryDirectory() as tmp:
            source = Path(tmp) / "source"
            source.mkdir()
            for name in ("LICENSE", "NOTICE"):
                (Path(tmp) / name).write_text(name)
                (source / name).write_text(name)
            check_notices(source, Path(tmp))
            (source / "NOTICE").write_text("new notice")
            with self.assertRaises(ValueError):
                check_notices(source, Path(tmp))
            (source / "NOTICE").unlink()
            with self.assertRaises(ValueError):
                check_notices(source, Path(tmp))
