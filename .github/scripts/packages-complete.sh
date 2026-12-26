#!/usr/bin/env bash
# Refuses to publish anything but the transport of each architecture and the homeserver once, each as .deb and .rpm and
# all at one version, so a channel never holds one architecture of a version without the other.
# usage: packages-complete.sh <directory holding amd64/ and arm64/, as the build jobs left them>
set -euo pipefail

fail() {
    echo "::error::$*; nothing is published" >&2
    exit 1
}

shopt -s nullglob
debs=() rpms=()
for deb in "$1"/*/*.deb; do
    debs+=("$(dpkg-deb -f "$deb" Package) $(dpkg-deb -f "$deb" Architecture) in $(basename "$(dirname "$deb")")")
    versions+=("$(dpkg-deb -f "$deb" Version)")
done
for rpm in "$1"/*/rpm/*/RPMS/*/*.rpm; do
    name=${rpm##*/}
    in=${rpm#"$1"/}
    # <name>-<version>-<release>.<architecture>.rpm
    arch=${name%.rpm}
    arch=${arch##*.}
    name=${name%".$arch.rpm"}
    release=${name##*-}
    name=${name%-*}
    rpms+=("${name%-*} $arch in ${in%%/*}")
    # A snapshot is <version>~snapshot.<run> as .deb, and <version>-snapshot.<run> as .rpm; a release's .rpm ends in -1.
    case $release in 1) versions+=("${name##*-}") ;; *) versions+=("${name##*-}~$release") ;; esac
done
transport=porelo-message-transport-matrix homeserver=porelo-matrix-homeserver
want=$(printf '%s\n' "$transport amd64 in amd64" "$transport arm64 in arm64" "$homeserver all in amd64" | sort)
got=$([ ${#debs[@]} -eq 0 ] || printf '%s\n' "${debs[@]}" | sort)
[ "$got" = "$want" ] || fail "the .debs are" "${debs[@]}" ", not" "$want"
want=$(printf '%s\n' "$transport x86_64 in amd64" "$transport aarch64 in arm64" "$homeserver noarch in amd64" | sort)
got=$([ ${#rpms[@]} -eq 0 ] || printf '%s\n' "${rpms[@]}" | sort)
[ "$got" = "$want" ] || fail "the .rpms are" "${rpms[@]}" ", not" "$want"
[ "$(printf '%s\n' "${versions[@]}" | sort -u | wc -l)" = 1 ] || fail "the packages have several versions: ${versions[*]}"
echo "six packages, all ${versions[0]}"
