#!/usr/bin/env python3
import datetime as dt
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import subprocess
import tempfile
import textwrap
import unittest
from unittest import mock
from zipfile import ZipFile

spec = importlib.util.spec_from_file_location("fork_release", Path(__file__).with_name("fork-release.py"))
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)
UPSTREAM = {"version": "1.0.0", "build": 26, "tag": "v1.0.0-beta.26"}


class ForkReleaseTest(unittest.TestCase):
    def test_github_sections_come_from_the_verified_apks_before_the_commit_log(self):
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(release, "recent_changes", return_value="## Recent changes\n\n"):
            root = Path(tmp)
            data = (release.highlights.EXTENDED_HEADER + "\n### Sports Guide\n- Scores. *(Silora)*\n"
                    "### Live TV\n- More channels. *(Silora)*\n").encode()
            info = dict(self.info(), release_highlights_sha256=hashlib.sha256(data).hexdigest())
            for module in ("androidApp", "androidTvApp"):
                apk = root / module / "build/outputs/apk/release" / f"{module}-universal-release.apk"
                apk.parent.mkdir(parents=True)
                with ZipFile(apk, "w") as archive:
                    archive.writestr("assets/" + release.highlights.ASSET, data)
            release.package(root, info, root / "dist")
            notes = (root / "dist/RELEASE_NOTES.md").read_text()
            self.assertIn("## What changed\n\n### Sports Guide\n\n- Scores. *(Silora)*\n\n"
                          "### Live TV\n\n- More channels. *(Silora)*\n\n## Recent changes", notes)
            self.assertNotIn(release.highlights.EXTENDED_HEADER, notes)
            with ZipFile(apk, "w") as archive:
                archive.writestr("assets/" + release.highlights.ASSET, data + b"\n")
            with self.assertRaisesRegex(ValueError, "differ from the reviewed summary"):
                release.package(root, info, root / "other")

    def info(self, now=None, run=1, run_id=123456789):
        return release.metadata(now or dt.datetime(2026, 10, 22, 1, tzinfo=dt.timezone.utc), run,
                                "a" * 40, "b" * 40, upstream=UPSTREAM, run_id=run_id)

    def test_pacific_day_and_monotonic_codes(self):
        first = self.info()
        later = self.info(dt.datetime(2026, 10, 22, 2, tzinfo=dt.timezone.utc), run=2)
        self.assertEqual(first["tag"], "build-2026-10-21.180000.123456789")
        self.assertEqual(first["version_name"], "1.0.0 (26) (silora:10212026)")
        self.assertEqual(first["title"], "Silora 1.0.0 (26) (silora:10212026)")
        self.assertEqual(first["upstream_version_tag"], "v1.0.0-beta.26")
        self.assertGreater(later["version_code_base"], first["version_code_base"])
        self.assertLess(first["version_code_base"] * 2 + 1, 2_100_000_000)

    def test_clock_keeps_codes_increasing_when_run_counter_resets(self):
        first = self.info(run=999)
        later = self.info(dt.datetime(2026, 10, 23, 1, tzinfo=dt.timezone.utc), run=1)
        self.assertGreater(later["version_code_base"], first["version_code_base"])
        self.assertEqual(self.info(run=1000)["build_number"], 26)
        self.assertEqual(first["version_name"], self.info(run=1000)["version_name"])

    def test_run_id_prevents_collisions_with_the_same_timestamp_and_run_counter(self):
        first = self.info(run_id=123456789)
        second = self.info(run_id=123456790)
        self.assertNotEqual(first["tag"], second["tag"])
        for key in ("version_name", "version_code_base", "build_number", "title"):
            self.assertEqual(first[key], second[key])

    def test_rejects_invalid_provenance(self):
        with self.assertRaises(ValueError):
            self.info(run=0)
        with self.assertRaises(ValueError):
            self.info(run_id=0)
        with self.assertRaises(ValueError):
            release.metadata(dt.datetime.now(dt.timezone.utc), 1, "main", "b" * 40, upstream=UPSTREAM)

    def test_reserved_tag_survives_a_build_crossing_pacific_midnight(self):
        now = dt.datetime(2026, 10, 23, 8, tzinfo=dt.timezone.utc)
        tag = "build-2026-10-22.235959.123456789"
        info = release.metadata(now, 7, "a" * 40, "b" * 40, tag,
                                upstream=UPSTREAM, run_id=123456789)
        self.assertEqual(info["tag"], tag)
        self.assertEqual(info["silora_date"], "10222026")
        self.assertEqual(info["run_id"], 123456789)
        for run_id in (None, 123456790):
            with self.subTest(run_id=run_id), self.assertRaises(ValueError):
                release.metadata(now, 7, "a" * 40, "b" * 40, tag,
                                 upstream=UPSTREAM, run_id=run_id)
        for tag in ("build-2026-10-22.250000.123456789", "build-2026-02-30.120000.123456789"):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                release.metadata(now, 7, "a" * 40, "b" * 40, tag,
                                 upstream=UPSTREAM, run_id=123456789)

    def test_legacy_reserved_tag_keeps_its_pacific_date(self):
        now = dt.datetime(2026, 10, 23, 8, tzinfo=dt.timezone.utc)
        info = release.metadata(now, 7, "a" * 40, "b" * 40, "daily-2026-10-22.7", upstream=UPSTREAM)
        self.assertEqual(info["tag"], "daily-2026-10-22.7")
        self.assertEqual(info["version_name"], "1.0.0 (26) (silora:10222026)")
        with self.assertRaises(ValueError):
            release.metadata(now, 7, "a" * 40, "b" * 40, "daily-2026-10-22.8", upstream=UPSTREAM)

    def test_legacy_manual_tag_keeps_the_same_version_scheme(self):
        now = dt.datetime(2026, 10, 23, 8, tzinfo=dt.timezone.utc)
        daily = release.metadata(now, 7, "a" * 40, "b" * 40, "daily-2026-10-22.7", upstream=UPSTREAM)
        manual = release.metadata(now, 7, "a" * 40, "b" * 40, "manual-2026-10-22.7", upstream=UPSTREAM)
        self.assertEqual(manual["tag"], "manual-2026-10-22.7")
        for key in ("version_name", "version_code_base", "build_number", "title", "silora_date"):
            self.assertEqual(manual[key], daily[key])
        with self.assertRaises(ValueError):
            release.metadata(now, 7, "a" * 40, "b" * 40, "manual-2026-10-22.8", upstream=UPSTREAM)

    def test_official_tag_selection_is_bound_to_the_upstream_snapshot(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)

            def git(*args):
                return subprocess.run(["git", *args], cwd=root, check=True,
                                      capture_output=True, text=True).stdout.strip()

            git("init", "--quiet")
            git("-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                "commit", "--allow-empty", "--quiet", "-m", "first")
            snapshot = git("rev-parse", "HEAD")
            # A fork-only tag and a lexically higher legacy version must not win.
            git("tag", "v9.9.9-beta.999")
            git("update-ref", "refs/silo-upstream/tags/v1.0.1-rc.2+3", snapshot)
            git("update-ref", "refs/silo-upstream/tags/v1.0.0+21", snapshot)
            self.assertEqual(release.upstream_version(root, snapshot),
                             {"version": "1.0.0", "build": 21, "tag": "v1.0.0+21"})
            # Exercise an annotated official tag as well as lightweight tags.
            git("-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                "tag", "-a", "v1.0.0-beta.26", "-m", "26")
            git("update-ref", "refs/silo-upstream/tags/v1.0.0-beta.26",
                git("rev-parse", "v1.0.0-beta.26"))
            git("-c", "user.name=Test", "-c", "user.email=test@example.invalid",
                "commit", "--allow-empty", "--quiet", "-m", "future")
            git("update-ref", "refs/silo-upstream/tags/v1.1.0-beta.27", "HEAD")
            self.assertEqual(release.upstream_version(root, snapshot), UPSTREAM)
            self.assertEqual(release.upstream_version(root, "HEAD"),
                             {"version": "1.1.0", "build": 27, "tag": "v1.1.0-beta.27"})
            env = dict(os.environ, SOURCE_SHA="a" * 40, UPSTREAM_SHA=snapshot,
                       GITHUB_RUN_NUMBER="7", GITHUB_RUN_ID="123456789",
                       FORK_RELEASE_TAG="build-2026-10-21.180000.123456789",
                       RUNNER_TEMP=tmp, GITHUB_ENV=str(root / "env"), GITHUB_OUTPUT=str(root / "outputs"))
            subprocess.run(["python3", str(Path(release.__file__).resolve()), "prepare"],
                           cwd=root, env=env, check=True, capture_output=True, text=True)
            self.assertIn("SILO_VERSION_NAME=1.0.0 (26) (silora:10212026)\n", (root / "env").read_text())
            self.assertIn("SILO_BUILD_NUMBER=26\n", (root / "env").read_text())
            info = json.loads((root / "fork-build-info.json").read_text())
            self.assertEqual(info["upstream_version_tag"], "v1.0.0-beta.26")
            self.assertEqual(info["run_id"], 123456789)
            self.assertEqual(info["tag"], env["FORK_RELEASE_TAG"])

    def test_missing_official_version_fails_instead_of_guessing(self):
        with tempfile.TemporaryDirectory() as tmp:
            subprocess.run(["git", "init", "--quiet", tmp], check=True)
            # Simulate a successful Git lookup with no official release refs.
            with mock.patch.object(release.subprocess, "run") as run:
                run.return_value.stdout = ""
                with self.assertRaisesRegex(ValueError, "no official Silo build tag"):
                    release.upstream_version(Path(tmp), "a" * 40)

    def test_requires_both_apks_before_packaging(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            with self.assertRaises(ValueError):
                release.package(root, self.info(), root / "dist")
            self.assertFalse((root / "dist").exists())

    def test_package_checksums_and_release_notes_use_the_selected_source(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            now = dt.datetime(2026, 10, 22, tzinfo=dt.timezone.utc)

            def git(*args):
                nonlocal now
                now += dt.timedelta(seconds=1)
                return subprocess.run(
                    ["git", "-c", "user.name=Test", "-c", "user.email=test@example.invalid", *args],
                    cwd=root, check=True, capture_output=True, text=True,
                    env=dict(os.environ, GIT_AUTHOR_DATE=now.isoformat(), GIT_COMMITTER_DATE=now.isoformat()),
                ).stdout.strip()

            def commit(subject):
                git("commit", "--allow-empty", "--quiet", "-m", subject)
                return git("rev-parse", "HEAD")

            git("init", "--quiet", "--initial-branch=silo-upstream")
            base = commit("Initial upstream commit")
            earlier_upstream = [commit(f"fix: upstream change {index}") for index in range(12)]
            git("switch", "--create", "silora", base)
            earlier_silora = commit("Earlier Silora change")
            git("switch", "silo-upstream")
            tip = commit("fix: include the [latest] upstream change")
            git("update-ref", f"{release.UPSTREAM_TAG_REFS}{UPSTREAM['tag']}", tip)
            git("switch", "silora")
            git("merge", "--no-ff", "-m", "Merge Silo upstream", "silo-upstream")
            merge = git("rev-parse", "HEAD")
            source = commit("Latest Silora change")
            info = dict(self.info(), source_sha=source, upstream_checked_sha=tip)
            git("switch", "silo-upstream")
            future = commit("Future upstream change")
            git("update-ref", "refs/silo-upstream/heads/main", future)
            git("switch", "silora")
            commit("Future Silora change")

            for module in ("androidApp", "androidTvApp"):
                path = root / module / "build/outputs/apk/release" / f"{module}-universal-release.apk"
                path.parent.mkdir(parents=True)
                path.write_bytes(module.encode())
            out = root / "dist"
            release.package(root, info, out)
            self.assertEqual({path.name for path in out.iterdir()}, {
                "silora-phone.apk", "silora-tv.apk", "build-info.json", "SHA256SUMS", "RELEASE_NOTES.md",
            })
            self.assertEqual(json.loads((out / "build-info.json").read_text())["source_sha"], source)
            for line in (out / "SHA256SUMS").read_text().splitlines():
                digest, name = line.split("  ")
                self.assertEqual(digest, hashlib.sha256((out / name).read_bytes()).hexdigest())
            self.assertEqual(len((out / "SHA256SUMS").read_text().splitlines()), 3)

            notes = (out / "RELEASE_NOTES.md").read_text()
            self.assertIn("**Ignore HEVC Level Limits** is on by default", notes)
            self.assertNotIn("defaulting to 6.2", notes)
            self.assertNotIn("## Upstream changes", notes)
            recent = notes.split("## Recent changes\n\n", 1)[1].split("\n\n", 1)[0]
            silora = "https://github.com/SiloraOSS/silora-android/commit"
            upstream = "https://github.com/Silo-Server/silo-android/commit"
            self.assertEqual(recent.splitlines(), [
                f"- [`{source[:9]}`]({silora}/{source}) Latest Silora change (Silora)",
                f"- [`{merge[:9]}`]({silora}/{merge}) Merge Silo upstream (Silora)",
                f"- [`{tip[:9]}`]({upstream}/{tip}) fix: include the \\[latest\\] upstream change (Silo Upstream)",
                f"- [`{earlier_silora[:9]}`]({silora}/{earlier_silora}) Earlier Silora change (Silora)",
                *[
                    f"- [`{sha[:9]}`]({upstream}/{sha}) fix: upstream change {index} (Silo Upstream)"
                    for index, sha in reversed(list(enumerate(earlier_upstream))[4:])
                ],
            ])

            initial = release.recent_changes(root, dict(info, source_sha=base, upstream_checked_sha=base))
            self.assertEqual(initial, "## Recent changes\n\n"
                             f"- [`{base[:9]}`]({upstream}/{base}) Initial upstream commit (Silo Upstream)\n\n")


class BuildDecisionTest(unittest.TestCase):
    source = "a" * 40
    tag = "build-2026-10-21.180000.123456789"

    def published(self, **changes):
        result = {
            "tag_name": self.tag, "draft": False, "prerelease": False,
            "published_at": "2026-10-21T23:00:00Z",
            "assets": [{"name": name, "size": 1} for name in [
                "silora-phone.apk", "silora-tv.apk",
                "build-info.json", "SHA256SUMS"]],
        }
        return dict(result, **changes)

    def test_same_files_skip_even_when_commit_history_changed(self):
        for brand in ("silora", "silune"):
            with self.subTest(brand=brand):
                published = self.published(assets=[{"name": name, "size": 1} for name in (
                    f"{brand}-phone.apk", f"{brand}-tv.apk", "build-info.json", "SHA256SUMS",
                )])
                tree = mock.Mock(return_value="b" * 40)
                needed, reason = release.build_decision(self.source, [published], tree)
                self.assertFalse(needed)
                self.assertIn("skipping build", reason)
                self.assertEqual(tree.call_args_list, [mock.call(self.source), mock.call(self.tag)])

    def test_changed_files_build_and_failed_runs_do_not_advance_baseline(self):
        for unfinished in [[], [self.published(tag_name="daily-2026-10-22.4", draft=True,
                                              published_at="2026-10-22T23:00:00Z")]]:
            with self.subTest(unfinished=unfinished):
                tree = mock.Mock(side_effect=["a" * 40, "b" * 40])
                needed, _ = release.build_decision(self.source, [self.published(), *unfinished], tree)
                self.assertTrue(needed)
                self.assertEqual(tree.call_args_list[-1], mock.call(self.tag))

    def test_first_release_and_incomplete_releases_require_builds(self):
        candidates = [
            [], [self.published(draft=True)], [self.published(prerelease=True)],
            [self.published(assets=[])], [self.published(tag_name="v1.0.0")],
        ]
        for releases in candidates:
            with self.subTest(releases=releases):
                tree = mock.Mock(side_effect=AssertionError("no baseline should be compared"))
                self.assertTrue(release.build_decision(self.source, releases, tree)[0])

    def test_most_recent_publication_wins_over_api_order(self):
        previous = self.published(tag_name="daily-2026-10-20.2", published_at="2026-10-20T23:00:00Z")
        tree = mock.Mock(return_value="b" * 40)
        self.assertFalse(release.build_decision(self.source, [self.published(), previous], tree)[0])
        self.assertEqual(tree.call_args_list[-1], mock.call(self.tag))

    def test_manual_release_advances_the_daily_source_baseline(self):
        manual = self.published(tag_name="manual-2026-10-22.1", published_at="2026-10-22T23:00:00Z")
        tree = mock.Mock(return_value="b" * 40)
        self.assertFalse(release.build_decision(self.source, [self.published(), manual], tree)[0])
        self.assertEqual(tree.call_args_list[-1], mock.call(manual["tag_name"]))

    def test_legacy_daily_release_remains_a_source_baseline(self):
        previous = self.published(tag_name="daily-2026-10-21.3")
        tree = mock.Mock(return_value="b" * 40)
        self.assertFalse(release.build_decision(self.source, [previous], tree)[0])
        self.assertEqual(tree.call_args_list[-1], mock.call(previous["tag_name"]))

    def test_force_build_does_not_need_release_or_tree_queries(self):
        tree = mock.Mock(side_effect=AssertionError("force must not compare trees"))
        self.assertTrue(release.build_decision(self.source, [self.published()], tree, force=True)[0])
        tree.assert_not_called()

    def test_lookup_errors_and_invalid_trees_do_not_silently_skip(self):
        with self.assertRaises(subprocess.CalledProcessError):
            release.build_decision(self.source, [self.published()],
                                   mock.Mock(side_effect=subprocess.CalledProcessError(1, "gh")))
        with self.assertRaisesRegex(ValueError, "tree SHA"):
            release.build_decision(self.source, [self.published()], lambda ref: "")

    def test_decide_reads_all_release_pages_and_writes_job_output(self):
        with tempfile.TemporaryDirectory() as tmp:
            output, summary = Path(tmp) / "output", Path(tmp) / "summary"
            env = dict(GITHUB_REPOSITORY="SiloraOSS/silora-android", SOURCE_SHA=self.source,
                       FORCE_BUILD="false", GITHUB_OUTPUT=str(output), GITHUB_STEP_SUMMARY=str(summary))
            def run(command, **kwargs):
                if "releases?per_page=100" in command[2]:
                    self.assertIn("--paginate", command)
                    self.assertIn("--slurp", command)
                    body = [[], [self.published()]]
                else:
                    body = {"commit": {"tree": {"sha": "b" * 40}}}
                return subprocess.CompletedProcess(command, 0, stdout=json.dumps(body))
            with mock.patch.dict(os.environ, env), mock.patch.object(release.subprocess, "run", side_effect=run):
                release.decide()
            self.assertEqual(output.read_text(), "should_build=false\n")
            self.assertIn("skipping build", summary.read_text())


class TagReservationTest(unittest.TestCase):
    def test_both_workflows_reserve_timestamp_tags_with_the_run_id(self):
        workflows = Path(__file__).resolve().parents[1] / ".github/workflows"
        for index, name in enumerate(("fork-daily-release.yml", "fork-manual-release.yml")):
            with self.subTest(workflow=name), tempfile.TemporaryDirectory() as tmp:
                root = Path(tmp)
                step = (workflows / name).read_text().split("      - name: Reserve the release source tag\n", 1)[1]
                script = textwrap.dedent(step.split("        run: |\n", 1)[1].split("\n  build:", 1)[0])
                (root / "date").write_text(
                    '#!/bin/bash\nset -eu\n'
                    'test "$TZ" = America/Los_Angeles\n'
                    'test "$1" = +%Y-%m-%d.%H%M%S\n'
                    'echo 2026-10-22.235959\n')
                (root / "gh").write_text(
                    '#!/bin/bash\nset -eu\n'
                    '[[ "$*" == *"--method POST"* ]] || exit 1\n'
                    'printf "%s\\n" "$@" > "$RUNNER_TEMP/request"\n')
                for tool in ("date", "gh"):
                    (root / tool).chmod(0o755)
                env = dict(os.environ, PATH=f"{root}:{os.environ['PATH']}", RUNNER_TEMP=tmp,
                           GITHUB_REPOSITORY="example/repo", SOURCE_SHA="a" * 40,
                           GITHUB_RUN_NUMBER="7", GITHUB_RUN_ID=str(123456789 + index),
                           GITHUB_OUTPUT=str(root / "output"))
                result = subprocess.run(["bash", "-c", script], env=env, capture_output=True, text=True)
                self.assertEqual(result.returncode, 0, result.stderr)
                tag = (root / "output").read_text().strip().removeprefix("tag=")
                self.assertEqual(tag, f"build-2026-10-22.235959.{env['GITHUB_RUN_ID']}")
                self.assertIn(f"ref=refs/tags/{tag}\n", (root / "request").read_text())
                info = release.metadata(dt.datetime(2026, 10, 23, 8, tzinfo=dt.timezone.utc),
                                        7, "a" * 40, "b" * 40, tag, upstream=UPSTREAM,
                                        run_id=int(env["GITHUB_RUN_ID"]))
                self.assertEqual(info["silora_date"], "10222026")


class PublishRecoveryTest(unittest.TestCase):
    workflow_name = "fork-daily-release.yml"

    def run_publish(self, state):
        workflow = Path(__file__).resolve().parents[1] / ".github/workflows" / self.workflow_name
        publish = workflow.read_text().split("      - name: Publish the GitHub release\n", 1)[1]
        script = textwrap.dedent(publish.split("        run: |\n", 1)[1])
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            dist = root / "dist"
            dist.mkdir()
            (dist / "phone.apk").write_bytes(b"signed-apk")
            (dist / "build-info.json").write_text(json.dumps({"version_code_base": 500_000_001}) + "\n")
            scripts = root / "scripts"
            scripts.mkdir()
            (scripts / "release-order.py").write_bytes(Path(__file__).with_name("release-order.py").read_bytes())
            (dist / "RELEASE_NOTES.md").write_text('Daily build\n')
            (dist / "SHA256SUMS").write_text(
                f"{hashlib.sha256(b'signed-apk').hexdigest()}  phone.apk\n")
            bin_dir = root / "bin"
            bin_dir.mkdir()
            gh = bin_dir / "gh"
            gh.write_text('''#!/usr/bin/python3
import json, os, pathlib, shutil, sys
args = sys.argv[1:]
root = pathlib.Path(os.environ['RUNNER_TEMP'])
with (root / 'calls').open('a') as out:
    print(' '.join(args), file=out)
state = os.environ['TEST_STATE']
if args[:2] == ['release', 'view']:
    if '--jq' in args:
        print('https://example.test/release')
    elif state == 'new':
        sys.exit(1)
    else:
        print(json.dumps({'isDraft': state != 'published',
                          'targetCommitish': 'main' if state == 'default-target' else 'a' * 40}))
elif args[0] == 'api':
    if 'releases?' in args[1]:
        print(json.dumps([[{'tag_name': 'previous', 'draft': False, 'prerelease': False, 'published_at': '2026-11-07'}]]))
    elif args[1].endswith('releases/latest'):
        print(json.dumps({'tag_name': 'previous'}))
    else:
        # A snapshot tag is reserved before the expensive build starts.
        print(('b' if state == 'wrong-tag' else 'a') * 40)
elif args[:2] == ['release', 'download']:
    destination = pathlib.Path(args[args.index('--dir') + 1])
    if args[2] == 'previous':
        (destination / 'build-info.json').write_text(json.dumps({'version_code_base': 500_000_002 if state == 'stale' else 500_000_000}))
        sys.exit(0)
    shutil.copytree(root / 'dist', destination)
    if state == 'corrupt':
        (destination / 'phone.apk').write_bytes(b'corrupted')
''')
            gh.chmod(0o755)
            env = dict(os.environ, PATH=f"{bin_dir}:{os.environ['PATH']}", RUNNER_TEMP=str(root),
                       TEST_STATE=state, TAG="daily-test.1", SOURCE_SHA="a" * 40,
                       GH_REPO="example/repo", TITLE="Daily build", GITHUB_STEP_SUMMARY=str(root / "summary"))
            result = subprocess.run(["bash", "-c", script], cwd=root, env=env, capture_output=True, text=True)
            calls = (root / "calls").read_text()
            return result.returncode, calls, result.stdout + result.stderr

    def test_new_and_interrupted_draft_publish_after_readback(self):
        for state in ("new", "draft"):
            with self.subTest(state=state):
                code, calls, output = self.run_publish(state)
                self.assertEqual(code, 0, output)
                self.assertIn("release upload", calls)
                self.assertLess(calls.index("release download"), calls.index("release edit"))
                self.assertIn("--draft=false", calls)
                self.assertIn("--prerelease=false --latest", calls)
                self.assertNotIn("--draft --prerelease", calls)
                if state == "new":
                    self.assertIn("--verify-tag", calls)
                    self.assertNotIn("--target", calls)

    def test_tag_for_a_different_source_blocks_release_creation(self):
        code, calls, _ = self.run_publish("wrong-tag")
        self.assertNotEqual(code, 0)
        self.assertNotIn("release create", calls)
        self.assertNotIn("release upload", calls)

    def test_published_assets_are_not_replaced(self):
        code, calls, output = self.run_publish("published")
        self.assertEqual(code, 0, output)
        self.assertNotIn("release upload", calls)
        self.assertNotIn("release edit", calls)

    def test_draft_with_unused_default_target_can_resume_from_verified_tag(self):
        code, calls, output = self.run_publish("default-target")
        self.assertEqual(code, 0, output)
        self.assertIn("release upload", calls)
        self.assertIn("--draft=false", calls)

    def test_stale_build_cannot_become_latest_on_publish_rerun(self):
        code, calls, output = self.run_publish("stale")
        self.assertNotEqual(code, 0)
        self.assertIn("newer than or equal", output)
        self.assertNotIn("release edit", calls)

    def test_failed_download_checksum_blocks_publication(self):
        code, calls, _ = self.run_publish("corrupt")
        self.assertNotEqual(code, 0)
        self.assertNotIn("release edit", calls)


class ManualPublishRecoveryTest(PublishRecoveryTest):
    workflow_name = "fork-manual-release.yml"


if __name__ == "__main__":
    unittest.main()
