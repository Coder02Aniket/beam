terraform {
  required_version = ">= 1.6.0"

  required_providers {
    azurerm = {
      source  = "hashicorp/azurerm"
      version = "~> 4.81.0"
    }
    random = {
      source  = "hashicorp/random"
      version = "~> 3.6"
    }
  }
}

provider "azurerm" {
  features {}
}

variable "location" {
  description = "Azure region for all resources."
  type        = string
  default     = "eastasia"
}

variable "name_prefix" {
  description = "Short lowercase prefix used in resource names."
  type        = string
  default     = "beam"

  validation {
    condition     = can(regex("^[a-z][a-z0-9]{1,10}$", var.name_prefix))
    error_message = "name_prefix must be 2-11 lowercase letters or digits and start with a letter."
  }
}

variable "ssh_public_key" {
  description = "OpenSSH public key for the VM administrator (for example the contents of ~/.ssh/id_ed25519.pub)."
  type        = string

  validation {
    condition     = length(trimspace(var.ssh_public_key)) > 0
    error_message = "ssh_public_key must not be empty."
  }
}

variable "admin_source_cidr" {
  description = "CIDR allowed to reach SSH (port 22), for example 203.0.113.10/32. Do not use 0.0.0.0/0 unless you really mean it."
  type        = string

  validation {
    condition     = can(cidrhost(var.admin_source_cidr, 0))
    error_message = "admin_source_cidr must be a valid IPv4 or IPv6 CIDR block."
  }
}

variable "domain_name" {
  description = "Optional custom DNS name that will point at the public IP (for example beam.example.com). Takes precedence over public_ip_dns_label for the Nginx server_name."
  type        = string
  default     = ""

  validation {
    condition = var.domain_name == "" || can(regex(
      "^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$",
      lower(trimspace(var.domain_name))
    ))
    error_message = "domain_name must be empty or a lowercase DNS name such as beam.example.com."
  }
}

variable "public_ip_dns_label" {
  description = "Optional DNS label for the public IP, producing <label>.<location>.cloudapp.azure.com. Leave empty to disable the free Azure hostname."
  type        = string
  default     = "tekina-share"

  validation {
    condition     = var.public_ip_dns_label == "" || can(regex("^[a-z0-9][a-z0-9-]{1,61}[a-z0-9]$", var.public_ip_dns_label))
    error_message = "public_ip_dns_label must be empty or 3-63 lowercase letters, digits, or hyphens, starting and ending with a letter or digit."
  }
}

variable "vm_size" {
  description = "Azure VM size. Standard_B2s (2 vCPU, 4 GB) is a sensible start for Java plus relay uploads."
  type        = string
  default     = "Standard_B2s"
}

variable "vm_disk_size_gb" {
  description = "OS/relay disk size in GB. Relay files live in /var/lib/beam/files on this disk."
  type        = number
  default     = 64

  validation {
    condition     = var.vm_disk_size_gb >= 32
    error_message = "vm_disk_size_gb must be at least 32."
  }
}

variable "vm_admin_username" {
  description = "SSH administrator username on the VM."
  type        = string
  default     = "beamadmin"

  validation {
    condition     = can(regex("^[a-z][a-z0-9_-]{2,31}$", var.vm_admin_username))
    error_message = "vm_admin_username must be 3-32 lowercase letters, digits, underscores or hyphens."
  }
}

variable "vnet_address_space" {
  description = "Address space of the dedicated Beam virtual network."
  type        = string
  default     = "10.30.0.0/16"

  validation {
    condition     = can(cidrhost(var.vnet_address_space, 0))
    error_message = "vnet_address_space must be a valid CIDR block."
  }
}

variable "vm_subnet_prefix" {
  description = "Subnet for the Beam VM."
  type        = string
  default     = "10.30.1.0/24"

  validation {
    condition     = can(cidrhost(var.vm_subnet_prefix, 0))
    error_message = "vm_subnet_prefix must be a valid CIDR block."
  }
}

