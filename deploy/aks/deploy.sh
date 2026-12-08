#!/bin/sh
# Deploys the system to the cluster kubectl points at: the AKS cluster from infra/terraform/cluster.
# The images must already be in the registry (.github/workflows/deploy-aks.yml builds and pushes them).
# Usage: deploy/aks/deploy.sh <image repository> <image tag>
set -eu
cd "$(dirname "$0")/../.."
REPOSITORY=${1:?usage: deploy.sh <image repository> <image tag>}
TAG=${2:?usage: deploy.sh <image repository> <image tag>}

# The same operators as on kind (deploy/kind/up.sh). AKS already runs metrics-server, and KEDA is an add-on.
helm repo add cnpg https://cloudnative-pg.github.io/charts --force-update > /dev/null
helm upgrade --install cnpg cnpg/cloudnative-pg --version 0.29.2 \
    --namespace cnpg-system --create-namespace --wait
helm upgrade --install eg oci://docker.io/envoyproxy/gateway-helm --version v1.10.0 \
    --namespace envoy-gateway-system --create-namespace --wait

helm upgrade --install flash-seat deploy/helm/flash-seat --reset-values --wait --timeout 15m \
    -f deploy/helm/flash-seat/values-aks.yaml \
    --set image.repository="$REPOSITORY" --set image.tag="$TAG"
