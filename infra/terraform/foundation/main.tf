# Applied once per subscription, before infra/terraform/cluster. Everything here outlives the cluster
# and costs at most a few cents a month: the resource group, the blob container that keeps the cluster's
# Terraform state, the identity the deploy workflow logs in as, and a monthly budget alert.

terraform {
  required_version = ">= 1.14"

  required_providers {
    azurerm = {
      source  = "hashicorp/azurerm"
      version = "~> 5.16"
    }
  }
}

provider "azurerm" {
  features {}
  subscription_id = var.subscription_id
}

variable "subscription_id" {
  type = string
}

variable "location" {
  description = "Azure for Students allows only a few regions; this one offers every small B-series size."
  type        = string
  default     = "indiasouthcentral"
}

variable "github_repository" {
  description = "The repository whose deploy workflow may log in to Azure, as GitHub names it in the token: owner@owner_id/name@repo_id."
  type        = string
  # GitHub puts the numeric ids in the token subject, so a renamed or re-created repository cannot reuse this login.
  default = "AayatHossain@174544142/flash-seat-engine@1472229774"
}

variable "budget_email" {
  description = "Where the budget alerts are sent."
  type        = string
}

variable "monthly_budget_usd" {
  type    = number
  default = 10
}

data "azurerm_client_config" "current" {}

locals {
  tags = { project = "flash-seat-engine", managed_by = "terraform" }

  # Storage account and registry names are global. Deriving them from the subscription keeps them
  # unique and the same in every session. infra/terraform/cluster uses the same rule for the registry.
  name_suffix = substr(sha1(var.subscription_id), 0, 8)
}

resource "azurerm_resource_group" "main" {
  name     = "flashseat"
  location = var.location
  tags     = local.tags
}

# --- Terraform state -------------------------------------------------------------------------------

resource "azurerm_storage_account" "state" {
  name                     = "flashseattf${local.name_suffix}"
  resource_group_name      = azurerm_resource_group.main.name
  location                 = azurerm_resource_group.main.location
  account_tier             = "Standard"
  account_replication_type = "LRS"
  min_tls_version          = "TLS1_2"

  # Only Entra ID logins can read the state: no account keys to leak.
  shared_access_key_enabled       = false
  allow_nested_items_to_be_public = false

  blob_properties {
    versioning_enabled = true
  }

  tags = local.tags
}

resource "azurerm_storage_container" "state" {
  name               = "tfstate"
  storage_account_id = azurerm_storage_account.state.id
}

resource "azurerm_role_assignment" "me_state_writer" {
  scope                = azurerm_storage_account.state.id
  role_definition_name = "Storage Blob Data Contributor"
  principal_id         = data.azurerm_client_config.current.object_id
}

# --- Who may run the cluster ------------------------------------------------------------------------
# Granted on the resource group, so the rights apply to every cluster and registry created in it.

resource "azurerm_role_assignment" "me_cluster_admin" {
  scope                = azurerm_resource_group.main.id
  role_definition_name = "Azure Kubernetes Service RBAC Cluster Admin"
  principal_id         = data.azurerm_client_config.current.object_id
}

# The deploy workflow logs in without any stored secret: GitHub signs a short-lived token for the
# "aks" environment of this repository, and Azure trusts that token for this identity only.
resource "azurerm_user_assigned_identity" "github_deploy" {
  name                = "flashseat-github-deploy"
  resource_group_name = azurerm_resource_group.main.name
  location            = azurerm_resource_group.main.location
  tags                = local.tags
}

resource "azurerm_federated_identity_credential" "github_deploy" {
  name                      = "github-aks-environment"
  user_assigned_identity_id = azurerm_user_assigned_identity.github_deploy.id
  issuer                    = "https://token.actions.githubusercontent.com"
  subject                   = "repo:${var.github_repository}:environment:aks"
  audience                  = ["api://AzureADTokenExchange"]
}

resource "azurerm_role_assignment" "github_push_images" {
  scope                = azurerm_resource_group.main.id
  role_definition_name = "AcrPush"
  principal_id         = azurerm_user_assigned_identity.github_deploy.principal_id
}

resource "azurerm_role_assignment" "github_get_credentials" {
  scope                = azurerm_resource_group.main.id
  role_definition_name = "Azure Kubernetes Service Cluster User Role"
  principal_id         = azurerm_user_assigned_identity.github_deploy.principal_id
}

# Cluster admin because the deploy also installs the operators, which add cluster-wide resources.
resource "azurerm_role_assignment" "github_cluster_admin" {
  scope                = azurerm_resource_group.main.id
  role_definition_name = "Azure Kubernetes Service RBAC Cluster Admin"
  principal_id         = azurerm_user_assigned_identity.github_deploy.principal_id
}

# --- Cost guard -------------------------------------------------------------------------------------

resource "azurerm_consumption_budget_subscription" "monthly" {
  name            = "flashseat-monthly"
  subscription_id = "/subscriptions/${var.subscription_id}"
  amount          = var.monthly_budget_usd
  time_grain      = "Monthly"

  time_period {
    start_date = formatdate("YYYY-MM-01'T'00:00:00Z", timestamp())
  }

  notification {
    threshold      = 50
    operator       = "GreaterThan"
    contact_emails = [var.budget_email]
  }

  notification {
    threshold      = 90
    operator       = "GreaterThan"
    threshold_type = "Forecasted"
    contact_emails = [var.budget_email]
  }

  lifecycle {
    ignore_changes = [time_period]
  }
}

# --- Outputs ----------------------------------------------------------------------------------------

output "backend_config" {
  description = "Save as infra/terraform/cluster/backend.hcl."
  value       = <<-EOT
    resource_group_name  = "${azurerm_resource_group.main.name}"
    storage_account_name = "${azurerm_storage_account.state.name}"
    container_name       = "${azurerm_storage_container.state.name}"
    key                  = "cluster.tfstate"
    use_azuread_auth     = true
  EOT
}

output "github_variables" {
  description = "Repository variables for the deploy workflow (Settings > Secrets and variables > Actions > Variables). None of them is secret."
  value = {
    AZURE_CLIENT_ID       = azurerm_user_assigned_identity.github_deploy.client_id
    AZURE_TENANT_ID       = data.azurerm_client_config.current.tenant_id
    AZURE_SUBSCRIPTION_ID = var.subscription_id
    AKS_RESOURCE_GROUP    = azurerm_resource_group.main.name
    AKS_CLUSTER           = "flashseat-aks"
    ACR_NAME              = "flashseat${local.name_suffix}"
  }
}
