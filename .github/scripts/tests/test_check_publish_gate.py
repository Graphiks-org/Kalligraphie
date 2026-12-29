import contextlib
import io
import json
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
import urllib.error
from datetime import datetime, timezone
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

import check_publish_gate as gate

SHA = "06e3d6a30821f3d83f3d2cf05e520f2890ffae33"
OTHER_SHA = "e7e41b98f1acc1d9eb9f195ae4162c3082c197ed"
RUN_URL = f"https://github.com/Graphiks-org/Kalligraphie/actions/runs/52560193600"

FONT_SPEC = gate.WorkflowSpec(workflow_id="341912764", name="Kalligraphie verification")
GOLDEN_SPEC = gate.WorkflowSpec(workflow_id="365475069", name="Golden portability")


def make_run(**overrides):
    raw = {
        "id": 52560193600,
        "name": "Kalligraphie verification",
        "event": "push",
        "status": "completed",
        "conclusion": "success",
        "head_sha": SHA,
        "head_branch": "master",
        "run_attempt": 1,
        "run_number": 379,
        "created_at": "2026-12-29T16:08:46Z",
        "html_url": RUN_URL,
        "pull_requests": [],
        "workflow_id": 341912764,
    }
    raw.update(overrides)
    return raw


def make_job(**overrides):
    raw = {
        "id": 162625095949,
        "name": "test",
        "status": "completed",
        "conclusion": "success",
        "run_attempt": 1,
        "html_url": f"{RUN_URL}/job/162625095949",
    }
    raw.update(overrides)
    return raw


def candidate(ref_name="master", sha=SHA):
    return gate.Candidate(sha=sha, ref_name=ref_name)


def run_git(repo, *args):
    return subprocess.run(
        ["git", *args], cwd=repo, check=True, capture_output=True, text=True
    ).stdout.strip()


@unittest.skipUnless(shutil.which("git"), "git is required for canonicalization tests")
class CanonicalizeCommitShaTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.repo = Path(self._tmp.name)
        run_git(self.repo, "init", "-q")
        run_git(self.repo, "config", "user.email", "test@example.com")
        run_git(self.repo, "config", "user.name", "Test")
        (self.repo / "file.txt").write_text("content", encoding="utf-8")
        run_git(self.repo, "add", "file.txt")
        run_git(self.repo, "commit", "-q", "-m", "initial")
        self.commit_sha = run_git(self.repo, "rev-parse", "HEAD")

    def test_a_branch_head_canonicalizes_to_its_commit_sha(self):
        self.assertEqual(self.commit_sha, gate.canonicalize_commit_sha(self.repo))

    def test_an_annotated_tag_canonicalizes_to_the_commit_not_the_tag_object(self):
        run_git(self.repo, "tag", "-a", "v1.0.0", "-m", "release")
        tag_object_sha = run_git(self.repo, "rev-parse", "refs/tags/v1.0.0")
        self.assertNotEqual(self.commit_sha, tag_object_sha)
        run_git(self.repo, "checkout", "-q", "v1.0.0")
        self.assertEqual(self.commit_sha, gate.canonicalize_commit_sha(self.repo))

    def test_a_head_resolving_to_the_tag_object_is_peeled_to_the_commit(self):
        run_git(self.repo, "tag", "-a", "v1.0.0", "-m", "release")
        tag_object_sha = run_git(self.repo, "rev-parse", "refs/tags/v1.0.0")
        run_git(self.repo, "symbolic-ref", "HEAD", "refs/tags/v1.0.0")
        self.assertEqual(tag_object_sha, run_git(self.repo, "rev-parse", "HEAD"))
        self.assertEqual(self.commit_sha, gate.canonicalize_commit_sha(self.repo))

    def test_a_lightweight_tag_canonicalizes_to_its_commit_sha(self):
        run_git(self.repo, "tag", "v1.0.0-light")
        run_git(self.repo, "checkout", "-q", "v1.0.0-light")
        self.assertEqual(self.commit_sha, gate.canonicalize_commit_sha(self.repo))

    def test_a_directory_that_is_not_a_repository_fails_closed(self):
        with tempfile.TemporaryDirectory() as empty:
            with self.assertRaises(gate.GateError):
                gate.canonicalize_commit_sha(empty)


