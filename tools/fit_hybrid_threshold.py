#!/usr/bin/env python3
# SPDX-License-Identifier: MIT
"""Fit the cost model of the two ways a round can be processed, and derive the adaptive miner's threshold.

The adaptive miner (arm T3-hybrid) mines a round from scratch when its batch touches more than a fraction
tau of the sequences, and updates it otherwise. This tool derives tau from a model of the cost of the two
ways, fitted per chain on timed runs, instead of picking it by hand. Everything below is fixed before the
runs it reads were made.

Model, per round r >= 1 of a chain:
  * update (arm T3):                          t_u(r) = a * L_r * T_r + c
  * mining from scratch (T3-hybrid, tau = 0): t_m(r) = b * n_r + d
  where L_r is the number of touched sequences (customers in the batch), T_r the tracked nodes the batch
  touched, n_r the number of sequences after the batch, and t the median over repetitions of the round's
  time. a, c and b, d are fitted by least squares on each chain separately.

Rounds whose batch is empty are left out (counted): the rule never mines them from scratch.

Fit quality: the median absolute relative error of each fitted way on each chain. Above MAX_FIT_ERROR on
any of them, the model does not fit and the tool stops with exit 1.

Threshold: on each chain, the cost of the rule "mine round r from scratch iff L_r / n_r > tau" is
predicted round by round from the fitted model (t_u with the round's own T_r, t_m with its n_r) and
summed; the candidates for tau are 0, every observed fraction and positive infinity. The common tau is
the candidate minimising the largest regret over the chains, a chain's regret being its predicted cost at
tau over its smallest predicted cost. Above MAX_REGRET, the chains disagree and the tool stops with exit 1.

The touched nodes T_r are known only after the update's first step; the rule uses L_r / n_r, known before
it. The model uses T_r of the update run for both ways, which the mining run does not have.

Usage: fit_hybrid_threshold.py INVARIANT_TREE TIMING_TREE CHAIN [CHAIN ...]
  CHAIN is DATASET/SPLIT/k/rho, e.g. SIGN/new-K100/10/20; the update run is the arm T3 file and the mining
  run the arm T3-hybrid file whose hybrid threshold is 0.0, both found by name under the trees.
"""

import csv
import math
import pathlib
import statistics
import sys

MAX_FIT_ERROR = 0.30
MAX_REGRET = 1.10


