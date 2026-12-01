#!/bin/sh
# Runs the whole system on a local Kubernetes cluster (kind). Needs Docker, kind, kubectl and helm.
# Safe to run again: it creates only what is missing and rolls the services onto freshly built images.
# Afterwards the gateway answers on http://127.0.0.1:9080 (use 127.0.0.1: "localhost" tries IPv6 first on Windows).
set -eu
cd "$(dirname "$0")/../.."
CLUSTER=flash-seat
SERVICES="inventory order worker auditor"

kind get clusters | grep -qx "$CLUSTER" || kind create cluster --config deploy/kind/cluster.yaml --wait 180s

# Operators: CloudNativePG runs Postgres (primary, replica, failover, PgBouncer); Envoy Gateway runs the entrance.
helm repo add cnpg https://cloudnative-pg.github.io/charts --force-update > /dev/null
helm upgrade --install cnpg cnpg/cloudnative-pg --version 0.29.2 \
    --namespace cnpg-system --create-namespace --wait
helm upgrade --install eg oci://docker.io/envoyproxy/gateway-helm --version v1.10.0 \
    --namespace envoy-gateway-system --create-namespace --wait

# kind cannot pull our local images from a registry, so they are copied into the cluster node.
docker compose --profile apps build $SERVICES
for service in $SERVICES; do
    kind load docker-image "flash-seat/$service:local" --name "$CLUSTER"
done

helm upgrade --install flash-seat deploy/helm/flash-seat --wait --timeout 10m
# The image tag stays "local", so restart the services to pick up images that were just rebuilt.
kubectl rollout restart deployment $SERVICES
kubectl rollout status deployment $SERVICES --timeout 5m 2>/dev/null || kubectl get pods

echo "Ready: http://127.0.0.1:9080"
