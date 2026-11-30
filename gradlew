#!/usr/bin/env sh
# Lightweight wrapper bootstrap. GitHub Actions provisions Gradle 8.4 on PATH.
if command -v gradle >/dev/null 2>&1; then exec gradle "$@"; fi
echo "Gradle is not installed. Run this project through the included GitHub Actions workflow." >&2
exit 1
