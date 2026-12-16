#!/bin/sh
# Runs a k6 script in Azure Container Instances, in the cluster's region but outside the cluster,
# so the load generator never competes with the pods it measures. Same arguments as run.sh.
# Results (the summary JSON and any K6_OUT file under /results) land in loadtest/results/.
# Usage: loadtest/run-aci.sh spike.js BASE_URL=http://<gateway ip> EVENT_ID=<id> SEATS=20000 RESULT_NAME=spike-1
# Needs: az logged in, kubectl pointed at the AKS cluster, the cluster stack applied (for the results share).
set -eu
cd "$(dirname "$0")"
SCRIPT=${1:?usage: run-aci.sh <script.js> [NAME=value ...]}
shift

AZ=${AZ:-az}
GROUP=flashseat
LOCATION=$($AZ group show -n "$GROUP" --query location -o tsv | tr -d '\r')
ACCOUNT=$($AZ storage account list -g "$GROUP" --query "[?starts_with(name, 'flashseatlt')].name | [0]" -o tsv | tr -d '\r')
KEY=$($AZ storage account keys list -g "$GROUP" -n "$ACCOUNT" --query "[0].value" -o tsv | tr -d '\r')
SHARE=loadtest-results
NAME="k6-$(date +%H%M%S)"
# The deployed services check the payment webhook against a generated secret; k6 has to sign with the same one.
WEBHOOK_SECRET=$(kubectl get secret app-secrets -o jsonpath='{.data.payment-webhook-secret}' | base64 -d)

SPEC=$(mktemp -d)/k6.yaml
trap 'rm -rf "$(dirname "$SPEC")"' EXIT

{
    echo "apiVersion: 2023-05-01"
    echo "type: Microsoft.ContainerInstance/containerGroups"
    echo "name: $NAME"
    echo "location: $LOCATION"
    echo "properties:"
    echo "  osType: Linux"
    echo "  restartPolicy: Never"
    echo "  containers:"
    echo "  - name: k6"
    echo "    properties:"
    echo "      image: grafana/k6:2.4.0"
    echo "      command: [k6, run, --quiet, /scripts/$SCRIPT]"
    echo "      resources: {requests: {cpu: 4, memoryInGB: 8}}"
    echo "      environmentVariables:"
    echo "      - {name: WEBHOOK_SECRET, secureValue: '$WEBHOOK_SECRET'}"
    for pair in "$@"; do
        echo "      - {name: '${pair%%=*}', value: '${pair#*=}'}"
    done
    echo "      volumeMounts:"
    echo "      - {name: scripts, mountPath: /scripts, readOnly: true}"
    echo "      - {name: results, mountPath: /results}"
    echo "  volumes:"
    echo "  - name: scripts"
    echo "    secret:"
    # Every script goes in, so imports such as ./lib.js resolve.
    for file in *.js; do
        echo "      $file: $(base64 -w0 "$file")"
    done
    echo "  - name: results"
    echo "    azureFile: {shareName: $SHARE, storageAccountName: $ACCOUNT, storageAccountKey: '$KEY'}"
} > "$SPEC"

$AZ container create -g "$GROUP" --file "$SPEC" --only-show-errors -o none
echo "k6 started in Container Instances as $NAME" >&2

state=""
until [ "$state" = "Terminated" ]; do
    sleep 10
    state=$($AZ container show -g "$GROUP" -n "$NAME" --query "containers[0].instanceView.currentState.state" -o tsv | tr -d '\r')
done

$AZ container logs -g "$GROUP" -n "$NAME"
exit_code=$($AZ container show -g "$GROUP" -n "$NAME" --query "containers[0].instanceView.currentState.exitCode" -o tsv | tr -d '\r')

mkdir -p results
for file in $($AZ storage file list --account-name "$ACCOUNT" --account-key "$KEY" -s "$SHARE" --query "[].name" -o tsv | tr -d '\r'); do
    $AZ storage file download --account-name "$ACCOUNT" --account-key "$KEY" -s "$SHARE" -p "$file" --dest "results/$file" --only-show-errors -o none
    $AZ storage file delete --account-name "$ACCOUNT" --account-key "$KEY" -s "$SHARE" -p "$file" -o none
done

$AZ container delete -g "$GROUP" -n "$NAME" --yes -o none
exit "$exit_code"