class ParseRunTest(unittest.TestCase):
    def test_a_well_formed_run_parses_into_evidence(self):
        evidence = gate.parse_run(make_run())
        self.assertEqual(52560193600, evidence.run_id)
        self.assertEqual("Kalligraphie verification", evidence.name)
        self.assertEqual("push", evidence.event)
        self.assertEqual("completed", evidence.status)
        self.assertEqual("success", evidence.conclusion)
        self.assertEqual(SHA, evidence.head_sha)
        self.assertEqual("master", evidence.head_branch)
        self.assertEqual(1, evidence.run_attempt)
        self.assertEqual(RUN_URL, evidence.html_url)
        self.assertEqual(
            datetime(2026, 12, 29, 16, 8, 46, tzinfo=timezone.utc), evidence.created_at
        )

    def test_a_pending_run_may_have_a_null_conclusion(self):
        evidence = gate.parse_run(make_run(status="in_progress", conclusion=None))
        self.assertIsNone(evidence.conclusion)

    def test_a_run_missing_the_head_sha_is_malformed(self):
        raw = make_run()
        del raw["head_sha"]
        with self.assertRaises(gate.MalformedEvidenceError):
            gate.parse_run(raw)

    def test_a_run_with_a_non_string_head_sha_is_malformed(self):
        with self.assertRaises(gate.MalformedEvidenceError):
            gate.parse_run(make_run(head_sha=123))

    def test_a_run_with_an_unparseable_creation_time_is_malformed(self):
        with self.assertRaises(gate.MalformedEvidenceError):
            gate.parse_run(make_run(created_at="not-a-date"))

    def test_a_run_with_a_non_integer_attempt_is_malformed(self):
        with self.assertRaises(gate.MalformedEvidenceError):
            gate.parse_run(make_run(run_attempt="1"))


class SelectMatchingRunsTest(unittest.TestCase):
    def test_an_exact_sha_ref_event_and_name_match_is_selected(self):
        selected = gate.select_matching_runs([make_run()], FONT_SPEC, candidate())
        self.assertEqual(1, len(selected))

    def test_a_workflow_dispatch_run_is_selected(self):
        selected = gate.select_matching_runs(
            [make_run(event="workflow_dispatch")], FONT_SPEC, candidate()
        )
        self.assertEqual(1, len(selected))

    def test_a_run_with_a_different_sha_is_not_selected(self):
        selected = gate.select_matching_runs(
            [make_run(head_sha=OTHER_SHA)], FONT_SPEC, candidate()
        )
        self.assertEqual([], selected)

    def test_a_run_with_a_different_ref_is_not_selected(self):
        selected = gate.select_matching_runs(
            [make_run(head_branch="other-branch")], FONT_SPEC, candidate()
        )
        self.assertEqual([], selected)

    def test_a_pull_request_run_is_excluded_even_with_the_same_sha_and_ref(self):
        selected = gate.select_matching_runs(
            [make_run(event="pull_request")], FONT_SPEC, candidate()
        )
        self.assertEqual([], selected)

    def test_a_run_from_a_differently_named_workflow_is_not_selected(self):
        selected = gate.select_matching_runs(
            [make_run(name="Golden portability")], FONT_SPEC, candidate()
        )
        self.assertEqual([], selected)

    def test_an_accepted_event_with_a_pull_request_association_is_ambiguous(self):
        with self.assertRaises(gate.MalformedEvidenceError):
            gate.select_matching_runs(
                [make_run(pull_requests=[{"id": 1}])], FONT_SPEC, candidate()
            )

    def test_a_tag_ref_candidate_matches_the_tag_name_ref(self):
        selected = gate.select_matching_runs(
            [make_run(head_branch="v1.0.0")], FONT_SPEC, candidate(ref_name="v1.0.0")
        )
        self.assertEqual(1, len(selected))

    def test_a_pr_associated_run_on_another_ref_is_skipped_before_the_fatal_check(self):
        selected = gate.select_matching_runs(
            [
                make_run(id=999, head_branch="other-ref", pull_requests=[{"id": 1}]),
                make_run(),
            ],
            FONT_SPEC,
            candidate(),
        )
        self.assertEqual([52560193600], [run.run_id for run in selected])

    def test_a_malformed_run_on_another_sha_is_skipped_before_strict_parsing(self):
        selected = gate.select_matching_runs(
            [
                make_run(id=998, head_sha=OTHER_SHA, created_at="not-a-date"),
                make_run(),
            ],
            FONT_SPEC,
            candidate(),
        )
        self.assertEqual([52560193600], [run.run_id for run in selected])

    def test_an_entry_whose_match_fields_cannot_be_read_is_skipped(self):
        selected = gate.select_matching_runs(
            [make_run(head_sha=None), make_run(head_branch=None), "not-an-object", make_run()],
            FONT_SPEC,
            candidate(),
        )
        self.assertEqual([52560193600], [run.run_id for run in selected])

    def test_a_malformed_matching_run_still_fails_closed(self):
        with self.assertRaises(gate.MalformedEvidenceError):
            gate.select_matching_runs(
                [make_run(created_at="not-a-date")], FONT_SPEC, candidate()
            )


