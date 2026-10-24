#!/usr/bin/env bash
#
# 便捷包装：真机渲染探针（不安装 App、不申请权限）
#   bash tools/run_render_probe.sh <in.pdf> <out.png> [pageIndex] [width]
#
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
exec bash "$HERE/tools/run_probe.sh" com.sslongxxpdf.viewer.probe.RenderProbe "$@"
