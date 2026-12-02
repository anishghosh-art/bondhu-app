#!/usr/bin/env bash
# Public-repo secret leak scan. Fails (exit 1) if any tracked file contains personal URLs, emails,
# token-looking values, or a keystore. Run locally and in CI:  bash scripts/secret-scan.sh
set -u
cd "$(git rev-parse --show-toplevel)"
fail=0
report() { echo "LEAK: $1"; fail=1; }

# 1. Keystore / key files must never be tracked.
if git ls-files | grep -Ei '\.(jks|keystore|p12|pfx|pem|key)$|(^|/)\.env$|google-services\.json$'; then
  report "keystore/key/env file is tracked"
fi

# Files to scan (skip binaries and this script, which must name the patterns).
mapfile -t files < <(git ls-files | grep -v -E '^scripts/secret-scan\.sh$|\.(jar|png|jpg|webp|apk)$')

scan() { # $1 = description, $2 = extended regex
  local hits
  hits=$(grep -nIE -- "$2" "${files[@]}" 2>/dev/null || true)
  if [ -n "$hits" ]; then echo "$hits"; report "$1"; fi
}

# 2. Personal hosts: Tailscale MagicDNS names and the owner's domain.
scan "Tailscale hostname"        '[A-Za-z0-9-]+\.ts\.net'
scan "owner domain"              'bynq\.co[.]in'
# 3. Email addresses (any).
scan "email address"             '[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}'
# 4. Token-looking assignments and well-known secret formats.
scan "hard-coded token value"    '(YANTRA_UI_TOKEN|CF[-_]Access[-_]Client[-_](Id|Secret)|BONDHU_KEYSTORE_PASSWORD|BONDHU_KEY_PASSWORD)["'"'"' ]*[:=][ ]*["'"'"'][A-Za-z0-9._~+/=-]{8,}'
scan "GitHub token"              'gh[pousr]_[A-Za-z0-9]{30,}'
scan "private key block"         '-----BEGIN [A-Z ]*PRIVATE KEY-----'
scan "Cloudflare Access client id" '[0-9a-f]{32}\.access'
scan "long base64 blob"          '[A-Za-z0-9+/]{200,}={0,2}'

if [ "$fail" -eq 0 ]; then echo "secret-scan: PASS (${#files[@]} tracked text files, 0 findings)"; fi
exit "$fail"
