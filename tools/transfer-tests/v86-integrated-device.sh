#!/usr/bin/env bash
set -euo pipefail
case "${TRANSFER_LAYOUT:?}" in
tv) exec bash tools/transfer-tests/v86-tv-layout-proof.sh ;;
phone|tablet) exec bash tools/transfer-tests/v86-handheld-proof.sh ;;
*) exit 2 ;;
esac
