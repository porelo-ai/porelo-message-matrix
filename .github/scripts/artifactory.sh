# Artifactory's REST interface over curl, for the jobs that publish: nothing is downloaded to speak to it, so
# nothing runs beside the token that a pin or a checksum would have to vouch for.
#
# Every upload and REST call is tried again by the rule of pinned.sh, each attempt ended after its own limit.
#
# Sourced, not run, with bash; a call is a statement of its own, so a failure ends the step. Needs JF_URL (the platform URL, without /artifactory), and JF_ACCESS_TOKEN for art_login.
# The token reaches each curl call as its config on standard input ('-K -'), never in a file and never on a
# command line: neither 'set -x' nor /proc/<pid>/cmdline shows it, and nothing is left on the runner's disk.

# shellcheck source=../actions/porelo-fetch/pinned.sh
. "$(dirname "${BASH_SOURCE[0]}")/../actions/porelo-fetch/pinned.sh"

# Refuses to go on without the token, before any call is made.
art_login() {
    # ':+set' so that a trace shows the word, not the token.
    if [ -z "${JF_ACCESS_TOKEN:+set}" ]; then
        echo "::error::secret JF_ACCESS_TOKEN is not set"
        return 1
    fi
    art_address
}

# Refuses an address that is no https one, before a call or a wait on one.
art_address() {
    case "${JF_URL:-}" in
        https://?*) ;;
        *)
            echo "::error::variable JF_URL is not an https address"
            return 1
            ;;
    esac
}

# art_curl ARGS...: curl with the token's header on standard input. Tracing is off while the token is printed.
art_curl() {
    case $- in *x*) art_trace=1; set +x ;; *) art_trace=0 ;; esac
    printf 'header = "Authorization: Bearer %s"\n' "$JF_ACCESS_TOKEN" \
        | curl -fsS --proto '=https' --connect-timeout 30 --speed-limit 1024 --speed-time 60 -K - "$@"
    art_status=$?
    [ "$art_trace" = 0 ] || set -x
    return "$art_status"
}

# art_put FILE TARGET [PROPERTIES]: uploads FILE to TARGET, a path in a repository; a TARGET ending in '/' takes
# the file's own name, as 'jf rt upload --flat=true' did. PROPERTIES are 'key=value' joined by ';', set with the
# upload - a Debian package needs deb.distribution, deb.component and deb.architecture, or it is stored and never
# indexed. Both checksums travel with it, and Artifactory refuses an upload whose bytes do not match them.
art_put() {
    art_file="$1" art_target="$2" art_props="${3:-}"
    [ -f "$art_file" ] || { echo "::error::no file '$art_file' to upload"; return 1; }
    case "$art_target" in */) art_target="$art_target$(basename "$art_file")" ;; esac
    pinned_retry --attempt 300 "the upload of $art_target" art_curl -o /dev/null -T "$art_file" \
        -H "X-Checksum-Sha1: $(sha1sum "$art_file" | cut -d' ' -f1)" \
        -H "X-Checksum-Sha256: $(sha256sum "$art_file" | cut -d' ' -f1)" \
        "${JF_URL%/}/artifactory/${art_target}${art_props:+;$art_props}" || return 1
    echo "  put   $art_target"
}

# art_api METHOD PATH: a call to the REST interface, PATH starting with '/'; prints the answer.
art_api() {
    pinned_retry --attempt 120 "$1 $2" art_curl -X "$1" "${JF_URL%/}/artifactory$2"
}

# art_read PATH FILE: a file of a repository everybody reads, once and bounded; the caller tries again.
art_read() {
    curl -fsSL --proto '=https' --proto-redir '=https' --connect-timeout 30 --max-time 60 -o "$2" "${JF_URL%/}/artifactory/$1"
}

# art_unreleased FILE PACKAGE...: refuses a .deb the releases index names already. An index that cannot be read is a
# failure, never 'not released'. FILE is where the index is kept.
art_unreleased() {
    art_index="$1"
    shift
    [ $# -gt 0 ] || { echo "::error::no package to look for in the releases index"; return 1; }
    art_address || return 1
    rm -f "$art_index"
    pinned_retry --attempt 120 "the releases index" \
        art_read porelo-dist-deb/dists/releases/main/binary-amd64/Packages "$art_index" || return 1
    # An answer without a file, or an empty one, is no index.
    [ -s "$art_index" ] || { echo "::error::the releases index is empty"; return 1; }
    for art_deb in "$@"; do
        art_name=$(dpkg-deb -f "$art_deb" Package) || return 1
        [ -n "$art_name" ] || { echo "::error::$art_deb names no package"; return 1; }
        if grep -qxF "Filename: pool/main/p/$art_name/$(basename "$art_deb")" "$art_index"; then
            echo "$(basename "$art_deb") is released already"
            return 1
        fi
    done
}
