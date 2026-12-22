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
  channel_call.py send --file <local_audio_path> [--file-name <name>] ...
      v7.1.2 step4: voice message. Uploads the local audio file to the
      phone via the daemon's existing POST /files/upload chunk endpoint
      (same loopback listener/port/token as /channel/send, no new
      external connection), landing it in /sdcard/Muse工作区/收件/<name>,
      then appends the chat message object with type="voice" and
      file=<name>. The App-side inbound bridge (PrivateChannelStore
      importInboundVoiceFile) copies it into chat/files/ so the voice
      bar plays it. Without --file, text-only send is unchanged.
  channel_call.py set-alarm --at 'YYYY-MM-DD HH:MM' --label <label>
  channel_call.py set-alarm --in-minutes N --label <label>
      v7.1.5 2d: alarm message. Sends type="alarm" with fixed-format text
      "[alarm ts_ms=<millis> label=<label>]" (millis = absolute target time)
      plus a human-readable hint appended. Exactly one of --at / --in-minutes
      is required. The App side parses this text to register the alarm.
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


def http_file_upload(base, auth, name, path, max_time=120):
    """v7.1.2 step4: chunked POST /files/upload (<=1MiB chunks, resumable).

    Same daemon/port/token as /channel/send (the tunnel sidecar carries
    it unchanged) — this is the existing private-channel file mechanism,
    no new external connection. Returns final size or None on failure.
    """
    size = os.path.getsize(path)
    offset = 0
    with open(path, 'rb') as f:
        while offset < size or offset == 0:
            f.seek(offset)
            chunk = f.read(1024 * 1024)
            final = offset + len(chunk) >= size
            cmd = ['curl', '-s', '--connect-timeout', '8',
                   '--max-time', str(max_time), '-X', 'POST',
                   '-H', 'Content-Type: application/octet-stream',
                   '-H', 'X-File-Name: %s' % urllib.parse.quote(name),
                   '-H', 'X-Chunk-Offset: %d' % offset,
                   '-H', 'X-Final: %d' % (1 if final else 0),
                   '--data-binary', '@-']
            # Reuse http()'s curl-config auth handling by inlining headers
            # below via a temp config, identical to http().
            fd, curlcfg = tempfile.mkstemp(prefix='droidbridge-curlcfg-')
            try:
                os.fchmod(fd, 0o600)
                with os.fdopen(fd, 'w') as f2:
                    f2.write('header = "Authorization: %s"\n' % auth)
                cmd += ['-K', curlcfg, base + '/files/upload']
                proxy_env = os.environ.get('HTTPS_PROXY') or os.environ.get('https_proxy')
                if proxy_env:
                    cmd += ['--proxy', proxy_env.rsplit(':', 1)[0] + ':3130']
                r = subprocess.run(cmd, input=chunk, capture_output=True, text=False)
            finally:
                try:
                    os.unlink(curlcfg)
                except OSError:
                    pass
            if r.returncode != 0:
                return None
            try:
                uploaded = json.loads(r.stdout.decode()).get('size', 0)
            except Exception:
                return None
            if uploaded <= offset:
                # No progress (daemon rejected the chunk): fail, no loop.
                return None
            offset = uploaded
            if final:
                return uploaded
    return offset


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
    p_send.add_argument('--text', default='')
    p_send.add_argument('--type', default='')
    p_send.add_argument('--file', dest='file_path', default='',
                        help='local audio file to send as a voice message '
                             '(v7.1.2 step4; uploads via /files/upload)')
    p_send.add_argument('--file-name', dest='file_name', default='',
                        help='remote name (default: basename of --file)')
    sub.add_parser('send-json')
    p_alarm = sub.add_parser(
        'set-alarm',
        help='send a type=alarm message: text is the fixed format '
             '[alarm ts_ms=<millis> label=<label>] (+ readable hint)')
    group = p_alarm.add_mutually_exclusive_group(required=True)
    group.add_argument('--at', metavar="'YYYY-MM-DD HH:MM'",
                       help='absolute local time, e.g. --at "2026-12-25 07:30"')
    group.add_argument('--in-minutes', dest='in_minutes', type=int, metavar='N',
                       help='alarm N minutes from now')
    p_alarm.add_argument('--label', default='',
                         help='short alarm label (goes into ts_ms/label text)')
    p_alarm.add_argument('--from', dest='sender', default='muse')
    p_alarm.add_argument('--via', default='')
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
        if args.cmd == 'set-alarm':
            # v7.1.5 2d：闹钟消息。text 固定格式 [alarm ts_ms=<毫秒> label=<label>]，
            # App 侧聊天刷新路径扫描 alarm 消息注册系统闹钟。
            if args.at:
                try:
                    target = time.mktime(time.strptime(args.at, '%Y-%m-%d %H:%M'))
                except ValueError:
                    print("set-alarm: --at must be 'YYYY-MM-DD HH:MM', got %r"
                          % args.at, file=sys.stderr)
                    return 2
            else:
                target = time.time() + args.in_minutes * 60
            ts_ms = int(target * 1000)
            when = time.strftime('%Y-%m-%d %H:%M', time.localtime(target))
            # App parseAlarmText 要求 text 以 ] 结尾（2026-12-21 真机实测：
            # 后缀可读提示会让解析失败、闹钟不注册），只发固定格式。
            text = '[alarm ts_ms=%d label=%s]' % (ts_ms, args.label)
            msg = {'id': '%s-%d-%d' % (args.sender, ts, os.getpid()),
                   'from': args.sender, 'type': 'alarm', 'text': text,
                   'file': '', 'size': 0, 'ts': ts, 'via': args.via}
        elif args.file_path:
            # v7.1.2 step4：语音消息 —— 先走既有 /files/upload 分块上传把音频
            # 落到手机 /sdcard/Muse工作区/收件/<name>（同 daemon/端口/token，
            # 不新开对外连接），再追加 type="voice" 消息（file=<name>）。
            # App 侧 importInboundVoiceFile 会把收件文件拷进 chat/files/ 后
            # 语音条才能播放。上传失败直接退出非零，不留 file 指向空文件的
            # 假语音消息。
            if not args.text:
                args.text = '语音消息'
            remote_name = args.file_name or os.path.basename(args.file_path)
            remote_name = remote_name.replace('/', '_').replace('\\', '_') or 'voice.ogg'
            size = http_file_upload(base, auth, remote_name, args.file_path)
            if size is None:
                print('send --file: /files/upload failed', file=sys.stderr)
                return 1
            msg = {'id': '%s-%d-%d' % (args.sender, ts, os.getpid()),
                   'from': args.sender, 'type': 'voice', 'text': args.text,
                   'file': remote_name, 'size': size, 'ts': ts, 'via': args.via}
        else:
            msg = {'id': '%s-%d-%d' % (args.sender, ts, os.getpid()),
                   'from': args.sender, 'type': args.type or 'text', 'text': args.text,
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
