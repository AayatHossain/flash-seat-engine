# Running on Azure (AKS)

The cloud setup is split in two Terraform stacks, so that a test session can create and destroy
everything that costs money without touching what must survive between sessions.

| Stack | What it creates | Lifetime | Cost |
|---|---|---|---|
| `terraform/foundation` | Resource group, Terraform state storage, the deploy workflow's identity and rights, a monthly budget alert | Created once | A few cents a month |
| `terraform/cluster` | Virtual network, container registry, AKS cluster (2 to 3 nodes) | One test session | About $0.2 to $0.45 an hour (estimate below) |

Tools: Azure CLI, Terraform 1.14 or newer, kubectl, helm and kubelogin. Log in first with `az login`.

## Once: the foundation

```sh
cd infra/terraform/foundation
cp terraform.tfvars.example terraform.tfvars        # subscription id and an email for budget alerts
terraform init
terraform apply
terraform output -raw backend_config > ../cluster/backend.hcl
terraform output github_variables
```

Add each of the `github_variables` to the repository under **Settings > Secrets and variables > Actions >
Variables**. None of them is secret: the deploy workflow logs in with a short-lived GitHub token that
Azure trusts for the `aks` environment of this repository only.

This stack keeps its own state in `foundation/terraform.tfstate` (git-ignored). Keep that file.

## Each test session

```sh
cd infra/terraform/cluster
cp terraform.tfvars.example terraform.tfvars        # first time only
terraform init -backend-config=backend.hcl
terraform apply                                     # about 10 minutes
# For a measurement session, pin the node count so no node is removed in the middle of a test:
# terraform apply -var min_nodes=3
```

1. Deploy: **Actions > Deploy to AKS > Run workflow**. It builds the four images, pushes them to the
   registry, installs the operators and the chart, and runs `deploy/aks/smoke-test.sh`.
2. Connect kubectl: run the command printed by `terraform output -raw connect_kubectl`.
3. Measure (k6 runs in Azure Container Instances, outside the cluster; `AZ` names the Azure CLI if it is
   not on the path as `az`):
   - `deploy/aks/spike-experiment.sh <fixed|reactive|prescaled> <run name> [peak]`: one autoscaling run,
     results in `loadtest/results/spike-<run name>-*`. Needs the node count pinned (above).
   - `deploy/aks/failure-test.sh [scenario ...]`: kills one part of the system in the middle of a sale, then
     audits the result.
4. Pause without losing anything: `az aks stop -g flashseat -n flashseat-aks` stops the node billing;
   `az aks start` brings it back.
5. Finish: `terraform destroy`, then check that only the foundation is left:
   `az resource list -g flashseat -o table` and `az group list -o table` (no `flashseat-nodes`).

## Cost estimate

Azure has not published prices for India South Central yet, so this uses the nearby India regions
(December 2026, Linux, pay-as-you-go). The real cost of each session is recorded in `loadtest/RESULTS.md`.

| Item | Per hour |
|---|---|
| Node, Standard_B2as_v2 (2 vCPUs, 8 GiB), 2 to 3 of them | $0.049 (Central India) to $0.115 (South India) each |
| AKS control plane, Free tier | $0 |
| Load balancer and two public IPs | about $0.035 |
| Node disks (64 GiB each) | about $0.015 each |
| Container registry, Basic | about $0.007 |
| k6 in Container Instances (4 vCPUs, 8 GiB), only while a test runs | about $0.20 |

## Limits of the student subscription

Azure for Students allows 6 vCPUs per region, only B-series machines and five regions. The cluster is
sized to that: at most three 2-vCPU nodes, which is also why node upgrades are not planned (an upgrade
needs a spare node). B-series machines are burstable: after a long stretch at full CPU they slow down
to a baseline until they earn credits again, so load tests are kept short.
