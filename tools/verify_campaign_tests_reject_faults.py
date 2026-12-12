#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Check that the tests of tools/campaign.py REJECT wrong implementations.

Each fault below is injected into tools/campaign.py one at a time, the tests
(tools/test_campaign.py) are run, and they must fail. The engine is shared
and lives in fault_injection.py, with the Python tests as runner.

Usage, from the repository root (the directory holding pom.xml):
    python3 tools/verify_campaign_tests_reject_faults.py [--report-dir DIR]
"""

import argparse
import os
import pathlib
import subprocess
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import fault_injection  # noqa: E402

CAMPAIGN = "tools/campaign.py"

INJECTIONS = [
    {
        "name": "calibrations-of-several-splits-mixed",
        "file": CAMPAIGN,
        "find": "             if len({r[\"split\"] for r in items}) > 1}",
        "replace": "             if False}",
        "expected_matches": 1,
        "what": "selects thresholds for a dataset from records of different splits together",
    },
    {
        "name": "trapezoid-without-the-end-rounds",
        "file": CAMPAIGN,
        "find": "    return total + (points[0][1] + points[-1][1]) / 2.0",
        "replace": "    return total",
        "expected_matches": 1,
        "what": "sums the trapezoids only, counting K rounds instead of K + 1",
    },
    {
        "name": "estimate-from-unfinished-samples",
        "file": CAMPAIGN,
        "find": '    if len(samples) < 2 or any(s["status"] != "OK" for s in samples):',
        "replace": "    if len(samples) < 2:",
        "expected_matches": 1,
        "what": "estimates the chain from samples that ran out of time",
    },
    {
        "name": "full-top-k-not-required",
        "file": CAMPAIGN,
        "find": '    if int(row["rounds_not_full"]) > 0:',
        "replace": '    if int(row["rounds_not_full"]) > 1000000:',
        "expected_matches": 1,
        "what": "lets a threshold pass whose top-k is not full in some round",
    },
    {
        "name": "budget-exceeded-by-one-allowed",
        "file": CAMPAIGN,
        "find": "    if estimate > RHO_CHAIN_BUDGET_SECONDS:",
        "replace": "    if estimate > RHO_CHAIN_BUDGET_SECONDS + 1:",
        "expected_matches": 1,
        "what": "lets a threshold pass whose estimated chain is over the budget",
    },
    {
        "name": "middle-level-by-arithmetic-mean",
        "file": CAMPAIGN,
        "find": "    target = math.sqrt(low * high)",
        "replace": "    target = (low + high) / 2.0",
        "expected_matches": 1,
        "what": "takes the middle level nearest the arithmetic mean of the ends",
    },
    {
        "name": "dataset-without-thresholds-skipped-silently",
        "file": CAMPAIGN,
        "find": '            problems.append(f"{dataset}: no calibrated thresholds in campaign.json")',
        "replace": "            pass",
        "expected_matches": 1,
        "what": "leaves out a dataset that has no thresholds without saying so",
    },
    {
        "name": "mining-from-scratch-not-first",
        "file": CAMPAIGN,
        "find": '    return ["T1"] + [a for a in arms if a != "T1"]',
        "replace": "    return list(arms)",
        "expected_matches": 1,
        "what": "runs the arms in the scenario's order, so an arm can run before the file it is compared with",
    },
    {
        "name": "repetitions-boundary-moved",
        "file": CAMPAIGN,
        "find": "    if seconds <= 120:\n        return 5",
        "replace": "    if seconds < 120:\n        return 5",
        "expected_matches": 1,
        "what": "gives 3 repetitions to a run of exactly 120 s",
    },
    {
        "name": "status-accepts-rounds-not-starting-at-zero",
        "file": CAMPAIGN,
        "find": "    if finished and rounds != list(range(increments + 1)):",
        "replace": "    if finished and rounds[-1:] != [increments]:",
        "expected_matches": 1,
        "what": "accepts a run whose rows lack round 0, as long as the last round is K",
    },
    {
        "name": "status-ignores-empty-fields",
        "file": CAMPAIGN,
        "find": '    empty = [k for r in rows for k, v in r.items() if v in ("", None)]',
        "replace": "    empty = []",
        "expected_matches": 1,
        "what": "accepts a row with an empty field",
    },
    {
        "name": "status-accepts-a-missing-timing-file",
        "file": CAMPAIGN,
        "find": '        problems.append(f"no paired timing file {timing.parent.name}/{timing.name}")',
        "replace": "        pass",
        "expected_matches": 1,
        "what": "accepts a run whose paired timing file is missing",
    },
    {
        "name": "scenario-threshold-override-ignored",
        "file": CAMPAIGN,
        "find": "        levels = override if override else levels_of(campaign, dataset, spec[\"rho\"])",
        "replace": "        levels = levels_of(campaign, dataset, spec[\"rho\"])",
        "expected_matches": 1,
        "what": "runs every calibrated threshold of a dataset whose scenario names its own",
    },
    {
        "name": "excluded-dataset-planned",
        "file": CAMPAIGN,
        "find": "        if d.get(\"excluded\"):",
        "replace": "        if False:",
        "expected_matches": 1,
        "what": "plans runs on a dataset excluded from the experiments",
    },
    # ----- the arm cost table and the probe scenario (work order M16) -----
    {
        "name": "unknown-arm-costed-silently",
        "file": CAMPAIGN,
        "find": "            unknown = [a for a in spec[\"arms\"] if a not in ARM_COST]",
        "replace": "            unknown = []",
        "expected_matches": 1,
        "what": "accepts a scenario naming an arm the cost model does not know",
    },
    {
        "name": "remine-costed-as-the-incremental-chain",
        "file": CAMPAIGN,
        "find": "    \"T1\": \"scratch\", \"T1-EUCS\": \"scratch\", \"remine\": \"scratch\",",
        "replace": "    \"T1\": \"scratch\", \"T1-EUCS\": \"scratch\", \"remine\": \"incremental\",",
        "expected_matches": 1,
        "what": "costs re-mining every round as the drop-aware chain",
    },
    {
        "name": "arm-factor-not-the-largest",
        "file": CAMPAIGN,
        "find": "            out[arm] = max(out.get(arm, 0.0), t / base)",
        "replace": "            out[arm] = t / base",
        "expected_matches": 1,
        "what": "keeps the last ratio of an arm to its base instead of the largest",
    },
    {
        "name": "probe-accepts-a-stopped-run",
        "file": CAMPAIGN,
        "find": "    if any(s != \"done\" for s in statuses):",
        "replace": "    if False:",
        "expected_matches": 1,
        "what": "reports a probe whose run stopped at a limit as complete",
    },
    {
        "name": "probe-accepts-runs-at-different-points",
        "file": CAMPAIGN,
        "find": "    if len({r[\"expanded\"] for r in rows}) != 1:",
        "replace": "    if False:",
        "expected_matches": 1,
        "what": "reports a probe whose four runs expanded different numbers of nodes as complete",
    },
    {
        "name": "probe-on-a-split-instead-of-the-whole-database",
        "file": CAMPAIGN,
        "find": "            splits = [f\"{dataset}/full.csv\"]",
        "replace": "            splits = [d[\"split\"].format(protocol=\"new\", K=100)]",
        "expected_matches": 1,
        "what": "runs the probe on a split directory instead of the whole database",
    },
    {
        "name": "own-trial-chain-ignored",
        "file": CAMPAIGN,
        "find": "    own = chains.get((dataset, split_name, k, rho, arm))\n",
        "replace": "    own = None\n",
        "expected_matches": 1,
        "what": "costs a run from its base even when the arm itself was timed at that cell",
    },
    {
        "name": "uncosted-run-read-as-a-dnf",
        "file": CAMPAIGN,
        "find": "            notes.add(f\"no calibration at rho={rho}\")\n            return UNCOSTED",
        "replace": "            notes.add(f\"no calibration at rho={rho}\")\n            return None",
        "expected_matches": 1,
        "what": "costs a run nothing can cost as a full timeout instead of reporting it uncosted",
    },
    {
        "name": "arm-factor-skipped",
        "file": CAMPAIGN,
        "find": "        if arm in factors:\n            t *= factors[arm]",
        "replace": "        if arm in factors:\n            pass",
        "expected_matches": 1,
        "what": "costs an arm as its base although its factor was measured",
    },
    {
        "name": "a-records-commit-read-as-other-code",
        "file": CAMPAIGN,
        "find": "        _same_code[key] = subprocess.run(command, cwd=repo, capture_output=True).returncode == 0",
        "replace": "        _same_code[key] = False",
        "expected_matches": 1,
        "what": "a commit that only adds records counts as other code, so every recorded run runs again",
    },
    {
        "name": "result-tree-matched-as-a-prefix",
        "file": CAMPAIGN,
        "find": "[f\":(exclude){t}\" for t in RESULT_TREES]",
        "replace": "[f\":(exclude){t}*\" for t in RESULT_TREES]",
        "expected_matches": 1,
        "what": "a code directory whose name starts like a result tree is ignored when comparing code",
    },
    {
        "name": "cell-timed-twice-costs-the-smaller-time",
        "file": CAMPAIGN,
        "find": "            median = max(median, out[key])",
        "replace": "            median = min(median, out[key])",
        "expected_matches": 1,
        "what": "a trial cell timed twice costs the smaller of its times",
    },
    {
        "name": "cell-timed-twice-costs-the-last-time",
        "file": CAMPAIGN,
        "find": "            median = max(median, out[key])",
        "replace": "            pass",
        "expected_matches": 1,
        "what": "a trial cell timed twice costs whichever time was read last",
    },
    # ----- batches (work order M17: the campaign in batches of a few hours) -----
    {
        "name": "batch-budget-never-stops",
        "file": CAMPAIGN,
        "find": "    return started_here == 0 or elapsed + predicted <= budget",
        "replace": "    return True",
        "expected_matches": 1,
        "what": "a batch keeps starting runs past its budget",
    },
    {
        "name": "batch-first-run-not-forced",
        "file": CAMPAIGN,
        "find": "    return started_here == 0 or elapsed + predicted <= budget",
        "replace": "    return elapsed + predicted <= budget",
        "expected_matches": 1,
        "what": "a run longer than the budget never starts, so the campaign never ends",
    },
    {
        "name": "machine-factor-as-the-smallest-ratio",
        "file": CAMPAIGN,
        "find": "    return sum(m for m, _ in pairs) / sum(e for _, e in pairs), len(pairs)",
        "replace": "    return min(m / e for m, e in pairs), len(pairs)",
        "expected_matches": 1,
        "what": "the factor of the machine is its most favourable run, so batches overrun",
    },
    {
        "name": "shared-run-planned-twice",
        "file": CAMPAIGN,
        "find": "                if key not in seen:\n                    seen.add(key)\n                    out.append((scenario,) + key)",
        "replace": "                out.append((scenario,) + key)",
        "expected_matches": 1,
        "what": "a run shared by two scenarios is planned twice",
    },
    {
        "name": "batch-scratch-not-first",
        "file": CAMPAIGN,
        "find": "            for arm in scenario_arms(spec):\n                key = (dataset, split, k, rho, arm)\n                if key not in seen:",
        "replace": "            for arm in spec.get(\"arms\", [PROBE_ARM]):\n                key = (dataset, split, k, rho, arm)\n                if key not in seen:",
        "expected_matches": 1,
        "what": "a batch runs arms in the order of campaign.json, so an arm can run before mining from scratch",
    },
    {
        "name": "batch-order-unchecked",
        "file": CAMPAIGN,
        "find": "    if sorted(order) != sorted(campaign[\"scenarios\"]):",
        "replace": "    if False:",
        "expected_matches": 1,
        "what": "a scenario left out of batch_order is never run by the batches",
    },
    {
        "name": "run-without-estimate-costs-nothing",
        "file": CAMPAIGN,
        "find": "        predicted = factor * (estimate_s if estimate_s is not None else timeout)\n        if not fits(elapsed, predicted, budget, len(start)):",
        "replace": "        predicted = factor * (estimate_s if estimate_s is not None else 0)\n        if not fits(elapsed, predicted, budget, len(start)):",
        "expected_matches": 1,
        "what": "a run nothing costs is planned as free, so a batch overruns",
    },
]


def run_unit_tests():
    process = subprocess.run([sys.executable, "-m", "unittest", "test_campaign", "-v"], capture_output=True, text=True,
                             cwd="tools", env=dict(os.environ, PYTHONDONTWRITEBYTECODE="1"))
    return process.returncode, process.stdout + process.stderr


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--report-dir", default="results-invariant/campaign-tool-fault-injection",
                        help="directory the report is written under")
    args = parser.parse_args()
    return fault_injection.verify(INJECTIONS, "tools: python3 -m unittest test_campaign", args.report_dir, __file__,
                                  runner=run_unit_tests)


if __name__ == "__main__":
    sys.exit(main())
