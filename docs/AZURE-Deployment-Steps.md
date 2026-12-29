# Deploying Beam to Azure (East Asia)

Beam keeps presence and WebRTC signaling in memory, stores its H2 database and relay files on local disk, and accepts 2 GB uploads. The deployment is therefore **one Linux VM running the Beam container image from Azure Container Registry (ACR)**.

The infrastructure is defined in [`deploy-terrafrom.tf`](../deploy-terrafrom.tf) at the repository root. Default region is `eastasia`.

## Architecture

```text
Phone / laptop
      │  HTTPS + WSS (80/443 open in NSG)
      ▼
Nginx on Ubuntu 24.04 VM ──► Docker container "beam" on 127.0.0.1:8080
      │                              │
      │                              └──► /var/lib/beam  (mounted at /app/data)
      │                                   ├── beamdb.mv.db  (H2 database)
      │                                   └── files/        (relay files)
      │
      └── SSH (22) allowed only from admin_source_cidr

Container image pulled from aniketapps.azurecr.io using the VM's system-assigned managed identity
```

- **One VM, one container.** Multiple VMs or containers would split the in-memory device registry, STOMP sessions, and WebRTC signaling, and two processes cannot share the embedded H2 database safely. Do not put this VM behind a scale set or autoscaler.
- **Image from ACR.** Terraform reads the existing registry with a data source and runs one Docker container from the configured image. Terraform does not create or modify the ACR itself.
- **No external database.** The container uses the image's default H2 file database at `/app/data/beamdb` (host path `/var/lib/beam/beamdb.mv.db`). There is no PostgreSQL server, delegated subnet, private DNS zone, or database password.
- **Local disk for state.** `/var/lib/beam` is bind-mounted to `/app/data` in the container and owned by UID/GID `10001`, matching the non-root user in the image. Relay files live under `/var/lib/beam/files` and expire after 24 hours (configurable), but the disk still needs room for files uploaded within that window. `vm_disk_size_gb = 64` leaves headroom; increase it if you expect many 2 GB transfers.
- **Proxy-aware security.** Nginx streams uploads/downloads (request and proxy buffering off, 2050 MB body limit), forwards WebSocket upgrades, and overwrites `X-Forwarded-For` with the real client address. `APP_TRUST_FORWARDED_HEADERS=true` is safe only because of that overwrite.
- **No port 8080 exposure.** The container publishes port 8080 on VM loopback only (`127.0.0.1:8080`).

### Managed identity and ACR pull

The VM uses a **system-assigned managed identity**:

- Azure creates the identity as part of the `azurerm_linux_virtual_machine` resource. It is tied to that VM's lifecycle and has no client secret stored anywhere.
- Terraform creates an `azurerm_role_assignment` that grants that identity's principal ID the **AcrPull** role on the existing ACR (`rg-khub` / `aniketapps` by default). The scope is the registry resource, not the whole subscription.
- On boot and on every `beam.service` start, `/usr/local/bin/beam-acr-login` calls the VM Instance Metadata Service to obtain a Microsoft Entra token for the VM identity, exchanges it at the ACR `/oauth2/exchange` endpoint for an ACR refresh token, and runs `docker login` with the all-zero GUID username and the token over stdin. Docker then pulls the Beam image.
- No ACR admin username/password, service-principal secret, or pull secret is stored on the VM. The Terraform operator's Azure CLI login is only used by Terraform on your machine; it is not placed on the VM.

### What `terraform apply` changes in Azure

Terraform creates:

- A resource group (for example `rg-beam-xxxxxx`).
- A virtual network and one VM subnet.
- An NSG allowing public `80/443` and SSH only from `admin_source_cidr`.
- A static public IP with an optional free Azure DNS name (`<location>.cloudapp.azure.com`) and a network interface.
- An Ubuntu 24.04 VM with a system-assigned managed identity and cloud-init.
- An `AcrPull` role assignment for that identity scoped to the existing ACR.

Terraform does **not** create or modify the ACR, and it does not create any PostgreSQL resources. Deleting the deployment with `terraform destroy` leaves the ACR and its images untouched.

