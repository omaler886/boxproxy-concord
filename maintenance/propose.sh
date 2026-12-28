#!/usr/bin/env bash
# Run only from the trusted concord checkout. Never check out a pending PR.
set -euo pipefail
: "${TREE:?}" "${GITHUB_REPOSITORY:?}" "${GH_TOKEN:?}"
base=$(git rev-parse HEAD)
branch="sync/concord-$base-$TREE"
owner=${GITHUB_REPOSITORY%%/*}
auth_git() { git -c credential.helper="!gh auth git-credential" "$@"; }

# An open review is immutable. Do not pile up overlapping proposals or overwrite edits.
pending=$(gh api "repos/$GITHUB_REPOSITORY/pulls?state=open&base=concord&per_page=100" --paginate --jq '.[] | select(.head.repo.full_name == .base.repo.full_name and (.head.ref | startswith("sync/concord-"))) | .html_url')
if [[ -n "$pending" ]]; then
  echo "Review pending; merge or close first: $pending"
  exit 0
fi
prior=$(gh api "repos/$GITHUB_REPOSITORY/pulls?state=all&base=concord&head=$owner:$branch" --jq '.[0].html_url // empty')
if [[ -n "$prior" ]]; then
  echo "This candidate already had a review: $prior"
  exit 0
fi
remote=$(auth_git ls-remote origin refs/heads/concord "refs/heads/$branch")
if ! grep -Fqx "$base"$'\t'refs/heads/concord <<<"$remote"; then
  echo "concord changed; run again" >&2
  exit 1
fi
export GIT_AUTHOR_NAME=github-actions[bot] GIT_COMMITTER_NAME=github-actions[bot]
export GIT_AUTHOR_EMAIL="41898282+${GIT_AUTHOR_NAME}@users.noreply.github.com"
export GIT_COMMITTER_EMAIL="$GIT_AUTHOR_EMAIL"
# Deterministic for safe retries after a PR permission failure.
GIT_AUTHOR_DATE=$(git show -s --format=%cI HEAD)
export GIT_AUTHOR_DATE GIT_COMMITTER_DATE="$GIT_AUTHOR_DATE"
commit=$(git commit-tree "$TREE" -p "$base" -m "Update Android and controller upstream pins")
if grep -Fq "refs/heads/$branch" <<<"$remote"; then
  grep -Fqx "$commit"$'\t'"refs/heads/$branch" <<<"$remote" || { echo "Review branch diverged; refusing to update it" >&2; exit 1; }
else
  auth_git push origin "$commit:refs/heads/$branch"
fi
body="Review upstream code, build scripts and package changes before merging. No upstream code was run.

$(git diff HEAD "$TREE" -- maintenance/upstreams.json)"
gh api --method POST "repos/$GITHUB_REPOSITORY/pulls" -f base=concord -f head="$branch" \
  -f title="Review Android and boxctl upstream changes" -f body="$body" --jq .html_url || {
  echo "Check Actions PR permission. Retry on the same base, or open a PR manually: $branch -> concord" >&2
  exit 1
}
