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
      v7.1.5 2d / v7.1.6 P0-1: alarm message. Sends type="alarm" with text
      "[alarm ts_ms=<millis> alarm_id=<id> revision=<N> tz=<tz> action=set label=<label>]"
      (millis = absolute target time). alarm_id is stable across one wake
      intent (reuse it to change/cancel); revision is monotonic per alarm_id.
      --alarm-id / --revision to override; defaults are generated & printed.
      Old format ([alarm ts_ms=.. label=..], revision=0) stays parseable on
      the App side for backward compatibility; a legacy message cannot be
      cancelled/changed (App treats revision=0 as create-or-expire only).
  channel_call.py cancel-alarm --alarm-id <id> [--revision <N>]
      v7.1.6: cancel message (action=cancel, no ts_ms). App tombstones the
      alarm (alarms.json status=cancelled) so a replayed older message
      cannot resurrect it.
   channel_call.py send-json   (message object JSON on stdin)

Config (url + token) lives in ~/.config/droidbridge/mcp.json (600);
the token only ever travels in a 0600 curl config file, never argv/logs.
Exit code is non-zero on transport/HTTP failure so callers can fall back
to the MCP command path.
"""
import argparse
import hashlib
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


# ---------------------------------------------------------------------------
# v7.1.6 P0-2：语音 manifest sidecar（协议已定死不许改之外的新增字段，向后兼容）。
# 云端发送侧生成 manifest 并随文件投递：<name>.manifest.json 上传到收件目录，
# 音频本体照旧走 /files/upload；App/daemon 侧校验哈希后才导入。
# 状态机：GENERATED → STAGED → VERIFIED → IMPORTED → ACKED；
# RETRYABLE_FAILED（可重试失败）、QUARANTINED（哈希不符，告警，不导入）。
# ---------------------------------------------------------------------------
def sha256_file(path):
    h = hashlib.sha256()
    with open(path, 'rb') as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()


def build_voice_manifest(local_path, remote_name, sender, session_seq=0):
    size = os.path.getsize(local_path)
    ext = os.path.splitext(remote_name)[1].lstrip('.').lower() or 'ogg'
    manifest = {
        'schema_version': 1,
        'kind': 'voice_manifest',
        'voice_id': 'voice-%s-%d-%d' % (
            time.strftime('%Y%m%dT%H%M%SZ', time.gmtime()), os.getpid(),
            int(size) & 0xFFFF),
        'file_name': remote_name,
        'created_ms': int(time.time() * 1000),
        'duration_ms': 0,      # 云端不解析音频时长，App/守护侧 MediaMetadataRetriever 回填
        'format': ext,
        'bytes': size,
        'sha256': sha256_file(local_path),
        'sender': sender,
        'session_seq': session_seq,
        'status': 'GENERATED',
        'attempts': 0,
    }
    return manifest


def upload_text_file(base, auth, name, text):
    """把小文本（manifest sidecar）当文件内容上传，复用分块机制，一次 final。"""
    import tempfile as _tf
    fd, tmp = _tf.mkstemp(prefix='droidbridge-manifest-')
    try:
        os.fchmod(fd, 0o600)
        with os.fdopen(fd, 'w') as f:
            f.write(text)
        return http_file_upload(base, auth, name, tmp)
    finally:
        try:
            os.unlink(tmp)
        except OSError:
            pass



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
    p_alarm.add_argument('--alarm-id', dest='alarm_id', default='',
                         help='stable logical alarm id (default: generated & printed); '
                              'reuse the same id to change/cancel the alarm')
    p_alarm.add_argument('--revision', type=int, default=1,
                         help='monotonic revision for this alarm_id (default: 1)')
    p_alarm.add_argument('--tz', default='',
                         help='IANA tz id for the alarm time (e.g. Asia/Shanghai); '
                              'default: local timezone of this machine')
    p_alarm.add_argument('--from', dest='sender', default='muse')
    p_alarm.add_argument('--via', default='')
    p_cancel = sub.add_parser(
        'cancel-alarm',
        help='send a type=alarm action=cancel message: tombstones the '
             'alarm on the phone (needs --alarm-id; same one as set-alarm)')
    p_cancel.add_argument('--alarm-id', dest='alarm_id', required=True)
    p_cancel.add_argument('--revision', type=int, default=1,
                          help='monotonic revision; must be >= the set revision (default: 1)')
    p_cancel.add_argument('--tz', default='',
                          help='IANA tz id (only informational for cancel; default local)')
    p_cancel.add_argument('--from', dest='sender', default='muse')
    p_cancel.add_argument('--via', default='')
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
        if args.cmd in ('set-alarm', 'cancel-alarm'):
            # v7.1.6 P0-1：闹钟消息（action=set / action=cancel）。
            # text 固定格式 [alarm ts_ms=<毫秒> alarm_id=<id> revision=<N>
            # tz=<IANA tz> action=set|cancel label=<label>]，App 侧
            # parseAlarmV716 解析（旧格式仍兼容：revision=0 只新建/自然过期）。
            if args.cmd == 'cancel-alarm':
                ts_ms = None
                action = 'cancel'
            elif args.at:
                try:
                    target = time.mktime(time.strptime(args.at, '%Y-%m-%d %H:%M'))
                except ValueError:
                    print("set-alarm: --at must be 'YYYY-MM-DD HH:MM', got %r"
                          % args.at, file=sys.stderr)
                    return 2
                ts_ms = int(target * 1000)
                action = 'set'
            else:
                ts_ms = int((time.time() + args.in_minutes * 60) * 1000)
                action = 'set'
            alarm_id = args.alarm_id or (
                'alarm-%s-%d' % (time.strftime('%Y%m%dT%H%M%SZ', time.gmtime()), os.getpid()))
            if not args.alarm_id:
                # 默认生成时打印，方便复用同一 id 改时/取消（四项决策 1）。
                print('alarm_id: %s' % alarm_id, file=sys.stderr)
            tz_id = args.tz or time.tzname[time.daylight] or 'UTC'
            # App parseAlarmV716 要求 text 以 ] 结尾（真机实测：后缀可读提示
            # 会让解析失败、闹钟不注册），只发固定格式；可读时间靠云端回显。
            parts = ['alarm']
            if ts_ms is not None:
                parts.append('ts_ms=%d' % ts_ms)
            parts += ['alarm_id=%s' % alarm_id, 'revision=%d' % args.revision,
                      'tz=%s' % tz_id, 'action=%s' % action]
            if getattr(args, 'label', ''):
                parts.append('label=%s' % args.label)
            text = '[%s]' % ' '.join(parts)
            msg = {'id': '%s-%d-%d' % (args.sender, ts, os.getpid()),
                   'from': args.sender, 'type': 'alarm', 'text': text,
                   'file': '', 'size': 0, 'ts': ts, 'via': args.via}
        elif args.file_path:
            # v7.1.2 step4：语音消息 —— 先走既有 /files/upload 分块机制把音频
            # 落到手机 /sdcard/Muse工作区/收件/<name>（同 daemon/端口/token，
            # 不新开对外连接），再追加 type="voice" 消息（file=<name>）。
            # App 侧 importInboundVoiceFile 会把收件文件拷进 chat/files/ 后
            # 语音条才能播放。上传失败直接退出非零，不留 file 指向空文件的
            # 假语音消息。
            if not args.text:
                args.text = '语音消息'
            remote_name = args.file_name or os.path.basename(args.file_path)
            remote_name = remote_name.replace('/', '_').replace('\\', '_') or 'voice.ogg'
            # v7.1.6 P0-2：云端发送侧生成 manifest sidecar（哈希/字节数/voice_id/
            # 状态机），随文件投递（<name>.manifest.json 同上传机制）。
            # manifest 上传失败不阻断语音本体（向后兼容旧 App），只告警——
            # App/守护侧对无 manifest 的音频走孤儿恢复路径（内容哈希恢复 ID）。
            manifest = build_voice_manifest(args.file_path, remote_name,
                                            args.sender, session_seq=ts % 1000000)
            msize = upload_text_file(base, auth, remote_name + '.manifest.json',
                                     json.dumps(manifest, ensure_ascii=False))
            if msize is None:
                print('send --file: manifest upload failed (voice sent without '
                      'manifest sidecar)', file=sys.stderr)
            size = http_file_upload(base, auth, remote_name, args.file_path)
            if size is None:
                print('send --file: /files/upload failed', file=sys.stderr)
                return 1
            msg = {'id': '%s-%d-%d' % (args.sender, ts, os.getpid()),
                   'from': args.sender, 'type': 'voice', 'text': args.text,
                   'file': remote_name, 'size': size, 'ts': ts, 'via': args.via,
                   'voice_id': manifest['voice_id'],
                   'voice_sha256': manifest['sha256'],
                   'voice_bytes': manifest['bytes'],
                   'voice_format': manifest['format']}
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