class LatestRunTest(unittest.TestCase):
    def test_no_runs_means_no_latest_run(self):
        self.assertIsNone(gate.latest_run([]))

    def test_the_most_recent_run_wins(self):
        older = gate.parse_run(make_run(id=1, created_at="2026-12-29T16:08:46Z"))
        newer = gate.parse_run(make_run(id=2, created_at="2026-12-29T17:08:46Z"))
        self.assertEqual(2, gate.latest_run([older, newer]).run_id)
        self.assertEqual(2, gate.latest_run([newer, older]).run_id)

    def test_a_creation_time_tie_is_broken_by_the_run_id(self):
        lower = gate.parse_run(make_run(id=1))
        higher = gate.parse_run(make_run(id=2))
        self.assertEqual(2, gate.latest_run([lower, higher]).run_id)


def make_golden_run(**overrides):
    overrides.setdefault("name", "Golden portability")
    overrides.setdefault("workflow_id", 365475069)
    return make_run(**overrides)


def green_jobs(run_attempt=1, count=2):
    return [
        make_job(id=1000 + index, name=f"job-{index}", run_attempt=run_attempt)
        for index in range(count)
    ]


class AssessWorkflowTest(unittest.TestCase):
    def assess(self, raw_runs, spec=FONT_SPEC, jobs=(), cand=None):
        return gate.assess_workflow(
            spec, raw_runs, lambda run_id: list(jobs), cand or candidate()
        )

    def test_a_completed_successful_run_with_all_jobs_green_is_green(self):
        assessment = self.assess([make_run()], jobs=green_jobs())
        self.assertIs(gate.State.GREEN, assessment.state)
        self.assertEqual(52560193600, assessment.run.run_id)
        self.assertEqual(2, len(assessment.jobs))

    def test_an_in_progress_run_is_pending(self):
        assessment = self.assess([make_run(status="in_progress", conclusion=None)])
        self.assertIs(gate.State.PENDING, assessment.state)

    def test_a_queued_run_is_pending(self):
        assessment = self.assess([make_run(status="queued", conclusion=None)])
        self.assertIs(gate.State.PENDING, assessment.state)

    def test_no_matching_run_is_absent(self):
        assessment = self.assess([])
        self.assertIs(gate.State.ABSENT, assessment.state)
        self.assertIsNone(assessment.run)

    def test_a_failed_run_fails(self):
        assessment = self.assess([make_run(conclusion="failure")])
        self.assertIs(gate.State.FAIL, assessment.state)

    def test_a_cancelled_run_fails(self):
        assessment = self.assess([make_run(conclusion="cancelled")])
        self.assertIs(gate.State.FAIL, assessment.state)

    def test_a_skipped_run_fails(self):
        assessment = self.assess([make_run(conclusion="skipped")])
        self.assertIs(gate.State.FAIL, assessment.state)

    def test_a_completed_run_without_a_conclusion_is_ambiguous_and_fails(self):
        assessment = self.assess([make_run(conclusion=None)])
        self.assertIs(gate.State.FAIL, assessment.state)

    def test_a_successful_run_with_a_failed_job_fails(self):
        jobs = green_jobs() + [make_job(id=2000, name="broken", conclusion="failure")]
        assessment = self.assess([make_run()], jobs=jobs)
        self.assertIs(gate.State.FAIL, assessment.state)

    def test_a_successful_run_with_a_skipped_job_fails(self):
        jobs = green_jobs() + [make_job(id=2000, name="skipped", conclusion="skipped")]
        assessment = self.assess([make_run()], jobs=jobs)
        self.assertIs(gate.State.FAIL, assessment.state)

    def test_a_successful_run_with_a_still_running_job_fails_closed(self):
        jobs = green_jobs() + [
            make_job(id=2000, name="running", status="in_progress", conclusion=None)
        ]
        assessment = self.assess([make_run()], jobs=jobs)
        self.assertIs(gate.State.FAIL, assessment.state)

    def test_a_successful_run_reporting_no_jobs_is_malformed(self):
        with self.assertRaises(gate.MalformedEvidenceError):
            self.assess([make_run()], jobs=[])

    def test_a_job_from_an_older_attempt_than_the_run_is_malformed(self):
        with self.assertRaises(gate.MalformedEvidenceError):
            self.assess(
                [make_run(run_attempt=2)], jobs=green_jobs(run_attempt=1)
            )

    def test_jobs_are_not_fetched_for_a_run_that_is_not_completed_successfully(self):
        calls = []

        def jobs_loader(run_id):
            calls.append(run_id)
            return green_jobs()

        gate.assess_workflow(
            FONT_SPEC,
            [make_run(status="in_progress", conclusion=None)],
            jobs_loader,
            candidate(),
        )
        self.assertEqual([], calls)


