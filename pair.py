#!/usr/bin/env python3
"""配对码连接：python3 pair.py <6位码> [节点名]
自动尝试已知节点名；令牌写入 ~/.config/droidbridge/mcp.json(600)，不打印。"""
import json, os, sys, urllib.error, urllib.request
if len(sys.argv) < 2:
    print("用法: python3 pair.py <6位配对码> [节点名]"); sys.exit(2)
code = sys.argv[1].strip()
candidates = [sys.argv[2]] if len(sys.argv) > 2 else []
cfg_path = os.path.expanduser("~/.config/droidbridge/mcp.json")
try:
    url = json.load(open(cfg_path)).get("url", "")
    host = url.split("//")[1].split(":")[0].split("/")[0]
    if host: candidates.append(host)
except Exception:
    pass
candidates += [n for n in ("muse-phone-2", "muse-phone-1", "muse-phone") if n not in candidates]
proxy = os.environ.get("HTTPS_PROXY", "")
tunnel = proxy.rsplit(":", 1)[0] + ":3130" if ":" in proxy else None
if not tunnel:
    print("未找到隧道代理环境变量，请在 Muse 云端运行"); sys.exit(2)
opener = urllib.request.build_opener(urllib.request.ProxyHandler({"http": tunnel}))
last = None
for node in candidates:
    req = urllib.request.Request(f"http://{node}:8766/pair",
        data=json.dumps({"code": code}).encode(),
        headers={"Content-Type": "application/json"}, method="POST")
    try:
        with opener.open(req, timeout=70) as resp:
            result = json.load(resp)
    except urllib.error.HTTPError as e:
        print(f"节点 {node} 返回 {e.code}：{e.read().decode(errors='ignore')[:200]}"); sys.exit(1)
    except Exception as e:
        last = e; print(f"节点 {node} 连不上，试下一个…"); continue
    token = (result.get("token") or "").strip()
    if not result.get("paired") or not token:
        print("配对失败：未拿到有效令牌", result); sys.exit(1)
    os.makedirs(os.path.dirname(cfg_path), exist_ok=True)
    with open(cfg_path, "w") as f:
        json.dump({"name": "droidbridge", "url": f"http://{node}:8766/mcp",
                   "headers": {"Authorization": "Bearer " + token}}, f)
    os.chmod(cfg_path, 0o600)
    print(f"配对成功（节点 {node}），配置已更新"); sys.exit(0)
print("所有节点都连不上：确认手机隧道已连接，或传节点名 python3 pair.py <码> <节点名>", last); sys.exit(1)