variable "transfer_ttl" {
  description = "Relay transfer lifetime (Spring Duration syntax)."
  type        = string
  default     = "24h"

  validation {
    condition     = can(regex("^[0-9]+(ns|us|ms|s|m|h|d)$", var.transfer_ttl))
    error_message = "transfer_ttl must be a Spring duration such as 24h or 30m."
  }
}

variable "max_file_size" {
  description = "Maximum relay file size (Spring DataSize syntax). Nginx is configured for 2050 MB."
  type        = string
  default     = "2GB"

  validation {
    condition     = can(regex("(?i)^[0-9]+(B|KB|MB|GB|TB)$", var.max_file_size))
    error_message = "max_file_size must be a DataSize such as 2GB or 500MB."
  }
}

variable "ipv4_prefix_length" {
  description = "IPv4 prefix used to group nearby clients (24 means a typical home Wi-Fi /24)."
  type        = number
  default     = 24

  validation {
    condition     = var.ipv4_prefix_length >= 0 && var.ipv4_prefix_length <= 32
    error_message = "ipv4_prefix_length must be between 0 and 32."
  }
}

variable "ipv6_prefix_length" {
  description = "IPv6 prefix used to group nearby clients."
  type        = number
  default     = 64

  validation {
    condition     = var.ipv6_prefix_length >= 0 && var.ipv6_prefix_length <= 128
    error_message = "ipv6_prefix_length must be between 0 and 128."
  }
}

variable "tags" {
  description = "Additional tags applied to resources."
  type        = map(string)
  default     = {}
}

variable "acr_resource_group_name" {
  description = "Resource group containing the existing Azure Container Registry that holds the Beam image."
  type        = string
  default     = "rg-khub"
}

variable "acr_name" {
  description = "Name of the existing Azure Container Registry (without .azurecr.io)."
  type        = string
  default     = "aniketapps"

  validation {
    condition     = can(regex("^[a-zA-Z0-9]{5,50}$", var.acr_name))
    error_message = "acr_name must be 5-50 letters and digits."
  }
}

variable "container_image_repository" {
  description = "ACR repository that holds the Beam container image."
  type        = string
  default     = "beam-app"

  validation {
    condition     = can(regex("^[a-z0-9]+([._-][a-z0-9]+)*$", var.container_image_repository))
    error_message = "container_image_repository must be a valid lowercase ACR repository name."
  }
}

variable "container_image_tag" {
  description = "Tag of the Beam image to run from ACR. Push a new image with the same tag and restart beam.service on the VM to update an existing deployment."
  type        = string
  default     = "1.00"

  validation {
    condition     = can(regex("^[A-Za-z0-9_][A-Za-z0-9._-]{0,127}$", var.container_image_tag))
    error_message = "container_image_tag must be a valid container image tag."
  }
}

# ---------------------------------------------------------------------------
# Beam is stateful: presence and WebRTC signalling live in memory, while the
# H2 database and relay files live on local disk. It therefore runs as ONE
# container on ONE VM and is not horizontally scalable. The VM pulls the Beam
# image from ACR with its system-assigned managed identity.
# ---------------------------------------------------------------------------

resource "random_string" "suffix" {
  length  = 6
  upper   = false
  lower   = true
  numeric = true
  special = false
}

resource "random_password" "token_secret" {
  length  = 64
  special = false
}

data "azurerm_client_config" "current" {}

data "azurerm_container_registry" "beam" {
  name                = var.acr_name
  resource_group_name = var.acr_resource_group_name
}

