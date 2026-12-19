#!/usr/bin/env python3
"""Private-channel realtime client for the spare-phone daemon (v4.2+).

Talks to the daemon's /channel/* endpoints on the same tunnel/port/token
as MCP, bypassing the MCP command path entirely: no retained-request
dedup entry is consumed and no root shell is spawned per message, so a
reply append is one plain HTTP round trip instead of a full MCP
tools/call + shell exec (measured several seconds through the tunnel).

Usage:
  channel_call.py wait --since <ts_ms> --timeout <secs<=30>
      Long-poll; prints {"messages":[...],"next_since":<ts>} JSON.
      Returns as soon as a message with ts > since exists.
  channel_call.py send --from muse --via direct --text "..."
      Append one text message; prints {"sent":true,"id":...}.
  channel_call.py send-json   (message object JSON on stdin)

Config (url + token) lives in ~/.config/droidbridge/mcp.json (600);
the token only ever travels in a 0600 curl config file, never argv/logs.
Exit code is non-zero on transport/HTTP failure so callers can fall back
to the MCP command path.
"""
import argparse
import json
import os
import subprocess
import sys
import tempfile
import time
import urllib.parse


def load_config():
    # Multi-device (2026-12-12): DROIDBRIDGE_MCP_CONFIG selects which
    # phone's daemon to talk to (default: Mi 10 Pro). The MIX4 poller
    # sets it to mcp-mix4.json so both phones get the same long-poll.
    path = os.path.expanduser(os.environ.get(
        'DROIDBRIDGE_MCP_CONFIG', '~/.config/droidbridge/mcp.json'))
    with open(path) as f:
        cfg = json.load(f)
    url = cfg['url']
    # Derive the channel base from the MCP url (same host/port).
    base = url[:-len('/mcp')] if url.endswith('/mcp') else url.rstrip('/')
    auth = cfg['headers']['Authorization']
    return base, auth


def http(method, url, auth, body=None, max_time=40):
    """One curl round trip through the runtime tunnel proxy (port 3130)."""
    fd, curlcfg = tempfile.mkstemp(prefix='droidbridge-curlcfg-')
    try:
        os.fchmod(fd, 0o600)
        with os.fdopen(fd, 'w') as f:
            f.write('header = "Authorization: %s"\n' % auth)
        # connect-timeout: a dead tunnel must fail in seconds, not hang the
        # poll loop; an established long-poll is unaffected by it.
        cmd = ['curl', '-s', '--connect-timeout', '8',
               '--max-time', str(max_time), '-K', curlcfg,
               '-X', method, '-w', '\n__HTTP_STATUS__:%{http_code}']
        proxy_env = os.environ.get('HTTPS_PROXY') or os.environ.get('https_proxy')
        if proxy_env:
            cmd += ['--proxy', proxy_env.rsplit(':', 1)[0] + ':3130']
        if body is not None:
            cmd += ['-H', 'Content-Type: application/json', '-d', body]
        cmd.append(url)
        r = subprocess.run(cmd, capture_output=True, text=True)
    finally:
        try:
            os.unlink(curlcfg)
        except OSError:
            pass
    out, status = r.stdout, ''
    if '__HTTP_STATUS__:' in out:
        out, status = out.rsplit('__HTTP_STATUS__:', 1)
        status = status.strip()
    if r.returncode != 0 or status != '200':
        print('HTTP %s: channel request failed' % (status or r.returncode),
              file=sys.stderr)
        if r.stderr.strip():
            print(r.stderr.strip()[:200], file=sys.stderr)
        return None
    return out


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='cmd', required=True)
    p_wait = sub.add_parser('wait')
    p_wait.add_argument('--since', type=int, required=True)
    p_wait.add_argument('--timeout', type=int, default=25)
    p_send = sub.add_parser('send')
    p_send.add_argument('--from', dest='sender', default='muse')
    p_send.add_argument('--via', default='')
    p_send.add_argument('--text', required=True)
    p_send.add_argument('--type', default='text')
    sub.add_parser('send-json')
    args = parser.parse_args()

    base, auth = load_config()
    if args.cmd == 'wait':
        timeout = max(1, min(args.timeout, 30))
        qs = urllib.parse.urlencode({'since': args.since, 'timeout': timeout})
        out = http('GET', '%s/channel/wait?%s' % (base, qs), auth,
                   max_time=timeout + 15)
        if out is None:
            return 1
        print(out)
        return 0

    if args.cmd == 'send-json':
        try:
            msg = json.load(sys.stdin)
        except Exception:
            print('send-json: stdin is not a JSON object', file=sys.stderr)
            return 2
        if not isinstance(msg, dict):
            print('send-json: stdin is not a JSON object', file=sys.stderr)
            return 2
    else:
        ts = int(time.time() * 1000)
        msg = {'id': '%s-%d-%d' % (args.sender, ts, os.getpid()),
               'from': args.sender, 'type': args.type, 'text': args.text,
               'file': '', 'size': 0, 'ts': ts, 'via': args.via}
    out = http('POST', base + '/channel/send', auth,
               body=json.dumps(msg, ensure_ascii=False), max_time=30)
    if out is None:
        return 1
    try:
        result = json.loads(out)
    except Exception:
        result = {}
    result['id'] = msg.get('id', '')
    print(json.dumps(result, ensure_ascii=False))
    return 0 if result.get('sent') else 1


if __name__ == '__main__':
    sys.exit(main())