## Prerequisites

- Terraform 1.6 or newer.
- Azure CLI logged in with `az login`. The identity running Terraform needs permission to create the Beam resource group and resources, read the existing ACR, and create a role assignment on the ACR. Role assignment creation requires **Owner** or **User Access Administrator** (or equivalent `Microsoft.Authorization/roleAssignments/write`) on the registry. If your account cannot create role assignments, ask an administrator to assign the VM identity `AcrPull` manually, or use an account with that permission for `terraform apply`.
- An existing Azure Container Registry with the Beam image pushed. Defaults in `terraform.tfvars.example` are:
  - Registry name: `aniketapps` in resource group `rg-khub`
  - Login server: `aniketapps.azurecr.io`
  - Repository and tag: `beam-app:1.00`
- Docker locally for building and pushing the image.
- An SSH key pair. On Windows:

  ```powershell
  ssh-keygen -t ed25519 -C "beam-azure"
  Get-Content "$env:USERPROFILE\.ssh\id_ed25519.pub"
  ```

- Your current public IP for the SSH allowlist:

  ```powershell
  (Invoke-RestMethod https://api.ipify.org) + "/32"
  ```

## 1. Configure Terraform

Run from `D:\CDING\Java\Beam`:

```powershell
Copy-Item terraform.tfvars.example terraform.tfvars
notepad terraform.tfvars
```

Fill in:

| Variable | Notes |
| --- | --- |
| `ssh_public_key` | Contents of your `.pub` file |
| `admin_source_cidr` | Your current public IP with `/32`; port 22 is closed to everyone else |
| `public_ip_dns_label` | Optional free Azure hostname label; defaults to `tekina-share`, producing `tekina-share.eastasia.cloudapp.azure.com`. Leave empty to disable |
| `domain_name` | Optional custom domain such as `beam.example.com`. Takes precedence over `public_ip_dns_label` for Nginx; point its DNS `A` record at the output IP after apply |
| `acr_resource_group_name` | Resource group holding your existing ACR; defaults to `rg-khub` |
| `acr_name` | Existing ACR name without `.azurecr.io`; defaults to `aniketapps` |
| `container_image_repository` | ACR repository; defaults to `beam-app` |
| `container_image_tag` | Image tag; defaults to `1.00` |
| `location` | Defaults to `eastasia` |
| `vm_size` | Defaults to `Standard_B2s` (2 vCPU, 4 GB) |

Terraform generates the device-token secret with `random_password`; you do not set it in `terraform.tfvars`. There are no database variables.

## 2. Build and push the image to ACR

Push the image before applying Terraform so the VM can pull it on first boot:

```powershell
az acr login --name aniketapps
docker build -t aniketapps.azurecr.io/beam-app:1.00 .
docker push aniketapps.azurecr.io/beam-app:1.00
```

If you use a different registry, repository, or tag, update `acr_resource_group_name`, `acr_name`, `container_image_repository`, and `container_image_tag` in `terraform.tfvars` to match. The Dockerfile builds the frontend and Spring Boot jar in earlier stages, so Java and Bun are not required on your machine.

## 3. Provision Azure resources

```powershell
terraform init
terraform fmt -check
terraform validate
terraform plan -out beam.tfplan
terraform apply beam.tfplan
```

Provisioning is much faster than the old PostgreSQL deployment. When it finishes, note the outputs:

```powershell
terraform output
terraform output -raw public_ip_address
terraform output -raw azure_hostname
terraform output container_image
```

The VM runs cloud-init on first boot to install Docker, Nginx, and Certbot. It creates:

