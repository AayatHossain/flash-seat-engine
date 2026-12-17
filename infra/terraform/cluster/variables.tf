variable "subscription_id" {
  type = string
}

variable "kubernetes_version" {
  type    = string
  default = "1.36"
}

variable "node_vm_size" {
  description = "2 vCPUs and 8 GiB, burstable."
  type        = string
  default     = "Standard_B2as_v2"
}

variable "min_nodes" {
  description = "Set it to max_nodes for measurement sessions, so the cluster autoscaler cannot remove a node mid-test."
  type        = number
  default     = 2
}

variable "max_nodes" {
  description = "The subscription's quota is 6 vCPUs per region: three 2-vCPU nodes."
  type        = number
  default     = 3
}
