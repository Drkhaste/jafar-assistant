#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Jafar PC Agent
==============
Runs on the user's laptop and connects to the Cloudflare Worker relay (WebSocket).
The Android app (or pc/telegram_bot.py) sends JSON commands through the worker and
this agent executes them locally: shell commands, screenshots, opening apps and
terminals, and managing coding agents such as OpenCode, Hermes, Claude, Codex, Aider...

Install:
    pip install -r pc/requirements.txt

Run:
    JAFAR_URL=wss://<worker>.workers.dev \
    JAFAR_TOKEN=<TOKEN> \
    python pc/agent.py

Optional environment:
    JAFAR_STATE_DIR   directory for managed-agent logs/state (default ~/.jafar)
    JAFAR_CMD_TIMEOUT default shell timeout in seconds (default 60)
"""

import asyncio
import base64
import io
import json
import os
import platform
import shlex
import shutil
import signal
import subprocess
import sys
import time
import uuid
from pathlib import Path

try:
    import websockets
except ImportError:  # imported lazily so pc/telegram_bot.py works without it
    websockets = None

STATE_DIR = Path(os.environ.get("JAFAR_STATE_DIR", str(Path.home() / ".jafar"))).expanduser()
AGENTS_FILE = STATE_DIR / "agents.json"
LOG_DIR = STATE_DIR / "logs"
CMD_TIMEOUT = float(os.environ.get("JAFAR_CMD_TIMEOUT", "60"))

KNOWN_TOOLS = [
    "opencode", "hermes", "claude", "codex", "aider", "gemini",
    "cursor-agent", "goose", "openbot", "qwen", "ollama",
]

_managed: dict[str, dict] = {}

IS_WIN = os.name == "nt"
IS_MAC = sys.platform == "darwin"


def _q(value: str) -> str:
    """Quote a shell argument for the current operating system."""
    if IS_WIN:
        return subprocess.list2cmdline([value])
    return shlex.quote(value)


def _new_process_kwargs(detached: bool = False) -> dict:
    if IS_WIN:
        flags = getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)
        if detached:
            flags |= getattr(subprocess, "DETACHED_PROCESS", 0)
        return {"creationflags": flags}
    return {"start_new_session": True}


# ---------------------------------------------------------------------------------------------
# State helpers
# ---------------------------------------------------------------------------------------------

def _load_state() -> None:
    global _managed
    try:
        raw = json.loads(AGENTS_FILE.read_text(encoding="utf-8"))
        if isinstance(raw, dict):
            _managed = {k: v for k, v in raw.items() if isinstance(v, dict)}
    except Exception:
        _managed = {}


def _save_state() -> None:
    try:
        STATE_DIR.mkdir(parents=True, exist_ok=True)
        AGENTS_FILE.write_text(json.dumps(_managed, ensure_ascii=False, indent=2), encoding="utf-8")
    except Exception:
        pass


def _pid_alive(pid: int) -> bool:
    if not pid or pid <= 0:
        return False
    if IS_WIN:
        try:
            import ctypes
            handle = ctypes.windll.kernel32.OpenProcess(0x1000, False, pid)
            if not handle:
                return False
            code = ctypes.c_ulong()
            ctypes.windll.kernel32.GetExitCodeProcess(handle, ctypes.byref(code))
            ctypes.windll.kernel32.CloseHandle(handle)
            return code.value == 259  # STILL_ACTIVE
        except Exception:
            return False
    try:
        stat = Path(f"/proc/{pid}/stat").read_text()
        # last ')' closes the comm field
        state = stat[stat.rfind(")") + 2:].split()[0]
        if state == "Z":
            return False
    except FileNotFoundError:
        return False
    except Exception:
        pass
    try:
        os.kill(pid, 0)
        return True
    except OSError:
        return False


def _kill_pid(pid: int, sig: int) -> None:
    if IS_WIN:
        try:
            subprocess.run(
                ["taskkill", "/F", "/T", "/PID", str(pid)],
                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=5,
            )
            return
        except Exception:
            pass
    try:
        os.killpg(pid, sig)
    except Exception:
        try:
            os.kill(pid, sig)
        except Exception:
            pass


def _desktop_env() -> dict:
    env = os.environ.copy()
    if not IS_WIN and not IS_MAC:
        # If agent was started from a systemd service/ssh without display vars, try common defaults.
        if not env.get("DISPLAY") and Path("/tmp/.X11-unix/X0").exists():
            env.setdefault("DISPLAY", ":0")
        if hasattr(os, "getuid"):
            runtime = Path(f"/run/user/{os.getuid()}")
            if not env.get("XDG_RUNTIME_DIR") and runtime.is_dir():
                env.setdefault("XDG_RUNTIME_DIR", str(runtime))
    return env


def _spawn_detached(argv: list[str]) -> subprocess.Popen:
    return subprocess.Popen(
        argv,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        env=_desktop_env(),
        **_new_process_kwargs(detached=True),
    )


def _open_target(target: str) -> None:
    """Open a file/folder/URL with the OS default handler."""
    if IS_WIN:
        os.startfile(target)  # type: ignore[attr-defined]
    elif IS_MAC:
        _spawn_detached(["open", target])
    else:
        _spawn_detached([shutil.which("xdg-open") or "xdg-open", target])


# ---------------------------------------------------------------------------------------------
# Commands
# ---------------------------------------------------------------------------------------------

async def run_shell(command: str, cwd: str | None = None, timeout: float | None = None) -> dict:
    command = (command or "").strip()
    if not command:
        return {"ok": False, "error": "دستور خالی است."}
    if cwd and not Path(cwd).expanduser().is_dir():
        return {"ok": False, "error": f"پوشه «{cwd}» وجود ندارد."}
    workdir = str(Path(cwd).expanduser()) if cwd else None
    timeout = timeout or CMD_TIMEOUT
    try:
        proc = await asyncio.create_subprocess_shell(
            command,
            cwd=workdir,
            stdin=asyncio.subprocess.DEVNULL,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.STDOUT,
            **_new_process_kwargs(),
        )
    except Exception as exc:
        return {"ok": False, "error": f"اجرای دستور ناموفق بود: {exc}"}
    try:
        out, _ = await asyncio.wait_for(proc.communicate(), timeout)
        text = out.decode("utf-8", errors="replace")[-8000:]
        code = proc.returncode
        return {
            "ok": True,
            "exit_code": code,
            "out": f"(exit {code})\n{text}".rstrip(),
        }
    except asyncio.TimeoutError:
        _kill_pid(proc.pid, signal.SIGKILL)
        try:
            await proc.wait()
        except Exception:
            pass
        return {"ok": False, "error": f"بیشتر از {int(timeout)} ثانیه طول کشید و متوقف شد."}


def take_screenshot() -> dict:
    try:
        import mss
        from PIL import Image
    except ImportError:
        return {"ok": False, "error": "برای اسکرین‌شات mss و pillow لازم است: pip install mss pillow"}
    try:
        with mss.mss() as sct:
            monitors = sct.monitors
            monitor = monitors[1] if len(monitors) > 1 else monitors[0]
            grab = sct.grab(monitor)
        img = Image.frombytes("RGB", grab.size, grab.rgb)
        img.thumbnail((1600, 1600))
        buf = io.BytesIO()
        img.save(buf, "JPEG", quality=72)
        return {"ok": True, "image": base64.b64encode(buf.getvalue()).decode("ascii")}
    except Exception as exc:
        return {"ok": False, "error": f"اسکرین‌شات ناموفق بود (DISPLAY/Wayland را بررسی کن): {exc}"}


def open_app(app: str) -> dict:
    app = (app or "").strip()
    if not app:
        return {"ok": False, "error": "نام برنامه یا مسیر مشخص نیست."}
    try:
        expanded = Path(app).expanduser()
        if expanded.exists():
            _open_target(str(expanded))
            return {"ok": True, "out": f"فایل/پوشه «{expanded}» باز شد."}
        if "://" in app:
            _open_target(app)
            return {"ok": True, "out": f"لینک «{app}» باز شد."}
        exe = shutil.which(app)
        if exe:
            _spawn_detached([exe])
            return {"ok": True, "out": f"برنامه «{app}» اجرا شد."}
        if IS_WIN:
            subprocess.Popen(
                f'start "" "{app}"', shell=True,
                stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
            )
            return {"ok": True, "out": f"درخواست باز کردن «{app}» ارسال شد."}
        if IS_MAC:
            _spawn_detached(["open", "-a", app])
            return {"ok": True, "out": f"درخواست باز کردن «{app}» ارسال شد."}
        xdg = shutil.which("xdg-open")
        if xdg:
            subprocess.Popen(
                xdg + " " + shlex.quote(app),
                shell=True,
                stdin=subprocess.DEVNULL,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                env=_desktop_env(),
                **_new_process_kwargs(detached=True),
            )
            return {"ok": True, "out": f"درخواست باز کردن «{app}» ارسال شد."}
        return {"ok": False, "error": "برنامه پیدا نشد و xdg-open هم نصب نیست."}
    except Exception as exc:
        return {"ok": False, "error": f"باز کردن برنامه ناموفق بود: {exc}"}


def open_terminal(command: str = "") -> dict:
    command = (command or "").strip()
    if IS_WIN:
        try:
            if shutil.which("wt.exe") or shutil.which("wt"):
                wt = shutil.which("wt.exe") or shutil.which("wt")
                argv = [wt, "cmd.exe", "/k", command] if command else [wt]
                _spawn_detached(argv)
            else:
                argv = ["cmd.exe", "/c", "start", "", "cmd.exe", "/k", command] if command else \
                    ["cmd.exe", "/c", "start", "", "cmd.exe"]
                _spawn_detached(argv)
            return {"ok": True, "out": "ترمینال ویندوز باز شد."}
        except Exception as exc:
            return {"ok": False, "error": f"ترمینال ویندوز باز نشد: {exc}"}
    if IS_MAC:
        try:
            STATE_DIR.mkdir(parents=True, exist_ok=True)
            script = STATE_DIR / f"terminal-{uuid.uuid4().hex[:8]}.command"
            body = "#!/bin/bash\n"
            if command:
                body += f"{command}\necho\necho '--- دستور تمام شد؛ Enter برای بستن ---'\nread -n 1 -s -r\n"
            body += "exec bash\n"
            script.write_text(body, encoding="utf-8")
            script.chmod(0o755)
            _spawn_detached(["open", "-a", "Terminal", str(script)])
            return {"ok": True, "out": "ترمینال مک باز شد."}
        except Exception as exc:
            return {"ok": False, "error": f"ترمینال مک باز نشد: {exc}"}
    if command:
        inner = f"{command}; echo; echo '--- دستور تمام شد؛ Enter برای بستن ---'; exec bash"
    else:
        inner = "exec bash"
    candidates: list[tuple[str, list[str]]] = []
    env_term = os.environ.get("TERMINAL")
    if env_term:
        candidates.append((env_term, [env_term, "-e", "bash", "-lc", inner]))
    for name in ["x-terminal-emulator", "gnome-terminal", "konsole", "xfce4-terminal",
                 "kitty", "alacritty", "wezterm", "xterm"]:
        exe = shutil.which(name)
        if not exe:
            continue
        if name == "gnome-terminal":
            argv = [exe, "--", "bash", "-lc", inner]
        elif name == "xfce4-terminal":
            argv = [exe, "--command", f"bash -lc {shlex.quote(inner)}"]
        elif name == "kitty":
            argv = [exe, "bash", "-lc", inner]
        elif name == "wezterm":
            argv = [exe, "start", "--", "bash", "-lc", inner]
        else:
            argv = [exe, "-e", "bash", "-lc", inner]
        candidates.append((name, argv))
    last_err = ""
    for name, argv in candidates:
        try:
            _spawn_detached(argv)
            return {"ok": True, "out": f"ترمینال «{Path(argv[0]).name}» باز شد."}
        except Exception as exc:
            last_err = f"{name}: {exc}"
    return {"ok": False, "error": f"ترمینال گرافیکی باز نشد (DISPLAY را بررسی کن). {last_err}"}


# ---------------------------------------------------------------------------------------------
# Managed agents
# ---------------------------------------------------------------------------------------------

def list_agents() -> dict:
    installed = [t for t in KNOWN_TOOLS if shutil.which(t)]
    # A few extra commands that are useful even if not in KNOWN_TOOLS
    extra_names = ["cmd", "powershell", "git", "node", "python"] if IS_WIN else ["bash", "tmux", "git", "node", "python3"]
    extra = [t for t in extra_names if shutil.which(t)]
    agents = []
    lines = ["ایجنت‌های مدیریت‌شده:"]
    if not _managed:
        lines.append("- (هیچ ایجنتی توسط جعفر اجرا نشده)")
    for aid, info in list(_managed.items()):
        pid = int(info.get("pid") or 0)
        alive = _pid_alive(pid)
        state = "در حال اجرا" if alive else "متوقف‌شده"
        agents.append({
            "id": aid,
            "kind": info.get("kind"),
            "pid": pid,
            "alive": alive,
            "cwd": info.get("cwd"),
            "cmd": info.get("cmd"),
            "started": info.get("started"),
        })
        lines.append(
            f"- {aid} [{info.get('kind')}] pid={pid} ({state}) | {info.get('cmd')} | {info.get('cwd') or '-'}"
        )
    # Also show external coding-agent processes running on the machine
    external = []
    markers = ["opencode", "hermes", "claude", "codex", "aider", "cursor-agent"]
    try:
        if IS_WIN:
            out = subprocess.run(
                ["tasklist", "/FO", "CSV", "/NH"],
                capture_output=True, text=True, timeout=4,
            ).stdout.splitlines()
            for line in out:
                cols = [c.strip('"') for c in line.split('","')]
                if len(cols) < 2:
                    continue
                name = cols[0].strip('"')
                pid_s = cols[1].strip('"')
                low = name.lower()
                if any(k in low for k in markers) and not any(str(a.get("pid")) == pid_s for a in agents):
                    external.append(f"- pid={pid_s} | {name}")
        else:
            ps_cmd = ["ps", "-axo", "pid=,etime=,command="] if IS_MAC else ["ps", "-eo", "pid=,etime=,args="]
            ps = subprocess.run(ps_cmd, capture_output=True, text=True, timeout=3).stdout.splitlines()
            for line in ps:
                parts = line.strip().split(None, 2)
                if len(parts) < 3:
                    continue
                pid_s, etime, args = parts
                low = args.lower()
                if any(k in low for k in markers):
                    if "ps -axo" in low or "ps -eo" in low or "agent.py" in low or "telegram_bot.py" in low:
                        continue
                    if any(str(a.get("pid")) == pid_s for a in agents):
                        continue
                    external.append(f"- pid={pid_s} زمان={etime} | {args[:180]}")
    except Exception:
        pass
    if external:
        lines.append("")
        lines.append("پروسه‌های ایجنت دیگر روی سیستم:")
        lines.extend(external[:20])
    lines.append("")
    lines.append("ابزارهای نصب‌شده: " + (", ".join(installed) if installed else "(هیچ‌کدام)"))
    return {
        "ok": True,
        "out": "\n".join(lines),
        "agents": agents,
        "external": external,
        "installed": installed,
        "commands": extra,
    }


def _agent_command(kind: str, prompt: str, command: str) -> tuple[str | None, str]:
    """Returns (shell_command or None, error_message)."""
    kind = (kind or "").strip()
    prompt = (prompt or "").strip()
    command = (command or "").strip()
    if command:
        return command, ""
    low = (kind or "opencode").lower()
    q = _q

    if low in ("shell", "bash", "sh", "terminal"):
        if not prompt:
            return None, "برای kind=shell باید prompt یا command بدهی."
        return prompt, ""

    aliases = {
        "open-code": "opencode", "open code": "opencode", "اوپن کد": "opencode",
        "هرمز": "hermes",
        "claude-code": "claude", "کلود": "claude",
        "کدکس": "codex",
    }
    low = aliases.get(low, low)
    exe = shutil.which(low) or low

    if low == "opencode":
        if not shutil.which("opencode"):
            return None, _missing_tool("opencode")
        if not prompt:
            return None, "برای OpenCode یک prompt بده (مثلاً: «باگ تست‌ها را بررسی کن») تا به‌صورت headless اجرا شود؛ یا در ترمینال بازش کن."
        return f"{q(exe)} run {q(prompt)}", ""
    if low == "hermes":
        if not shutil.which("hermes"):
            return None, _missing_tool("hermes")
        return (f"{q(exe)} {q(prompt)}" if prompt else q(exe)), ""
    if low == "claude":
        if not shutil.which("claude"):
            return None, _missing_tool("claude")
        return (f"{q(exe)} -p {q(prompt)}" if prompt else q(exe)), ""
    if low == "codex":
        if not shutil.which("codex"):
            return None, _missing_tool("codex")
        return (f"{q(exe)} exec {q(prompt)}" if prompt else q(exe)), ""
    if low == "aider":
        if not shutil.which("aider"):
            return None, _missing_tool("aider")
        return (f"{q(exe)} --message {q(prompt)}" if prompt else q(exe)), ""
    if low == "gemini":
        if not shutil.which("gemini"):
            return None, _missing_tool("gemini")
        return (f"{q(exe)} -p {q(prompt)}" if prompt else q(exe)), ""
    if shutil.which(kind):
        return (f"{q(kind)} {q(prompt)}" if prompt else q(kind)), ""
    if shutil.which(low):
        return (f"{q(low)} {q(prompt)}" if prompt else q(low)), ""
    installed = [t for t in KNOWN_TOOLS if shutil.which(t)]
    return None, f"ابزار «{kind}» نصب نیست. ابزارهای نصب‌شده: {', '.join(installed) or '(هیچ‌کدام)'}"


def _missing_tool(name: str) -> str:
    installed = [t for t in KNOWN_TOOLS if shutil.which(t)]
    return f"ابزار «{name}» روی لپ‌تاپ نصب نیست. ابزارهای نصب‌شده: {', '.join(installed) or '(هیچ‌کدام)'}"


async def start_agent(kind: str, prompt: str = "", command: str = "", cwd: str = "") -> dict:
    shell_cmd, error = _agent_command(kind, prompt, command)
    if not shell_cmd:
        return {"ok": False, "error": error}
    workdir = str(Path(cwd).expanduser()) if cwd else str(Path.home())
    if not Path(workdir).is_dir():
        return {"ok": False, "error": f"پوشه «{workdir}» وجود ندارد."}
    aid = uuid.uuid4().hex[:8]
    STATE_DIR.mkdir(parents=True, exist_ok=True)
    LOG_DIR.mkdir(parents=True, exist_ok=True)
    log_path = LOG_DIR / f"{aid}.log"
    try:
        log_file = open(log_path, "ab", buffering=0)
        proc = await asyncio.create_subprocess_shell(
            shell_cmd,
            cwd=workdir,
            stdin=asyncio.subprocess.DEVNULL,
            stdout=log_file,
            stderr=asyncio.subprocess.STDOUT,
            env=_desktop_env(),
            **_new_process_kwargs(),
        )
        log_file.close()
    except Exception as exc:
        return {"ok": False, "error": f"اجرای ایجنت ناموفق بود: {exc}"}
    _managed[aid] = {
        "id": aid,
        "kind": (kind or "custom"),
        "pid": proc.pid,
        "cmd": shell_cmd,
        "cwd": workdir,
        "started": time.strftime("%Y-%m-%d %H:%M:%S"),
        "log": str(log_path),
    }
    _save_state()
    # give it a moment to fail fast and report
    await asyncio.sleep(0.25)
    alive = _pid_alive(proc.pid)
    tail = _tail_file(log_path, 600)
    if not alive and tail:
        return {
            "ok": False,
            "error": f"ایجنت بلافاصله خارج شد:\n{tail}",
            "agent_id": aid,
        }
    return {
        "ok": True,
        "agent_id": aid,
        "out": f"ایجنت {kind} با شناسه {aid} شروع شد (PID {proc.pid})، پوشه: {workdir}",
    }


async def stop_agent(agent_id: str) -> dict:
    agent_id = (agent_id or "").strip()
    info = _managed.get(agent_id)
    if not info:
        return {"ok": False, "error": f"ایجنت با شناسه «{agent_id}» پیدا نشد."}
    pid = int(info.get("pid") or 0)
    if not _pid_alive(pid):
        _managed.pop(agent_id, None)
        _save_state()
        return {"ok": True, "out": "ایجنت از قبل متوقف شده بود."}
    _kill_pid(pid, signal.SIGTERM)
    for _ in range(15):
        await asyncio.sleep(0.1)
        if not _pid_alive(pid):
            break
    if _pid_alive(pid):
        _kill_pid(pid, signal.SIGKILL)
        await asyncio.sleep(0.1)
    _managed.pop(agent_id, None)
    _save_state()
    return {"ok": True, "out": f"ایجنت {agent_id} متوقف شد."}


def _tail_file(path: Path, max_chars: int = 8000) -> str:
    try:
        data = Path(path).read_bytes()
        return data[-max_chars:].decode("utf-8", errors="replace")
    except Exception:
        return ""


def agent_log(agent_id: str) -> dict:
    agent_id = (agent_id or "").strip()
    info = _managed.get(agent_id)
    log_path = Path(info.get("log")) if info else (LOG_DIR / f"{agent_id}.log")
    if not log_path.is_file():
        return {"ok": False, "error": f"لاگی برای «{agent_id}» پیدا نشد."}
    tail = _tail_file(log_path, 8000)
    return {"ok": True, "out": tail[-8000:] if tail else "(لاگ خالی است)"}


def sysinfo() -> dict:
    try:
        hostname = platform.node() or os.uname().nodename
    except Exception:
        hostname = "?"
    try:
        import psutil  # type: ignore
    except Exception:
        psutil = None

    up = "?"
    mem = ""
    load = "?"
    disk_txt = "?"
    if psutil is not None:
        try:
            uptime_s = max(0.0, time.time() - psutil.boot_time())
            up = f"{int(uptime_s // 86400)}d {int((uptime_s % 86400) // 3600)}h {int((uptime_s % 3600) // 60)}m"
            vm = psutil.virtual_memory()
            mem = f"{vm.available / 1024 / 1024 / 1024:.1f} GB آزاد از {vm.total / 1024 / 1024 / 1024:.1f} GB"
            try:
                disk = psutil.disk_usage(str(Path.home()))
                disk_txt = f"{disk.free / 1e9:.1f} GB آزاد از {disk.total / 1e9:.1f} GB"
            except Exception:
                pass
        except Exception:
            pass
    if up == "?":
        try:
            uptime_s = float(Path("/proc/uptime").read_text().split()[0])
            up = f"{int(uptime_s // 86400)}d {int((uptime_s % 86400) // 3600)}h {int((uptime_s % 3600) // 60)}m"
        except Exception:
            pass
    if not mem:
        try:
            kv = {}
            for line in Path("/proc/meminfo").read_text().splitlines():
                parts = line.split()
                if len(parts) >= 2:
                    kv[parts[0].rstrip(":")] = int(parts[1])
            total = kv.get("MemTotal", 0)
            avail = kv.get("MemAvailable", 0)
            if total:
                mem = f"{avail / 1024 / 1024:.1f} GB آزاد از {total / 1024 / 1024:.1f} GB"
        except Exception:
            pass
    try:
        if hasattr(os, "getloadavg"):
            load = "%.2f %.2f %.2f" % os.getloadavg()
    except Exception:
        pass
    if disk_txt == "?":
        try:
            disk = shutil.disk_usage(str(Path.home()))
            disk_txt = f"{disk.free / 1e9:.1f} GB آزاد از {disk.total / 1e9:.1f} GB"
        except Exception:
            disk_txt = "?"
    display = os.environ.get("WAYLAND_DISPLAY") or os.environ.get("DISPLAY") or ""
    if not display and (IS_WIN or IS_MAC):
        display = "دسکتاپ"
    info = {
        "hostname": hostname,
        "system": f"{platform.system()} {platform.release()} ({platform.machine()})",
        "user": os.environ.get("USER") or os.environ.get("USERNAME") or os.environ.get("LOGNAME") or "?",
        "uptime": up,
        "memory": mem or "?",
        "load": load,
        "cpus": os.cpu_count(),
        "disk_home": disk_txt,
        "display": display,
    }
    out = (
        f"🖥 {info['hostname']} — {info['system']}\n"
        f"👤 کاربر: {info['user']}\n"
        f"⏱ آپ‌تایم: {info['uptime']}\n"
        f"🧠 حافظه: {info['memory']}\n"
        f"📈 بار سیستم: {info['load']} ({info['cpus']} هسته)\n"
        f"💾 دیسک خانه: {info['disk_home']}\n"
        f"🪟 نمایش: {info['display'] or 'ندارد (headless)'}"
    )
    return {"ok": True, "out": out, "info": info}

# ---------------------------------------------------------------------------------------------
# Dispatcher
# ---------------------------------------------------------------------------------------------

async def handle(msg: dict) -> dict:
    kind = (msg.get("type") or "").strip()
    if kind == "run":
        return await run_shell(msg.get("command") or msg.get("cmd") or "", msg.get("cwd"), msg.get("timeout"))
    if kind == "shot":
        return await asyncio.to_thread(take_screenshot)
    if kind == "open_app":
        app = msg.get("app") or msg.get("name") or ""
        return await asyncio.to_thread(open_app, app)
    if kind == "open_terminal":
        return await asyncio.to_thread(open_terminal, msg.get("command") or "")
    if kind == "list_agents":
        return await asyncio.to_thread(list_agents)
    if kind == "start_agent":
        return await start_agent(
            msg.get("kind") or msg.get("name") or "opencode",
            msg.get("prompt") or "",
            msg.get("command") or "",
            msg.get("cwd") or "",
        )
    if kind == "stop_agent":
        return await stop_agent(msg.get("id") or msg.get("agent_id") or "")
    if kind == "agent_log":
        return await asyncio.to_thread(agent_log, msg.get("id") or msg.get("agent_id") or "")
    if kind == "sysinfo":
        return await asyncio.to_thread(sysinfo)
    if kind == "ping":
        return {"ok": True, "out": "pong"}
    return {"ok": False, "error": f"نوع دستور «{kind}» پشتیبانی نمی‌شود."}


# ---------------------------------------------------------------------------------------------
# WebSocket loop
# ---------------------------------------------------------------------------------------------

async def _connect(url: str, headers: dict):
    if websockets is None:
        raise RuntimeError("Missing dependency: pip install -r pc/requirements.txt")
    try:
        return await websockets.connect(url, additional_headers=headers, ping_interval=25, ping_timeout=20)
    except TypeError:
        # older websockets versions
        return await websockets.connect(url, extra_headers=headers, ping_interval=25, ping_timeout=20)


async def main() -> None:
    _load_state()
    url = os.environ.get("JAFAR_URL", "").strip()
    token = os.environ.get("JAFAR_TOKEN", "").strip()
    if not url or not token:
        print("Usage: JAFAR_URL=wss://<worker>.workers.dev JAFAR_TOKEN=<token> python pc/agent.py", file=sys.stderr)
        sys.exit(2)
    if websockets is None:
        print("Missing dependency: pip install -r pc/requirements.txt", file=sys.stderr)
        sys.exit(2)
    headers = {"Authorization": f"Bearer {token}"}
    print(f"[jafar] agent starting; relay={url}; host={os.uname().nodename}", flush=True)
    while True:
        try:
            async with await _connect(url, headers) as ws:
                print("[jafar] connected to relay", flush=True)
                async for raw in ws:
                    try:
                        msg = json.loads(raw)
                    except Exception:
                        continue
                    mid = msg.get("id")
                    try:
                        res = await handle(msg)
                    except Exception as exc:
                        res = {"ok": False, "error": f"خطای داخلی ایجنت: {exc}"}
                    try:
                        await ws.send(json.dumps({"id": mid, **res}, ensure_ascii=False))
                    except Exception:
                        break
        except asyncio.CancelledError:
            raise
        except Exception as exc:
            print(f"[jafar] relay disconnected ({exc}); reconnecting in 5s", flush=True)
        await asyncio.sleep(5)


if __name__ == "__main__":
    try:
        asyncio.run(main())
    except KeyboardInterrupt:
        pass
