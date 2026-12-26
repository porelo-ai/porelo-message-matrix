#!/usr/bin/env bash
# Which of build/packages-ubuntu-24.04.list this runner lacks, as the step outputs missing and skopeo. GitHub's runner
# images hold what the build needs, so nothing is fetched there; a package the runner holds keeps its version.
# skopeo is apart: only the steps that copy images need it.
# usage: runner-lacks.sh >> "$GITHUB_OUTPUT"
set -euo pipefail

list=build/packages-ubuntu-24.04.list
echo 'missing<<EOF'
while IFS= read -r pin || [ -n "$pin" ]; do
    name=${pin%%=*}
    case $name in skopeo) continue ;; esac
    dpkg-query -W -f='${db:Status-Abbrev}' "$name" 2>/dev/null | grep '^ii' >/dev/null || echo "$pin"
done <"$list"
echo EOF
skopeo=$(sed -n 's/^skopeo=//p' "$list")
[ -n "$skopeo" ] || {
    echo "::error::$list pins no skopeo" >&2
    exit 1
}
echo "skopeo=$skopeo"
