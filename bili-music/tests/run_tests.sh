#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
case "${1:---host-only}" in
  --host-only) export BILI_MUSIC_TEST_APK=0 ;;
  --with-apk) export BILI_MUSIC_TEST_APK=1 ;;
  *) printf 'Usage: %s [--host-only|--with-apk]\n' "$0" >&2; exit 2 ;;
esac
python3 -m unittest discover -s . -p 'test_*.py' -v
