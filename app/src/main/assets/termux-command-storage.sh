#!/data/data/com.termux/files/usr/bin/bash
# Command-aware cold storage manager; shared libraries and package state stay internal.
set -u
PREFIX="${PREFIX:-/data/data/com.termux/files/usr}"
HOME="${HOME:-/data/data/com.termux/files/home}"
WORKSPACE="${WORKSPACE:-${TERMUX_SD_WORKSPACE:-}}"
STORE="${TERMUX_COMMAND_STORAGE_ROOT:-${WORKSPACE:+$WORKSPACE/Termux-Command-Store}}"
DB="$PREFIX/var/lib/termux-command-storage"
INDEX="$STORE/commands.tsv"
ARCHIVES="$STORE/archives"
LOCK="$STORE/.manager-lock"
UID_SELF="$(id -u 2>/dev/null || printf '0')"
log() { printf '%s\n' "$*" >&2; }
fail() { log "termux-command-storage: $*"; return 1; }
[[ -n "$STORE" && -n "$WORKSPACE" && "$STORE" == "$WORKSPACE/Termux-Command-Store" ]] || { fail "SD workspace is not configured safely."; exit 1; }
mkdir -p "$STORE" "$ARCHIVES" "$DB/checksums" "$DB/tmp" 2>/dev/null || { fail "cannot prepare storage directories."; exit 1; }
hash_text() { printf '%s' "$1" | sha256sum | awk '{print $1}'; }
is_elf() {
  local magic
  [[ -f "$1" && -x "$1" ]] || return 1
  magic="$(od -An -tx1 -N4 "$1" 2>/dev/null | tr -d ' \n')"
  [[ "$magic" == "7f454c46" ]]
}
is_protected_package() {
  local package="$1" metadata essential priority status
  case "$package" in
    bash|zsh|dash|fish|termux-exec|termux-tools|termux-am-socket|apt|apt-utils|dpkg|dpkg-perl|gpgv|ca-certificates|termux-keyring|coreutils|findutils|grep|sed|tar|gzip|bzip2|xz-utils|gawk|mawk|procps|readline|ncurses|libc++|libandroid-support|libandroid-glob|libandroid-shmem|libandroid-spawn|libandroid-posix-semaphore|libandroid-math|libandroid-execinfo|libandroid-random|libandroid-resolv|libandroid-icu|libandroid-iconv|libandroid-libffi|libandroid-ncurses|nodejs|nodejs-lts|python|python2|python3|ruby|perl|php|npm|corepack) return 0 ;;
  esac
  metadata="$(dpkg-query -W -f='${Essential}\t${Priority}\t${db:Status-Abbrev}' "$package" 2>/dev/null)" || return 0
  IFS=$'\t' read -r essential priority status <<< "$metadata"
  [[ "$status" == ii* ]] || return 0
  [[ "$essential" == yes || "$priority" == required || "$priority" == important ]]
}
package_is_installed() {
  local status
  status="$(dpkg-query -W -f='${db:Status-Abbrev}' "$1" 2>/dev/null)" || return 1
  [[ "$status" == ii* ]]
}
module_root_for_target() {
  local target="$1" base relative first rest second
  case "$target" in
    "$PREFIX"/lib/node_modules/*) base="$PREFIX/lib/node_modules"; relative="${target#"$base"/}" ;;
    "$HOME"/.bun/install/global/node_modules/*) base="$HOME/.bun/install/global/node_modules"; relative="${target#"$base"/}" ;;
    *) return 1 ;;
  esac
  first="${relative%%/*}"
  [[ -n "$first" && "$first" != "$relative" ]] || return 1
  if [[ "$first" == @* ]]; then
    rest="${relative#"$first"/}"; second="${rest%%/*}"
    [[ -n "$second" && "$second" != "$rest" ]] || return 1
    printf '%s/%s/%s\n' "$base" "$first" "$second"
  else
    printf '%s/%s\n' "$base" "$first"
  fi
}
path_is_in_use() {
  local target="$1" is_directory="$2" process uid ref resolved args
  for process in /proc/[0-9]*; do
    [[ -d "$process" ]] || continue
    uid="$(awk '/^Uid:/{print $2; exit}' "$process/status" 2>/dev/null)"
    [[ -n "$uid" && "$uid" == "$UID_SELF" ]] || continue
    for ref in "$process/exe" "$process/cwd" "$process"/fd/*; do
      resolved="$(readlink "$ref" 2>/dev/null)" || continue
      if [[ "$is_directory" == yes ]]; then
        case "$resolved" in "$target"|"$target"/*|"$target (deleted)"*) return 0 ;; esac
      else
        case "$resolved" in "$target"|"$target (deleted)") return 0 ;; esac
      fi
    done
    if [[ "$is_directory" == yes && -r "$process/cmdline" ]]; then
      args="$(tr '\0' ' ' < "$process/cmdline" 2>/dev/null)"
      case "$args" in *"$target"*) return 0 ;; esac
    fi
  done
  return 1
}
archive_path() { printf '%s/%s.tar\n' "$ARCHIVES" "$1"; }
checksum_path() { printf '%s/%s.sha256\n' "$DB/checksums" "$1"; }
acquire_lock() {
  local attempt
  for attempt in {1..200}; do
    if mkdir "$LOCK" 2>/dev/null; then printf '%s\n' "$$" > "$LOCK/pid"; return 0; fi
    sleep 0.05
  done
  fail "another storage operation is active."
}
release_lock() { rm -f "$LOCK/pid" 2>/dev/null || true; rmdir "$LOCK" 2>/dev/null || true; }
publish_archive() {
  local key="$1" temporary="$2" actual check
  actual="$(sha256sum "$temporary" | awk '{print $1}')" || return 1
  [[ -n "$actual" ]] && tar -tf "$temporary" >/dev/null 2>&1 || return 1
  mv -f "$temporary" "$(archive_path "$key")" || return 1
  check="$(checksum_path "$key")"
  printf '%s\n' "$actual" > "$check.tmp" && mv -f "$check.tmp" "$check" || return 1
  sync
}
verify_archive() {
  local key="$1" archive expected actual
  archive="$(archive_path "$key")"; expected_file="$(checksum_path "$key")"
  [[ -s "$archive" && -s "$expected_file" ]] || return 1
  expected="$(cat "$expected_file" 2>/dev/null)" || return 1
  actual="$(sha256sum "$archive" 2>/dev/null | awk '{print $1}')" || return 1
  [[ -n "$expected" && "$expected" == "$actual" ]]
}
safe_tar_listing() {
  local archive="$1" allowed_prefix="$2" member
  while IFS= read -r member; do
    member="${member#./}"
    [[ "$member" != /* && "$member" != *"/../"* && "$member" != ../* && "$member" != */.. ]] || return 1
    [[ "$member" == "$allowed_prefix"* ]] || return 1
  done < <(tar -tf "$archive" 2>/dev/null)
}
scan_index() {
  local fresh="$DB/tmp/commands.fresh" merged="$DB/tmp/commands.merged"
  local dir candidate name target owner root id kind path
  : > "$fresh"
  IFS=: read -r -a path_dirs <<< "${PATH:-$PREFIX/bin}"
  for dir in "${path_dirs[@]}"; do
    case "$dir" in "$PREFIX"/bin|"$HOME"/.local/bin|"$HOME"/.cargo/bin|"$HOME"/go/bin|"$HOME"/.bun/bin) ;; *) continue ;; esac
    [[ -d "$dir" ]] || continue
    for candidate in "$dir"/*; do
      [[ -e "$candidate" || -L "$candidate" ]] || continue
      name="${candidate##*/}"
      [[ "$name" != *$'\t'* && "$name" != *$'\n'* ]] || continue
      target="$(readlink -f "$candidate" 2>/dev/null)" || continue
      [[ -f "$target" && -x "$target" ]] || continue
      root="$(module_root_for_target "$target" 2>/dev/null || true)"
      if [[ -n "$root" && -d "$root" ]]; then
        case "$root" in "$PREFIX"/lib/node_modules/npm|"$PREFIX"/lib/node_modules/corepack|"$PREFIX"/lib/node_modules/npx|"$HOME"/.bun/install/global/node_modules/npm|"$HOME"/.bun/install/global/node_modules/corepack) continue ;; esac
        kind=dir; path="$root"; id="$(hash_text "$kind|$path")"
        printf '%s\t%s\t%s\t%s\n' "$name" "$kind" "$id" "$path" >> "$fresh"
        continue
      fi
      is_elf "$target" || continue
      owner="$(dpkg-query -S "$target" 2>/dev/null | sed -n '1s/: .*//p')"
      if [[ -n "$owner" ]]; then
        is_protected_package "$owner" && continue
        kind=apt; id="$owner"; path="$target"
      else
        kind=file; path="$target"; id="$(hash_text "$kind|$path")"
      fi
      printf '%s\t%s\t%s\t%s\n' "$name" "$kind" "$id" "$path" >> "$fresh"
    done
  done
  if [[ -s "$INDEX" ]]; then
    awk -F '\t' 'NR==FNR { present[$1]=1; next } !($1 in present)' "$fresh" "$INDEX" > "$merged"
    cat "$fresh" >> "$merged"
  else
    cp "$fresh" "$merged"
  fi
  awk -F '\t' '{ row[$1]=$0; order[++n]=$1 } END { for (i=1;i<=n;i++) if (!seen[order[i]]++) print row[order[i]] }' "$merged" > "$INDEX.tmp"
  mv -f "$INDEX.tmp" "$INDEX"
}
collect_package_binaries() {
  local package="$1" output="$2" path
  : > "$output"
  while IFS= read -r path; do
    case "$path" in "$PREFIX"/bin/*) ;; *) continue ;; esac
    [[ ! -L "$path" ]] || continue
    is_elf "$path" || continue
    printf '%s\n' "${path#/}" >> "$output"
  done < <(dpkg-query -L "$package" 2>/dev/null)
  [[ -s "$output" ]]
}
offload_apt() {
  local package="$1" key="apt-$package" list="$DB/tmp/$package.files" archive temporary member full_path
  is_protected_package "$package" && return 0
  package_is_installed "$package" || return 0
  collect_package_binaries "$package" "$list" || return 0
  while IFS= read -r member; do full_path="/$member"; path_is_in_use "$full_path" no && return 0; done < "$list"
  temporary="$ARCHIVES/.$key.$$.tmp"; rm -f "$temporary"
  tar -C / -cpf "$temporary" -T "$list" 2>/dev/null || { rm -f "$temporary"; return 0; }
  safe_tar_listing "$temporary" "data/data/com.termux/files/usr/bin/" || { rm -f "$temporary"; return 0; }
  publish_archive "$key" "$temporary" || { rm -f "$temporary"; return 0; }
  while IFS= read -r member; do full_path="/$member"; path_is_in_use "$full_path" no || rm -f -- "$full_path"; done < "$list"
}
offload_file() {
  local id="$1" path="$2" key="file-$id" temporary
  [[ -f "$path" && -x "$path" ]] || return 0
  is_elf "$path" && ! path_is_in_use "$path" no || return 0
  temporary="$ARCHIVES/.$key.$$.tmp"; rm -f "$temporary"
  tar -C / -cpf "$temporary" "${path#/}" 2>/dev/null || { rm -f "$temporary"; return 0; }
  safe_tar_listing "$temporary" "${path#/}" || { rm -f "$temporary"; return 0; }
  publish_archive "$key" "$temporary" || { rm -f "$temporary"; return 0; }
  path_is_in_use "$path" no || rm -f -- "$path"
}
offload_directory() {
  local id="$1" path="$2" key="dir-$id" temporary parent name
  [[ -d "$path" && ! -L "$path" ]] || return 0
  case "$path" in "$PREFIX"/lib/node_modules/*|"$HOME"/.bun/install/global/node_modules/*) ;; *) return 0 ;; esac
  path_is_in_use "$path" yes && return 0
  parent="${path%/*}"; name="${path##*/}"
  temporary="$ARCHIVES/.$key.$$.tmp"; rm -f "$temporary"
  tar -C "$parent" -cpf "$temporary" "$name" 2>/dev/null || { rm -f "$temporary"; return 0; }
  safe_tar_listing "$temporary" "$name/" || { rm -f "$temporary"; return 0; }
  publish_archive "$key" "$temporary" || { rm -f "$temporary"; return 0; }
  path_is_in_use "$path" yes || rm -rf -- "$path"
}
sweep_locked() {
  local command_name kind id path key
  scan_index
  while IFS=$'\t' read -r command_name kind id path; do
    [[ -n "$kind" && -n "$id" && -n "$path" ]] || continue
    key="$kind|$id"
    grep -Fqx "$key" "$DB/tmp/swept.keys" 2>/dev/null && continue
    printf '%s\n' "$key" >> "$DB/tmp/swept.keys"
    case "$kind" in apt) offload_apt "$id" ;; file) offload_file "$id" "$path" ;; dir) offload_directory "$id" "$path" ;; esac
  done < "$INDEX"
  rm -f "$DB/tmp/swept.keys"
}
restore_locked() {
  local command_name="$1" row kind id path key archive parent name target
  row="$(awk -F '\t' -v name="$command_name" '$1==name { row=$0 } END { print row }' "$INDEX" 2>/dev/null)"
  [[ -n "$row" ]] || return 1
  IFS=$'\t' read -r _ kind id path <<< "$row"
  case "$kind" in
    apt)
      package_is_installed "$id" || return 1
      key="apt-$id"; archive="$(archive_path "$key")"; verify_archive "$key" || return 1
      safe_tar_listing "$archive" "data/data/com.termux/files/usr/bin/" || return 1
      tar -C / -xpf "$archive" 2>/dev/null || return 1
      [[ -x "$path" || -L "$path" ]] || { target="$(readlink -f "$path" 2>/dev/null || true)"; [[ -n "$target" && -x "$target" ]]; } ;;
    file)
      key="file-$id"; verify_archive "$key" || return 1
      case "$path" in "$PREFIX"/bin/*|"$HOME"/.local/bin/*|"$HOME"/.cargo/bin/*|"$HOME"/go/bin/*|"$HOME"/.bun/bin/*) ;; *) return 1 ;; esac
      safe_tar_listing "$(archive_path "$key")" "${path#/}" || return 1
      tar -C / -xpf "$(archive_path "$key")" 2>/dev/null || return 1
      [[ -x "$path" ]] ;;
    dir)
      key="dir-$id"; verify_archive "$key" || return 1
      case "$path" in "$PREFIX"/lib/node_modules/*|"$HOME"/.bun/install/global/node_modules/*) ;; *) return 1 ;; esac
      parent="${path%/*}"; name="${path##*/}"; mkdir -p "$parent" || return 1
      safe_tar_listing "$(archive_path "$key")" "$name/" || return 1
      tar -C "$parent" -xpf "$(archive_path "$key")" 2>/dev/null || return 1
      [[ -d "$path" ]] ;;
    *) return 1 ;;
  esac
}
case "${1:-}" in
  sweep)
    acquire_lock || exit 0
    sweep_locked
    release_lock ;;
  restore)
    [[ -n "${2:-}" ]] || exit 1
    acquire_lock || exit 1
    restore_locked "$2"; result=$?
    release_lock
    exit "$result" ;;
  status)
    printf 'Command storage: %s\n' "$STORE"
    printf 'Indexed commands: %s\n' "$(wc -l < "$INDEX" 2>/dev/null || printf '0')"
    printf 'Cold archives: %s\n' "$(find "$ARCHIVES" -type f -name '*.tar' 2>/dev/null | wc -l)" ;;
  *)
    printf 'Usage: %s {sweep|restore COMMAND|status}\n' "$0" >&2
    exit 2 ;;
esac
