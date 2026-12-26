#!/usr/bin/env bash
# Makes the homeserver's pinned image ready for the integration tests: loaded into podman, or without podman its own
# binary, named to the tests in MATRIX_TEST_TUWUNEL.
# usage: homeserver-for-tests.sh <reference by digest> <directory of the fetched archives>
set -euo pipefail

ref=$1 images=$2
fail() {
    echo "::error::$*" >&2
    exit 1
}

if command -v podman >/dev/null; then
    bash .github/actions/porelo-fetch/porelo-image.sh load "$ref" "$images"
    podman image exists "$ref" || fail "podman does not find $ref after loading it"
    echo "podman: the tests start the homeserver's image $ref"
    exit 0
fi
# A runner without podman, as the host's forge has, runs the image's own binary as a task does; the tests that need a
# container then skip. A later layer's copy replaces an earlier one's, as in the image.
case $(uname -m) in
    x86_64) arch=amd64 ;;
    aarch64) arch=arm64 ;;
    *) fail "no homeserver image for $(uname -m)" ;;
esac
layout="$RUNNER_TEMP/tuwunel-layout"
blobs="$layout/blobs/sha256"
rm -rf "$layout" "$RUNNER_TEMP/tuwunel"
mkdir -p "$layout"
tar -xf "$images/${ref##*@sha256:}.tar" -C "$layout"
# skopeo checks every blob as it copies; the archive's own check reads the index alone, so each blob taken out of it,
# from the cache perhaps, is checked against its digest here.
checked() { # <digest>
    [[ "$1" =~ ^sha256:[0-9a-f]{64}$ ]] || fail "'$1' is no sha256 digest"
    # A link or a device in the archive is no blob.
    { [ -f "$blobs/${1#sha256:}" ] && [ ! -L "$blobs/${1#sha256:}" ]; } || fail "$1 is no file in the archive"
    echo "${1#sha256:}  $blobs/${1#sha256:}" | sha256sum -c --quiet - || fail "$1 is not what was pinned"
}
checked "${ref##*@}"
manifest=$(jq -r --arg arch "$arch" '.manifests[] | select(.platform.os == "linux" and .platform.architecture == $arch
    and .platform.variant == null) | .digest' "$blobs/${ref##*@sha256:}")
[ "$(wc -w <<<"$manifest")" = 1 ] || fail "$ref has no single linux/$arch image"
checked "$manifest"
jq -r '.layers[] | .mediaType + " " + .digest' "$blobs/${manifest#sha256:}" >"$RUNNER_TEMP/layers"
dir="$RUNNER_TEMP/tuwunel"
mkdir -p "$dir"
while read -r type layer; do
    case "$type" in
        *.tar+zstd) unpack=--zstd ;;
        *.tar+gzip) unpack=--gzip ;;
        *) fail "a layer of $ref is $type" ;;
    esac
    checked "$layer"
    # Listed into a file: a pipe into grep -q would end tar early, and pipefail would read that as no match.
    tar "$unpack" -tf "$blobs/${layer#sha256:}" >"$dir/listing"
    if grep -qxF usr/bin/tuwunel "$dir/listing"; then
        tar "$unpack" -xf "$blobs/${layer#sha256:}" -C "$dir" usr/bin/tuwunel
    fi
done <"$RUNNER_TEMP/layers"
rm -rf "$dir/listing" "$layout"
"$dir/usr/bin/tuwunel" --version
echo "MATRIX_TEST_TUWUNEL=$dir/usr/bin/tuwunel" >>"$GITHUB_ENV"
