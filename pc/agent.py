# pip install websockets mss pillow
# JAFAR_URL=wss://jafar-relay.xxx.workers.dev JAFAR_TOKEN=... python agent.py
import asyncio, base64, io, json, os, signal
import websockets

async def run(cmd):
    p = await asyncio.create_subprocess_shell(cmd, stdout=-1, stderr=-2, start_new_session=True)
    try:
        out, _ = await asyncio.wait_for(p.communicate(), 45)
    except asyncio.TimeoutError:
        os.killpg(p.pid, signal.SIGKILL)
        return {"out": "بیشتر از ۴۵ ثانیه طول کشید و متوقف شد."}
    return {"out": f"(exit {p.returncode})\n" + out.decode(errors="replace")[-6000:]}

def shot():
    import mss
    from PIL import Image
    with mss.mss() as s:
        g = s.grab(s.monitors[0])
    img = Image.frombytes("RGB", g.size, g.rgb)
    img.thumbnail((1600, 1600))
    buf = io.BytesIO()
    img.save(buf, "JPEG", quality=70)
    return {"image": base64.b64encode(buf.getvalue()).decode()}

async def main():
    auth = {"Authorization": "Bearer " + os.environ["JAFAR_TOKEN"]}
    while True:
        try:
            async with websockets.connect(os.environ["JAFAR_URL"], additional_headers=auth) as ws:
                print("connected")
                async for raw in ws:
                    m = json.loads(raw)
                    try:
                        res = shot() if m["type"] == "shot" else await run(m["cmd"])
                    except Exception as e:
                        res = {"out": f"خطا: {e}"}
                    await ws.send(json.dumps({"id": m["id"], **res}))
        except Exception as e:
            print("reconnecting:", e)
        await asyncio.sleep(5)

asyncio.run(main())
