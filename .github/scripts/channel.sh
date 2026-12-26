#!/usr/bin/env bash
# The channel this run builds for and Maven's arguments for it, as the step outputs channel and args. main publishes
# snapshots and a tag a release; each refuses the other's version, so a release is never a snapshot by mistake and a
# snapshot never takes a release's number. For a release the pom's package versions are rewritten, so every job that
# builds packages runs this first.
# usage: channel.sh <run number> >> "$GITHUB_OUTPUT"
set -euo pipefail

fail() {
    echo "::error::$*" >&2
    exit 1
}

version=$(sed -n '/<artifactId>porelo-message-matrix<\/artifactId>/{n;s/.*<version>\(.*\)<\/version>.*/\1/p;}' pom.xml)
[ -n "$version" ] || fail "no version in pom.xml"
if [ "$GITHUB_REF_TYPE" = tag ]; then
    [ "$GITHUB_REF_NAME" = "v$version" ] || fail "the tag $GITHUB_REF_NAME is not v$version, the pom's version"
    case $version in *-SNAPSHOT) fail "a tag on a snapshot version: $version" ;; esac
    # In the pom itself, not as -D: the rpm plugin takes the pom's own value over one given there.
    sed -i -e "s|<deb.version>.*</deb.version>|<deb.version>\${package.version}</deb.version>|" \
        -e "s|<rpm.release>.*</rpm.release>|<rpm.release>1</rpm.release>|" pom.xml
    echo "channel=releases"
    echo "args="
else
    case $version in *-SNAPSHOT) ;; *) fail "a branch carries a release version: $version" ;; esac
    echo "channel=snapshots"
    echo "args=-Dporelo.snapshot.run=$1 -Dporelo.snapshot.suffix="
fi