class FakeClock:
    def __init__(self):
        self.now = 0.0

    def __call__(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds


class FakeFetcher:
    """Serves scripted per-call API payloads; the last payload repeats."""

    def __init__(self, run_scripts, job_scripts=None, error_script=None):
        self.run_scripts = {key: list(value) for key, value in run_scripts.items()}
        self.job_scripts = {key: list(value) for key, value in (job_scripts or {}).items()}
        self.error_script = list(error_script or [])
        self.run_calls = 0
        self.job_calls = 0

    @staticmethod
    def _next(scripts, key):
        script = scripts[key]
        if len(script) > 1:
            return script.pop(0)
        return script[0]

    def list_workflow_runs(self, spec, head_sha):
        self.run_calls += 1
        if self.error_script:
            error = self.error_script.pop(0)
            if error is not None:
                raise error
        return self._next(self.run_scripts, spec.workflow_id)

    def list_run_jobs(self, run_id):
        self.job_calls += 1
        return self._next(self.job_scripts, run_id)


TIMING = gate.Timing(
    creation_grace_seconds=60, overall_deadline_seconds=120, poll_interval_seconds=30
)


def both_green_fetcher():
    return FakeFetcher(
        {
            FONT_SPEC.workflow_id: [[make_run()]],
            GOLDEN_SPEC.workflow_id: [[make_golden_run(id=52560193763)]],
        },
        {
            52560193600: [green_jobs()],
            52560193763: [green_jobs()],
        },
    )


def run_gate(fetcher, cand=None, timing=TIMING, specs=(FONT_SPEC, GOLDEN_SPEC)):
    clock = FakeClock()
    result = gate.wait_for_verification(
        fetcher, specs, cand or candidate(), timing, clock=clock, sleeper=clock.sleep
    )
    return result, clock


class WaitForVerificationTest(unittest.TestCase):
    def test_both_workflows_green_publishes_the_candidate_sha(self):
        result, clock = run_gate(both_green_fetcher())
        self.assertEqual("success", result.decision)
        self.assertEqual(SHA, result.candidate.sha)
        self.assertEqual(0.0, clock.now)

    def test_one_pending_workflow_waits_until_it_turns_green(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [[make_run()]],
                GOLDEN_SPEC.workflow_id: [
                    [make_golden_run(id=52560193763, status="in_progress", conclusion=None)],
                    [make_golden_run(id=52560193763)],
                ],
            },
            {52560193600: [green_jobs()], 52560193763: [green_jobs()]},
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("success", result.decision)
        self.assertEqual(30.0, clock.now)
        self.assertEqual(4, fetcher.run_calls)

    def test_a_pending_run_past_the_overall_deadline_fails(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [[make_run()]],
                GOLDEN_SPEC.workflow_id: [
                    [make_golden_run(id=52560193763, status="in_progress", conclusion=None)]
                ],
            },
            {52560193600: [green_jobs()]},
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("failure", result.decision)
        self.assertEqual(120.0, clock.now)
        self.assertTrue(any("deadline" in reason for reason in result.reasons))

    def test_an_absent_run_within_the_creation_grace_keeps_waiting(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [[make_run()]],
                GOLDEN_SPEC.workflow_id: [
                    [],
                    [make_golden_run(id=52560193763)],
                ],
            },
            {52560193600: [green_jobs()], 52560193763: [green_jobs()]},
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("success", result.decision)
        self.assertEqual(30.0, clock.now)

    def test_an_absent_run_past_the_creation_grace_fails(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [[make_run()]],
                GOLDEN_SPEC.workflow_id: [[]],
            },
            {52560193600: [green_jobs()]},
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("failure", result.decision)
        self.assertEqual(60.0, clock.now)
        self.assertTrue(any("absent" in reason.lower() for reason in result.reasons))

    def test_a_failed_run_fails_immediately_without_sleeping(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [[make_run(conclusion="failure")]],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=52560193763)]],
            },
            {52560193763: [green_jobs()]},
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("failure", result.decision)
        self.assertEqual(0.0, clock.now)

    def test_a_cancelled_run_fails_immediately(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [[make_run(conclusion="cancelled")]],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=52560193763)]],
            },
            {52560193763: [green_jobs()]},
        )
        result, _ = run_gate(fetcher)
        self.assertEqual("failure", result.decision)

    def test_runs_with_only_a_wrong_sha_are_absent_and_fail_after_the_grace(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [[make_run(head_sha=OTHER_SHA)]],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=2, head_sha=OTHER_SHA)]],
            }
        )
        result, _ = run_gate(fetcher)
        self.assertEqual("failure", result.decision)
        self.assertTrue(any("absent" in reason.lower() for reason in result.reasons))

    def test_a_pull_request_run_with_the_same_sha_and_ref_is_not_accepted(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [[make_run(event="pull_request")]],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=2, event="pull_request")]],
            }
        )
        result, _ = run_gate(fetcher)
        self.assertEqual("failure", result.decision)

    def test_a_newer_failed_run_supersedes_an_older_green_run(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [
                    [
                        make_run(id=1, created_at="2026-12-29T16:08:46Z"),
                        make_run(
                            id=2,
                            created_at="2026-12-29T17:08:46Z",
                            conclusion="failure",
                        ),
                    ]
                ],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=3)]],
            },
            {3: [green_jobs()]},
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("failure", result.decision)
        self.assertEqual(0.0, clock.now)

    def test_a_newer_green_run_supersedes_an_older_failed_run(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [
                    [
                        make_run(id=1, created_at="2026-12-29T16:08:46Z", conclusion="failure"),
                        make_run(id=2, created_at="2026-12-29T17:08:46Z"),
                    ]
                ],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=3)]],
            },
            {2: [green_jobs()], 3: [green_jobs()]},
        )
        result, _ = run_gate(fetcher)
        self.assertEqual("success", result.decision)

    def test_an_older_green_run_is_not_accepted_while_a_newer_run_is_pending(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [
                    [
                        make_run(id=1, created_at="2026-12-29T16:08:46Z"),
                        make_run(
                            id=2,
                            created_at="2026-12-29T17:08:46Z",
                            status="in_progress",
                            conclusion=None,
                        ),
                    ],
                    [
                        make_run(id=1, created_at="2026-12-29T16:08:46Z"),
                        make_run(id=2, created_at="2026-12-29T17:08:46Z"),
                    ],
                ],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=3)]],
            },
            {2: [green_jobs()], 3: [green_jobs()]},
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("success", result.decision)
        self.assertEqual(30.0, clock.now)

    def test_a_rerun_attempt_in_progress_waits_instead_of_failing_on_the_old_attempt(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [
                    [make_run(run_attempt=2, status="in_progress", conclusion=None)],
                    [make_run(run_attempt=2)],
                ],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=3)]],
            },
            {
                52560193600: [green_jobs(run_attempt=2)],
                3: [green_jobs()],
            },
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("success", result.decision)
        self.assertEqual(30.0, clock.now)

    def test_a_failed_latest_attempt_fails_even_if_an_earlier_attempt_was_green(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [
                    [make_run(run_attempt=2, conclusion="failure")]
                ],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=3)]],
            },
            {3: [green_jobs()]},
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("failure", result.decision)
        self.assertEqual(0.0, clock.now)

    def test_malformed_api_data_fails_closed_immediately(self):
        # The malformation is on a run whose SHA/ref/name/event all match the
        # candidate: matching evidence must be well formed or the gate fails closed.
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [[make_run(created_at="not-a-date")]],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=3)]],
            },
            {3: [green_jobs()]},
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("failure", result.decision)
        self.assertEqual(0.0, clock.now)
        self.assertTrue(any("malformed" in reason.lower() for reason in result.reasons))

    def test_a_pr_associated_run_on_another_ref_does_not_abort_a_clean_green_gate(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [
                    [
                        make_run(id=999, head_branch="other-ref", pull_requests=[{"id": 1}]),
                        make_run(),
                    ]
                ],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=3)]],
            },
            {52560193600: [green_jobs()], 3: [green_jobs()]},
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("success", result.decision)
        self.assertEqual(0.0, clock.now)

    def test_a_malformed_nonmatching_run_does_not_abort_a_clean_green_gate(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [
                    [
                        make_run(id=998, head_sha=OTHER_SHA, created_at="not-a-date"),
                        make_run(),
                    ]
                ],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=3)]],
            },
            {52560193600: [green_jobs()], 3: [green_jobs()]},
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("success", result.decision)
        self.assertEqual(0.0, clock.now)

    def test_a_pr_associated_matching_run_still_fails_closed_immediately(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [[make_run(pull_requests=[{"id": 1}])]],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=3)]],
            },
            {3: [green_jobs()]},
        )
        result, clock = run_gate(fetcher)
        self.assertEqual("failure", result.decision)
        self.assertEqual(0.0, clock.now)
        self.assertTrue(any("pull request" in reason.lower() for reason in result.reasons))

    def test_a_transient_api_error_is_retried(self):
        fetcher = both_green_fetcher()
        fetcher.error_script = [gate.ApiError("boom", transient=True), None, None]
        result, _ = run_gate(fetcher)
        self.assertEqual("success", result.decision)

    def test_a_persistent_transient_api_error_fails_at_the_deadline(self):
        fetcher = both_green_fetcher()
        fetcher.error_script = [gate.ApiError("boom", transient=True)] * 10
        result, clock = run_gate(fetcher)
        self.assertEqual("failure", result.decision)
        self.assertEqual(120.0, clock.now)

    def test_a_non_transient_api_error_fails_immediately(self):
        fetcher = both_green_fetcher()
        fetcher.error_script = [gate.ApiError("forbidden", transient=False)]
        result, clock = run_gate(fetcher)
        self.assertEqual("failure", result.decision)
        self.assertEqual(0.0, clock.now)


