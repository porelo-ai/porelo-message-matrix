#!/usr/bin/env bash
# Installs packages in a fresh container each, the .debs in Ubuntu 26.04 and the .rpms in Fedora 44, with what they
# depend on from Porelo's snapshots channel and the distribution, and asks the installed adapter to describe itself.
# Not on the runner itself: porelo needs podman 5, which Ubuntu 24.04 does not have.
# usage: packages-installed.sh <directory of the fetched images> <package>...
#        packages-installed.sh --inside deb|rpm      (in the container, as root)
set -euo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
fetch=$here/../actions/porelo-fetch
base=https://fuinorg.jfrog.io/artifactory
# shellcheck source=../actions/porelo-fetch/pinned.sh
. "$fetch/pinned.sh"

fail() {
    echo "::error::packages-installed: $*" >&2
    exit 1
}

if [ "${1:-}" = --inside ]; then
    # shellcheck source=/dev/null
    . /etc/os-release
    bash "$fetch/porelo-packages.sh" mirrors "$ID-$VERSION_ID"
    # systemd first, which every machine has and the images leave out: the filter's package calls systemd-tmpfiles.
    case $2 in
        deb)
            export DEBIAN_FRONTEND=noninteractive
            lists() { pinned_retry "apt's lists" apt-get update -qq -o APT::Update::Error-Mode=any; }
            lists
            pinned_retry 'the system packages' apt-get install -y -qq --no-install-recommends ca-certificates systemd
            echo "deb [signed-by=/work/porelo.asc] $base/porelo-dist-deb snapshots main" \
                >/etc/apt/sources.list.d/porelo.list
            lists
            # A package the channel does not hold is not there on the next try either.
            [ -n "$(apt-cache madison porelo)" ] || fail "the snapshots channel offers no porelo for $(uname -m)"
            # Only the download is tried again: a package that does not install will not the next time either.
            pinned_retry 'the packages' apt-get install -y -qq --no-install-recommends --download-only /work/deb/*.deb
            dpkg -i /var/cache/apt/archives/*.deb /work/deb/*.deb
            ;;
        rpm)
            printf '[porelo]\nname=Porelo\nbaseurl=%s/porelo-dist-rpm/snapshots\nenabled=1\ngpgcheck=0\n' "$base" \
                >/etc/yum.repos.d/porelo.repo
            pinned_retry 'the system packages' dnf -q install -y --setopt=install_weak_deps=False systemd
            pinned_retry "dnf's metadata" dnf -q makecache
            [ -n "$(dnf -q -C repoquery porelo)" ] || fail "the snapshots channel offers no porelo for $(uname -m)"
            pinned_retry 'the packages' dnf -q install -y --setopt=install_weak_deps=False --setopt=keepcache=1 \
                --setopt=system_cachedir=/var/tmp/fetched --downloadonly /work/rpm/*.rpm
            mapfile -t fetched < <(find /var/tmp/fetched -name '*.rpm')
            rpm -U /work/rpm/*.rpm "${fetched[@]}"
            ;;
        *) fail "'$2' is neither deb nor rpm" ;;
    esac
    said=$(env -i PATH=/usr/bin:/bin HOME=/root /usr/libexec/porelo/adapters/matrix/adapter describe)
    case $said in
        *'"adapter":"matrix"'*) echo "$ID-$VERSION_ID $(uname -m): the installed adapter answers describe" ;;
        *) fail "the installed adapter describes $said" ;;
    esac
    exit 0
fi

[ $# -gt 1 ] || fail 'usage: packages-installed.sh <directory of the fetched images> <package>...'
images=$1
shift
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
chmod 755 "$work"
mkdir "$work/deb" "$work/rpm"
for package in "$@"; do
    case $package in
        *.deb) cp "$package" "$work/deb/" ;;
        *.rpm) cp "$package" "$work/rpm/" ;;
        *) fail "'$package' is no package" ;;
    esac
done
# The key is trusted by its fingerprint, written here apart from the server it comes from.
pinned_retry --attempt 60 "the repository's key" curl -fsSL --proto '=https' --proto-redir '=https' \
    -o "$work/porelo.asc" "$base/api/security/keypair/porelo-packages/public"
gpg --show-keys --with-colons "$work/porelo.asc" >"$work/key"
grep -q '^fpr:::::::::BF27A2FA637F505CAFBE431768D19D175D904415:' "$work/key" || fail "the repository's key is another one"
engine=podman
command -v podman >/dev/null || engine=docker
for kind in deb rpm; do
    case $kind in deb) pin=build/image-ubuntu-26.04 ;; rpm) pin=build/image-fedora-44 ;; esac
    compgen -G "$work/$kind/*" >/dev/null || fail "no .$kind to install"
    bash "$fetch/porelo-image.sh" load "$(cat "$pin")" "$images" --tag "localhost/porelo-install:$kind"
done
installed() { # <deb|rpm>
    "$engine" run --rm --pull=never -v "$PWD:/checkout:ro" -v "$work:/work:ro" "localhost/porelo-install:$1" \
        bash /checkout/.github/scripts/packages-installed.sh --inside "$1"
}
# Both at once, each into its own log, shown whole.
installed deb >"$work/deb.log" 2>&1 &
deb=$!
installed rpm >"$work/rpm.log" 2>&1 &
rpm=$!
bad=0
wait "$deb" || bad=1
wait "$rpm" || bad=1
cat "$work/deb.log" "$work/rpm.log"
[ "$bad" -eq 0 ] || fail 'a package did not install, or its adapter did not answer'
