# Everything that costs money while it runs. Created for a test session, destroyed the same day.
# The resource group, the deploy identity and its rights come from infra/terraform/foundation.

data "azurerm_client_config" "current" {}

data "azurerm_resource_group" "main" {
  name = "flashseat"
}

locals {
  tags     = { project = "flash-seat-engine", managed_by = "terraform" }
  location = data.azurerm_resource_group.main.location

  # Same rule as in infra/terraform/foundation, so the registry keeps its name across sessions.
  registry_name = "flashseat${substr(sha1(var.subscription_id), 0, 8)}"
}

resource "azurerm_virtual_network" "main" {
  name                = "flashseat-vnet"
  resource_group_name = data.azurerm_resource_group.main.name
  location            = local.location
  address_space       = ["10.10.0.0/16"]
  tags                = local.tags
}

# Only nodes take addresses here: with Azure CNI Overlay, pods get theirs from a separate private range.
resource "azurerm_subnet" "nodes" {
  name                 = "nodes"
  resource_group_name  = data.azurerm_resource_group.main.name
  virtual_network_name = azurerm_virtual_network.main.name
  address_prefixes     = ["10.10.0.0/22"]
}

resource "azurerm_container_registry" "main" {
  name                = local.registry_name
  resource_group_name = data.azurerm_resource_group.main.name
  location            = local.location
  sku                 = "Basic"
  admin_enabled       = false
  tags                = local.tags
}

resource "azurerm_kubernetes_cluster" "main" {
  name                = "flashseat-aks"
  resource_group_name = data.azurerm_resource_group.main.name
  location            = local.location
  node_resource_group = "flashseat-nodes"
  dns_prefix          = "flashseat"
  kubernetes_version  = var.kubernetes_version
  sku_tier            = "Free"

  default_node_pool {
    name                 = "system"
    vm_size              = var.node_vm_size
    vnet_subnet_id       = azurerm_subnet.nodes.id
    auto_scaling_enabled = true
    min_count            = var.min_nodes
    max_count            = var.max_nodes
    os_disk_size_gb      = 64

    # AKS reserves memory per possible pod; 40 instead of 250 leaves about 1 GiB more per node for us.
    max_pods = 40

    # AKS's own default, written out so that every plan does not try to remove it.
    upgrade_settings {
      max_surge = "10%"
    }
  }

  # Nodes come only from the pool above, scaled by the cluster autoscaler (no node auto-provisioning).
  node_provisioning_profile {
    mode = "Manual"
  }

  auto_scaler_profile {
    scale_down_unneeded        = "5m"
    scale_down_delay_after_add = "5m"
  }

  identity {
    type = "SystemAssigned"
  }

  # People and the deploy workflow log in with Entra ID; permissions are Azure role assignments.
  local_account_disabled            = true
  role_based_access_control_enabled = true
  azure_active_directory_role_based_access_control {
    azure_rbac_enabled = true
    tenant_id          = data.azurerm_client_config.current.tenant_id
  }

  oidc_issuer_enabled       = true
  workload_identity_enabled = true

  # KEDA as a managed add-on: it scales the ticket worker on Kafka lag and the services on the sale calendar.
  workload_autoscaler_profile {
    keda_enabled = true
  }

  # Outbound traffic leaves through the cluster's load balancer, so no NAT gateway is billed.
  network_profile {
    network_plugin      = "azure"
    network_plugin_mode = "overlay"
    load_balancer_sku   = "standard"
    outbound_type       = "loadBalancer"
    pod_cidr            = "10.244.0.0/16"
    service_cidr        = "10.20.0.0/16"
    dns_service_ip      = "10.20.0.10"
  }

  tags = local.tags
}

resource "azurerm_role_assignment" "cluster_network" {
  scope                = azurerm_subnet.nodes.id
  role_definition_name = "Network Contributor"
  principal_id         = azurerm_kubernetes_cluster.main.identity[0].principal_id
}

# Nodes pull images with their own identity, so the cluster holds no registry password.
resource "azurerm_role_assignment" "nodes_pull_images" {
  scope                            = azurerm_container_registry.main.id
  role_definition_name             = "AcrPull"
  principal_id                     = azurerm_kubernetes_cluster.main.kubelet_identity[0].object_id
  skip_service_principal_aad_check = true
}