locals {
  name_prefix     = "${var.name_prefix}-${random_string.suffix.result}"
  azure_hostname  = var.public_ip_dns_label != "" ? "${var.public_ip_dns_label}.${var.location}.cloudapp.azure.com" : ""
  server_name     = var.domain_name != "" ? lower(trimspace(var.domain_name)) : (local.azure_hostname != "" ? local.azure_hostname : "_")
  container_image = "${data.azurerm_container_registry.beam.login_server}/${var.container_image_repository}:${var.container_image_tag}"
  tags = merge(
    {
      application = "beam"
      managed_by  = "terraform"
    },
    var.tags,
  )

  cloud_init = <<-CLOUD_INIT
    #cloud-config
    timezone: UTC
    package_update: true
    package_upgrade: false
    packages:
      - docker.io
      - nginx
      - certbot
      - python3-certbot-nginx
      - curl
      - ca-certificates
      - python3

    write_files:
      - path: /etc/beam/beam.env
        owner: root:root
        permissions: "0600"
        content: |
          PORT=8080
          APP_TOKEN_SECRET=${random_password.token_secret.result}
          APP_STORAGE_PATH=/app/data/files
          APP_TRUST_FORWARDED_HEADERS=true
          APP_TRANSFER_TTL=${var.transfer_ttl}
          APP_MAX_FILE_SIZE=${var.max_file_size}
          APP_NETWORK_IPV4_PREFIX_LENGTH=${var.ipv4_prefix_length}
          APP_NETWORK_IPV6_PREFIX_LENGTH=${var.ipv6_prefix_length}
          SERVER_FORWARD_HEADERS_STRATEGY=framework

      - path: /usr/local/bin/beam-acr-login
        owner: root:root
        permissions: "0755"
        content: |
          #!/usr/bin/env bash
          set -euo pipefail

          REGISTRY="${data.azurerm_container_registry.beam.login_server}"
          TENANT_ID="${data.azurerm_client_config.current.tenant_id}"

          for attempt in $(seq 1 20); do
            if AAD_TOKEN=$(curl -fsS --max-time 10 -H Metadata:true "http://169.254.169.254/metadata/identity/oauth2/token?api-version=2018-02-01&resource=https%3A%2F%2Fmanagement.azure.com%2F" | python3 -c 'import json, sys; print(json.load(sys.stdin)["access_token"])'); then
              if REFRESH_TOKEN=$(curl -fsS --max-time 20 -X POST "https://$REGISTRY/oauth2/exchange" -H "Content-Type: application/x-www-form-urlencoded" --data-urlencode "grant_type=access_token" --data-urlencode "service=$REGISTRY" --data-urlencode "tenant=$TENANT_ID" --data-urlencode "access_token=$AAD_TOKEN" | python3 -c 'import json, sys; print(json.load(sys.stdin)["refresh_token"])'); then
                if printf '%s' "$REFRESH_TOKEN" | docker login "$REGISTRY" --username "00000000-0000-0000-0000-000000000000" --password-stdin >/dev/null; then
                  exit 0
                fi
              fi
            fi
            echo "Beam ACR login attempt $attempt/20 failed; retrying in 15s" >&2
            sleep 15
          done

          echo "Beam ACR login failed after 20 attempts" >&2
          exit 1

      - path: /etc/systemd/system/beam.service
        owner: root:root
        permissions: "0644"
        content: |
          [Unit]
          Description=Beam device sharing (ACR container)
          Wants=network-online.target docker.service
          After=network-online.target docker.service
          Requires=docker.service

          [Service]
          Type=simple
          ExecStartPre=-/usr/bin/docker rm -f beam
          ExecStartPre=/usr/local/bin/beam-acr-login
          ExecStartPre=/usr/bin/docker pull ${local.container_image}
          ExecStart=/usr/bin/docker run --rm --name beam --pull=never --env-file /etc/beam/beam.env --publish 127.0.0.1:8080:8080 --volume /var/lib/beam:/app/data --log-driver json-file --log-opt max-size=10m --log-opt max-file=3 --security-opt no-new-privileges:true ${local.container_image}
          Restart=always
          RestartSec=15
          TimeoutStartSec=0
          TimeoutStopSec=45

          [Install]
          WantedBy=multi-user.target

      - path: /etc/nginx/conf.d/websocket-upgrade.conf
        owner: root:root
        permissions: "0644"
        content: |
          map $http_upgrade $connection_upgrade {
              default upgrade;
              ''      close;
          }

      - path: /etc/nginx/sites-available/beam
        owner: root:root
        permissions: "0644"
        content: |
          server {
              listen 80 default_server;
              listen [::]:80 default_server;
              server_name ${local.server_name};

              client_max_body_size 2050m;
              proxy_request_buffering off;
              proxy_buffering off;

              location / {
                  proxy_pass http://127.0.0.1:8080;
                  proxy_http_version 1.1;

                  proxy_set_header Host $host;
                  proxy_set_header X-Real-IP $remote_addr;
                  proxy_set_header X-Forwarded-For $remote_addr;
                  proxy_set_header X-Forwarded-Proto $scheme;
                  proxy_set_header Upgrade $http_upgrade;
                  proxy_set_header Connection $connection_upgrade;

                  proxy_read_timeout 3600s;
                  proxy_send_timeout 3600s;
              }
          }

    runcmd:
      - |
        set -eux
        install -d -o 10001 -g 10001 -m 0750 /var/lib/beam /var/lib/beam/files
        install -d -o root -g root -m 0750 /etc/beam
        chown root:root /etc/beam/beam.env
        chmod 0600 /etc/beam/beam.env
        rm -f /etc/nginx/sites-enabled/default
        ln -sfn /etc/nginx/sites-available/beam /etc/nginx/sites-enabled/beam
        nginx -t
        systemctl daemon-reload
        systemctl enable --now docker
        systemctl enable --now nginx
        systemctl reload nginx
        systemctl enable beam
        systemctl start beam || true
  CLOUD_INIT
}

