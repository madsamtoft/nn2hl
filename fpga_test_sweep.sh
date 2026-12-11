#!/usr/bin/env bash
# Sequential SRAM programming/UART verification; only saved builds and vectors.
set -euo pipefail

usage() {
    cat <<'EOF'
Usage: ./fpga_test_sweep.sh [MAKE_VARIABLE=value ...]

Environment (space-separated lists):
  MODELS         Default: "mnist small_resnet gan simple_mnist mlp denoising_cnn housing_mlp sms_cnn"
  PARALLELISMS   Default: "1 2 4 8 16 32"
  DUALPORTS      Default: "true" (true/P=1 is skipped)
  PIPELININGS    Default: "0"
  LOG_DIR        New output directory; default: logs/fpga_test_sweep_<timestamp>_<id>

Uses make fpga-verify-existing, which programs
SRAM through make fpga-program-only and tests every existing reference vector.
Never trains, extracts, generates references, elaborates, synthesizes or routes.
Missing/incompatible builds or references fail that configuration.
MODELS accepts base names or exact quantized artifact names.
Extra Make assignments apply to every run (e.g. UART_PORT=/dev/ttyUSB0).
Set sweep axes through the environment, not Make assignments.
Keeps per-configuration Markdown/JSON/CSV reports, UART traces and logs,
plus a combined summary.md, summary.log and summary.tsv.
Continues after failures and exits nonzero if any configuration fails.
LOG_DIR must be inside the repository; relative paths start at its root.
EOF
}

die() { printf 'Error: %s\n' "$*" >&2; exit 2; }

if [[ ${1:-} == --help || ${1:-} == -h ]]; then
    usage
    exit 0
fi
for argument in "$@"; do
    [[ $argument =~ ^[a-zA-Z_][a-zA-Z0-9_]*= ]] || die "Expected a Make assignment: $argument"
    case ${argument%%=*} in
        MODEL|QUANT_MODEL|PARALLELISM|DUALPORT|PIPELINING)
            die "Set MODELS, PARALLELISMS, DUALPORTS and PIPELININGS in the environment" ;;
        FPGA_REPORT_DIR) die "Set LOG_DIR in the environment; reports are separate per configuration" ;;
    esac
done

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
read -r -a models <<< "${MODELS-mnist small_resnet gan simple_mnist mlp denoising_cnn housing_mlp sms_cnn}"
read -r -a parallelisms <<< "${PARALLELISMS-32 16 8 4 2 1}"
read -r -a dualports <<< "${DUALPORTS-true false}"
read -r -a pipelinings <<< "${PIPELININGS-1 0}"