class FormatAuditTest(unittest.TestCase):
    def test_the_audit_records_sha_ref_runs_attempts_conclusions_and_decision(self):
        result, _ = run_gate(both_green_fetcher())
        lines = gate.format_audit(result)
        audit = "\n".join(lines)
        self.assertIn(SHA, audit)
        self.assertIn("master", audit)
        self.assertIn("52560193600", audit)
        self.assertIn("52560193763", audit)
        self.assertIn(RUN_URL, audit)
        self.assertIn("attempt=1", audit)
        self.assertIn("conclusion=success", audit)
        self.assertIn("Kalligraphie verification", audit)
        self.assertIn("Golden portability", audit)
        self.assertIn("SUCCESS", audit)

    def test_a_failure_audit_records_the_decision_and_reasons(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [[make_run(conclusion="failure")]],
                GOLDEN_SPEC.workflow_id: [[make_golden_run(id=3)]],
            },
            {3: [green_jobs()]},
        )
        result, _ = run_gate(fetcher)
        audit = "\n".join(gate.format_audit(result))
        self.assertIn("FAILURE", audit)
        self.assertIn("conclusion=failure", audit)


class ParseWorkflowSpecTest(unittest.TestCase):
    def test_an_id_and_name_pair_parses(self):
        spec = gate.parse_workflow_spec("341912764:Kalligraphie verification")
        self.assertEqual("341912764", spec.workflow_id)
        self.assertEqual("Kalligraphie verification", spec.name)

    def test_a_missing_separator_is_rejected(self):
        with self.assertRaises(ValueError):
            gate.parse_workflow_spec("341912764")

    def test_an_empty_name_is_rejected(self):
        with self.assertRaises(ValueError):
            gate.parse_workflow_spec("341912764:")


