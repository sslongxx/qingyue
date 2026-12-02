#!/usr/bin/env bash
#
# API 26（Android 8.0）兼容性审计。实现见 tools/api_compat_check.sh。
#
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
exec bash "$HERE/tools/api_compat_check.sh" 26 "$@"
