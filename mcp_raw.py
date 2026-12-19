#!/usr/bin/env python3
"""Generic JSON-RPC call to the phone MCP (method + params json). Token stays in curl config."""
import json, os, subprocess, sys
import tempfile
cfg = json.load(open(os.path.expanduser('~/.config/droidbridge/mcp.json')))
proxy = os.environ['HTTPS_PROXY'].rsplit(':', 1)[0] + ':3130'
method = sys.argv[1]
params = json.loads(sys.argv[2]) if len(sys.argv) > 2 else {}
payload = {"jsonrpc": "2.0", "id": 1, "method": method, "params": params}
curlcfg = os.path.join(tempfile.mkdtemp(), 'curlcfg')
with open(curlcfg, 'w') as f:
    f.write('header = "Authorization: %s"\n' % cfg['headers']['Authorization'])
os.chmod(curlcfg, 0o600)
r = subprocess.run(['curl', '-s', '--max-time', '180', '--proxy', proxy, '-K', curlcfg,
                    '-H', 'Content-Type: application/json',
                    '-H', 'Accept: application/json, text/event-stream',
                    '-d', json.dumps(payload), cfg['url']],
                   capture_output=True, text=True)
print(r.stdout)
if r.returncode != 0:
    print(r.stderr, file=sys.stderr)
    sys.exit(r.returncode)
