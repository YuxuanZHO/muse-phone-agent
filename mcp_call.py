#!/usr/bin/env python3
"""Call the spare-phone DroidBridge MCP service through the Tailscale tunnel.
Usage: mcp_call.py <tool> <action> '<input-json>'
Config (url + token) lives in ~/.config/droidbridge/mcp.json (600)."""
import json, os, subprocess, sys, tempfile
# Multi-device (2026-12-12): see channel_call.py load_config.
cfg = json.load(open(os.path.expanduser(os.environ.get(
    'DROIDBRIDGE_MCP_CONFIG', '~/.config/droidbridge/mcp.json'))))
proxy = os.environ['HTTPS_PROXY'].rsplit(':', 1)[0] + ':3130'
tool, action = sys.argv[1], sys.argv[2]
inp = json.loads(sys.argv[3]) if len(sys.argv) > 3 else {}
payload = {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
           "params": {"name": tool, "arguments": {"action": action, "input": inp}}}
# curl config carries the Authorization header so the token never hits argv/logs
# Per-process temp file (2026-12-12): the old fixed /tmp path raced when the
# Mi 10 Pro and MIX4 pollers ran concurrently and could swap tokens.
_fd, curlcfg = tempfile.mkstemp(prefix='droidbridge-curlcfg-')
os.fchmod(_fd, 0o600)
with os.fdopen(_fd, 'w') as f:
    f.write('header = "Authorization: %s"\n' % cfg['headers']['Authorization'])
r = subprocess.run(['curl', '-s', '--max-time', '120', '--proxy', proxy, '-K', curlcfg,
                    '-H', 'Content-Type: application/json',
                    '-H', 'Accept: application/json, text/event-stream',
                    '-w', '\n__HTTP_STATUS__:%{http_code}', '-d', json.dumps(payload), cfg['url']],
                   capture_output=True, text=True)
try:
    os.unlink(curlcfg)
except OSError:
    pass
out = r.stdout
status = ''
if '__HTTP_STATUS__:' in out:
    out, status = out.rsplit('__HTTP_STATUS__:', 1)
    status = status.strip()
print(out)
if status and status != '200':
    hints = {'401': '令牌不匹配：手机 App 里重新生成过令牌，云端配置已过期，需同步新令牌',
             '403': 'Host/Origin 被拒', '405': '方法不允许'}
    print(f'HTTP {status}: {hints.get(status, "非200响应")}', file=sys.stderr)
if r.returncode != 0:
    print(r.stderr, file=sys.stderr); sys.exit(r.returncode)