- `/var/lib/beam` and `/var/lib/beam/files` for the H2 database and relay storage, owned by UID/GID `10001`
- `/etc/beam/beam.env` (`0600 root:root`) with the runtime configuration (token secret, upload limits, storage path inside the container, forwarded-header settings). No `SPRING_DATASOURCE_*` variables are set, so Spring Boot uses the default H2 file database at `/app/data/beamdb`.
- `/usr/local/bin/beam-acr-login`, which obtains a Microsoft Entra token from the VM's managed identity over IMDS and logs Docker in to ACR. It retries for a few minutes while the `AcrPull` role assignment propagates.
- `/etc/systemd/system/beam.service`, which logs in to ACR, pulls the configured image, and runs one container:

  ```text
  docker run --rm --name beam --pull=never \
    --env-file /etc/beam/beam.env \
    --publish 127.0.0.1:8080:8080 \
    --volume /var/lib/beam:/app/data \
    aniketapps.azurecr.io/beam-app:1.00
  ```

- `/etc/nginx/sites-available/beam`, which proxies port 80 to the container on `127.0.0.1:8080`

`beam.service` is enabled and started at the end of cloud-init. If ACR login is not ready yet, systemd restarts it every 15 seconds.

`custom_data` is ignored on later applies so Terraform will not replace the VM and wipe H2 data or relay files if the template or variables change. Cloud-init only runs on first boot; treat the VM as stateful and update config on the host if you change it later. In particular, changing `container_image_tag` in Terraform after the VM exists does not rewrite the systemd unit.

## 4. Enable HTTPS

PWA installation and WebRTC direct transfers need a secure context, so use HTTPS for real devices.

### Option A: Free Azure hostname (default)

Setting `public_ip_dns_label = "tekina-share"` gives the public IP the name:

```text
tekina-share.eastasia.cloudapp.azure.com
```

The label must be unique within the `eastasia` region. The Azure DNS record is created automatically when the public IP is created or updated. Verify it with:

```powershell
terraform output -raw azure_hostname
Resolve-DnsName tekina-share.eastasia.cloudapp.azure.com -Type A
```

On a **new** deployment, Nginx already has this Azure hostname as `server_name`. On the **existing** VM, cloud-init only ran on first boot, so update Nginx once:

```bash
sudo sed -i 's/server_name .*/server_name tekina-share.eastasia.cloudapp.azure.com;/' /etc/nginx/sites-available/beam
sudo nginx -t
sudo systemctl reload nginx
```

Then issue the certificate:

```bash
sudo certbot --nginx -d tekina-share.eastasia.cloudapp.azure.com --redirect -m you@example.com --agree-tos
sudo certbot renew --dry-run
```

After certbot succeeds, `terraform output -raw https_url` returns `https://tekina-share.eastasia.cloudapp.azure.com`.

### Option B: Custom domain

1. Set `domain_name = "beam.example.com"` in `terraform.tfvars` (it takes precedence over `public_ip_dns_label`).
2. Create a DNS `A` record for `domain_name` pointing at `terraform output -raw public_ip_address`.
3. Wait for DNS to resolve, then connect with the output `ssh_command`, for example:

   ```powershell
   ssh beamadmin@<public-ip>
   ```

4. On the VM, set the Nginx `server_name` to the domain (on an existing VM, `custom_data` is not re-run), then issue the certificate:

   ```bash
   sudo sed -i 's/server_name .*/server_name beam.example.com;/' /etc/nginx/sites-available/beam
   sudo nginx -t
   sudo systemctl reload nginx
   sudo certbot --nginx -d beam.example.com --redirect -m you@example.com --agree-tos
   sudo certbot renew --dry-run
   ```

Certbot edits the Nginx site to add TLS and an HTTP-to-HTTPS redirect, and enables its automatic renewal timer.

If using Cloudflare DNS, keep the record **DNS only** (not proxied): Cloudflare's proxy limits request bodies well below Beam's 2 GB relay upload size.

If neither `domain_name` nor `public_ip_dns_label` is set, Nginx uses a default server on port 80. You can still test over HTTP, but HTTPS is needed before using phones or PWA installs.

## 5. Verify the deployment

On the VM:

```bash
cloud-init status --wait
sudo systemctl status docker --no-pager
sudo systemctl status beam --no-pager
sudo journalctl -u beam -b --no-pager
sudo docker ps --filter name=beam
sudo docker logs beam --tail 100
ls -la /var/lib/beam
```