class FakeTransport:
    def __init__(self, responses):
        self.responses = list(responses)
        self.urls = []

    def __call__(self, url, headers, timeout):
        self.urls.append(url)
        status, body = self.responses.pop(0)
        return status, body


def client_with(transport):
    return gate.GitHubApiClient(
        "token", "Graphiks-org/Kalligraphie", transport=transport
    )


class GitHubApiClientTest(unittest.TestCase):
    def test_list_workflow_runs_targets_the_workflow_and_exact_sha(self):
        transport = FakeTransport(
            [(200, json.dumps({"workflow_runs": [make_run()]}).encode())]
        )
        runs = client_with(transport).list_workflow_runs(FONT_SPEC, SHA)
        self.assertEqual(1, len(runs))
        url = transport.urls[0]
        self.assertIn("/repos/Graphiks-org/Kalligraphie/actions/workflows/341912764/runs", url)
        self.assertIn("head_sha=" + SHA, url)

    def test_list_workflow_runs_paginates_until_a_short_page(self):
        full_page = [make_run(id=index) for index in range(gate.PER_PAGE)]
        transport = FakeTransport(
            [
                (200, json.dumps({"workflow_runs": full_page}).encode()),
                (200, json.dumps({"workflow_runs": [make_run(id=999)]}).encode()),
            ]
        )
        runs = client_with(transport).list_workflow_runs(FONT_SPEC, SHA)
        self.assertEqual(gate.PER_PAGE + 1, len(runs))
        self.assertEqual(2, len(transport.urls))
        self.assertIn("page=2", transport.urls[1])

    def test_a_payload_without_a_runs_list_is_malformed(self):
        transport = FakeTransport([(200, json.dumps({"unexpected": []}).encode())])
        with self.assertRaises(gate.MalformedEvidenceError):
            client_with(transport).list_workflow_runs(FONT_SPEC, SHA)

    def test_list_run_jobs_requests_the_latest_attempt_only(self):
        transport = FakeTransport(
            [(200, json.dumps({"jobs": [make_job()]}).encode())]
        )
        jobs = client_with(transport).list_run_jobs(52560193600)
        self.assertEqual(1, len(jobs))
        self.assertIn("/actions/runs/52560193600/jobs", transport.urls[0])
        self.assertIn("filter=latest", transport.urls[0])

    def test_a_forbidden_response_is_not_transient(self):
        transport = FakeTransport([(403, b"{}")])
        with self.assertRaises(gate.ApiError) as caught:
            client_with(transport).list_workflow_runs(FONT_SPEC, SHA)
        self.assertFalse(caught.exception.transient)

    def test_a_server_error_is_transient(self):
        transport = FakeTransport([(500, b"{}")])
        with self.assertRaises(gate.ApiError) as caught:
            client_with(transport).list_workflow_runs(FONT_SPEC, SHA)
        self.assertTrue(caught.exception.transient)

    def test_an_unparseable_body_is_malformed(self):
        transport = FakeTransport([(200, b"not json")])
        with self.assertRaises(gate.MalformedEvidenceError):
            client_with(transport).list_workflow_runs(FONT_SPEC, SHA)

    def test_the_default_transport_maps_network_failures_to_transient_errors(self):
        client = gate.GitHubApiClient("token", "Graphiks-org/Kalligraphie")
        with mock.patch(
            "urllib.request.urlopen",
            side_effect=urllib.error.URLError("no network"),
        ):
            with self.assertRaises(gate.ApiError) as caught:
                client.list_workflow_runs(FONT_SPEC, SHA)
        self.assertTrue(caught.exception.transient)


