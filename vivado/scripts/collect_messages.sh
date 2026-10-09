#!/usr/bin/env bash
# Extract diagnostic messages from a completed Vivado batch log.
#
# Vivado's in-memory message database is scoped to the process which produced
# it and is not a reliable end-of-flow source after a Tcl error.  The -log
# file, on the other hand, contains diagnostics from Tcl, synthesis, and
# implementation even when the process exits unsuccessfully.
set -euo pipefail

if [[ $# -ne 2 ]]; then
    echo "Usage: $0 VIVADO_LOG MESSAGE_DIR" >&2
    exit 2
fi

log_file=$1
message_dir=$2

mkdir -p "$message_dir"
# Earlier revisions wrote an unsupported `critical` category.  Remove it so a
# run cannot leave a misleading report from an older flow beside the three
# Vivado severities supported here.
rm -f -- "$message_dir/critical"
for category in errors critical_warnings warnings; do
    : > "$message_dir/$category"
done

if [[ ! -f "$log_file" ]]; then
    echo "Vivado log was not created: $log_file" >&2
    exit 1
fi

category=
while IFS= read -r line || [[ -n $line ]]; do
    # Batch logs written on Windows can retain a CR when read by Bash.
    line=${line%$'\r'}
    case $line in
        ERROR:*)
            category=errors
            ;;
        "CRITICAL WARNING:"*)
            category=critical_warnings
            ;;
        WARNING:*)
            category=warnings
            ;;
        "Vivado flow failed:"*)
            # flow.tcl emits this after catching an unsuccessful Tcl command.
            # Keep its indented stack trace with the error report below.
            category=errors
            ;;
        [[:space:]]*)
            # Vivado prints continuation lines indented below their diagnostic.
            # Retain them without allowing an ordinary log line to bleed into a
            # preceding message.
            ;;
        *)
            category=
            ;;
    esac

    if [[ -n $category ]]; then
        printf '%s\n' "$line" >> "$message_dir/$category"
    fi
done < "$log_file"
