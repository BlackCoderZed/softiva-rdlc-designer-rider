#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
revision=6782cfec5d4f56208aa45870c91dc45faa9674d1
engine="${RDLCORE_PATH:-$PWD/build/engine/RdlCore}"
if [[ ! -d "$engine" ]]; then
    git init -q "$engine"
    git -C "$engine" fetch --depth=1 https://github.com/NicFT/RdlCore.git "$revision"
    git -C "$engine" checkout -q --detach FETCH_HEAD
fi
[[ "$(git -C "$engine" rev-parse HEAD)" == "$revision" ]] || { echo "Expected RdlCore $revision" >&2; exit 1; }
# A separate configuration keeps Roslyn and the engine assemblies available for dynamic compilation.
DOTNET_PROCESSOR_COUNT=2 dotnet publish -m:1 -p:RunAnalyzers=false -p:UseSharedCompilation=false renderer/Rdlc.Render.csproj -p:RdlCorePath="$engine" -c Plugin -r linux-x64 \
    -p:DirectoryBuildTargetsPath="$PWD/renderer/Dependencies.targets" -p:Optimize=true -p:NoWarn=CS0618 -p:DebugType=None \
    -p:SatelliteResourceLanguages=en --self-contained false -o build/renderer
