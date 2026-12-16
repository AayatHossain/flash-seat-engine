# The load generator runs k6 in Azure Container Instances, next to the cluster but outside it,
# so the test never takes CPU from the pods it measures. k6 writes every request to this file share.

resource "azurerm_storage_account" "loadtest" {
  name                     = "flashseatlt${substr(sha1(var.subscription_id), 0, 8)}"
  resource_group_name      = data.azurerm_resource_group.main.name
  location                 = local.location
  account_tier             = "Standard"
  account_replication_type = "LRS"
  min_tls_version          = "TLS1_2"

  # Container Instances can only mount a file share with the account key.
  # It holds test results only and is destroyed with the rest of the session.
  shared_access_key_enabled = true

  tags = local.tags
}

resource "azurerm_storage_share" "results" {
  name               = "loadtest-results"
  storage_account_id = azurerm_storage_account.loadtest.id
  quota              = 5
}
