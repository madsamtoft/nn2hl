#!/usr/bin/env bash
# Run Windows Vivado from WSL while keeping the repository as the project root.
set -euo pipefail

if [[ $(uname -r | tr '[:upper:]' '[:lower:]') != *microsoft* ]] ||
   [[ $(uname -r | tr '[:upper:]' '[:lower:]') != *wsl2* ]]; then
    echo 'Windows Vivado launcher requires WSL2.' >&2
    exit 2
fi
for tool in cmd.exe wslpath; do
    if ! command -v "$tool" >/dev/null 2>&1; then
        echo "Windows interop is unavailable: $tool was not found." >&2
        exit 2
    fi
done
if [[ $# -lt 1 ]]; then
    echo 'Usage: vivado-wsl.sh WINDOWS_OR_WSL_VIVADO_BAT [VIVADO_ARGS...]' >&2
    exit 2
fi

vivado_path=$1
shift
if [[ $vivado_path =~ ^[A-Za-z]:[\\/] ]]; then
    vivado_linux=$(wslpath -u "$vivado_path")
    vivado_windows=$vivado_path
else
    vivado_linux=$vivado_path
    vivado_windows=$(wslpath -w "$vivado_linux")
fi
if [[ ! -f $vivado_linux ]]; then
    echo "Windows Vivado batch launcher was not found: $vivado_path" >&2
    exit 2
fi

# The batch file lives on a Windows-accessible UNC path. Inside it, pushd maps
# the WSL repository to a drive letter; Vivado then sees a drive-based project
# root, and relative RTL, XDC and INIT_FILE paths all resolve in one checkout.
repo_windows=$(wslpath -w "$PWD")
temporary=$(mktemp --suffix=.cmd)
status_file=$(mktemp)
rm -f -- "$status_file"
trap 'rm -f -- "$temporary" "$status_file"' EXIT

cmd_quote() {
    local value=$1
    # These characters undergo expansion in cmd.exe even inside double quotes.
    # Reject them instead of executing a different command than Make requested.
    if [[ $value == *'"'* || $value == *'%'* || $value == *'!'* ||
          $value == *'^'* || $value == *$'\r'* || $value == *$'\n'* ]]; then
        echo "Cannot pass this value safely through Windows CMD: $value" >&2
        return 2
    fi
    printf '"%s"' "$value"
}

cmd_quote "$repo_windows" >/dev/null
cmd_quote "$vivado_windows" >/dev/null

# The 2026.1 vendor batch file clears the Vivado process errorlevel during its
# cleanup. Our Tcl entry points write their actual result here. A missing status
# means Vivado exited before the script completed and is always a failure.
has_source=0
has_tclargs=0
for argument in "$@"; do
    [[ $argument == -source ]] && has_source=1
    [[ $argument == -tclargs ]] && has_tclargs=1
done
if (( has_source )); then
    if (( ! has_tclargs )); then set -- "$@" -tclargs; fi
    set -- "$@" "NN2HL_STATUS_FILE=$(wslpath -w "$status_file")"
fi

{
    printf '@echo off\r\n'
    printf 'pushd %s || exit /b 2\r\n' "$(cmd_quote "$repo_windows")"
    printf 'call %s' "$(cmd_quote "$vivado_windows")"
    for argument in "$@"; do
        if [[ $argument == /* ]]; then
            argument=$(wslpath -w "$argument")
        elif [[ $argument == *=/* ]]; then
            argument="${argument%%=*}=$(wslpath -w "${argument#*=}")"
        fi
        cmd_quote "$argument" >/dev/null
        printf ' %s' "$(cmd_quote "$argument")"
    done
    printf '\r\nexit /b %%errorlevel%%\r\n'
} > "$temporary"

# Starting cmd.exe in a mounted Windows drive avoids its UNC-current-directory
# fallback warning before the batch file has a chance to map the repository.
if [[ -d /mnt/c ]]; then
    cd /mnt/c
else
    echo 'Windows C: drive is not mounted at /mnt/c.' >&2
    exit 2
fi
cmd.exe /D /C "$(wslpath -w "$temporary")"
batch_status=$?
if (( ! has_source )); then exit "$batch_status"; fi
if (( batch_status != 0 )); then exit "$batch_status"; fi
if [[ ! -f $status_file ]]; then
    echo 'Vivado exited without reporting its Tcl result; inspect the Vivado log.' >&2
    exit 1
fi
vivado_status=$(tr -d '\r\n' < "$status_file")
if [[ ! $vivado_status =~ ^[0-9]+$ ]] || (( vivado_status > 255 )); then
    echo "Invalid Vivado Tcl result: $vivado_status" >&2
    exit 1
fi
exit "$vivado_status"