resource "azurerm_resource_group" "beam" {
  name     = "rg-${local.name_prefix}"
  location = var.location
  tags     = local.tags
}

resource "azurerm_virtual_network" "beam" {
  name                = "vnet-${local.name_prefix}"
  location            = azurerm_resource_group.beam.location
  resource_group_name = azurerm_resource_group.beam.name
  address_space       = [var.vnet_address_space]
  tags                = local.tags
}

resource "azurerm_subnet" "vm" {
  name                 = "snet-${local.name_prefix}-vm"
  resource_group_name  = azurerm_resource_group.beam.name
  virtual_network_name = azurerm_virtual_network.beam.name
  address_prefixes     = [var.vm_subnet_prefix]
}

resource "azurerm_network_security_group" "vm" {
  name                = "nsg-${local.name_prefix}-vm"
  location            = azurerm_resource_group.beam.location
  resource_group_name = azurerm_resource_group.beam.name
  tags                = local.tags

  security_rule {
    name                       = "AllowHttpHttpsFromInternet"
    priority                   = 100
    direction                  = "Inbound"
    access                     = "Allow"
    protocol                   = "Tcp"
    source_port_range          = "*"
    destination_port_ranges    = ["80", "443"]
    source_address_prefix      = "Internet"
    destination_address_prefix = "*"
  }

  security_rule {
    name                       = "AllowSshFromAdminCidr"
    priority                   = 110
    direction                  = "Inbound"
    access                     = "Allow"
    protocol                   = "Tcp"
    source_port_range          = "*"
    destination_port_range     = "22"
    source_address_prefix      = var.admin_source_cidr
    destination_address_prefix = "*"
  }
}

resource "azurerm_subnet_network_security_group_association" "vm" {
  subnet_id                 = azurerm_subnet.vm.id
  network_security_group_id = azurerm_network_security_group.vm.id
}

