#!/bin/bash
# already_passed.sh <job>...: which jobs passed before on exactly this code, so they aren't run again. Prints <job>=true or
# <job>=false. What isn't in the app is left out of the comparison: the workflow, the update texts, the tools, the tests. (A new
# or changed test is run by itself before a release: the workflow's ui_test.)
# Anything unclear (no answer from GitHub, a commit that's gone) counts as not passed: then the job simply runs.
R="${GITHUB_REPOSITORY:?}"; W=jellyreco-ios.yml
same() { git cat-file -e "$1^{commit}" 2>/dev/null || git fetch -q --depth 1 origin "$1" 2>/dev/null || return 1
  git diff --quiet "$1" HEAD -- . ':(exclude).github' ':(exclude)tools' ':(exclude)JellyRecoUITests' ':(exclude)README.md'; }
runs=$(gh api "repos/$R/actions/workflows/$W/runs?per_page=15" -q '.workflow_runs[]|select(.head_branch=="ios-preview" or .head_branch=="jellyfin")|[.id,.head_sha]|@tsv') || runs=""
declare -A done
while IFS=$'\t' read -r id sha; do
  [ -n "$id" ] && same "$sha" || continue
  # (Exact names: a run of a single screen test has another name.)
  for j in $(gh api "repos/$R/actions/runs/$id/jobs?per_page=50" -q '.jobs[]|select(.conclusion=="success")|.name|select(test("^[a-z-]+$"))'); do
    [ -n "${done[$j]}" ] || { done[$j]=1; echo "$j passed on this code: run $id (${sha:0:7})" >&2; }
  done
done <<< "$runs"
for j in "$@"; do echo "$j=$([ -n "${done[$j]}" ] && echo true || echo false)"; done
