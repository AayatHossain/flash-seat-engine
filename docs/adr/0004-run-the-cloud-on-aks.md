# 0004: Run the cloud deployment on Azure Kubernetes Service, created per test session

- Status: accepted
- Date: 2026-12-08

## Context

The system already runs on Kubernetes locally (kind), with the same Helm chart we want in the cloud. The plan was AWS EKS, but opening an AWS account needs a payment card for verification, which this project does not have. Azure for Students gives USD 100 of credit with no card, and Kubernetes, the chart and the operators do not depend on the cloud.

The student subscription has hard limits: 6 vCPUs per region, only burstable B-series machines, and five allowed regions (of which only India South Central offers every small B-series size). The credit cannot be refilled, so the cluster must not run when nobody is testing.

## Decision

- **AKS on the Free tier** (no charge for the control plane), in India South Central.
- **One node pool of Standard_B2as_v2** (2 vCPUs, 8 GiB) with the **cluster autoscaler from 2 to 3 nodes**, which is the whole quota. Pods that do not fit wait for a new node, which is the delay pre-scaling from the sale calendar exists to hide.
- **Two Terraform stacks.** `foundation` is applied once and holds what costs nothing to keep: the resource group, remote state, the deploy identity and its rights, and a budget alert. `cluster` holds everything that costs money and is destroyed at the end of each session.
- **Remote state** in a blob container with locking and versioning, reachable only through Entra ID (shared keys are disabled).
- **No stored credentials anywhere.** People and the deploy workflow log in with Entra ID, and the cluster's local accounts are disabled; permissions are Azure role assignments. GitHub Actions logs in through a federated identity that trusts only this repository's `aks` environment. Nodes pull images from the registry with their own managed identity.
- **Azure CNI Overlay** networking, and outbound traffic through the cluster's load balancer instead of a NAT gateway.
- **KEDA as the managed AKS add-on**; metrics-server is built into AKS. CloudNativePG and Envoy Gateway are installed by `deploy/aks/deploy.sh`, as on kind.
- **Random secrets.** With a public address, the chart generates every password and signing key on first install and keeps them on upgrade, instead of using the development values.
- **Deploys are started by hand** (`workflow_dispatch`), because the cluster only exists during a session. Every push still checks the Terraform (`fmt`, `validate`) and lints the chart with both value sets.

## Consequences

- A test day costs a few dollars instead of a monthly bill. Creating the cluster takes about 10 minutes, and the deploy workflow takes another 10.
- The cluster is small. Results are reported for this size, and CPU requests are lowered for AKS (`values-aks.yaml`) so the most pods the autoscalers can ask for still fit.
- B-series CPUs are burstable. Long runs at full CPU would slow the nodes down to their baseline, so load tests stay short and their write-ups mention it.
- A node upgrade needs a spare node, which the quota does not leave. The cluster lives for hours, so upgrades are not planned.
- Kafka stays a single plain pod rather than a Strimzi-managed cluster of three brokers: three brokers do not fit in 6 vCPUs beside everything else. Its data is on a persistent volume, so unread events survive a restart or a move to another node. This matters because the outbox marks an event sent as soon as Kafka has it; until 2026-12-09 the chart kept Kafka's data inside the container, and a deleted pod lost those events for good. Losing the disk itself would still lose them: that is the price of one broker.
  **Correction (2026-12-17):** the disk was mounted one level above Kafka's data folder, and the image's own volume for that folder hid it, so the data was still not on the disk. The kafka-crash test on AKS lost 39 tickets this way. Since `02298e9` the disk is mounted on the data folder itself, and the same test loses none.
- Moving to AWS would change only the infrastructure layer: EKS instead of AKS, ECR instead of ACR, an IAM role trusted by GitHub's OIDC instead of the federated identity, and an S3 bucket for state. The Helm chart and the deploy script stay the same.
