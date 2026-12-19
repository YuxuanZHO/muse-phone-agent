import subprocess, json, base64, os, hashlib
path=os.path.expanduser("~/workspace/phone-agent/incoming/1796913150046_photo_1796913150044.jpg")
remote="/data/user/0/com.droidbridge.root/files/chat/files/1796913150046_photo_1796913150044.jpg"
chunk=32768
total=212161
out=b""
for i in range((total+chunk-1)//chunk):
    cmd=f"dd if={remote} bs={chunk} skip={i} count=1 2>/dev/null | base64 -w 0"
    inp=json.dumps({"command":cmd,"run_as":"root"})
    r=subprocess.run(["python3",os.path.expanduser("~/workspace/phone-agent/mcp_call.py"),"command","run",inp],capture_output=True,text=True,timeout=120)
    data=json.loads(r.stdout)
    inner=json.loads(data["result"]["content"][0]["text"])
    raw=base64.b64decode(inner["stdout"].strip())
    print(i,len(raw),flush=True)
    out+=raw
open(path,"wb").write(out)
print("saved",len(out),hashlib.sha256(out).hexdigest()[:16])
