"""Gate publication on the existing verification runs of the exact candidate.

The publish workflow must never run a second Gradle/matrix verification. Instead
this script looks up the Actions runs that the candidate ref already triggered in
the required verification workflows and decides, from that read-only evidence,
whether publication may proceed. Every doubt fails closed.

Standard library only; the API client is injectable so unit tests need no network.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from dataclasses import dataclass
from datetime import datetime
from enum import Enum
from pathlib import Path
from typing import Callable, Iterable, Mapping, Protocol, Sequence

ACCEPTED_EVENTS = ("push", "workflow_dispatch")
PER_PAGE = 100
MAX_PAGES = 20
SHA_RE = re.compile(r"[0-9a-f]{40}(?:[0-9a-f]{24})?")


class GateError(Exception):
    """Any condition that must fail the gate closed."""


class MalformedEvidenceError(GateError):
    """API data that is missing, mistyped, or self-contradictory."""


class ApiError(GateError):
    """A GitHub API call failed; transient errors may be retried while polling."""

    def __init__(self, message: str, *, transient: bool) -> None:
        super().__init__(message)
        self.transient = transient


@dataclass(frozen=True)
class WorkflowSpec:
    workflow_id: str
    name: str


@dataclass(frozen=True)
class Candidate:
    sha: str
    ref_name: str


@dataclass(frozen=True)
class RunEvidence:
    run_id: int
    name: str
    event: str
    status: str
    conclusion: str | None
    head_sha: str
    head_branch: str
    run_attempt: int
    created_at: datetime
    html_url: str
    pull_request_count: int


@dataclass(frozen=True)
class JobEvidence:
    job_id: int
    name: str
    status: str
    conclusion: str | None
    run_attempt: int
    html_url: str


def canonicalize_commit_sha(workspace: str | Path) -> str:
    """Peel the checked-out candidate ref to its commit SHA.

    `HEAD^{commit}` resolves annotated tags to the commit they point at, so the
    SHA used for run correlation never depends on tag object identities.
    """
    result = subprocess.run(
        ["git", "rev-parse", "HEAD^{commit}"],
        cwd=workspace,
        capture_output=True,
        text=True,
    )
    if result.returncode != 0:
        raise GateError(
            f"cannot canonicalize the candidate ref in {workspace}: {result.stderr.strip()}"
        )
    sha = result.stdout.strip()
    if not SHA_RE.fullmatch(sha):
        raise GateError(f"unexpected canonical SHA from git rev-parse: {sha!r}")
    return sha


def _require(mapping: Mapping[str, object], key: str, kind: type) -> object:
    if key not in mapping:
        raise MalformedEvidenceError(f"missing key {key!r} in API object")
    value = mapping[key]
    if kind is int and isinstance(value, bool):
        raise MalformedEvidenceError(f"key {key!r} must be an integer, got {value!r}")
    if not isinstance(value, kind):
        raise MalformedEvidenceError(
            f"key {key!r} must be {kind.__name__}, got {value!r}"
        )
    return value


def _optional_string(mapping: Mapping[str, object], key: str) -> str | None:
    value = mapping.get(key)
    if value is None:
        return None
    if not isinstance(value, str):
        raise MalformedEvidenceError(f"key {key!r} must be a string or null, got {value!r}")
    return value


def _parse_created_at(value: object) -> datetime:
    if not isinstance(value, str):
        raise MalformedEvidenceError(f"created_at must be a string, got {value!r}")
    try:
        parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
    except ValueError as error:
        raise MalformedEvidenceError(f"unparseable created_at {value!r}") from error
    if parsed.tzinfo is None:
        raise MalformedEvidenceError(f"created_at {value!r} lacks a timezone")
    return parsed


def parse_run(raw: Mapping[str, object]) -> RunEvidence:
    if not isinstance(raw, Mapping):
        raise MalformedEvidenceError(f"run entry must be an object, got {raw!r}")
    pull_requests = raw.get("pull_requests", [])
    if not isinstance(pull_requests, list):
        raise MalformedEvidenceError("pull_requests must be a list")
    return RunEvidence(
        run_id=_require(raw, "id", int),
        name=_require(raw, "name", str),
        event=_require(raw, "event", str),
        status=_require(raw, "status", str),
        conclusion=_optional_string(raw, "conclusion"),
        head_sha=_require(raw, "head_sha", str),
        head_branch=_require(raw, "head_branch", str),
        run_attempt=_require(raw, "run_attempt", int),
        created_at=_parse_created_at(raw.get("created_at")),
        html_url=_require(raw, "html_url", str),
        pull_request_count=len(pull_requests),
    )


def parse_job(raw: Mapping[str, object]) -> JobEvidence:
    if not isinstance(raw, Mapping):
        raise MalformedEvidenceError(f"job entry must be an object, got {raw!r}")
    return JobEvidence(
        job_id=_require(raw, "id", int),
        name=_require(raw, "name", str),
        status=_require(raw, "status", str),
        conclusion=_optional_string(raw, "conclusion"),
        run_attempt=_require(raw, "run_attempt", int),
        html_url=_require(raw, "html_url", str),
    )


def _raw_matches_candidate(
    raw: object, spec: WorkflowSpec, candidate: Candidate
) -> bool:
    """Lenient pre-filter on the raw match fields; never raises.

    Only entries whose raw SHA, ref, workflow name, and event all match the
    candidate undergo strict parsing and the PR-association check. Every other
    entry is skipped first, so a broken or PR-associated run on another ref or
    SHA can never abort the gate while a clean matching run exists. An entry
    whose match fields are missing or unreadable cannot match and is skipped
    too; skipping can never produce a green, it only avoids a spurious abort.
    """
    if not isinstance(raw, Mapping):
        return False
    return (
        raw.get("head_sha") == candidate.sha
        and raw.get("head_branch") == candidate.ref_name
        and raw.get("name") == spec.name
        and raw.get("event") in ACCEPTED_EVENTS
    )


def select_matching_runs(
    raw_runs: Iterable[object],
    spec: WorkflowSpec,
    candidate: Candidate,
) -> list[RunEvidence]:
    """Keep only runs that prove verification of the exact candidate SHA and ref.

    Nonmatching entries are skipped before any strict parsing; matching entries
    must be well formed and must not be PR-associated, else the gate fails closed.
    """
    selected: list[RunEvidence] = []
    for raw in raw_runs:
        if not _raw_matches_candidate(raw, spec, candidate):
            continue
        run = parse_run(raw)
        if run.pull_request_count:
            raise MalformedEvidenceError(
                f"run {run.run_id} has event {run.event!r} but is associated with a pull request"
            )
        selected.append(run)
    return selected


def latest_run(runs: Sequence[RunEvidence]) -> RunEvidence | None:
    """Deterministic latest-run policy: newest creation time, then highest run id."""
    if not runs:
        return None
    return max(runs, key=lambda run: (run.created_at, run.run_id))


class State(Enum):
    GREEN = "green"
    PENDING = "pending"
    ABSENT = "absent"
    FAIL = "fail"


@dataclass(frozen=True)
class WorkflowAssessment:
    spec: WorkflowSpec
    state: State
    run: RunEvidence | None
    jobs: tuple[JobEvidence, ...]
    reasons: tuple[str, ...]


@dataclass(frozen=True)
class Timing:
    creation_grace_seconds: float
    overall_deadline_seconds: float
    poll_interval_seconds: float


@dataclass(frozen=True)
class GateResult:
    decision: str
    candidate: Candidate
    assessments: tuple[WorkflowAssessment, ...]
    reasons: tuple[str, ...]


class Fetcher(Protocol):
    def list_workflow_runs(
        self, spec: WorkflowSpec, head_sha: str
    ) -> list[Mapping[str, object]]: ...

    def list_run_jobs(self, run_id: int) -> list[Mapping[str, object]]: ...


JobsLoader = Callable[[int], Iterable[Mapping[str, object]]]


def assess_workflow(
    spec: WorkflowSpec,
    raw_runs: Iterable[object],
    jobs_loader: JobsLoader,
    candidate: Candidate,
) -> WorkflowAssessment:
    """Assess one required workflow against the exact candidate SHA and ref.

    Only the latest matching run is judged, and only its latest attempt, so a
    newer run or re-run supersedes older evidence in both directions.
    """
    run = latest_run(select_matching_runs(raw_runs, spec, candidate))
    if run is None:
        return WorkflowAssessment(
            spec,
            State.ABSENT,
            None,
            (),
            (
                f"no accepted run for sha={candidate.sha} ref={candidate.ref_name!r} "
                f"event in {ACCEPTED_EVENTS}",
            ),
        )
    if run.status != "completed":
        return WorkflowAssessment(
            spec, State.PENDING, run, (), (f"run {run.run_id} status={run.status}",)
        )
    if run.conclusion != "success":
        return WorkflowAssessment(
            spec,
            State.FAIL,
            run,
            (),
            (f"run {run.run_id} conclusion={run.conclusion}",),
        )
    jobs = tuple(parse_job(raw) for raw in jobs_loader(run.run_id))
    if not jobs:
        raise MalformedEvidenceError(
            f"run {run.run_id} completed successfully but reports no jobs"
        )
    for job in jobs:
        if job.run_attempt != run.run_attempt:
            raise MalformedEvidenceError(
                f"job {job.job_id} belongs to attempt {job.run_attempt} but run "
                f"{run.run_id} is at attempt {run.run_attempt}"
            )
    unsuccessful = [
        job
        for job in jobs
        if not (job.status == "completed" and job.conclusion == "success")
    ]
    if unsuccessful:
        detail = ", ".join(
            f"{job.name}(status={job.status}, conclusion={job.conclusion})"
            for job in unsuccessful
        )
        return WorkflowAssessment(
            spec, State.FAIL, run, jobs, (f"unsuccessful jobs: {detail}",)
        )
    return WorkflowAssessment(
        spec,
        State.GREEN,
        run,
        jobs,
        (f"{len(jobs)} job(s) successful on attempt {run.run_attempt}",),
    )


def wait_for_verification(
    fetcher: Fetcher,
    specs: Sequence[WorkflowSpec],
    candidate: Candidate,
    timing: Timing,
    *,
    clock: Callable[[], float],
    sleeper: Callable[[float], None],
) -> GateResult:
    """Poll the existing runs until every required workflow is green or evidence fails."""
    started = clock()
    transient_errors: list[str] = []
    while True:
        assessments: tuple[WorkflowAssessment, ...] | None = None
        try:
            assessments = tuple(
                assess_workflow(
                    spec,
                    fetcher.list_workflow_runs(spec, candidate.sha),
                    fetcher.list_run_jobs,
                    candidate,
                )
                for spec in specs
            )
        except ApiError as error:
            if not error.transient:
                return GateResult(
                    "failure", candidate, (), (f"api error: {error}",)
                )
            transient_errors.append(str(error))
        except MalformedEvidenceError as error:
            return GateResult(
                "failure", candidate, (), (f"malformed evidence: {error}",)
            )

        if assessments is not None:
            if all(assessment.state is State.GREEN for assessment in assessments):
                return GateResult("success", candidate, assessments, ())
            failed = [a for a in assessments if a.state is State.FAIL]
            if failed:
                reasons = tuple(
                    reason for assessment in failed for reason in assessment.reasons
                )
                return GateResult("failure", candidate, assessments, reasons)

        elapsed = clock() - started
        if assessments is not None:
            absent = [a for a in assessments if a.state is State.ABSENT]
            if absent and elapsed >= timing.creation_grace_seconds:
                names = ", ".join(a.spec.name for a in absent)
                return GateResult(
                    "failure",
                    candidate,
                    assessments,
                    (
                        f"required run(s) absent after the "
                        f"{timing.creation_grace_seconds:.0f}s creation grace: {names}",
                    ),
                )
        if elapsed >= timing.overall_deadline_seconds:
            pending = ""
            if assessments is not None:
                waiting = [a for a in assessments if a.state is not State.GREEN]
                if waiting:
                    pending = "; still waiting on " + ", ".join(
                        a.spec.name for a in waiting
                    )
            reasons = tuple(transient_errors[-3:])
            return GateResult(
                "failure",
                candidate,
                assessments or (),
                (
                    f"overall deadline of {timing.overall_deadline_seconds:.0f}s "
                    f"reached{pending}",
                )
                + reasons,
            )
        sleeper(timing.poll_interval_seconds)


def format_audit(result: GateResult) -> list[str]:
    """Render the audit summary: SHA/ref, run IDs/URLs, attempts, conclusions, decision."""
    lines = [
        "Publish gate audit",
        f"  candidate sha: {result.candidate.sha}",
        f"  candidate ref: {result.candidate.ref_name}",
        f"  decision: {result.decision.upper()}",
    ]
    for assessment in result.assessments:
        run = assessment.run
        header = (
            f"  workflow {assessment.spec.workflow_id} "
            f"({assessment.spec.name}): {assessment.state.value.upper()}"
        )
        if run is None:
            lines.append(header)
        else:
            lines.append(
                f"{header} run_id={run.run_id} attempt={run.run_attempt} "
                f"status={run.status} conclusion={run.conclusion} url={run.html_url}"
            )
            lines.append(
                f"    jobs: {len(assessment.jobs)} evaluated on the latest attempt"
            )
        for reason in assessment.reasons:
            lines.append(f"    reason: {reason}")
    for reason in result.reasons:
        lines.append(f"  reason: {reason}")
    if result.decision == "success":
        lines.append(f"  verified_sha: {result.candidate.sha}")
    return lines


def parse_workflow_spec(value: str) -> WorkflowSpec:
    workflow_id, separator, name = value.partition(":")
    if not separator or not workflow_id.strip() or not name.strip():
        raise ValueError(f"workflow spec must be ID:NAME, got {value!r}")
    return WorkflowSpec(workflow_id=workflow_id.strip(), name=name.strip())


Transport = Callable[[str, Mapping[str, str], float], tuple[int, bytes]]


class GitHubApiClient:
    """Minimal read-only Actions API client; the transport is injectable for tests."""

    def __init__(
        self,
        token: str,
        repository: str,
        *,
        api_url: str = "https://api.github.com",
        timeout: float = 30.0,
        transport: Transport | None = None,
    ) -> None:
        self._token = token
        self._repository = repository
        self._api_url = api_url.rstrip("/")
        self._timeout = timeout
        self._transport = transport or self._urllib_transport

    def _urllib_transport(
        self, url: str, headers: Mapping[str, str], timeout: float
    ) -> tuple[int, bytes]:
        request = urllib.request.Request(url, headers=dict(headers))
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                return response.status, response.read()
        except urllib.error.HTTPError as error:
            return error.code, error.read()
        except urllib.error.URLError as error:
            raise ApiError(f"network error reaching {url}: {error.reason}", transient=True) from error

    def _get(self, path: str, params: Mapping[str, object]) -> object:
        url = f"{self._api_url}{path}?{urllib.parse.urlencode(params)}"
        headers = {
            "Accept": "application/vnd.github+json",
            "Authorization": f"Bearer {self._token}",
            "X-GitHub-Api-Version": "2022-11-28",
        }
        status, body = self._transport(url, headers, self._timeout)
        if status in (401, 403):
            raise ApiError(f"API request to {path} was refused (HTTP {status})", transient=False)
        if status == 429 or status >= 500:
            raise ApiError(f"API request to {path} failed (HTTP {status})", transient=True)
        if status != 200:
            raise ApiError(f"API request to {path} returned HTTP {status}", transient=False)
        try:
            return json.loads(body)
        except json.JSONDecodeError as error:
            raise MalformedEvidenceError(f"API response from {path} is not JSON") from error

    def _paginated(self, path: str, params: Mapping[str, object], key: str) -> list[Mapping[str, object]]:
        items: list[Mapping[str, object]] = []
        for page in range(1, MAX_PAGES + 1):
            payload = self._get(path, {**params, "per_page": PER_PAGE, "page": page})
            if not isinstance(payload, dict) or not isinstance(payload.get(key), list):
                raise MalformedEvidenceError(
                    f"API response from {path} lacks a {key!r} list"
                )
            batch = payload[key]
            items.extend(batch)
            if len(batch) < PER_PAGE:
                return items
        raise GateError(f"API response from {path} exceeded {MAX_PAGES} pages")

    def list_workflow_runs(
        self, spec: WorkflowSpec, head_sha: str
    ) -> list[Mapping[str, object]]:
        return self._paginated(
            f"/repos/{self._repository}/actions/workflows/{spec.workflow_id}/runs",
            {"head_sha": head_sha},
            "workflow_runs",
        )

    def list_run_jobs(self, run_id: int) -> list[Mapping[str, object]]:
        return self._paginated(
            f"/repos/{self._repository}/actions/runs/{run_id}/jobs",
            {"filter": "latest"},
            "jobs",
        )


def _append_line(path: str, line: str) -> None:
    with open(path, "a", encoding="utf-8") as handle:
        handle.write(line + "\n")


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Gate publication on the existing verification runs of the exact candidate."
    )
    parser.add_argument("--repository", required=True, help="owner/name")
    parser.add_argument("--candidate-ref-name", required=True, help="short ref name, e.g. master or v1.2.3")
    parser.add_argument("--workspace", default=".", help="checkout of the candidate ref")
    parser.add_argument(
        "--workflow",
        action="append",
        required=True,
        metavar="ID:NAME",
        help="required verification workflow; repeat for each",
    )
    parser.add_argument("--creation-grace-seconds", type=float, default=600.0)
    parser.add_argument("--overall-deadline-seconds", type=float, default=4800.0)
    parser.add_argument("--poll-interval-seconds", type=float, default=30.0)
    parser.add_argument("--api-url", default="https://api.github.com")
    args = parser.parse_args(argv)

    try:
        specs = tuple(parse_workflow_spec(value) for value in args.workflow)
    except ValueError as error:
        parser.error(str(error))
    if len({spec.workflow_id for spec in specs}) != len(specs):
        parser.error("duplicate workflow IDs are not allowed")

    try:
        token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
        if not token:
            raise GateError("GITHUB_TOKEN or GH_TOKEN must be set")
        candidate = Candidate(
            sha=canonicalize_commit_sha(args.workspace),
            ref_name=args.candidate_ref_name,
        )
        client = GitHubApiClient(token, args.repository, api_url=args.api_url)
        result = wait_for_verification(
            client,
            specs,
            candidate,
            Timing(
                creation_grace_seconds=args.creation_grace_seconds,
                overall_deadline_seconds=args.overall_deadline_seconds,
                poll_interval_seconds=args.poll_interval_seconds,
            ),
            clock=time.monotonic,
            sleeper=time.sleep,
        )
    except GateError as error:
        print(f"publish gate error: {error}", file=sys.stderr)
        return 1

    audit_lines = format_audit(result)
    for line in audit_lines:
        print(line)
    summary_path = os.environ.get("GITHUB_STEP_SUMMARY")
    if summary_path:
        for line in audit_lines:
            _append_line(summary_path, line)
    if result.decision != "success":
        return 1
    output_path = os.environ.get("GITHUB_OUTPUT")
    if output_path:
        _append_line(output_path, f"verified_sha={result.candidate.sha}")
    print(f"verified_sha={result.candidate.sha}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
