#!/usr/bin/env bash
# The approval of a publish on GitHub, for driftwood-publish.yml and driftwood-beta.yml. It only reads (GH_TOKEN with
# "actions: read"), and stops the run whenever something isn't as it should be or can't be read.
#
#   approval.sh ready <environment>      before anything uses the environment: it is there, and nobody but APPROVER approves.
#                                        GitHub makes a missing one by itself, without any protection.
#   approval.sh approved <environment>   in the job "publish", once it runs: APPROVER did approve this run, and no other
#                                        publish is at work (else it waits for that one).
#
# APPROVER: one GitHub name, or several with a space between them: any one of them approves.
#
# The taking of turns is done here and not with a concurrency group both workflows share: GitHub doesn't say whether a job
# that waits for its approval holds such a group, and one forgotten approval must not block or cancel the other workflow.
set -euo pipefail
WHAT="${1:?ready or approved}"; ENVIRONMENT="${2:?the environment}"
: "${APPROVER:?}" "${GITHUB_REPOSITORY:?}" "${GITHUB_RUN_ID:?}"
API="repos/$GITHUB_REPOSITORY"
stop() { echo "::error::$1"; exit 1; }
NAMES="${APPROVER// / or }"
WHO="$(printf '"%s",' $APPROVER)"; WHO="[${WHO%,}]"   # for jq

case "$WHAT" in
ready)
  # OUTSIDE: whether a job without the environment sees any of its secrets ("true" or "false", never the secrets)
  [ "${OUTSIDE:?}" = false ] || stop "The DRIFTWOOD_PUBLISH_... secrets belong in the environment $ENVIRONMENT, not in the repository's own secrets."
  who="$(gh api "$API/environments/$ENVIRONMENT" \
    --jq '[.protection_rules[] | select(.type == "required_reviewers") | .reviewers[] | .type + ":" + .reviewer.login] | join(" ")')" || who=
  ok=; [ -z "$who" ] || ok=true
  for w in $who; do case " $APPROVER " in *" ${w#User:} "*) [[ "$w" == User:* ]] || ok=;; *) ok=;; esac; done
  [ "$ok" = true ] || stop "The environment $ENVIRONMENT must exist with nobody but $NAMES as a required reviewer (now: ${who:-none})."
  ;;
approved)
  ok="$(gh api "$API/actions/runs/$GITHUB_RUN_ID/approvals" \
    --jq "any(.[]; .state == \"approved\" and (.user.login | IN($WHO[])) and any(.environments[]; .name == \"$ENVIRONMENT\"))")"
  [ "$ok" = true ] || stop "$NAMES hasn't approved this run."
  # A job that waits for its approval isn't "in_progress", so it holds nobody up. Whichever started first goes first.
  at_work() { gh api "$API/actions/runs/$1/jobs" --jq '.jobs[] | select(.name == "publish" and .status == "in_progress") | .started_at + " " + (.id | tostring)'; }
  export LC_ALL=C
  me="$(at_work "$GITHUB_RUN_ID")"; [ -n "$me" ] || stop "Can't find this job in its run."
  for ((i = 0; ; i++)); do
    before=
    for w in driftwood-publish driftwood-beta; do
      runs="$(gh api "$API/actions/workflows/$w.yml/runs?status=in_progress" --jq '.workflow_runs[].id')"
      for r in $runs; do
        [ "$r" != "$GITHUB_RUN_ID" ] || continue
        other="$(at_work "$r")"
        [ -z "$other" ] || [[ "$other" > "$me" ]] || before="$r"
      done
    done
    [ -n "$before" ] || break
    [ "$i" -lt 90 ] || stop "Run $before is still publishing. Run this job again when it is done."
    [ "$i" != 0 ] || echo "Waiting for run $before, which is publishing."
    sleep "${PAUSE:-20}"
  done
  ;;
*) stop "ready or approved" ;;
esac