resource "azurerm_public_ip" "beam" {
  name                = "pip-${local.name_prefix}"
  location            = azurerm_resource_group.beam.location
  resource_group_name = azurerm_resource_group.beam.name
  allocation_method   = "Static"
  sku                 = "Standard"
  domain_name_label   = var.public_ip_dns_label != "" ? var.public_ip_dns_label : null
  tags                = local.tags
}

resource "azurerm_network_interface" "beam" {
  name                = "nic-${local.name_prefix}"
  location            = azurerm_resource_group.beam.location
  resource_group_name = azurerm_resource_group.beam.name
  tags                = local.tags

  ip_configuration {
    name                          = "external"
    subnet_id                     = azurerm_subnet.vm.id
    private_ip_address_allocation = "Dynamic"
    public_ip_address_id          = azurerm_public_ip.beam.id
  }
}

resource "azurerm_linux_virtual_machine" "beam" {
  name                = "vm-${local.name_prefix}"
  resource_group_name = azurerm_resource_group.beam.name
  location            = azurerm_resource_group.beam.location
  size                = var.vm_size
  admin_username      = var.vm_admin_username
  tags                = local.tags

  identity {
    type = "SystemAssigned"
  }

  disable_password_authentication = true

  admin_ssh_key {
    username   = var.vm_admin_username
    public_key = trimspace(var.ssh_public_key)
  }

  network_interface_ids = [azurerm_network_interface.beam.id]

  os_disk {
    caching              = "ReadWrite"
    storage_account_type = "StandardSSD_LRS"
    disk_size_gb         = var.vm_disk_size_gb
  }

  source_image_reference {
    publisher = "Canonical"
    offer     = "ubuntu-24_04-lts"
    sku       = "server"
    version   = "latest"
  }

  custom_data = base64encode(local.cloud_init)

  lifecycle {
    # cloud-init runs only on first boot and embeds generated secrets. Ignoring
    # changes here prevents an apply from replacing the VM (and its relay disk).
    ignore_changes = [custom_data]
  }

  depends_on = [
    azurerm_subnet_network_security_group_association.vm,
  ]
}

resource "azurerm_role_assignment" "vm_acr_pull" {
  scope                            = data.azurerm_container_registry.beam.id
  role_definition_name             = "AcrPull"
  principal_id                     = azurerm_linux_virtual_machine.beam.identity[0].principal_id
  principal_type                   = "ServicePrincipal"
  skip_service_principal_aad_check = true
}

output "resource_group_name" {
  description = "Azure resource group holding the deployment."
  value       = azurerm_resource_group.beam.name
}

output "public_ip_address" {
  description = "Static public IPv4 address of the Beam VM. Point your DNS A record here before running certbot."
  value       = azurerm_public_ip.beam.ip_address
}

output "bootstrap_url" {
  description = "Plain HTTP URL that works immediately after the VM boots. Use HTTPS for PWA installability and WebRTC."
  value       = "http://${azurerm_public_ip.beam.ip_address}"
}

output "azure_hostname" {
  description = "Free Azure DNS name for the public IP (<public_ip_dns_label>.<location>.cloudapp.azure.com), or null when public_ip_dns_label is empty."
  value       = local.azure_hostname != "" ? local.azure_hostname : null
}

output "custom_domain_url" {
  description = "HTTPS URL for domain_name after DNS points at public_ip_address and certbot has been run, or null when domain_name is empty."
  value       = var.domain_name != "" ? "https://${lower(trimspace(var.domain_name))}" : null
}

output "https_url" {
  description = "HTTPS URL for the configured custom domain or Azure hostname after certbot has been run, or null when neither is configured."
  value       = local.server_name != "_" ? "https://${local.server_name}" : null
}

output "ssh_command" {
  description = "SSH command for operating the Beam VM and completing HTTPS setup."
  value       = "ssh ${var.vm_admin_username}@${azurerm_public_ip.beam.ip_address}"
}

output "container_image" {
  description = "Beam container image pulled from ACR and run by the VM."
  value       = local.container_image
}
