output "connect_kubectl" {
  value = "az aks get-credentials --resource-group ${data.azurerm_resource_group.main.name} --name ${azurerm_kubernetes_cluster.main.name} && kubelogin convert-kubeconfig -l azurecli"
}

output "registry" {
  value = azurerm_container_registry.main.login_server
}

output "loadtest_storage_account" {
  value = azurerm_storage_account.loadtest.name
}
