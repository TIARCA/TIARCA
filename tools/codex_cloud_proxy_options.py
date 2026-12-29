import os, sys, shlex
from urllib.parse import urlsplit
existing = os.getenv(sys.argv[1], '') if len(sys.argv)>1 else ''
out=[]
for scheme in ('http','https'):
    raw=os.getenv(scheme+'_proxy') or os.getenv(scheme.upper()+'_PROXY')
    if raw:
        p=urlsplit(raw if '://' in raw else 'http://'+raw)
        if p.hostname:
            out.extend(['-D'+scheme+'.proxyHost='+p.hostname,'-D'+scheme+'.proxyPort='+str(p.port or (443 if p.scheme=='https' else 80))])
patterns=[]
for item in (os.getenv('no_proxy') or os.getenv('NO_PROXY') or '').split(','):
    item=item.strip()
    if not item or '/' in item or ':' in item: continue
    if item.startswith('.'): patterns.extend([item[1:], '*'+item])
    else: patterns.append(item)
if patterns: out.append('-Dhttp.nonProxyHosts='+'|'.join(dict.fromkeys(patterns)))
# Cloud proxy CA is present in the OS-managed Java truststore; preserve TLS verification.
if os.path.isfile('/etc/ssl/certs/java/cacerts') and any(os.getenv(k) for k in ('http_proxy','https_proxy','HTTP_PROXY','HTTPS_PROXY')):
    out.append('-Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts')
print(' '.join(shlex.quote(x) for x in out if x.split('=')[0]+'=' not in existing))
