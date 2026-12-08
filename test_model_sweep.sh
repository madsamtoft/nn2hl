#!/usr/bin/env bash
# Sequential saved-model simulation sweep; never prepares artifacts/references.
set -euo pipefail

usage() {
    cat <<'EOF'
Usage: ./test_model_sweep.sh [MAKE_VARIABLE=value ...]

Environment (space-separated lists):
  MODELS         Default: "mnist small_resnet gan simple_mnist mlp denoising_cnn housing_mlp sms_cnn"
  PARALLELISMS   Default: "32 16 8 4 2 1"
  DUALPORTS      Default: "true false" (true/P=1 is skipped)
  PIPELININGS    Default: "1 0"
  LOG_DIR        New output directory; default: logs/test_model_sweep_<timestamp>_<id>

Runs make test-model for each valid combination using existing references.
MODELS accepts base names or exact quantized artifact names.
Extra Make assignments apply to every run (e.g. TEST_VECTORS=3).
Set sweep axes through the environment, not Make assignments.
Models change first, then parallelism, then the dualport/pipelining pair.
Keeps stdout/stderr per configuration and a formatted summary.log.
Continues after failures and exits nonzero if any configuration fails.
Relative LOG_DIR paths are resolved from the repository root.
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
    esac
done

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"
read -r -a models <<< "${MODELS-mnist small_resnet gan simple_mnist mlp denoising_cnn housing_mlp sms_cnn}"
read -r -a parallelisms <<< "${PARALLELISMS-32 16 8 4 2 1}"
read -r -a dualports <<< "${DUALPORTS-true false}"
read -r -a pipelinings <<< "${PIPELININGS-1 0}"

(( ${#models[@]} )) || die "No models selected; create extracted artifacts first"
(( ${#parallelisms[@]} && ${#dualports[@]} && ${#pipelinings[@]} )) || die "Sweep axes must not be empty"
for model in "${models[@]}"; do
    [[ $model =~ ^[a-zA-Z0-9_][a-zA-Z0-9_.-]*$ ]] || die "Invalid artifact name: $model"
    if [[ $model == *_int8 ]]; then
        quantized=$model
    elif [[ $model == gan ]]; then
        quantized=gan_generator_int8
    else
        quantized=${model}_int8
    fi
    [[ -f artifacts/$quantized/model.json ]] || die "Missing artifacts/$quantized/model.json"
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
    mkdir -p -- "$(dirname -- "$LOG_DIR")"
    mkdir -- "$LOG_DIR"
else
    mkdir -p logs
    LOG_DIR=$(mktemp -d "logs/test_model_sweep_$(date +%Y%m%d_%H%M%S)_XXXXXX")
fi

SUMMARY="$LOG_DIR/summary.log"

model_width=20
for model in "${models[@]}"; do
    if (( ${#model} > model_width )); then
        model_width=${#model}
    fi
done

TABLE_FORMAT="%-${model_width}s %-12s %-10s %-12s %-10s %-10s %-17s %s\n"

write_row() {
    printf "$TABLE_FORMAT" "$@" >> "$SUMMARY"
}

write_row model parallelism dualport pipelining status exit_code elapsed_seconds log
printf '=== Test-model sweep at %s; logs: %s ===\n' "$(date -Iseconds)" "$LOG_DIR"
passed=0
failed=0
skipped=0

for dualport in "${dualports[@]}"; do
    for pipelining in "${pipelinings[@]}"; do
        for p in "${parallelisms[@]}"; do
            for model in "${models[@]}"; do
                if [[ $model == *_int8 ]]; then
                    quantized=$model
                elif [[ $model == gan ]]; then
                    quantized=gan_generator_int8
                else
                    quantized=${model}_int8
                fi
                name="${model}_p${p}_dualport${dualport}_pipeline${pipelining}"
                if [[ $dualport == true && $p == 1 ]]; then
                    printf '=== %s: SKIPPED (dualport requires P>=2) ===\n' "$name"
                    write_row "$model" "$p" "$dualport" "$pipelining" SKIPPED - 0 -
                    skipped=$((skipped + 1))
                    continue
                fi
                log="$LOG_DIR/$name.log"
                # Also avoid overwrites if an axis accidentally contains duplicates.
                [[ ! -e $log ]] || die "Duplicate configuration: $name"
                command=(make test-model "$@" "MODEL=$model" "QUANT_MODEL=$quantized"
                    "PARALLELISM=$p" "DUALPORT=$dualport" "PIPELINING=$pipelining")
                printf '=== Starting %s at %s ===\n' "$name" "$(date -Iseconds)"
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
                printf '=== %s: %s (exit %s, %ss) ===\n' "$name" "$status" "$code" "$elapsed"
                write_row "$model" "$p" "$dualport" "$pipelining" "$status" "$code" "$elapsed" "${log##*/}"
            done
        done
    done
done

printf '=== Finished at %s: %s passed, %s failed, %s skipped ===\n' "$(date -Iseconds)" "$passed" "$failed" "$skipped"
(( failed == 0 && passed > 0 ))
