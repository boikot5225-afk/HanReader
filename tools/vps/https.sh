#!/bin/bash
# Ubuntu, nginx sites-enabled, existing Certbot registration
set -euo pipefail
umask 022
host=amauta.saintjust.space
site=/etc/nginx/sites-enabled/zz-amauta.conf
root=/var/www/amauta-acme
cert=/etc/letsencrypt/live/$host
hook=/etc/letsencrypt/renewal-hooks/deploy/amauta-reload
marker="# Managed Amauta HTTPS v1"
[[ $EUID == 0 ]] || { echo "Run as root"; exit 1; }
exec 9>/run/amauta-https.lock
flock -n 9 || exit 1
work=$(mktemp -d)
changed=no
created_hook=no
probe=
finish() {
    if [[ $changed == yes ]]; then
        echo "Restoring previous nginx setup"
        if [[ -f $work/old ]]; then
            cp -p "$work/old" "$site"
        else
            rm -f "$site"
        fi
        if [[ $created_hook == yes ]]; then rm -f "$hook"; fi
        nginx -t && systemctl reload nginx
    fi
    if [[ -n $probe ]]; then rm -f "$probe"; fi
    rm -rf "$work"
}
trap finish EXIT
trap 'exit 1' INT TERM
for file in "$site" "$hook"; do
    if [[ -L $file ]] || { [[ -e $file ]] && ! grep -Fxq "$marker" "$file"; }; then
        echo "Existing unmanaged file: $file"
        exit 1
    fi
done
command -v certbot >/dev/null
nginx -t
systemctl is-active --quiet nginx
if [[ -e $site ]]; then
    cp -p "$site" "$work/old"
elif nginx -T 2>/dev/null | grep -E '^[[:space:]]*server_name[[:space:]].*amauta\.saintjust\.space' >/dev/null; then
    echo "Domain already configured elsewhere"
    exit 1
fi
get() { curl --noproxy '*' -fsS --max-time 10 "$@"; }
check_health() {
    get "$@" | python3 -I -c 'import json,sys,re
h=json.load(sys.stdin)
if h.get("service")!="amauta" or not re.fullmatch("[0-9a-f]{40}",h.get("revision","")): sys.exit(1)
print(h["revision"])'
}
revision=$(check_health http://127.0.0.1:18765/healthz)
install -d -m 755 "$root/.well-known/acme-challenge"
cat > "$work/site" <<EOF
$marker
server {
    listen 80;
    listen [::]:80;
    server_name $host;
    location ^~ /.well-known/acme-challenge/ {
        root $root;
        default_type text/plain;
        try_files \$uri =404;
    }
    location / { return 301 https://$host\$request_uri; }
}
EOF
apply_site() {
    changed=yes
    install -m 644 "$work/site" "$site"
    nginx -t
    systemctl reload nginx
    sleep 1
}
if [[ ! -s $cert/fullchain.pem || ! -s $cert/privkey.pem ]]; then
    apply_site
    token=$(openssl rand -hex 20)
    probe="$root/.well-known/acme-challenge/$token"
    echo "$token" > "$probe"
    url="http://$host/.well-known/acme-challenge/$token"
    [[ $(get --resolve "$host:80:127.0.0.1" "$url") == "$token" ]] || { echo "Local ACME check failed"; exit 1; }
    [[ $(get -L --max-redirs 3 --proto-redir '=https' "$url") == "$token" ]] || { echo "Public ACME check failed. Check Cloudflare HTTPS redirects or access rules."; exit 1; }
    certbot certonly --non-interactive --webroot -w "$root" --cert-name "$host" -d "$host" --keep-until-expiring
fi
cat >> "$work/site" <<EOF
server {
    listen 443 ssl;
    listen [::]:443 ssl;
    server_name $host;
    ssl_certificate $cert/fullchain.pem;
    ssl_certificate_key $cert/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;
    location = /healthz {
        limit_except GET { deny all; }
        proxy_pass_request_body off;
        proxy_pass_request_headers off;
        proxy_set_header Content-Length "";
        proxy_set_header Host $host;
        proxy_pass http://127.0.0.1:18765/healthz;
        proxy_read_timeout 5s;
        add_header Cache-Control "no-store" always;
    }
    location / { return 404; }
}
EOF
# Keep the optional speech endpoint when refreshing the certificate configuration.
if [[ -f /etc/nginx/snippets/amauta-gateway.conf ]]; then
    sed -i '/^    ssl_protocols /a\    include /etc/nginx/snippets/amauta-gateway.conf;' "$work/site"
elif [[ -f "$site" ]] && grep -Fq 'location = /v1/speech {' "$site"; then
    sed -n '/^    location = \/v1\/speech {$/,/^    }$/p' "$site" > "$work/speech"
    sed -i "/^    ssl_protocols /r $work/speech" "$work/site"
fi
apply_site
[[ $(check_health --resolve "$host:443:127.0.0.1" "https://$host/healthz") == "$revision" ]] || { echo "Local TLS check failed"; exit 1; }
if [[ ! -e $hook ]]; then
    install -d -m 755 "$(dirname "$hook")"
    created_hook=yes
    cat > "$hook" <<'EOF'
#!/bin/sh
# Managed Amauta HTTPS v1
if [ "$RENEWED_LINEAGE" = /etc/letsencrypt/live/amauta.saintjust.space ]; then
    nginx -t && systemctl reload nginx
fi
EOF
    chmod 755 "$hook"
fi
changed=no
echo "Origin TLS ready $revision"
if ! systemctl is-active --quiet certbot.timer; then echo "Check certificate renewal schedule"; fi
if [[ $(check_health "https://$host/healthz") == "$revision" ]]; then
    echo "Amauta HTTPS ready $revision"
else
    echo "Origin ready. Check Cloudflare SSL mode and rules for this hostname."
    exit 1
fi
