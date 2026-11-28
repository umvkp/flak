#!/usr/bin/env bash
# Checks that every commit title in BASE..HEAD (and the PR title, when given) is a Conventional Commit:
#   type(scope)!: summary   — see CONTRIBUTING.md. Merge commits are skipped. Old history is never checked.
set -euo pipefail
base="${1:?base sha}"; head="${2:?head sha}"; pr_title="${3:-}"
pattern='^(feat|fix|refactor|perf|docs|test|build|ci|chore|security|revert)(\([a-z0-9-]+(,[a-z0-9-]+)*\))?!?: .{1,100}$'
bad=0
check() {
  if [[ ! "$1" =~ $pattern ]]; then echo "::error::Not a Conventional Commit title: $1"; bad=1; fi
}
while IFS= read -r title; do check "$title"; done < <(git log --no-merges --format=%s "$base..$head")
[[ -n "$pr_title" ]] && check "$pr_title"
if (( bad )); then echo "Expected: type(scope): summary — types and scopes in CONTRIBUTING.md"; exit 1; fi
echo "All titles are Conventional Commits."
