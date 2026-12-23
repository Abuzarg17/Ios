#!/bin/sh
# What swiftc needs besides the sources to build ZipWriter, ZipLock and the unpacking. On a Mac nothing: CommonCrypto
# and Compression are there. Elsewhere the headers in Stand-in/ take their names, and OpenSSL and zlib do the work
# (libssl-dev and zlib1g-dev), so that the checks run the very code that the iPhone runs.
set -e
[ "$(uname)" = Darwin ] && exit 0
here="$(cd "$(dirname "$0")" && pwd)/Stand-in"
made="${TMPDIR:-/tmp}/printjet-zip-stand-in.$$.o"
${CC:-cc} -O2 -w -c -o "$made" -I "$here" "$here/stand-in.c" >&2
echo "-I $here/CommonCrypto -I $here/Compression $made"