Cloud-init can still be finishing when `terraform apply` returns, so `cloud-init status --wait` makes sure Docker, Nginx, `/etc/beam/beam.env`, and the Beam unit are ready. Its log is at `/var/log/cloud-init-output.log` if something fails. After the app starts, `/var/lib/beam/beamdb.mv.db` should appear when H2 initializes.

Check the proxy and security headers:

```bash
curl -I http://localhost
curl -s -o /dev/null -w '%{http_code}\n' http://localhost/api/config/ice   # 401 without a device token
```

From outside, use your domain (after certbot) or `http://<public-ip>`:

```bash
curl -I https://beam.example.com
# expect HTTP 200 and Content-Security-Policy, X-Content-Type-Options, etc.
```

Open the site on two devices (for example a laptop and a phone). Same-NAT or same-LAN devices should show `NEARBY`; different networks show `REMOTE` and use the relay.

## 6. Updating Beam

The deployment uses a mutable tag (`1.00` by default). To release a new build, push it under the same tag and restart the service:

```powershell
az acr login --name aniketapps
docker build -t aniketapps.azurecr.io/beam-app:1.00 .
docker push aniketapps.azurecr.io/beam-app:1.00
ssh beamadmin@<public-ip>
```

On the VM:

```bash
sudo systemctl restart beam
sudo systemctl status beam --no-pager
sudo docker ps --filter name=beam
```

On restart, `beam.service` logs in to ACR again, pulls the tag, and starts a fresh container with the same `/var/lib/beam` data and `/etc/beam/beam.env`. Running containers are replaced; the old container is removed automatically.

If you want to change the tag itself (for example `1.00` to `1.01`) on an existing VM, update the image references in `/etc/systemd/system/beam.service`, reload systemd, and restart:

```bash
sudo sed -i 's#beam-app:1.00#beam-app:1.01#g' /etc/systemd/system/beam.service
sudo systemctl daemon-reload
sudo systemctl restart beam
```

Setting `container_image_tag` in Terraform only affects a newly created VM because `custom_data` is first-boot only.

`APP_TOKEN_SECRET` stays stable across restarts because it lives in `/etc/beam/beam.env`. In-memory presence and STOMP sessions drop during the restart; browsers reconnect and re-register automatically.

## Operations and security notes

- **Terraform state contains secrets.** The generated `APP_TOKEN_SECRET` is in a `random_password` resource, and the rendered cloud-init contains it. Keep `terraform.tfstate` offline/private and do not commit it. For team use, configure an encrypted remote backend and use Azure Key Vault/Managed Identity instead of cloud-init secrets.
- **Cloud-init custom data** is delivered to the VM and is readable by root and the instance metadata service. It is acceptable for a personal deployment but is another reason to restrict access to the VM and protect state.
- **ACR access** uses the VM's system-assigned managed identity with `AcrPull`; no registry admin password or pulled-image secret is stored on the VM. The Docker login credential cache lives in `/root/.docker/config.json` and is refreshed on each service start. If you rotate the image, restarting `beam.service` picks it up.
- **H2 database and relay storage** both live under `/var/lib/beam`, bind-mounted to `/app/data` and owned by UID/GID `10001` to match the image's non-root `beam` user. H2 supports only one JVM at a time, which matches the single-container design. Back up or snapshot the VM disk if you need the database or relay files; there is no managed database backup service.
- **SSH** is limited to `admin_source_cidr`. Update that variable (or the NSG rule) when your IP changes.
- **Relay files** are ephemeral by design but live on the VM OS disk. Take an Azure disk snapshot before risky upgrades if you need a rollback point.
- **Costs** vary by region and usage. The stack is one B2s VM, one 64 GB StandardSSD disk, and one static Standard public IP; there is no PostgreSQL cost. Check the Azure pricing calculator before creating resources.
- **Destroying** with `terraform destroy` deletes the VM disk, H2 database, relay files, and public IP. The existing ACR in `rg-khub` is referenced by a data source, so Terraform does not delete it or the images in it. Take a snapshot/backup first if you need the VM data.
