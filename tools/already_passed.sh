#!/bin/bash
# already_passed.sh <job>...: which jobs passed before on exactly this code, so they aren't run again. Prints <job>=true or
# <job>=false. What isn't in the app is left out of the comparison: the workflow, the update texts, the tools, the tests. (A new
# or changed test is run by itself before a release: the workflow's ui_test.)
# The screen tests (uitest) also count when a full run on this code failed only in tests that then passed by themselves on this
# code (AniList not answering, a slow simulator).
# Anything unclear (no answer from GitHub, a commit that's gone) counts as not passed: then the job simply runs.
R="${GITHUB_REPOSITORY:?}"; W=jellyreco-ios.yml
# (--depth 1 cuts off the history of a full copy, whose next push GitHub then refuses.)
[ "$(git rev-parse --is-shallow-repository)" = true ] && depth="--depth 1" || depth=""
same() { git cat-file -e "$1^{commit}" 2>/dev/null || git fetch -q $depth origin "$1" 2>/dev/null || return 1
  git diff --quiet "$1" HEAD -- . ':(exclude).github' ':(exclude)tools' ':(exclude)JellyRecoUITests' ':(exclude)README.md'; }
runs=$(gh api "repos/$R/actions/workflows/$W/runs?per_page=15" -q '.workflow_runs[]|select(.head_branch=="ios-preview" or .head_branch=="jellyfin")|[.id,.head_sha]|@tsv') || runs=""
declare -A done
# (curl: gh refuses to print a log with colour codes in it, since 2.108.)
log() { curl -fsSL --retry 3 -H "Authorization: Bearer ${GH_TOKEN:-$(gh auth token)}" "https://api.github.com/repos/$R/actions/jobs/$1/logs" | grep -aoE "Test Case '-\[[^]]+\]' (passed|failed)|\*\* TEST EXECUTE [A-Z]+ \*\*" | sed -E "s/^Test Case '-\[JellyRecoUITests\.([^ ]+) ([^]]+)\]' /\1\/\2 /" | sort -u; }
missing=""; alone=""      # (what the newest full run on this code left open; what passed alone on it)
while IFS=$'\t' read -r id sha; do
  [ -n "$id" ] && same "$sha" || continue
  # (Exact names: a run of a single screen test has another name.)
  for j in $(gh api "repos/$R/actions/runs/$id/jobs?per_page=50" -q '.jobs[]|select(.conclusion=="success")|.name|select(test("^[a-z-]+$"))'); do
    [ -n "${done[$j]}" ] || { done[$j]=1; echo "$j passed on this code: run $id (${sha:0:7})" >&2; }
  done
  while IFS=$'\t' read -r job result name; do
    [ -n "$job" ] || continue
    L=$(log "$job"); ok=$(sed -n 's/ passed$//p' <<< "$L" | sort -u)
    if [ "$name" = uitest ] && [ "$result" = failure ] && [ -z "$missing" ]; then
      # Both parts have to have run to their end (the second one, on the largest iPhone, only ever passes or fails as a whole).
      full=$(gh api "repos/$R/actions/jobs/$job" -q '[.steps[]|select(.name=="Run UI tests")|.conclusion]|first')
      [ "$full" = failure ] && grep -q "TEST EXECUTE SUCCEEDED" <<< "$L" && grep -q "TEST EXECUTE FAILED" <<< "$L" || continue
      missing=$(comm -23 <(sed -n 's/ failed$//p' <<< "$L" | sort -u) <(echo "$ok"))
    elif [ "$name" != uitest ] && [ "$result" = success ]; then alone+="$ok"$'\n'; fi
  done < <(gh api "repos/$R/actions/runs/$id/jobs?per_page=50" -q '.jobs[]|select(.name|startswith("uitest"))|[.id,.conclusion,.name]|@tsv')
done <<< "$runs"
if [ -z "${done[uitest]}" ] && [ -n "$missing" ]; then
  left=$(comm -23 <(echo "$missing") <(sort -u <<< "$alone" | sed '/^$/d'))
  if [ -z "$left" ]; then done[uitest]=1; echo "uitest: everything passed, these by themselves: $(tr '\n' ' ' <<< "$missing")" >&2
  else echo "uitest: still to pass: $(tr '\n' ' ' <<< "$left")" >&2; fi
fi
for j in "$@"; do echo "$j=$([ -n "${done[$j]}" ] && echo true || echo false)"; done
