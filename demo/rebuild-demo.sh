#!/bin/sh
# Rebuilds the branch demo/not-yet-valid from the branches it demonstrates.
#
# The branch is generated: never commit to it. Change one of the branches below,
# then run this script again. It resets the demo branch to the base, merges every
# branch in order, records this script in the result, and builds the tooling
# library that ij-scenarios/tools/run.mjs loads.
#
# Usage: rebuild-demo.sh [--no-build]
#   REPO  any checkout of the kson repository (default: the directory of this script's repository)
#   DEMO  the worktree that holds the demo branch (default: <REPO>/../kson-demo-not-yet-valid)
set -eu

BASE=17d0f7ff
# The evaluator stack is linear, each branch on the one before it.  Its last branch,
# diagnostics-inside-unclosed-containers, needs both the stack and the unclosed-delimiters
# fix, so it already contains that fix merged in; the fix is listed after it for the record.
# The fixes are independent branches off upstream/main.
BRANCHES="
evaluator/schema-pointers
evaluator/a-validate-from-record
evaluator/union-summary-as-related-info
evaluator/required-names-its-schema
evaluator/b-half-written-values
evaluator/c-navigator-on-record
evaluator/hover-overview
evaluator/diagnostics-past-syntax-errors
evaluator/d-inspect-instance
evaluator/diagnostics-inside-unclosed-containers
fix/unclosed-delimiters-keep-contents
f3a6da60
evaluator/union-related-info-per-branch
evaluator/undecided-if-diagnostic
"

SELF=$(cd "$(dirname "$0")" && pwd)/$(basename "$0")
REPO=${REPO:-$(git -C "$(dirname "$SELF")" rev-parse --show-toplevel)}
DEMO=${DEMO:-$(dirname "$(git -C "$REPO" rev-parse --path-format=absolute --git-common-dir)")/../kson-demo-not-yet-valid}
SCRIPT_COPY=$(mktemp)
cp "$SELF" "$SCRIPT_COPY"

if [ -d "$DEMO" ]; then
    if [ -n "$(git -C "$DEMO" status --porcelain)" ]; then
        echo "The demo worktree $DEMO has uncommitted changes; refusing to reset it." >&2
        exit 1
    fi
    git -C "$DEMO" checkout --quiet -B demo/not-yet-valid "$BASE"
else
    git -C "$REPO" worktree add --quiet -B demo/not-yet-valid "$DEMO" "$BASE"
fi

for branch in $BRANCHES; do
    git -C "$DEMO" merge --quiet --no-ff -m "Merge $branch into the demo build" "$branch"
    echo "merged $(git -C "$REPO" rev-parse --short "$branch") $branch"
done

mkdir -p "$DEMO/demo"
cp "$SCRIPT_COPY" "$DEMO/demo/rebuild-demo.sh"
chmod +x "$DEMO/demo/rebuild-demo.sh"
{
    echo "# Demo build for \"Not Yet Valid\""
    echo
    echo "This branch, \`demo/not-yet-valid\`, is generated. Never commit to it."
    echo "To change the demo, change one of the branches below and run"
    echo "\`demo/rebuild-demo.sh\` from any checkout that has it, which rebuilds this branch from"
    echo "\`$BASE\` and builds the tooling library."
    echo
    echo "Merged, in this order:"
    echo
    for branch in $BRANCHES; do
        echo "- \`$branch\` at \`$(git -C "$REPO" rev-parse --short "$branch")\`"
    done
} > "$DEMO/demo/README.md"
git -C "$DEMO" add demo
git -C "$DEMO" commit --quiet -m "Record how the demo build is assembled"
rm -f "$SCRIPT_COPY"
echo "demo/not-yet-valid is at $(git -C "$DEMO" rev-parse --short HEAD) in $DEMO"

if [ "${1:-}" != "--no-build" ]; then
    (cd "$DEMO" && ./gradlew :kson-tooling-lib:jsNodeProductionLibraryDistribution)
fi
