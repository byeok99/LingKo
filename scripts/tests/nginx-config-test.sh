#!/usr/bin/env bash
# 운영 Nginx 스캐너 차단 규칙이 앱·광고·약관 경로를 막지 않고, 로그에서 확인한 스캐너 경로는 막는지 검증한다.
# Nginx regex(PCRE)를 perl로 같은 의미로 평가한다. 실제 문법 검증은 서버의 nginx -t가 맡는다.
set -euo pipefail

root_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
snippet="$root_dir/backend/nginx/snippets/lingko-block-scanners.conf"
site="$root_dir/backend/nginx/lingko-api.conf"

grep -Fq 'include snippets/lingko-block-scanners.conf;' "$site"
# 차단은 HTTPS server에만 둔다. 80 server는 HTTPS redirect와 certbot 갱신용이다.
require_https_include() {
  awk '/listen 443/{tls=1} /^}/{if (tls) exit; inc=0} /lingko-block-scanners/{inc=1} END{exit !(inc && tls)}' "$site"
}
require_https_include || { echo 'FAIL: scanner snippet must be included in the 443 server' >&2; exit 1; }

# "location ~ <re>" 또는 "location ~* <re>"(대소문자 무시)를 "i<TAB>re" 형태로 뽑는다.
rules=$(perl -ne 'print(($1 eq "~*" ? "i" : "-"), "\t", $2, "\n") if /^location (~\*?) (\S+) \{/' "$snippet")
test -n "$rules"

blocked() {
  RULES="$rules" perl -e '
    for (split /\n/, $ENV{RULES}) { my ($f, $re) = split /\t/; my $m = $f eq "i" ? qr/$re/i : qr/$re/;
      exit 0 if $ARGV[0] =~ $m } exit 1' "$1"
}

for path in /api/sentences/today /api/quota/ad-rewards/ssv /api/auth/oauth/login /legal/privacy \
  /app-ads.txt /robots.txt / /favicon.ico /.well-known/acme-challenge/token /test-support/guide-video.mp4; do
  if blocked "$path"; then echo "FAIL: required path is blocked: $path" >&2; exit 1; fi
done
for path in /.env /.git/config /index.php /admin/config.php /mcp /mcp/ /sse /boaform/admin/login.asp \
  /developmentserver/metadatauploader /wp-login.php /cgi-bin/luci /phpmyadmin/ /backup.SQL; do
  if ! blocked "$path"; then echo "FAIL: scanner path is not blocked: $path" >&2; exit 1; fi
done

echo 'nginx config test: PASS'