(( ${#models[@]} )) || die "No models selected"
(( ${#parallelisms[@]} && ${#dualports[@]} && ${#pipelinings[@]} )) || die "Sweep axes must not be empty"
for model in "${models[@]}"; do
    [[ $model =~ ^[a-zA-Z0-9_]+$ ]] || die "Invalid artifact name: $model"
done
for p in "${parallelisms[@]}"; do
    [[ $p =~ ^[1-9][0-9]{0,8}$ ]] && (( (p & (p - 1)) == 0 )) || die "Parallelism must be a positive power of two: $p"
done
for dualport in "${dualports[@]}"; do
    [[ $dualport == true || $dualport == false ]] || die "Invalid dualport value: $dualport"
done
for pipelining in "${pipelinings[@]}"; do
    [[ $pipelining == 0 || $pipelining == 1 ]] || die "Invalid pipelining value: $pipelining"
done

# Require a fresh directory so an earlier campaign's evidence cannot be replaced.
if [[ ${LOG_DIR+x} ]]; then
    [[ -n $LOG_DIR ]] || die "LOG_DIR must not be empty"
    # Resolve with the configured Python to support Linux and macOS alike.
    LOG_DIR=$("${PYTHON:-python3}" -c 'import pathlib, sys; p = pathlib.Path(sys.argv[1]).resolve(); p.relative_to(pathlib.Path.cwd()); print(p)' "$LOG_DIR") || die "LOG_DIR must be inside the repository"
    [[ $LOG_DIR != "$PWD" ]] || die "LOG_DIR must be a new directory"
    mkdir -p -- "$(dirname -- "$LOG_DIR")"
    mkdir -- "$LOG_DIR"
else
    mkdir -p logs
    LOG_DIR=$(mktemp -d "logs/fpga_test_sweep_$(date +%Y%m%d_%H%M%S)_XXXXXX")
fi
SUMMARY="$LOG_DIR/summary.log"
TABLE="$LOG_DIR/summary.tsv"
REPORT="$LOG_DIR/summary.md"
printf '# FPGA saved-build test sweep\n\n| Model | P | Dual port | Pipelining | Result | Seconds | Details |\n| --- | ---: | --- | ---: | --- | ---: | --- |\n' > "$REPORT"
printf 'model\tparallelism\tdualport\tpipelining\tstatus\texit_code\telapsed_seconds\tlog\treport\n' > "$TABLE"
printf '=== FPGA saved-build test sweep at %s; logs: %s ===\n' "$(date -Iseconds)" "$LOG_DIR" | tee -a "$SUMMARY"
passed=0
failed=0
skipped=0

for model in "${models[@]}"; do
    if [[ $model == *_int8 ]]; then
        quantized=$model
    elif [[ $model == gan ]]; then
        quantized=gan_generator_int8
    else
        quantized=${model}_int8
    fi
    for p in "${parallelisms[@]}"; do
        for dualport in "${dualports[@]}"; do
            for pipelining in "${pipelinings[@]}"; do
                name="${model}_p${p}_dualport${dualport}_pipeline${pipelining}"
                if [[ $dualport == true && $p == 1 ]]; then
                    printf '=== %s: SKIPPED (dualport requires P>=2) ===\n' "$name" | tee -a "$SUMMARY"
                    printf '%s\t%s\t%s\t%s\tSKIPPED\t-\t0\t-\t-\n' "$model" "$p" "$dualport" "$pipelining" >> "$TABLE"
                    printf '| %s | %s | %s | %s | SKIPPED | 0 | P=1 has no dual-port mode |\n' "$model" "$p" "$dualport" "$pipelining" >> "$REPORT"
                    skipped=$((skipped + 1))
                    continue
                fi
                log="$LOG_DIR/$name.log"
                # Also avoid overwrites if an axis accidentally contains duplicates.
                [[ ! -e $log ]] || die "Duplicate configuration: $name"
                command=(make fpga-verify-existing "$@" "MODEL=$model" "QUANT_MODEL=$quantized"
                    "PARALLELISM=$p" "DUALPORT=$dualport" "PIPELINING=$pipelining"
                    "FPGA_REPORT_DIR=$LOG_DIR/$name")
                printf '=== Starting %s at %s ===\n' "$name" "$(date -Iseconds)" | tee -a "$SUMMARY"
                printf 'Command:' > "$log"
                printf ' %q' "${command[@]}" >> "$log"
                printf '\n' >> "$log"
                start=$SECONDS
                if "${command[@]}" >> "$log" 2>&1; then
                    status=PASSED
                    code=0
                    passed=$((passed + 1))
                else
                    code=$?
                    status=FAILED
                    failed=$((failed + 1))
                fi
                elapsed=$((SECONDS - start))
                printf '=== %s: %s (exit %s, %ss) ===\n' "$name" "$status" "$code" "$elapsed" | tee -a "$SUMMARY"
                printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$model" "$p" "$dualport" "$pipelining" "$status" "$code" "$elapsed" "${log##*/}" "$name/summary.md" >> "$TABLE"
                printf '| %s | %s | %s | %s | %s | %s | [report](%s/summary.md), [log](%s.log) |\n' "$model" "$p" "$dualport" "$pipelining" "$status" "$elapsed" "$name" "$name" >> "$REPORT"
            done
        done
    done
done

printf '=== Finished at %s: %s passed, %s failed, %s skipped ===\n' "$(date -Iseconds)" "$passed" "$failed" "$skipped" | tee -a "$SUMMARY"
printf '\n%s passed, %s failed, %s skipped.\n' "$passed" "$failed" "$skipped" >> "$REPORT"
(( failed == 0 && passed > 0 ))
