#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../../.." && pwd)"
MANAGER="$ROOT/app/src/main/assets/termux-command-storage.sh"
TEMP_ROOT="$(mktemp -d)"
trap 'rm -rf "$TEMP_ROOT"' EXIT

export PREFIX="$TEMP_ROOT/prefix"
export HOME="$TEMP_ROOT/home"
export WORKSPACE="$TEMP_ROOT/sd"
export TERMUX_SD_WORKSPACE="$WORKSPACE"
export TERMUX_COMMAND_STORAGE_ROOT="$WORKSPACE/Termux-Command-Store"
export PATH="$PREFIX/bin:/usr/bin:/bin"

mkdir -p "$PREFIX/bin" "$HOME" "$WORKSPACE"
for command_name in auto-swap-alpha auto-swap-beta; do
    cat > "$PREFIX/bin/$command_name" <<'COMMAND'
#!/usr/bin/env sh
printf '%s\n' "automatic-swap-ok"
COMMAND
    chmod 0755 "$PREFIX/bin/$command_name"
done

# A prompt-triggered sweep must move both eligible idle commands to SD without
# requiring a manual per-command operation from the Termux user.
bash "$MANAGER" sweep
[[ ! -e "$PREFIX/bin/auto-swap-alpha" ]]
[[ ! -e "$PREFIX/bin/auto-swap-beta" ]]
archive_count="$(find "$TERMUX_COMMAND_STORAGE_ROOT/archives" -type f -name '*.tar' | wc -l)"
[[ "$archive_count" -eq 2 ]]

# Calling one cold command must restore only its own bundle.
bash "$MANAGER" restore auto-swap-alpha
[[ -x "$PREFIX/bin/auto-swap-alpha" ]]
[[ ! -e "$PREFIX/bin/auto-swap-beta" ]]
alpha_output=$("$PREFIX/bin/auto-swap-alpha")
[[ "$alpha_output" == "automatic-swap-ok" ]]

# The second cold command remains recoverable independently.
bash "$MANAGER" restore auto-swap-beta
[[ -x "$PREFIX/bin/auto-swap-beta" ]]
beta_output=$("$PREFIX/bin/auto-swap-beta")
[[ "$beta_output" == "automatic-swap-ok" ]]

echo "Automatic command storage swap smoke test passed."
