#!/usr/bin/env bash

models=(simple_mnist mnist mlp denoising_cnn gan small_resnet)
parallelisms=(2 4 8 16 32)

LOG_DIR="logs/sweep_$(date +%Y%m%d_%H%M%S)"
mkdir -p "$LOG_DIR"

SUMMARY="$LOG_DIR/summary.log"

for model in "${models[@]}"; do
    for p in "${parallelisms[@]}"; do
        name="${model}_p${p}_dual_pipeline"
        start=$SECONDS

        echo "=== Starting $name at $(date) ===" | tee -a "$SUMMARY"

        if make fpga-build \
            MODEL="$model" \
            PARALLELISM="$p" \
            DUALPORT=true \
            PIPELINING=1 \
            > "$LOG_DIR/${name}.log" 2>&1; then

            status="PASSED"
        else
            status="FAILED"
        fi

        elapsed=$((SECONDS - start))

        echo "=== $name: $status (${elapsed}s) ===" | tee -a "$SUMMARY"
    done
    echo ""
done

echo "=== All builds finished at $(date) ===" | tee -a "$SUMMARY"