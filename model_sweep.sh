#!/usr/bin/env bash

# Build configurations
models=(simple_mnist mnist mlp denoising_cnn gan small_resnet)
parallelisms=(1 2 4 8 16 32)
pipelining=1
dualport=true

# Logging
LOG_DIR="logs/sweep_$(date +%Y%m%d_%H%M%S)_dualport${dualport}_pipeline${pipelining}"
mkdir -p "$LOG_DIR"

SUMMARY="$LOG_DIR/summary.log"

# Build sweep
for model in "${models[@]}"; do
    for p in "${parallelisms[@]}"; do
        name="${model}_p${p}_dualport${dualport}_pipeline${pipelining}"
        start=$SECONDS

        echo "=== Starting $name at $(date) ===" | tee -a "$SUMMARY"

        if make fpga-build \
            MODEL="$model" \
            PARALLELISM="$p" \
            DUALPORT="$dualport" \
            PIPELINING="$pipelining" \
            > "$LOG_DIR/${name}.log" 2>&1; then

            status="PASSED"
        else
            status="FAILED"
        fi

        elapsed=$((SECONDS - start))

        echo "=== $name: $status (${elapsed}s) ===" | tee -a "$SUMMARY"
    done
    echo "" | tee -a "$SUMMARY"
done

echo "=== All builds finished at $(date) ===" | tee -a "$SUMMARY"