def read_csv(path):
    with open(path, newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def find(tree, name, want=None):
    """The newest file of that name under tree/<run id>/; with want, the newest whose rows satisfy it."""
    for record in sorted((p for p in pathlib.Path(tree).iterdir() if p.is_dir()), reverse=True):
        f = record / name
        if f.is_file() and (want is None or want(read_csv(f))):
            return f
    return None


def median_round_seconds(timing_file):
    by_round = {}
    for r in read_csv(timing_file):
        if r["status"] == "OK":
            by_round.setdefault(int(r["round"]), []).append(float(r["round_ms"]) / 1000.0)
    return {k: statistics.median(v) for k, v in by_round.items()}


def least_squares(xs, ys):
    """Slope and intercept of the least-squares line; the slope is 0 when x does not vary."""
    mx, my = statistics.fmean(xs), statistics.fmean(ys)
    sxx = sum((x - mx) ** 2 for x in xs)
    slope = sum((x - mx) * (y - my) for x, y in zip(xs, ys)) / sxx if sxx > 0 else 0.0
    return slope, my - slope * mx


def relative_error(xs, ys, slope, intercept):
    return statistics.median(abs(slope * x + intercept - y) / y for x, y in zip(xs, ys) if y > 0)


def chain_model(invariant_tree, timing_tree, chain):
    dataset, split, k, rho = chain.split("/")
    stem = f"{dataset}__{split}__k{k}__rho{rho}__"
    upd_inv = find(invariant_tree, stem + "T3.csv")
    rem_inv = find(invariant_tree, stem + "T3-hybrid.csv", lambda rows: rows[0]["hybrid_threshold"] == "0.0")
    if upd_inv is None or rem_inv is None:
        sys.exit(f"refusing: {chain} needs an arm T3 file and an arm T3-hybrid file with threshold 0.0")
    upd_t = median_round_seconds(pathlib.Path(timing_tree) / upd_inv.parent.name / upd_inv.name)
    rem_t = median_round_seconds(pathlib.Path(timing_tree) / rem_inv.parent.name / rem_inv.name)
    upd_rows = {int(r["round"]): r for r in read_csv(upd_inv) if r["status"] == "OK"}
    rem_rows = {int(r["round"]): r for r in read_csv(rem_inv) if r["status"] == "OK"}
    rounds = sorted(r for r in upd_rows if r >= 1 and r in rem_rows and r in upd_t and r in rem_t)
    # A round with an empty batch has no choice to make: the rule never mines it from scratch (0 / n is not
    # above any threshold), so it is left out of the fit and of the predicted costs, and counted.
    empty = [r for r in rounds if int(upd_rows[r]["batch_customers"]) == 0]
    rounds = [r for r in rounds if r not in empty]
    not_remined = [r for r in rounds if rem_rows[r]["remined"] != "yes"]
    if not_remined:
        sys.exit(f"refusing: {chain}: the threshold-0 run did not mine rounds {not_remined[:5]} from scratch")
    L = {r: int(upd_rows[r]["batch_customers"]) for r in rounds}
    T = {r: int(upd_rows[r]["touched_nodes"]) for r in rounds}
    n = {r: int(upd_rows[r]["sequences"]) for r in rounds}
    xu = [L[r] * T[r] for r in rounds]
    yu = [upd_t[r] for r in rounds]
    xm = [n[r] for r in rounds]
    ym = [rem_t[r] for r in rounds]
    a, c = least_squares(xu, yu)
    b, d = least_squares(xm, ym)
    return {
        "chain": chain, "rounds": rounds, "empty": len(empty), "L": L, "T": T, "n": n,
        "a": a, "c": c, "b": b, "d": d,
        "err_update": relative_error(xu, yu, a, c), "err_mining": relative_error(xm, ym, b, d),
        "measured_update": sum(yu), "measured_mining": sum(ym),
    }


def predicted_cost(m, tau):
    total = 0.0
    for r in m["rounds"]:
        if m["L"][r] / m["n"][r] > tau:
            total += m["b"] * m["n"][r] + m["d"]
        else:
            total += m["a"] * m["L"][r] * m["T"][r] + m["c"]
    return total


def main(argv):
    if len(argv) < 4:
        sys.exit(__doc__)
    models = [chain_model(argv[1], argv[2], c) for c in argv[3:]]
    fit_ok = True
    print("chain,rounds,empty_batches_left_out,a_per_LT,c,b_per_n,d,median_rel_error_update,median_rel_error_mining,"
          "fraction_min,fraction_median,fraction_max")
    for m in models:
        f = sorted(m["L"][r] / m["n"][r] for r in m["rounds"])
        print(f"{m['chain']},{len(m['rounds'])},{m['empty']},{m['a']:.3e},{m['c']:.4f},{m['b']:.3e},{m['d']:.4f},"
              f"{m['err_update']:.3f},{m['err_mining']:.3f},{f[0]:.4f},{statistics.median(f):.4f},{f[-1]:.4f}")
        if m["err_update"] > MAX_FIT_ERROR or m["err_mining"] > MAX_FIT_ERROR:
            fit_ok = False
    candidates = sorted({0.0, math.inf} | {m["L"][r] / m["n"][r] for m in models for r in m["rounds"]})
    best = {m["chain"]: min(predicted_cost(m, t) for t in candidates) for m in models}
    per_chain = {}
    for m in models:
        cost = {t: predicted_cost(m, t) for t in candidates}
        low = min(cost.values())
        good = [t for t in candidates if cost[t] <= low * (1 + 1e-9)]
        per_chain[m["chain"]] = (min(good), max(good))
    regret = {t: max(predicted_cost(m, t) / best[m["chain"]] for m in models) for t in candidates}
    tau = min(candidates, key=lambda t: (regret[t], t))
    print("chain,best_tau_low,best_tau_high,predicted_cost_at_common_tau_over_best")
    for m in models:
        lo, hi = per_chain[m["chain"]]
        print(f"{m['chain']},{lo:.4f},{hi:.4f},{predicted_cost(m, tau) / best[m['chain']]:.3f}")
    print(f"common tau: {tau:.4f} (largest regret {regret[tau]:.3f})")
    if not fit_ok:
        print(f"STOP: a fitted way's median relative error exceeds {MAX_FIT_ERROR}; the model does not fit")
        return 1
    if regret[tau] > MAX_REGRET:
        print(f"STOP: the chains disagree: the best common tau is {regret[tau]:.3f} times a chain's own best")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
