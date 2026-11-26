#!/usr/bin/env bash
# Create the annotated release tag only after the current branch has passed
# the release, Android storage/navigation, remote-push prototype and Firebase
# configuration workflows. The tag build repeats the full release gates and
# creates an unpublished draft; publication is a separate verified action.
set -euo pipefail

VERSION="${1:-}"
if [[ ! "$VERSION" =~ ^v[0-9]+\.[0-9]+(\.[0-9]+)?$ ]]; then
  echo "Usage: $0 vMAJOR.MINOR[.PATCH]" >&2
  exit 2
fi

ROOT="$(git rev-parse --show-toplevel)"
cd "$ROOT"
BRANCH="$(git branch --show-current)"
if [[ ! "$BRANCH" =~ ^arena/ ]]; then
  echo "Refusing to release from non-Arena branch: $BRANCH" >&2
  exit 1
fi
if [[ -n "$(git status --porcelain)" ]]; then
  echo "Refusing to tag a dirty worktree:" >&2
  git status --short >&2
  exit 1
fi

HEAD="$(git rev-parse HEAD)"
echo "Candidate: $VERSION on $BRANCH at $HEAD"
git fetch --tags origin "$BRANCH"
REMOTE_HEAD="$(git rev-parse "refs/remotes/origin/$BRANCH")"
if [[ "$HEAD" != "$REMOTE_HEAD" ]]; then
  echo "Refusing to tag: local HEAD is not the pushed branch tip ($REMOTE_HEAD)" >&2
  exit 1
fi
if git show-ref --verify --quiet "refs/tags/$VERSION" || \
   git ls-remote --exit-code --tags origin "refs/tags/$VERSION" >/dev/null 2>&1; then
  echo "Refusing to overwrite existing tag $VERSION" >&2
  exit 1
fi
if [[ ! -f "docs/RELEASE_NOTES_${VERSION}.md" ]]; then
  echo "Missing owner-approved notes: docs/RELEASE_NOTES_${VERSION}.md" >&2
  exit 1
fi

LATEST="$(gh api repos/vzhem/APUMIR/releases/latest --jq .tag_name)"
python3 - "$VERSION" "$LATEST" <<'PY'
import re
import sys

def version(tag):
    match = re.fullmatch(r"v(\d+)\.(\d+)(?:\.(\d+))?", tag)
    if not match:
        raise SystemExit(f"Unexpected release tag: {tag}")
    return tuple(int(part or 0) for part in match.groups())

candidate, latest = sys.argv[1:]
if version(candidate) <= version(latest):
    raise SystemExit(f"{candidate} must be newer than Latest {latest}")
print(f"Latest stable baseline: {latest}")
PY
if ! git rev-parse --verify --quiet "refs/tags/${LATEST}^{commit}" >/dev/null; then
  echo "Fetching latest stable tag $LATEST"
  git fetch origin "refs/tags/$LATEST:refs/tags/$LATEST"
fi
if ! git merge-base --is-ancestor "refs/tags/${LATEST}^{commit}" "$HEAD"; then
  echo "Refusing to tag: candidate does not descend from Latest $LATEST" >&2
  exit 1
fi

RUNS="$(gh run list -R vzhem/APUMIR --branch "$BRANCH" --limit 50 \
  --json name,headSha,status,conclusion,databaseId)"
python3 - "$HEAD" "$RUNS" <<'PY'
import json
import sys

head, raw = sys.argv[1:]
runs = json.loads(raw)
required = {
    "Build Release APK",
    "Android storage and navigation tests",
    "Remote push prototype tests",
    "Firebase Android configuration preflight",
}
failed = []
for name in sorted(required):
    matches = [run for run in runs if run.get("name") == name and run.get("headSha") == head]
    if not any(run.get("status") == "completed" and run.get("conclusion") == "success" for run in matches):
        failed.append(name)
if failed:
    raise SystemExit("No successful run for this exact candidate: " + ", ".join(failed))
print("All required GitHub Actions checks succeeded for this exact commit.")
PY

# No tag is created until every check above passes.
git tag -a "$VERSION" -m "Release $VERSION"
git push origin "$VERSION"
echo "Pushed $VERSION. Wait for Build Release APK to create a draft, then verify assets before publication."