class MainTest(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)
        self.repo = Path(self._tmp.name) / "repo"
        self.repo.mkdir()
        run_git(self.repo, "init", "-q")
        run_git(self.repo, "config", "user.email", "test@example.com")
        run_git(self.repo, "config", "user.name", "Test")
        (self.repo / "file.txt").write_text("content", encoding="utf-8")
        run_git(self.repo, "add", "file.txt")
        run_git(self.repo, "commit", "-q", "-m", "initial")
        self.commit_sha = run_git(self.repo, "rev-parse", "HEAD")
        self.output_file = Path(self._tmp.name) / "github_output"
        self.summary_file = Path(self._tmp.name) / "github_summary"

    def argv(self):
        return [
            "--repository", "Graphiks-org/Kalligraphie",
            "--candidate-ref-name", "master",
            "--workspace", str(self.repo),
            "--workflow", "341912764:Kalligraphie verification",
            "--workflow", "365475069:Golden portability",
            "--creation-grace-seconds", "60",
            "--overall-deadline-seconds", "120",
            "--poll-interval-seconds", "30",
        ]

    def run_main(self, fetcher, env_extra=None):
        env = {
            "GITHUB_TOKEN": "token",
            "GITHUB_OUTPUT": str(self.output_file),
            "GITHUB_STEP_SUMMARY": str(self.summary_file),
        }
        env.update(env_extra or {})
        stdout = io.StringIO()
        with (
            mock.patch.object(gate, "GitHubApiClient", lambda *a, **k: fetcher),
            mock.patch.dict(os.environ, env, clear=False),
            contextlib.redirect_stdout(stdout),
        ):
            code = gate.main(self.argv())
        return code, stdout.getvalue()

    def green_fetcher(self):
        return FakeFetcher(
            {
                FONT_SPEC.workflow_id: [[make_run(head_sha=self.commit_sha)]],
                GOLDEN_SPEC.workflow_id: [
                    [make_golden_run(id=2, head_sha=self.commit_sha)]
                ],
            },
            {
                52560193600: [green_jobs()],
                2: [green_jobs()],
            },
        )

    def test_a_green_gate_writes_the_verified_sha_and_returns_zero(self):
        code, stdout = self.run_main(self.green_fetcher())
        self.assertEqual(0, code)
        self.assertIn(f"verified_sha={self.commit_sha}", self.output_file.read_text())
        self.assertIn(self.commit_sha, stdout)
        self.assertIn("SUCCESS", self.summary_file.read_text())

    def test_a_failing_gate_returns_one_and_writes_no_verified_sha(self):
        fetcher = FakeFetcher(
            {
                FONT_SPEC.workflow_id: [
                    [make_run(head_sha=self.commit_sha, conclusion="failure")]
                ],
                GOLDEN_SPEC.workflow_id: [
                    [make_golden_run(id=2, head_sha=self.commit_sha)]
                ],
            },
            {2: [green_jobs()]},
        )
        code, _ = self.run_main(fetcher)
        self.assertEqual(1, code)
        self.assertFalse(self.output_file.exists())

    def test_a_missing_token_fails_closed(self):
        # Both token variables are blanked so the test does not depend on any
        # ambient GITHUB_TOKEN or GH_TOKEN in the environment running it.
        with contextlib.redirect_stderr(io.StringIO()):
            code, _ = self.run_main(
                self.green_fetcher(), env_extra={"GITHUB_TOKEN": "", "GH_TOKEN": ""}
            )
        self.assertEqual(1, code)

    def test_a_workspace_that_is_not_a_repository_fails_closed(self):
        with tempfile.TemporaryDirectory() as empty:
            argv = self.argv()
            argv[argv.index("--workspace") + 1] = empty
            stdout = io.StringIO()
            with (
                mock.patch.dict(
                    os.environ, {"GITHUB_TOKEN": "token"}, clear=False
                ),
                contextlib.redirect_stdout(stdout),
                contextlib.redirect_stderr(io.StringIO()),
            ):
                code = gate.main(argv)
        self.assertEqual(1, code)


if __name__ == "__main__":
    unittest.main()
